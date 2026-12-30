package com.asterion.nexus

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.OpenableColumns
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** A companion-produced model is an expendable rendering workspace, not a
 * second Library original, a permanent imported derivative or a publication
 * request. Only the exact signed operation's verified bytes can be reopened.
 * Android may evict this workspace under pressure; the original card is
 * never placed in this cache or modified. */
internal object NexusCardRenderCache {
    data class Model(val uri:Uri,val sha:String,val length:Long)
    private val active=ConcurrentHashMap<String,Int>()
    private fun root(c:Context)=File(c.cacheDir,"nexus-card-models").apply{
        check(isDirectory||mkdirs()||isDirectory)
    }
    private fun validate(id:String,sha:String){
        require(id.matches(Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))&&
            sha.matches(Regex("[0-9a-f]{64}"))){"Invalid character workspace identity"}
    }
    private fun file(c:Context,id:String,sha:String):File{
        validate(id,sha);return File(File(root(c),id),sha+".glb")
    }
    internal fun locate(c:Context,uri:Uri):File{
        require(uri.scheme=="content"&&uri.authority==c.packageName+".card-render"&&
            uri.pathSegments.size==2&&uri.query==null&&uri.fragment==null)
        val f=file(c,uri.pathSegments[0],uri.pathSegments[1])
        require(f.isFile&&f.length()>0){"Temporary model was released; reopen the card"}
        return f
    }
    private fun digest(input:InputStream,stop:()->Unit={},output:java.io.OutputStream?=null,extent:Long):String{
        val md=MessageDigest.getInstance("SHA-256")
        val block=ByteArray(131072);var total=0L
        while(true){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Character model stopped")
            stop()
            val n=input.read(block);if(n<0)break
            if(n==0)throw IOException("Character model transfer stalled")
            total=Math.addExact(total,n.toLong());check(total<=extent){"Character model extent changed"}
            md.update(block,0,n);output?.write(block,0,n)
        }
        check(total==extent){"Incomplete character model"}
        return NexusCorpusProtocol.hex(md.digest())
    }
    fun stage(c:Context,id:String,sha:String,length:Long,input:InputStream,checkApproval:()->Unit):Model{
        require(length>0)
        val target=file(c,id,sha);val dir=requireNotNull(target.parentFile)
        check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        check(length<=dir.usableSpace){"Not enough temporary model workspace"}
        val partial=File.createTempFile("render-",".part",dir)
        try{
            partial.outputStream().use{output->
                check(digest(input,checkApproval,output,length)==sha){"Returned character model checksum mismatch"}
                output.fd.sync()
            }
            checkApproval()
            if(target.exists()){
                val existing=verified(c,id,sha,length)
                if(existing!=null)return existing
                check(target.delete()){"Invalid temporary character model could not be retired"}
            }
            check(partial.renameTo(target)){"Could not commit temporary character model"}
            val model=verified(c,id,sha,length)?:error("Temporary model failed independent readback")
            prune(c,id)
            return model
        }finally{partial.delete()}
    }
    fun verified(c:Context,id:String,sha:String,length:Long):Model?=runCatching{
        val target=file(c,id,sha)
        if(!target.isFile||target.length()!=length||length<=0)return null
        if(target.inputStream().use{digest(it,extent=length)}!=sha)return null
        target.setLastModified(System.currentTimeMillis())
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".card-render")
            .appendPath(id).appendPath(sha).build()
        Model(uri,sha,length)
    }.getOrNull()
    fun claim(uri:Uri){
        val id=uri.pathSegments.first();active.compute(id){_,n->(n?:0)+1}
    }
    fun release(c:Context,uri:Uri){
        if(uri.authority!=c.packageName+".card-render"||uri.pathSegments.size!=2)return
        val id=uri.pathSegments[0]
        val remaining=active.compute(id){_,n->if((n?:0)<=1)null else n!!-1}
        if(remaining==null)runCatching{
            val target=file(c,id,uri.pathSegments[1]);target.delete();target.parentFile?.delete()
        }
    }
    private fun prune(c:Context,keep:String){
        // Crash-abandoned workspaces are not originals. Keep a recently
        // returned result for recovery, release genuinely stale unclaimed
        // model workspaces; never enter other cache locations or live leases.
        val cutoff=System.currentTimeMillis()-24L*60*60*1000
        root(c).listFiles().orEmpty().filter{dir->
            dir.isDirectory&&dir.name!=keep&&dir.name.matches(Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))&&
                active[dir.name]==null&&dir.listFiles().orEmpty().all{it.isFile&&it.lastModified()<cutoff}
        }.forEach{it.deleteRecursively()}
    }
}

/** App-internal, read-only view over a verified ephemeral model. No grant to
 * other apps, arbitrary path resolution, write access or original access. */
class NexusCardRenderProvider:ContentProvider(){
    override fun onCreate()=true
    private fun selected(uri:Uri):File{
        check(Binder.getCallingUid()==Process.myUid()){"Character rendering is private to Nexus"}
        return NexusCardRenderCache.locate(requireNotNull(context),uri)
    }
    override fun getType(uri:Uri):String{selected(uri);return "model/gltf-binary"}
    override fun openFile(uri:Uri,mode:String):ParcelFileDescriptor{
        require(mode=="r");return ParcelFileDescriptor.open(selected(uri),ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):Cursor{
        val file=selected(uri)
        val fields=projection?.toList()?.toTypedArray()?:arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
        return MatrixCursor(fields).apply{addRow(fields.map{column->when(column){
            OpenableColumns.DISPLAY_NAME->"character.glb"
            OpenableColumns.SIZE->file.length()
            "last_modified"->file.lastModified()
            "mime_type"->"model/gltf-binary"
            else->null
        }}.toTypedArray())}
    }
    override fun insert(uri:Uri,values:ContentValues?):Uri?=throw UnsupportedOperationException()
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?):Int=throw UnsupportedOperationException()
}
