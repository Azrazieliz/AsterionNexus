package com.asterion.nexus

import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.locks.ReentrantLock

/** Prove that the actual existing execution lease is idle before treating
 * a retained running marker as stale. Never create or replace the lock. */
internal object NexusExistingLearningLease {
    fun <T> tryIdle(file:File,inProcess:ReentrantLock,inspect:()->T):T?{
        // The global mutex is reentrant but the native lease is not.
        // Never open a second channel on the existing owner's lock.
        if(inProcess.isHeldByCurrentThread||!inProcess.tryLock())return null
        try{
            require(file.canonicalFile==file)
            val path=file.toPath()
            val noFollow=LinkOption.NOFOLLOW_LINKS
            if(Files.notExists(path,noFollow))return null
            require(Files.isRegularFile(path,noFollow))
            return FileChannel.open(path,StandardOpenOption.WRITE,noFollow).use{channel->
                val active=try{channel.tryLock()}catch(_:OverlappingFileLockException){null}
                active?.use{inspect()}
            }
        }finally{inProcess.unlock()}
    }
}
