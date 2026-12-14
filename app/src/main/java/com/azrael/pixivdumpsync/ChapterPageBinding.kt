package com.azrael.pixivdumpsync

import com.asterion.nexus.NexusOriginalStore
import com.asterion.videoflow.DirectRangeJournal
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.ZipFile

/** Cache evidence, not a second archive authority. The ordinal is one part
 * of the selected identity; no unbound legacy page can be relabelled. */
internal data class ChapterPageBinding(
    val selection:String, val entry:String, val size:Long, val sha256:String, val strongTag:String
) {
    companion object {
        private val hex=Regex("[0-9a-f]{64}")
        fun selection(series:String,chapter:String,chapterIndex:Int,image:String,pageIndex:Int)=
            NexusOriginalStore.sourceKey(listOf("nexus-comic-page-v1",series,chapter,chapterIndex.toString(),
                image,pageIndex.toString()).joinToString(":"){NexusOriginalStore.sourceKey(it)})

        /** Only private receipts carry the validator. A portable CBZ contains
         * source and content digests, not publisher locators or ETags. */
        fun read(file:File,expected:String):ChapterPageBinding? {
            if(!file.isFile || file.length() !in 1..65536L)return null
            return runCatching{
                DataInputStream(file.inputStream().buffered()).use{input->
                    require(input.readUTF()=="comic-page/1")
                    val value=ChapterPageBinding(input.readUTF(),input.readUTF(),input.readLong(),
                        input.readUTF(),input.readUTF())
                    require(input.read()==-1 && value.selection==expected && value.size>128 &&
                        hex.matches(value.sha256) && value.entry.isNotBlank() &&
                        DirectRangeJournal.strong(value.strongTag))
                    value
                }
            }.getOrNull()
        }

        fun sha256(file:File,stop:()->Boolean):String=file.inputStream().use{input->
            copyDigest(input,null,file.length(),stop)
        }

        fun copyDigest(input:InputStream,sink:OutputStream?,expected:Long,stop:()->Boolean):String {
            val digest=MessageDigest.getInstance("SHA-256")
            val buffer=ByteArray(131072)
            var remaining=expected
            while(true){
                if(stop() || Thread.currentThread().isInterrupted)throw CancellationException("Archive paused")
                val n=input.read(buffer)
                if(n<0)break
                check(n>0 && n<=remaining){"Comic page extent changed"}
                sink?.write(buffer,0,n)
                digest.update(buffer,0,n)
                remaining-=n
            }
            check(remaining==0L){"Comic page was truncated"}
            return digest.digest().joinToString(""){"%02x".format(it)}
        }
    }

    fun save(file:File){
        val next=File(file.parentFile,file.name+".new")
        try{
            next.outputStream().use{stream->
                val out=DataOutputStream(stream)
                out.writeUTF("comic-page/1")
                out.writeUTF(selection)
                out.writeUTF(entry)
                out.writeLong(size)
                out.writeUTF(sha256)
                out.writeUTF(strongTag)
                out.flush()
                stream.fd.sync()
            }
            Files.move(next.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        }finally{next.delete()}
    }

    /** Called only after same-resource strong ETag revalidation. Avoid
     * retaining a second library-sized cache after a successful archive. */
    fun materialize(target:File,previous:ZipFile?,stop:()->Boolean):Boolean {
        if(target.isFile && target.length()==size && Companion.sha256(target,stop)==sha256)return true
        val archive=previous?:return false
        val item=archive.getEntry(entry)?:return false
        if(item.isDirectory || item.size!=size)return false
        val partial=File(target.parentFile,target.name+".previous")
        try{
            val copied=archive.getInputStream(item).use{input->
                partial.outputStream().use{output->copyDigest(input,output,size,stop)}
            }
            if(copied!=sha256)return false
            Files.move(partial.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
            return true
        }catch(_:IOException){return false}
        finally{partial.delete()}
    }
}
