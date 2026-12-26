package com.asterion.nexus

import android.os.CancellationSignal
import android.system.Os
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/** Reuse a verified *private, read-only, singly linked* original while its
 * exact inode and modification identity remain unchanged. After restart or
 * any change, hash the full source again. A legacy hard link never receives
 * this fast path; live Library revision checks still occur independently. */
internal object NexusE08VisualSpool {
    private data class Pin(val device:Long,val inode:Long,val size:Long,val modified:String,val changed:Long,val sha:String)
    private val witnesses=HashMap<File,Pair<File,Pin>>()
    private fun pin(file:File,bytes:Long,sha:String):Pin?=runCatching {
        require(file.canonicalFile==file&&file.isFile)
        val st=Os.stat(file.path)
        val attr=Files.readAttributes(file.toPath(),BasicFileAttributes::class.java)
        if(st.st_size!=bytes||st.st_nlink.toLong()!=1L||st.st_mode and 0x92!=0||attr.size()!=bytes)return@runCatching null
        Pin(st.st_dev,st.st_ino,st.st_size,attr.lastModifiedTime().toString(),st.st_ctime,sha)
    }.getOrNull()
    @Synchronized fun matches(file:File,bytes:Long,sha:String,signal:CancellationSignal):Boolean {
        signal.throwIfCanceled()
        val before=pin(file,bytes,sha)
        val directory=checkNotNull(file.parentFile)
        if(before!=null&&witnesses[directory]==(file to before))return true
        witnesses.remove(directory)
        if(!NexusOriginalStore.matches(file,bytes,sha){signal.throwIfCanceled()})return false
        val after=pin(file,bytes,sha)
        if(before!=null){
            if(after!=before)return false
            witnesses[directory]=file to before
        }
        signal.throwIfCanceled()
        return true
    }
    @Synchronized fun forget(file:File){file.parentFile?.let{witnesses.remove(it)}}
}
