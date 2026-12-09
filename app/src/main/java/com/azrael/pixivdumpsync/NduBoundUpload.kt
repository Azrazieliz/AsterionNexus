package com.azrael.pixivdumpsync

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.security.MessageDigest
import java.util.Locale

/** Exact source manifest and account/path-bound multipart receipts. The
 * provider's acknowledged MD5 for each part is retained; a local receipt
 * alone never counts as final publication. No original bytes or login
 * cookies are kept in the journal. */
internal object NduBoundUpload {
    data class Part(val bytes:Int,val md5:String,val sha256:String)
    data class Plan(val bytes:Long,val md5:String,val sha256:String,val parts:List<Part>){
        init{
            require(bytes>0&&md5.matches(Regex("[0-9a-f]{32}"))&&sha256.matches(Regex("[0-9a-f]{64}")))
            require(parts.isNotEmpty()&&parts.size<=1024&&parts.sumOf{it.bytes.toLong()}==bytes)
        }
    }
    fun hex(raw:ByteArray)=raw.joinToString(""){"%02x".format(Locale.ROOT,it.toInt() and 255)}
    fun active(stop:()->Boolean){
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Cloud publication interrupted")
    }
    fun scan(c:Context,uri:Uri,stop:()->Boolean,expectedSha:String?=null,expectedBytes:Long?=null):Plan{
        val size=c.contentResolver.openFileDescriptor(uri,"r")?.use{it.statSize}?:-1L
        require(size in 1..128L*1024*1024*1024&&(expectedBytes==null||expectedBytes==size)){"Invalid or changed source extent"}
        return c.contentResolver.openInputStream(uri)?.buffered()?.use{scan(it,size,NduTeraboxClient.chunkSizeFor(size),stop,expectedSha)}
            ?:throw IOException("Original stream unavailable")
    }
    internal fun scan(input:InputStream,size:Long,chunk:Int,stop:()->Boolean,expectedSha:String?=null):Plan{
        require(size>0&&chunk>0&&(size-1)/chunk<1024)
        val wholeMd5=MessageDigest.getInstance("MD5");val wholeSha=MessageDigest.getInstance("SHA-256")
        val parts=ArrayList<Part>();val buffer=ByteArray(128*1024);var received=0L
        while(received<size){
            active(stop)
            val extent=minOf(chunk.toLong(),size-received).toInt()
            val md5=MessageDigest.getInstance("MD5");val sha=MessageDigest.getInstance("SHA-256")
            var left=extent
            while(left>0){
                active(stop)
                val n=input.read(buffer,0,minOf(left,buffer.size))
                if(n<=0)throw EOFException("Original truncated or made no progress")
                wholeMd5.update(buffer,0,n);wholeSha.update(buffer,0,n)
                md5.update(buffer,0,n);sha.update(buffer,0,n);left-=n
            }
            parts.add(Part(extent,hex(md5.digest()),hex(sha.digest())));received+=extent
        }
        active(stop)
        if(input.read()!=-1)throw IOException("Original grew during manifest preparation")
        val digest=hex(wholeSha.digest())
        require(expectedSha==null||digest==expectedSha){"Original does not match registered SHA-256"}
        return Plan(size,hex(wholeMd5.digest()),digest,parts)
    }
    fun copyPart(input:InputStream,output:OutputStream?,part:Part,stop:()->Boolean){
        val sha=MessageDigest.getInstance("SHA-256");val md5=MessageDigest.getInstance("MD5")
        val buffer=ByteArray(128*1024);var left=part.bytes
        while(left>0){
            active(stop)
            val n=input.read(buffer,0,minOf(left,buffer.size))
            if(n<=0)throw EOFException("Original truncated during upload")
            output?.write(buffer,0,n);sha.update(buffer,0,n);md5.update(buffer,0,n);left-=n
        }
        require(hex(sha.digest())==part.sha256&&hex(md5.digest())==part.md5){"Original changed after exact upload manifest"}
    }
    fun verifyStream(input:InputStream,plan:Plan,stop:()->Boolean){
        for(part in plan.parts)copyPart(input,null,part,stop)
        active(stop)
        require(input.read()==-1){"Original grew after exact upload manifest"}
    }
    class Session private constructor(private val record:AtomicFile,private val handle:RandomAccessFile,
        private val lease:FileLock,private val plan:Plan,private val binding:String):Closeable{
        private var value:JSONObject?=load()
        private fun load():JSONObject?{
            val row=try{JSONObject(record.readFully().toString(Charsets.UTF_8))}
                catch(_:FileNotFoundException){return null}
                catch(_:org.json.JSONException){return null}
            if(row.optInt("version")!=1||row.optString("binding")!=binding||
                row.optString("sha256")!=plan.sha256||row.optLong("bytes")!=plan.bytes||
                row.optString("md5")!=plan.md5||row.optJSONArray("parts")==null||
                row.optString("uploadId").isBlank()||row.optString("uploadId").length>1024)return null
            val hashes=row.getJSONArray("parts")
            if(hashes.length()>plan.parts.size)return null
            for(i in 0 until hashes.length())if(hashes.optString(i)!=plan.parts[i].md5)return null
            return row
        }
        val uploadId:String? get()=value?.getString("uploadId")
        val count:Int get()=value?.getJSONArray("parts")?.length()?:0
        fun begin(id:String){
            require(id.isNotBlank()&&id.length<=1024&&id.none{it.isISOControl()})
            value=JSONObject().put("version",1).put("binding",binding).put("bytes",plan.bytes)
                .put("sha256",plan.sha256).put("md5",plan.md5).put("uploadId",id).put("parts",JSONArray())
            persist()
        }
        fun acknowledged(index:Int,md5:String){
            val row=checkNotNull(value);val hashes=row.getJSONArray("parts")
            require(index==hashes.length()&&index in plan.parts.indices&&md5==plan.parts[index].md5)
            hashes.put(md5);persist()
        }
        private fun persist(){
            val stream=record.startWrite()
            try{stream.write(checkNotNull(value).toString().toByteArray(Charsets.UTF_8));record.finishWrite(stream)}
            catch(e:Exception){record.failWrite(stream);throw e}
        }
        fun clear(){record.delete();value=null}
        override fun close(){try{lease.release()}finally{handle.close()}}
        companion object{
            fun open(c:Context,account:String,host:String,path:String,plan:Plan):Session{
                require(account.matches(Regex("[A-Za-z0-9._:-]{1,128}")))
                val binding=hex(MessageDigest.getInstance("SHA-256").digest(
                    JSONArray().put("ndu-bound-upload/1").put(account).put(host).put(path)
                        .put(plan.sha256).put(plan.bytes).put(plan.parts.first().bytes)
                        .toString().toByteArray(Charsets.UTF_8)))
                val root=File(c.noBackupFilesDir,"nexus-upload-checkpoints-v1")
                require(root.isDirectory||root.mkdirs()||root.isDirectory)
                val handle=RandomAccessFile(File(root,binding+".lock"),"rw")
                try{
                    val lease=try{handle.channel.tryLock()}catch(_:OverlappingFileLockException){null}
                        ?:throw IOException("This exact publication is already active")
                    try{return Session(AtomicFile(File(root,binding+".json")),handle,lease,plan,binding)}
                    catch(e:Throwable){lease.release();throw e}
                }catch(e:Throwable){handle.close();throw e}
            }
        }
    }
}
