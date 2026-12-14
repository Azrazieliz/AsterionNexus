package com.azrael.pixivdumpsync

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.azrael.pixivdumpsync.TorrentVerifiedExport.Receipt
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale

/** A queued path can never identify an existing Downloads file by name.
 * The ticket is an app-private, per-attempt reservation generated *before*
 * insertion. It is never a user's basename, and is replaced on publication. */
internal class TorrentPendingCopy(private val c:Context,private val id:String,
                                  private val journal:TorrentMediaJournal){
    private val resolver=c.contentResolver
    private val collection=MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    private fun folder(row:Receipt):String{
        val parent=row.path.substringBeforeLast('/',"")
        return Environment.DIRECTORY_DOWNLOADS+"/Asterion/Torrents/$id/"+
            if(parent.isEmpty())"" else "$parent/"
    }
    private fun extension(row:Receipt)=row.path.substringAfterLast('.',"")
        .lowercase(Locale.ROOT).takeIf{it.matches(Regex("[a-z0-9]{1,16}"))}?:"bin"
    private fun temporaryName(row:Receipt)="NexusPending-"+row.ticket+"."+extension(row)

    private fun locate(row:Receipt):Uri?{
        require(row.prepared&&row.ticket.isNotEmpty())
        val name=temporaryName(row)
        val relative=folder(row)
        val args=Bundle().apply{
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING,MediaStore.MATCH_INCLUDE)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                MediaStore.Downloads.DISPLAY_NAME+"=? AND "+MediaStore.Downloads.RELATIVE_PATH+"=?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,arrayOf(name,relative))
        }
        val projection=arrayOf(MediaStore.Downloads._ID,MediaStore.Downloads.DISPLAY_NAME,
            MediaStore.Downloads.RELATIVE_PATH,MediaStore.Downloads.IS_PENDING,
            MediaStore.MediaColumns.OWNER_PACKAGE_NAME)
        val cursor=resolver.query(collection,projection,args,null)
            ?:throw IOException("Cannot check the pending Downloads row")
        return cursor.use{result->
            if(!result.moveToFirst())return@use null
            val found=ContentUris.withAppendedId(collection,result.getLong(0))
            check(result.getString(1)==name&&result.getString(2)==relative&&result.getInt(3)==1&&
                result.getString(4)==c.packageName&&!result.moveToNext()){
                "Ambiguous or unowned Downloads row. No bytes changed."
            }
            found
        }
    }

    private fun bind(reservation:Receipt,active:()->Unit):Receipt{
        val prior=locate(reservation)
        if(reservation.uri.isNotEmpty()){
            check(prior?.toString()==reservation.uri){"Original pending row unavailable. Private copy retained."}
            return reservation
        }
        val uri=prior?:run{
            val mime=MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension(reservation))
                ?:"application/octet-stream"
            val values=ContentValues().apply{
                put(MediaStore.Downloads.DISPLAY_NAME,temporaryName(reservation))
                put(MediaStore.Downloads.MIME_TYPE,mime)
                put(MediaStore.Downloads.RELATIVE_PATH,folder(reservation))
                put(MediaStore.Downloads.IS_PENDING,1)
            }
            active()
            resolver.insert(collection,values)?:throw IOException("Cannot reserve the selected Downloads file")
        }
        // Save the returned URI before the first byte, even if a pause
        // arrived during insert. A lost insert reply is recovered by locate.
        val row=journal.advance(reservation,reservation.copy(uri=uri.toString()))
        check(locate(row)==uri){"Downloads did not retain the exact reserved file"}
        return row
    }

    fun resume(row:Receipt,source:File,active:()->Unit):Receipt{
        val bound=bind(row,active)
        val uri=Uri.parse(bound.uri)
        active()
        val descriptor=resolver.openFileDescriptor(uri,"rw")
            ?:throw IOException("Cannot resume the private Downloads copy")
        ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use{target->
            // 'rw', never 'w': no truncation. A non-seekable or changed
            // destination remains intact for review, not silently overwritten.
            val channel=target.channel
            val offset=channel.size()
            check(offset in 0L..bound.size)
            source.inputStream().buffered(131_072).use{input->
                val prefix=resolver.openInputStream(uri)
                    ?:throw IOException("Cannot reopen pending export")
                prefix.use{
                    check(channel.position(offset).position()==offset)
                    TorrentPrefixCopy.resume(input,it,offset,target,bound.size,bound.sha256,active)
                }
            }
            target.flush()
            channel.force(true)
            check(channel.size()==row.size){"Pending export length changed"}
        }
        active()
        check(source.length()==row.size && locate(bound)==uri &&
            resolver.openInputStream(uri)?.use{
                TorrentExportIntegrity.matches(it,row.size,row.sha256,active)
            }==true){"Pending export failed independent verification"}
        return journal.advance(bound,bound.copy(ticket=""))
    }
}

/** Verify every already-written byte against the exact private source before
 * appending. No whole-file copies and no reliance on a stale byte counter. */
internal object TorrentPrefixCopy {
    fun resume(input:InputStream,prefix:InputStream,offset:Long,output:OutputStream,
               size:Long,expected:String,active:()->Unit){
        require(offset in 0L..size)
        val hash=MessageDigest.getInstance("SHA-256")
        val bytes=ByteArray(131_072)
        val old=ByteArray(bytes.size)
        var done=0L
        while(done<offset){
            active()
            val count=prefix.read(old,0,minOf(offset-done,old.size.toLong()).toInt())
            check(count>0){"Pending export ended before the measured offset"}
            var read=0
            while(read<count){
                val n=input.read(bytes,read,count-read)
                check(n>0){"Selected source is incomplete"}
                read+=n
            }
            for(index in 0 until count)if(bytes[index]!=old[index])
                throw IOException("Pending bytes do not match. Existing files retained.")
            hash.update(bytes,0,count)
            done+=count
        }
        check(prefix.read()==-1){"Pending export changed during verification"}
        while(done<size){
            active()
            val count=input.read(bytes,0,minOf(size-done,bytes.size.toLong()).toInt())
            check(count>0){"Selected source is incomplete"}
            output.write(bytes,0,count)
            hash.update(bytes,0,count)
            done+=count
        }
        check(input.read()==-1&&hash.digest().joinToString(""){"%02x".format(it)}==expected){
            "Selected source changed since its private integrity review"
        }
    }
}
