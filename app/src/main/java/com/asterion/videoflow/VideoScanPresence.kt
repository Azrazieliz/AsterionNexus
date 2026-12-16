package com.asterion.videoflow

import android.content.Context
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** An OS-held presence signal, not a persisted claim that work is running.
 * Android releases the lock on process death. No source, URL, title, account,
 * authorization or pending request is stored or restored by this signal. */
internal class VideoScanPresence(private val directory:File,private val process:String){
    init{require(process.matches(Regex("[0-9]+")))}
    private var channel:FileChannel?=null
    private var lock:java.nio.channels.FileLock?=null
    private var users=0

    fun enter():Closeable=synchronized(localSignals){
        if(users==0){
            check(directory.isDirectory||directory.mkdirs()||directory.isDirectory)
            val path=File(directory,"scan-$process.lock").absolutePath
            check(path !in localActive)
            val opened=RandomAccessFile(path,"rw").channel
            try{
                // Only brief shared status reads can hold this process's
                // signal before its first entry. Wait for that read rather
                // than dropping the presence of the whole scan.
                lock=opened.lock()
                channel=opened
                localActive.add(path)
            }catch(failure:Exception){opened.close();throw failure}
        }
        users++
        val closed=AtomicBoolean(false)
        Closeable{
            if(closed.compareAndSet(false,true))leave()
        }
    }
    private fun leave()=synchronized(localSignals){
        check(users>0)
        if(--users==0){
            try{lock?.release()}finally{
                lock=null
                try{channel?.close()}finally{
                    channel=null
                    localActive.remove(File(directory,"scan-$process.lock").absolutePath)
                }
            }
        }
    }

    companion object{
        private val localSignals=Any()
        private val localActive=hashSetOf<String>()
        /** Unlocked files are stopped/terminated processes, never live work.
         * Do not delete a signal while another process could be opening it. */
        fun running(directory:File):Boolean?=synchronized(localSignals){
            // Do not open a second descriptor for our own locked inode:
            // closing it can release POSIX locks held by this same process.
            if(localActive.any{File(it).parent==directory.absolutePath})return@synchronized true
            if(!directory.exists())return@synchronized false
            val files=directory.listFiles()?:return@synchronized null
            var unknown=false
            val signals=files.filter{it.name.matches(Regex("scan-[0-9]+\\.lock"))}
            if(signals.size>256)return@synchronized null
            for(file in signals){
                try{
                    RandomAccessFile(file,"rw").channel.use{channel->
                        try{
                            // Status readers may coexist across Android
                            // processes. Their shared probes must never be
                            // mistaken for an exclusive scanner presence.
                            val lease=channel.tryLock(0L,Long.MAX_VALUE,true)?:return@synchronized true
                            lease.release()
                        }catch(_:OverlappingFileLockException){return@synchronized true}
                    }
                }catch(_:Exception){unknown=true}
            }
            if(unknown)null else false
        }
    }
}

/** Observability must not change provider admission or break an existing scan. */
internal object VideoScanStatus{
    private val processSignals=ConcurrentHashMap<String,VideoScanPresence>()
    private fun directory(context:Context)=File(context.noBackupFilesDir,"video-scan-presence")
    fun running(context:Context):Boolean?=VideoScanPresence.running(directory(context))
    fun <T> during(context:Context,scan:()->T):T{
        val directory=directory(context)
        val signal=processSignals.getOrPut(directory.absolutePath){
            VideoScanPresence(directory,android.os.Process.myPid().toString())
        }
        val presence=runCatching{signal.enter()}.getOrNull()
        return try{scan()}finally{runCatching{presence?.close()}}
    }
}
