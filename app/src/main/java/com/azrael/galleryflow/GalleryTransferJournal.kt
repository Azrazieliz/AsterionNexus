package com.azrael.galleryflow

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.security.MessageDigest

/** Private temporary acquisition checkpoint. It is not a second Library.
 * A receipt belongs to one exact admitted selection. The bytes are forced
 * before publication of the receipt; a failed handoff retains the original.
 * Successful registry recovery also cleans a checkpoint left by process death.
 */
internal class GalleryTransferJournal private constructor(
    private val dir:File, private val binding:String,
    private val handle:RandomAccessFile, private val lock:FileLock
):Closeable{
    data class Receipt(val name:String,val mime:String,val bytes:Long,val sha:String)
    val payload=File(dir,"original.part")
    private val record=AtomicFile(File(dir,"verified.json"))
    private var committed=false
    fun recover(check:()->Unit):Receipt?{
        check()
        val saved=try{JSONObject(record.readFully().toString(Charsets.UTF_8))}
            catch(_:java.io.FileNotFoundException){null}
            catch(_:org.json.JSONException){null}
        if(saved==null||saved.optString("binding")!=binding||
            !payload.isFile||payload.length()<=0||
            saved.optLong("bytes",-1)!=payload.length()||
            !saved.optString("sha").matches(Regex("[0-9a-f]{64}"))||
            saved.optString("name").isBlank()||saved.optString("mime").isBlank()){
            complete();return null
        }
        val digest=MessageDigest.getInstance("SHA-256")
        payload.inputStream().buffered().use{input->
            val buffer=ByteArray(128*1024)
            while(true){check();val n=input.read(buffer);if(n<0)break;if(n>0)digest.update(buffer,0,n)}
        }
        if(hex(digest.digest())!=saved.getString("sha")){complete();return null}
        check()
        committed=true
        return Receipt(saved.getString("name"),saved.getString("mime"),saved.getLong("bytes"),saved.getString("sha"))
    }
    fun commit(receipt:Receipt){
        require(payload.isFile&&payload.length()==receipt.bytes&&receipt.bytes>0&&
            receipt.sha.matches(Regex("[0-9a-f]{64}")))
        val data=JSONObject().put("binding",binding).put("name",receipt.name).put("mime",receipt.mime)
            .put("bytes",receipt.bytes).put("sha",receipt.sha).toString().toByteArray(Charsets.UTF_8)
        val out=record.startWrite()
        try{out.write(data);record.finishWrite(out);committed=true}
        catch(e:Exception){record.failWrite(out);throw e}
    }
    fun discardUncommitted(){if(!committed){record.delete();payload.delete()}}
    fun complete(){record.delete();payload.delete();committed=false}
    override fun close(){try{lock.release()}finally{handle.close()}}
    companion object{
        private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it)}
        private fun hash(value:String)=hex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))
        internal fun identity(media:MediaRef):String=hash(JSONArray().put(media.source.wireName)
            .put(media.galleryStableId).put(media.stableId).put(media.normalizedUrl)
            .put(media.referer).put(media.kind.name).put(media.mimeHint)
            .put(media.provider).put(media.archivePassword).put(media.archiveVideosOnly)
            .put(media.expectedArchivePhotos).put(media.expectedOriginalWidth).put(media.expectedOriginalHeight)
            .put(media.expectedOriginalBytes).put(media.publicationArea).toString())
        fun open(context:Context,media:MediaRef):GalleryTransferJournal{
            val root=File(context.noBackupFilesDir,"nexus-gallery-transfer-v1")
            val key=hash(JSONArray().put(media.source.wireName).put(media.galleryStableId).put(media.stableId).toString())
            val locks=File(root,"locks")
            require(locks.isDirectory||locks.mkdirs()){"Transfer checkpoint storage unavailable"}
            val handle=RandomAccessFile(File(locks,key.take(4)+".lock"),"rw")
            try{
                val lock=try{handle.channel.tryLock()}catch(_:OverlappingFileLockException){null}
                    ?:throw IOException("Selected transfer checkpoint is in use")
                try{
                    val dir=File(root,key)
                    require(dir.isDirectory||dir.mkdirs()){"Transfer checkpoint directory unavailable"}
                    return GalleryTransferJournal(dir,identity(media),handle,lock)
                }catch(e:Throwable){lock.release();throw e}
            }catch(e:Throwable){handle.close();throw e}
        }
    }
}
