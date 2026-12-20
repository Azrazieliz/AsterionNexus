package com.asterion.nexus

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Only the verified private cache is replaceable. The protected original is
 * opened by the caller for read-only access. Reviewer and edition are not
 * learned from the file or the fact that its SHA matches. */
internal object NexusApprovedAnalysisCache {
    fun restore(dest:File, sha:String, bytes:Long,
                read:((InputStream)->Unit)->Unit, current:()->Unit,
                verify:(File)->Unit, publish:(()->Unit)->Boolean) {
        require(bytes>0 && sha.matches(Regex("[a-f0-9]{64}")) && dest.name==sha+".asterion")
        require(dest.absoluteFile==dest.canonicalFile)
        current()
        val pending=File.createTempFile("restore-", ".asterion", dest.parentFile)
        try {
            FileOutputStream(pending).use { output ->
                var consumed=false
                read { input ->
                    check(!consumed)
                    val measured=NexusBaselineDocuments.copy(input,output,bytes,current)
                    require(measured.first==sha && measured.second==bytes) {
                        "This is not the previously approved Analysis edition."
                    }
                    consumed=true
                }
                check(consumed)
                output.fd.sync()
            }
            require(pending.setReadOnly())
            current()
            verify(pending)
            current()
            var swapped=false
            check(publish {
                current()
                require(dest.canonicalFile==dest && (!dest.exists() || dest.isFile))
                Files.move(pending.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
                swapped=true
            } && swapped) { "Core changed before restoration completed." }
        } finally {
            pending.delete()
        }
    }
}
