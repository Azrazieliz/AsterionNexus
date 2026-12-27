package com.asterion.nexus

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Migration of an obsolete disposable cache only. Never touch Registry
 * originals, explicit pins, user files, or a pending publication workspace. */
internal object NexusVerifiedOriginalCache {
    fun clearLegacy(c:Context){
        val directory=File(c.cacheDir.canonicalFile,"asterion-verified-original-cache")
        if(directory!=directory.canonicalFile||!directory.isDirectory)return
        for(file in directory.listFiles().orEmpty()){
            if(Thread.currentThread().isInterrupted)return
            if(!file.name.matches(Regex("[a-f0-9]{64}[.]original|verified-[A-Za-z0-9._-]+[.]part")))continue
            if(file==file.canonicalFile&&Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS))
                file.delete()
        }
        directory.delete() // only succeeds when empty
    }
}
