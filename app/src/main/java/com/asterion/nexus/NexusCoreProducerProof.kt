package com.asterion.nexus

import android.os.CancellationSignal
import android.system.Os
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/** Read-only integrated model verification reused across ordinary Core
 * images. An immutable process-local inode witness is only a byte-hash
 * optimization; live ordinary route checks and native signed opening remain
 * independently required. A changed or writable file is rehashed. */
internal object NexusCoreProducerProof {
    private data class Pin(val device:Long,val inode:Long,val bytes:Long,val modified:String,val changed:Long,val digest:String)
    private var witness:Pair<File,Pin>?=null
    private fun pin(file:File,bytes:Long,digest:String):Pin?=runCatching{
        if(file.canonicalFile!=file||!file.isFile)return@runCatching null
        val stat=Os.stat(file.path)
        val attr=Files.readAttributes(file.toPath(),BasicFileAttributes::class.java)
        if(stat.st_size!=bytes||stat.st_nlink.toLong()!=1L||stat.st_mode and 0x92!=0||attr.size()!=bytes)return@runCatching null
        Pin(stat.st_dev,stat.st_ino,stat.st_size,attr.lastModifiedTime().toString(),stat.st_ctime,digest)
    }.getOrNull()
    @Synchronized fun matches(file:File,bytes:Long,digest:String,signal:CancellationSignal,current:()->Unit,
                                     verify:()->Boolean):Boolean {
        signal.throwIfCanceled();current()
        val before=pin(file,bytes,digest)
        if(before!=null&&witness==(file to before))return true
        witness=null
        if(!verify())return false
        val after=pin(file,bytes,digest)
        if(before!=null&&after!=before)return false
        if(after!=null)witness=file to after
        signal.throwIfCanceled();current()
        return true
    }
}
