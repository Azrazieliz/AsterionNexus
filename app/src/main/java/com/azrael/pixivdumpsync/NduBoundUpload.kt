package com.azrael.pixivdumpsync

import android.content.Context
import com.asterion.nexus.NexusPhoneBudget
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
    internal const val MAX_JOURNAL_BYTES=256*1024
    internal const val MAX_SOURCE_BYTES=128L*1024*1024*1024
    internal const val JOURNAL_ROOM=2L*MAX_JOURNAL_BYTES
    /** Private stage bytes and upload scratch are different resources.
     * Even when the original is already staged we need the largest single
     * part and headroom for the journal and its atomic replacement. */
    internal fun transferRoom(length:Long):Long{
        require(length in 1..MAX_SOURCE_BYTES)
        return minOf(length,NduTeraboxClient.chunkSizeFor(length).toLong())+JOURNAL_ROOM
    }
    internal fun freeAfterTransfer(c:Context,room:Long):Long{
        require(room>JOURNAL_ROOM)
        // Android generally puts these under one private volume. Also
        // check the actual scratch and journal roots if they differ.
        if(NexusPhoneBudget.spendable(c.cacheDir)<room||
            NexusPhoneBudget.spendable(c.noBackupFilesDir)<JOURNAL_ROOM)return -1L
        return NexusPhoneBudget.spendable(c.filesDir)-room
    }

    data class Part(val bytes:Int,val md5:String,val sha256:String)
    data class Plan(val bytes:Long,val md5:String,val sha256:String,val parts:List<Part>){
        init{
            require(bytes>0&&md5.matches(Regex("[0-9a-f]{32}"))&&sha256.matches(Regex("[0-9a-f]{64}")))
            require(parts.isNotEmpty()&&parts.size<=1024&&parts.sumOf{it.bytes.toLong()}==bytes)
        }
    }
    internal fun folderStageName(folderId:Long,sha:String,finalName:String):String{
        require(folderId>0&&sha.matches(Regex("[0-9a-f]{64}")))
        require(NduTeraboxClient.safeFileName(finalName)==finalName)
        return "nexus-folder-"+hex(MessageDigest.getInstance("SHA-256")
            .digest((folderId.toString()+"\n"+sha+"\n"+finalName).toByteArray(Charsets.UTF_8)))
    }
    internal fun operationStageName(folderId:Long,sha:String,finalName:String,operation:String):String{
        // Root identity zero is valid only for the explicit account-scoped
        // operation path; ordinary acquisition category binding stays unchanged.
        require(folderId>=0&&sha.matches(Regex("[0-9a-f]{64}"))&&operation.matches(Regex("[0-9a-f]{64}")))
        require(finalName.isNotBlank()&&finalName.length<=255&&finalName!="."&&finalName!=".."&&
            finalName.none{it=='/'||it=='\\'||it.isISOControl()})
        return "nexus-folder-"+hex(MessageDigest.getInstance("SHA-256")
            .digest(("operation\n"+operation+"\n"+folderId+"\n"+sha+"\n"+finalName).toByteArray(Charsets.UTF_8)))
    }
    internal fun requireStageName(name:String,sha:String,folderId:Long?,finalName:String?){
        require(if(folderId==null)name.startsWith("nexus-"+sha+"-") else
            finalName!=null&&name==folderStageName(folderId,sha,finalName)){
            "Exact content-addressed staging path required"
        }
    }
    fun hex(raw:ByteArray)=raw.joinToString(""){"%02x".format(Locale.ROOT,it.toInt() and 255)}
    fun active(stop:()->Boolean){
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Cloud publication interrupted")
    }
    fun scan(c:Context,uri:Uri,stop:()->Boolean,expectedSha:String?=null,expectedBytes:Long?=null,
             progress:(Long,Long)->Unit={_,_->}):Plan{
        val observed=try{c.contentResolver.openFileDescriptor(uri,"r")?.use{it.statSize}?:-1L}
            catch(e:IOException){if(expectedBytes==null)throw e else -1L}
        // A pipe-backed SAF document may report -1. A previously observed
        // exact byte extent is sufficient because scan verifies every byte,
        // EOF and the supplied digest, not a metadata-only length estimate.
        val size=if(observed>=0)observed else expectedBytes?:-1L
        require(size in 1..MAX_SOURCE_BYTES&&(expectedBytes==null||expectedBytes==size)){"Invalid or changed source extent"}
        return c.contentResolver.openInputStream(uri)?.buffered()?.use{
            scan(it,size,NduTeraboxClient.chunkSizeFor(size),stop,expectedSha){bytes->progress(bytes,size)}
        }
            ?:throw IOException("Original stream unavailable")
    }
    internal fun scan(input:InputStream,size:Long,chunk:Int,stop:()->Boolean,expectedSha:String?=null,
                      observed:(Long)->Unit={}):Plan{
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
            observed(received)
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
    fun verifyStream(input:InputStream,plan:Plan,stop:()->Boolean)=verifyMeasured(input,plan,stop){}
    internal fun verifyMeasured(input:InputStream,plan:Plan,stop:()->Boolean,observed:(Long)->Unit){
        var checked=0L
        for(part in plan.parts){
            copyPart(input,null,part,stop)
            checked+=part.bytes
            observed(checked)
        }
        active(stop)
        require(input.read()==-1){"Original grew after exact upload manifest"}
    }
    private const val MAX_REPLACEMENTS=3
    private fun validId(id:String)=id.isNotBlank()&&id.length<=1024&&id.none{it.isISOControl()}
    private fun idDigest(id:String)=hex(MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8)))
    internal fun initial(plan:Plan,binding:String,id:String):JSONObject{
        require(validId(id))
        return JSONObject().put("version",2).put("binding",binding).put("bytes",plan.bytes)
            .put("sha256",plan.sha256).put("md5",plan.md5).put("uploadId",id).put("parts",JSONArray())
            .put("retired",JSONArray())
    }
    private fun verifyParts(parts:JSONArray,plan:Plan){
        require(parts.length()<=plan.parts.size)
        for(i in 0 until parts.length())require(parts.getString(i)==plan.parts[i].md5)
    }
    internal fun validateState(row:JSONObject,plan:Plan,binding:String):JSONObject{
        val version=row.getInt("version")
        require(version in 1..2&&row.getString("binding")==binding&&row.getString("sha256")==plan.sha256&&
            row.getLong("bytes")==plan.bytes&&row.getString("md5")==plan.md5&&validId(row.getString("uploadId"))){
            "Existing upload journal does not match the exact original"
        }
        verifyParts(row.getJSONArray("parts"),plan)
        if(version==1){
            // Preserve every acknowledged part of the previous schema.
            require(!row.has("retired"))
            return JSONObject(row.toString()).put("version",2).put("retired",JSONArray())
        }
        val retired=row.getJSONArray("retired")
        require(retired.length()<=MAX_REPLACEMENTS)
        val seen=hashSetOf(idDigest(row.getString("uploadId")))
        for(i in 0 until retired.length()){
            val record=retired.getJSONObject(i)
            val id=record.getString("uploadIdSha256")
            require(id.matches(Regex("[0-9a-f]{64}"))&&seen.add(id)&&
                record.getString("operation") in setOf("Upload part","Finalize upload")&&record.getInt("code")!=0)
            verifyParts(record.getJSONArray("parts"),plan)
        }
        return row
    }
    internal fun mayRenegotiate(row:JSONObject,operation:String,code:Int):Boolean =
        operation in setOf("Upload part","Finalize upload")&&code!=0&&code !in setOf(-6,-9,2)&&
            row.getJSONArray("retired").length()<MAX_REPLACEMENTS
    /** A rejection alone never proves expiry. Archive old acknowledgements
     * only after authenticated negotiation returns a distinct provider ID.
     * The old ID is not a permission to finalize a new session. */
    internal fun replacement(prior:JSONObject,plan:Plan,binding:String,oldId:String,newId:String,
                             operation:String,code:Int):JSONObject{
        val current=validateState(prior,plan,binding)
        require(current.getString("uploadId")==oldId&&validId(newId)&&newId!=oldId&&mayRenegotiate(current,operation,code))
        val next=initial(plan,binding,newId)
        val retired=JSONArray(current.getJSONArray("retired").toString())
        val newDigest=idDigest(newId)
        for(i in 0 until retired.length())require(retired.getJSONObject(i).getString("uploadIdSha256")!=newDigest){
            "Provider returned a previously rejected upload ID"
        }
        retired.put(JSONObject().put("uploadIdSha256",idDigest(oldId)).put("operation",operation)
            .put("code",code).put("parts",JSONArray(current.getJSONArray("parts").toString())))
        return next.put("retired",retired)
    }
    class Session private constructor(private val record:AtomicFile,private val handle:RandomAccessFile,
        private val lease:FileLock,private val plan:Plan,private val binding:String,private val scratch:File):Closeable{
        private var value:JSONObject?=load()
        private fun load():JSONObject?{
            // Check the exact opened inode before allocating. A missing
            // file can begin a session; a failed read of an existing
            // checkpoint or its atomic backup cannot.
            val input=try{record.openRead()}catch(e:FileNotFoundException){
                if(record.baseFile.exists()||File(record.baseFile.path+".bak").exists())throw e
                return null
            }
            val bytes=input.use{
                val size=it.channel.size()
                require(size in 1L..MAX_JOURNAL_BYTES.toLong()){"Invalid retained upload journal"}
                val data=ByteArray(size.toInt())
                DataInputStream(it).readFully(data)
                require(it.read()==-1){"Upload journal changed during recovery"}
                data
            }
            // Invalid existing receipts are not permission to discard them
            // and allocate a different provider session.
            return validateState(JSONObject(bytes.toString(Charsets.UTF_8)),plan,binding)
        }
        val uploadId:String? get()=value?.getString("uploadId")
        val count:Int get()=value?.getJSONArray("parts")?.length()?:0
        fun begin(id:String){
            require(value==null){"Existing upload session must be reconciled before replacement"}
            persist(initial(plan,binding,id))
        }
        fun canReplace(operation:String,code:Int)=value?.let{mayRenegotiate(it,operation,code)}==true
        fun replaceRejected(oldId:String,newId:String,operation:String,code:Int){
            persist(replacement(checkNotNull(value),plan,binding,oldId,newId,operation,code))
        }
        fun acknowledged(index:Int,md5:String){
            val row=JSONObject(checkNotNull(value).toString());val hashes=row.getJSONArray("parts")
            require(index==hashes.length()&&index in plan.parts.indices&&md5==plan.parts[index].md5)
            hashes.put(md5);persist(row)
        }
        private fun persist(next:JSONObject){
            validateState(next,plan,binding)
            val bytes=next.toString().toByteArray(Charsets.UTF_8)
            require(bytes.size in 1..MAX_JOURNAL_BYTES)
            require(NexusPhoneBudget.spendable(checkNotNull(record.baseFile.parentFile))>=MAX_JOURNAL_BYTES){
                "Insufficient space for the upload checkpoint"
            }
            val stream=record.startWrite()
            try{stream.write(bytes);record.finishWrite(stream)}
            catch(e:Exception){record.failWrite(stream);throw e}
            value=next
        }
        /** Only the holder of this exact durable session can reuse its
         * transient part file. Provider acknowledgement stays in the journal. */
        fun partFile():File{
            removeScratch(scratch)
            require(scratch.createNewFile()){"Upload part scratch unavailable"}
            return scratch
        }
        fun clear(){record.delete();value=null;removeScratch(scratch)}
        override fun close(){try{removeScratch(scratch)}finally{try{lease.release()}finally{handle.close()}}}
        companion object{
            private fun removeScratch(file:File){
                val path=file.toPath()
                if(java.nio.file.Files.exists(path,java.nio.file.LinkOption.NOFOLLOW_LINKS)){
                    require(java.nio.file.Files.isRegularFile(path,java.nio.file.LinkOption.NOFOLLOW_LINKS)){"Unsafe upload scratch identity"}
                    java.nio.file.Files.delete(path)
                }
            }
            private fun scratchRoot(c:Context)=File(c.cacheDir,"nexus-upload-parts-v1").apply{
                require(isDirectory||mkdirs()||isDirectory)
            }
            /** Recover scratch files left by process death, using the same
             * OS session lease. Never delete a part held by an active writer. */
            fun reapScratch(c:Context,maximum:Int){
                val root=File(c.noBackupFilesDir,"nexus-upload-checkpoints-v1")
                if(!root.isDirectory)return
                val scratch=scratchRoot(c)
                var visited=0
                java.nio.file.Files.newDirectoryStream(scratch.toPath(),"*.part").use{paths->
                    for(path in paths){
                        if(visited++>=maximum)break
                        val name=path.fileName.toString().removeSuffix(".part")
                        if(!name.matches(Regex("[0-9a-f]{64}")))continue
                        val lock=File(root,name+".lock")
                        if(!lock.isFile)continue
                        runCatching{
                            RandomAccessFile(lock,"rw").use{handle->
                                val lease=try{handle.channel.tryLock()}catch(_:OverlappingFileLockException){null}
                                if(lease!=null)lease.use{removeScratch(path.toFile())}
                            }
                        }
                    }
                }
            }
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
                    try{
                        val scratch=File(scratchRoot(c),binding+".part")
                        removeScratch(scratch)
                        return Session(AtomicFile(File(root,binding+".json")),handle,lease,plan,binding,scratch)
                    }
                    catch(e:Throwable){lease.release();throw e}
                }catch(e:Throwable){handle.close();throw e}
            }
        }
    }
}
