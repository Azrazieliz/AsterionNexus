package com.asterion.nexus

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import java.io.InterruptedIOException
import java.security.MessageDigest
import com.openlocal.office.core.FgTeraboxDocumentsProvider

/** The existing persisted SAF source grant is the authority for device I/O.
 * This adapter performs only exact document enumeration, revision checks and
 * byte verification, never semantic interpretation or copied library imports. */
internal object NexusCorpusDevice{
    private val P=NexusCorpusProtocol
    private val columns=arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE,DocumentsContract.Document.COLUMN_SIZE,DocumentsContract.Document.COLUMN_LAST_MODIFIED)
    data class Entry(val id:String,val name:String,val mime:String,val bytes:Long,val modified:Long){
        val directory get()=mime==DocumentsContract.Document.MIME_TYPE_DIR
    }
    data class Page(val entries:List<Entry>,val more:Boolean)
    fun trees(c:Context)=NexusSourceRegistry(c).roots().filter{
        it.authority!=FgTeraboxDocumentsProvider.AUTHORITY&&DocumentsContract.isTreeUri(it)
    }
    fun requireTree(c:Context,raw:String):Uri{
        val tree=Uri.parse(raw)
        P.require(raw.length<=4096&&tree.scheme=="content"&&tree.query==null&&tree.fragment==null&&
            trees(c).any{it==tree},"REVOKED","Persistent Nexus device folder permission is unavailable")
        return tree
    }
    fun root(c:Context,raw:String)=DocumentsContract.getTreeDocumentId(requireTree(c,raw))
    private fun valid(id:String)=id.isNotBlank()&&id.length<=4096&&id.none{it.isISOControl()}
    fun document(c:Context,raw:String,id:String):Uri{
        val tree=requireTree(c,raw)
        P.require(valid(id),"INTEGRITY","Invalid provider document identity")
        return DocumentsContract.buildDocumentUriUsingTree(tree,id)
    }
    fun assetId(tree:String,id:String)="device:"+P.digest(P.canonical(org.json.JSONArray().put(Uri.parse(tree).authority).put(id)))
    fun revision(tree:String,e:Entry)=P.digest(P.canonical(org.json.JSONArray().put(assetId(tree,e.id)).put(e.bytes).put(e.modified).put(e.mime)))
    private fun row(r:android.database.Cursor):Entry{
        val id=r.getString(0);val name=r.getString(1);val mime=r.getString(2)
        P.require(valid(id)&&name!=null&&name.isNotBlank()&&mime!=null&&mime.isNotBlank(),"INTEGRITY","Incomplete device document metadata")
        val bytes=if(r.isNull(3))-1L else r.getLong(3)
        val modified=if(r.isNull(4))-1L else r.getLong(4)
        return Entry(id,name,NexusRegistry.canonicalComicMime(name,mime),bytes,modified)
    }
    fun stat(c:Context,tree:String,id:String):Entry{
        val uri=document(c,tree,id)
        val actual=c.contentResolver.query(uri,columns,null,null,null)?.use{r->
            P.require(r.moveToFirst(),"UNAVAILABLE","Document is no longer available")
            val result=row(r)
            P.require(result.id==id&&!r.moveToNext(),"INTEGRITY","Provider returned another document")
            result
        }?:throw NexusCorpusProtocol.Denied("UNAVAILABLE","Device document metadata unavailable")
        requireTree(c,tree)
        return actual
    }
    fun children(c:Context,raw:String,id:String,page:Int,size:Int,stop:()->Boolean):Page{
        val tree=requireTree(c,raw)
        P.require(valid(id)&&page in 1..100000&&size in 1..256,"SCHEMA","Invalid directory continuation")
        val uri=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id)
        val offset=Math.multiplyExact(page-1,size)
        val resolver=c.contentResolver
        val args=Bundle().apply{
            putInt(ContentResolver.QUERY_ARG_OFFSET,offset);putInt(ContentResolver.QUERY_ARG_LIMIT,size+1)
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS,arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID))
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION,ContentResolver.QUERY_SORT_DIRECTION_ASCENDING)
        }
        var cursor=resolver.query(uri,columns,args,null)?:throw NexusCorpusProtocol.Denied("UNAVAILABLE","Device folder unavailable")
        val honoured=cursor.extras.getStringArray(ContentResolver.EXTRA_HONORED_ARGS).orEmpty().toSet()
        if(ContentResolver.QUERY_ARG_OFFSET !in honoured&&ContentResolver.QUERY_ARG_LIMIT in honoured){
            cursor.close();cursor=resolver.query(uri,columns,null,null,null)
                ?:throw NexusCorpusProtocol.Denied("UNAVAILABLE","Device folder unavailable")
        }
        val list=ArrayList<Entry>(size)
        var more=false
        cursor.use{r->
            val actual=r.extras.getStringArray(ContentResolver.EXTRA_HONORED_ARGS).orEmpty().toSet()
            if(offset>0&&ContentResolver.QUERY_ARG_OFFSET !in actual&&!r.moveToPosition(offset-1))return Page(emptyList(),false)
            while(r.moveToNext()){
                if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Device inventory interrupted")
                if(list.size==size){more=true;break}
                val e=row(r)
                P.require(e.id!=id,"INTEGRITY","Document provider returned its own folder")
                list.add(e)
            }
        }
        requireTree(c,raw)
        return Page(list,more)
    }
    fun verify(c:Context,tree:String,id:String,expectedRevision:String,stop:()->Boolean):String{
        val before=stat(c,tree,id)
        P.require(!before.directory&&before.bytes>0&&before.modified>0&&revision(tree,before)==expectedRevision,
            "STALE","Device original changed or provider has no stable extent/revision")
        // The exact existing device proof remains usable if all provider
        // identity/extent/revision fields still match; no repeated full read.
        val retained=NexusRegistry(c).corpusReadDatabase().use{db->
            db.rawQuery("SELECT sha256 FROM device_content_proofs WHERE tree_uri=? AND document_id=? AND bytes=? AND modified=? AND mime=?",
                arrayOf(tree,id,before.bytes.toString(),before.modified.toString(),before.mime)).use{if(it.moveToFirst())it.getString(0)else null}
        }
        if(retained!=null&&P.sha.matches(retained)&&!stop()&&stat(c,tree,id)==before)return retained
        val uri=document(c,tree,id)
        val sha=MessageDigest.getInstance("SHA-256")
        var count=0L
        c.contentResolver.openInputStream(uri)?.use{input->
            val bytes=ByteArray(256*1024);var empty=0
            while(true){
                if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Device verification stopped")
                val n=input.read(bytes)
                if(n<0)break
                if(n==0){if(++empty>8)throw java.io.IOException("Device stream made no progress");continue}
                empty=0
                P.require(n<=before.bytes-count,"INTEGRITY","Device original extent changed")
                sha.update(bytes,0,n);count+=n
            }
        }?:throw NexusCorpusProtocol.Denied("UNAVAILABLE","Device original stream unavailable")
        P.require(!stop()&&count==before.bytes&&stat(c,tree,id)==before,"STALE","Device original changed during verification")
        val digest=P.hex(sha.digest())
        NexusRegistry(c).registerVerifiedDevice(tree,id,digest,count,before.modified,before.mime,before.name)
        return digest
    }
    /** Only a seekable descriptor can satisfy the exact native read contract.
     * A nonseekable provider is reported unavailable, not silently staged. */
    fun open(c:Context,tree:String,id:String,extent:Long,modified:Long,mime:String,signal:CancellationSignal?):ParcelFileDescriptor{
        val before=stat(c,tree,id)
        P.require(before.bytes==extent&&before.modified==modified&&before.mime==mime&&!before.directory,
            "STALE","Device original revision changed")
        val fd=c.contentResolver.openFileDescriptor(document(c,tree,id),"r",signal)
            ?:throw NexusCorpusProtocol.Denied("UNAVAILABLE","Device original descriptor unavailable")
        try{
            P.require(OsConstants.S_ISREG(Os.fstat(fd.fileDescriptor).st_mode),"UNSUPPORTED","Device provider lacks a seekable original descriptor")
            Os.lseek(fd.fileDescriptor,0,OsConstants.SEEK_SET)
            return fd
        }catch(e:Exception){fd.close();throw e}
    }
}
