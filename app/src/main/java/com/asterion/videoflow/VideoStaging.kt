package com.asterion.videoflow

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

/**
 * Resume bytes must not remain in Android's evictable cache directory.
 * Migrate older .part, .ytdl, validators and completed staging files before
 * starting either extractor. Never delete the only existing copy.
 */
internal object VideoStaging {
    /**
     * Explicitly cancelled video only. root is the app-owned staging root,
     * never the MediaStore Downloads folder. A paused/retry job must NOT call
     * this method. Refuse path traversal, symbolic-link escapes and any other
     * job's directory.
     */
    fun discardCancelled(root:File,id:Long):Long {
        if(id<=0L || !root.isDirectory)return 0L
        val base=runCatching{root.canonicalFile}.getOrNull()?:return 0L
        val directory=File(base,id.toString())
        if(!directory.isDirectory)return 0L
        val target=runCatching{directory.canonicalFile}.getOrNull()?:return 0L
        if(target.parentFile!=base)return 0L
        var deleted=0L
        val prefix=target.path+File.separator
        for(entry in directory.walkBottomUp()){
            val resolved=runCatching{entry.canonicalPath}.getOrNull()?:continue
            if(resolved!=target.path && !resolved.startsWith(prefix))continue
            if(entry.isFile){
                val size=entry.length().coerceAtLeast(0L)
                if(entry.delete())deleted+=size
            }else if(entry.isDirectory)entry.delete()
        }
        return deleted
    }

    private fun sameBytes(first:File,second:File):Boolean{
        if(!first.isFile || !second.isFile ||
            first.length()!=second.length())return false
        fun checksum(file:File):ByteArray {
            val sha=java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use{input->
                val buf=ByteArray(256*1024)
                while(true){
                    val n=input.read(buf)
                    if(n<0)break
                    if(n>0)sha.update(buf,0,n)
                }
            }
            return sha.digest()
        }
        return runCatching{
            java.security.MessageDigest.isEqual(
                checksum(first),checksum(second))
        }.getOrDefault(false)
    }

    fun prepare(legacyCache:File, durable:File):File {
        if(!durable.isDirectory && !durable.mkdirs())
            throw IOException("Unable to create durable video staging directory")
        if(!durable.canWrite())
            throw IOException("Durable video staging directory is not writable")
        if(legacyCache.isDirectory && legacyCache.canonicalPath!=durable.canonicalPath) {
            val oldFiles=legacyCache.listFiles().orEmpty().filter{it.isFile && it.length()>0L}
            val duplicates=HashSet<File>()
            // An earlier download may have resumed in this durable stage
            // and selected different bytes. Length does not choose the
            // current revision. On a conflict, neither replace the durable
            // file nor graft other cache sidecars onto its current payload.
            for(old in oldFiles){
                val destination=File(durable,old.name)
                val existing=try{
                    Files.readAttributes(destination.toPath(),BasicFileAttributes::class.java,NOFOLLOW_LINKS)
                }catch(_:NoSuchFileException){null}
                if(existing!=null){
                    if(!existing.isRegularFile||!sameBytes(old,destination))return durable
                    duplicates.add(old)
                }
            }
            for(old in oldFiles){
                val destination=File(durable,old.name)
                if(old in duplicates){
                    // The overlap preflight may have checked other files
                    // since this one. Do not remove the cache copy if the
                    // durable copy became unavailable or changed.
                    if(!Files.isRegularFile(destination.toPath(),NOFOLLOW_LINKS)||!sameBytes(old,destination))
                        throw IOException("Durable video staging changed during migration")
                    old.delete()
                    continue
                }
                val temporary=File(durable,"."+old.name+".migrating")
                if(temporary.exists() && !temporary.delete())
                    throw IOException("Unable to recover staging migration")
                try {
                    old.inputStream().buffered().use{input->
                        FileOutputStream(temporary).use{output->
                            input.copyTo(output,256*1024)
                            output.fd.sync()
                        }
                    }
                    if(!sameBytes(old,temporary))
                        throw IOException("Incomplete migration of resumable video bytes")
                    if(!Files.notExists(destination.toPath(),NOFOLLOW_LINKS))
                        throw IOException("Durable video staging changed during migration")
                    Files.move(temporary.toPath(),destination.toPath())
                    // The synced, verified private copy now has its durable
                    // name; the cache copy is redundant only at this point.
                    old.delete()
                } finally {
                    if(temporary.exists())temporary.delete()
                }
            }
        }
        return durable
    }
}
