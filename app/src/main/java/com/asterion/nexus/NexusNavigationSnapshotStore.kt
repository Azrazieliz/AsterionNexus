package com.asterion.nexus

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Local, exact activity-owned state outside Android's shared Binder buffer.
 * Each active task has a separate slot: preferences written by another task
 * cannot replace a suspended task's private route. A slot never grants access
 * and its contents still pass the ordinary route/selector validation. */
internal class NexusNavigationSnapshotStore(private val directory:File){
    companion object{
        private val slotPattern=Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val digestPattern=Regex("[0-9a-f]{64}")
        fun validSlot(slot:String)=slotPattern.matches(slot)
        private fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString(""){ "%02x".format(it.toInt() and 255) }
    }
    fun write(slot:String,trail:String):String?{
        if(!validSlot(slot))return null
        return runCatching{
            check(directory.isDirectory||directory.mkdirs())
            val bytes=trail.toByteArray(Charsets.UTF_8)
            val checksum=digest(bytes)
            val temporary=File.createTempFile("trail-",".tmp",directory)
            try{
                FileOutputStream(temporary).use{it.write(bytes);it.fd.sync()}
                Files.move(temporary.toPath(),File(directory,slot).toPath(),
                    StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
                checksum
            }finally{temporary.delete()}
        }.getOrNull()
    }
    fun read(slot:String,expectedDigest:String):String?{
        if(!validSlot(slot)||!digestPattern.matches(expectedDigest))return null
        return runCatching{
            val bytes=File(directory,slot).readBytes()
            if(digest(bytes)==expectedDigest)String(bytes,Charsets.UTF_8) else null
        }.getOrNull()
    }
    fun remove(slot:String){
        if(validSlot(slot))runCatching{File(directory,slot).delete()}
    }
}
