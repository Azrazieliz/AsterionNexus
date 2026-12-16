package com.asterion.nexus

import android.system.Os
import android.system.StructStat
import java.io.File
import java.io.FileInputStream

/** A change detector for an already reviewed private original. This
 * snapshot alone is never evidence that a file had the expected bytes. */
internal data class NexusPrivateFileStamp(val device:Long,val inode:Long,val bytes:Long,val mode:Int,
    val links:Long,val modified:Long,val modifiedNs:Long,val changed:Long,val changedNs:Long){
    constructor(s:StructStat):this(s.st_dev,s.st_ino,s.st_size,s.st_mode,s.st_nlink.toLong(),
        s.st_mtime,s.st_mtim.tv_nsec,s.st_ctime,s.st_ctim.tv_nsec)
    // Coarse timestamps and recent writes always get another full read.
    fun reusable(nowSeconds:Long)=links==1L && modifiedNs in 1L..999999999L &&
        changedNs in 1L..999999999L && changed>0L && changed<nowSeconds-1L
    fun current(input:FileInputStream,file:File)=runCatching{
        input.fd.valid() && this==NexusPrivateFileStamp(Os.fstat(input.fd)) && this==NexusPrivateFileStamp(Os.lstat(file.path))
    }.getOrDefault(false)
}
