package com.asterion.nexus

import android.content.Context
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import java.util.function.BooleanSupplier

/** Reclaims only this adapter's expendable private copies, never Registry
 * originals or application jobs. A held lease covers creation, verification,
 * and the consumer's use of the prepared file, including another process. */
internal object NexusProcessingScratch {
    private val pattern=Regex("media-[a-f0-9]{32}")
    private val monitor=Any()
    private val active=mutableSetOf<File>()

    internal class Lease(
        private val dir:File, private val handle:RandomAccessFile, private val lock:FileLock
    ):Closeable {
        val file=File(dir,"source.part")
        override fun close(){
            synchronized(monitor){
                if(dir !in active)return
                val removed=runCatching{Files.deleteIfExists(file.toPath())}.isSuccess
                try { lock.release() } finally {
                    try { handle.close() } finally { active.remove(dir) }
                }
                if(removed)removeEmpty(dir)
            }
        }
    }

    private fun removeEmpty(dir:File){
        runCatching{Files.deleteIfExists(File(dir,"lease").toPath());Files.deleteIfExists(dir.toPath())}
    }

    internal fun reclaim(root:File,stop:()->Boolean){
        // No listing proportional to the cache. Reclaim a bounded number
        // per real preparation, under the same creation gate as new leases.
        Files.newDirectoryStream(root.toPath(),"media-*").use{paths->
            for(path in paths.asSequence().take(128)){
                if(stop()||Thread.currentThread().isInterrupted)return
                val dir=path.toFile()
                synchronized(monitor){
                    if(dir in active||!pattern.matches(dir.name)||!Files.isDirectory(path,NOFOLLOW_LINKS))
                        return@synchronized
                    val marker=File(dir,"lease").toPath()
                    val data=File(dir,"source.part").toPath()
                    if(!Files.exists(marker,NOFOLLOW_LINKS)){
                        // Death before acquiring the lease cannot leave data.
                        // Don't touch a directory with a missing marker but
                        // surviving bytes (e.g. partial Android cache eviction).
                        if(!Files.exists(data,NOFOLLOW_LINKS))runCatching{Files.deleteIfExists(path)}
                        return@synchronized
                    }
                    if(!Files.isRegularFile(marker,NOFOLLOW_LINKS)||
                        (Files.exists(data,NOFOLLOW_LINKS)&&!Files.isRegularFile(data,NOFOLLOW_LINKS)))
                        return@synchronized
                    runCatching{
                        RandomAccessFile(marker.toFile(),"rw").use{handle->
                            val lock=try{handle.channel.tryLock()}catch(_:OverlappingFileLockException){null}
                            if(lock!=null)lock.use{
                                Files.deleteIfExists(data)
                                removeEmpty(dir)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun <T> creationGate(context:Context,stop:BooleanSupplier,block:()->T):T {
        // This is not a publication folder lane. Archive adapters may
        // already hold one of those hashed locks when opening scratch.
        val path=File(context.filesDir.canonicalFile,"nexus-media-scratch-admission.lock")
        if(path!=path.canonicalFile)throw IOException("Private media preparation unavailable")
        return synchronized(monitor){
            fun active(){
                if(stop.asBoolean||Thread.currentThread().isInterrupted)
                    throw java.io.InterruptedIOException("Media preparation stopped")
            }
            active()
            RandomAccessFile(path,"rw").use{handle->
                var lock:FileLock?=null
                while(lock==null){
                    active()
                    lock=handle.channel.tryLock()
                    if(lock==null){
                        try{Thread.sleep(25L)}catch(_:InterruptedException){
                            Thread.currentThread().interrupt()
                            active()
                        }
                    }
                }
                checkNotNull(lock).use{active();block()}
            }
        }
    }

    internal fun obtain(context:Context,stop:BooleanSupplier,admit:()->Unit):Lease =
        creationGate(context,stop){
            val root=File(context.cacheDir.canonicalFile,"nexus-processing-v2")
            if((!root.mkdir()&&!root.isDirectory)||root!=root.canonicalFile)
                throw IOException("Private media preparation unavailable")
            reclaim(root,stop::getAsBoolean)
            admit()
            val dir=File(root,"media-"+UUID.randomUUID().toString().replace("-",""))
            if(!dir.mkdir())throw IOException("Cannot reserve media scratch")
            var handle:RandomAccessFile?=null
            try {
                val opened=RandomAccessFile(File(dir,"lease"),"rw")
                handle=opened
                val lease=opened.channel.tryLock()?:throw IOException("Cannot reserve media scratch")
                active.add(dir)
                Lease(dir,opened,lease)
            }catch(error:Throwable){
                try{handle?.close()}finally{removeEmpty(dir)}
                throw error
            }
        }
}
