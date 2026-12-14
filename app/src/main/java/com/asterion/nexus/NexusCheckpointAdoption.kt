package com.asterion.nexus

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

/** Private immutable vault slots. A damaged slot can be repaired from the
 * exact same authenticated packet, without unlinking another job's inode.
 * The enclosing owner holds the learning lease and validates the complete
 * signed packet and the encrypted stream terminator before calling this. */
internal object NexusCheckpointAdoption {
    private val metadata=setOf("capsule.json","request.json","progress.json","approval.json")
    private val span=Regex("acquisition-span-[0-9a-f]{64}")
    private fun regular(path:File):Boolean{
        require(path.canonicalFile==path)
        if(Files.notExists(path.toPath(),LinkOption.NOFOLLOW_LINKS))return false
        require(Files.isRegularFile(path.toPath(),LinkOption.NOFOLLOW_LINKS)){"Checkpoint entry is not a private regular file"}
        return true
    }
    fun inspect(dir:File,allowed:(String)->Boolean){
        require(dir.canonicalFile==dir&&Files.isDirectory(dir.toPath(),LinkOption.NOFOLLOW_LINKS))
        Files.newDirectoryStream(dir.toPath()).use{entries->
            for(entry in entries){
                val name=entry.fileName.toString()
                require((name in metadata||span.matches(name))&&allowed(name)&&regular(entry.toFile())){
                    "The private checkpoint contains unrelated files. Its contents were not replaced."
                }
            }
        }
    }

    /** Rename an already verified exact private entry. Never overwrite
     * bytes in place: surviving hard links retain their previous inode.
     * A failed atomic move is a refusal, not a copy-and-delete fallback. */
    fun repair(ready:File,target:File,correct:(File)->Boolean):Boolean{
        require(ready!=target&&ready.name==target.name&&(ready.name in metadata||span.matches(ready.name)))
        val exists=regular(target)
        if(exists&&correct(target))return false
        require(regular(ready)&&correct(ready)){"An authenticated replacement is unavailable"}
        Files.move(ready.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        return true
    }
    fun identical(file:File,expected:ByteArray):Boolean{
        if(file.length()!=expected.size.toLong())return false
        return file.inputStream().use{input->
            val buffer=ByteArray(16384)
            try{
                var at=0
                while(at<expected.size){
                    val n=input.read(buffer,0,minOf(buffer.size,expected.size-at))
                    if(n<=0)return@use false
                    for(i in 0 until n)if(buffer[i]!=expected[at+i])return@use false
                    at+=n
                }
                input.read()==-1
            }finally{buffer.fill(0)}
        }
    }
}
