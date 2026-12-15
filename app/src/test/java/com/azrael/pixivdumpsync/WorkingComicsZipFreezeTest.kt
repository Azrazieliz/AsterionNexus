package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** Nexus-approved complete-title CBZ adapter retaining the verified donor page retrieval.
 * This baseline must not silently change while repairing unrelated
 * providers, model search, or video parallelism.
 */
class WorkingComicsZipFreezeTest {
    private val frozen=linkedMapOf(
        "ChapterArchives.kt" to "71dda57fb422679076d4f48e22db1fcf6d4e859a",
        "ChapterArchiveJobService.kt" to "ba5539405d26b4e5052989e6bf32fb7573d355b5"
    )
    // Source-only OP007 candidate. The original owner-accepted hash above
    // remains authoritative for acceptance until exact physical requalification.
    private val sourceOnlyPageBinding="494e777a15a93a4267fbc55bc3d7fd499f27d8a0"
    @Test fun ownerApprovedComicsZipTransferStaysFrozen(){
        assertEquals(2,frozen.size)
        val cwd=File(System.getProperty("user.dir") ?: ".")
        val module=if(File(cwd,"src/main/java").isDirectory)cwd
            else File(cwd,"app")
        val sourceOnly=System.getProperty("nexus.sourceVerification")=="true"
        frozen.forEach{(name,approved)->
            val sha=if(sourceOnly && name=="ChapterArchives.kt")sourceOnlyPageBinding else approved
            val target=File(module,
                "src/main/java/com/azrael/pixivdumpsync/"+name)
            assertTrue("Frozen ZIP implementation missing: "+name,
                target.isFile)
            val bytes=target.readText(Charsets.UTF_8)
                .replace("\r\n","\n").toByteArray(Charsets.UTF_8)
            val digest=MessageDigest.getInstance("SHA-1")
            digest.update("blob ${bytes.size}\u0000"
                .toByteArray(StandardCharsets.US_ASCII))
            digest.update(bytes)
            assertEquals("Approved Nexus comic flow changed: "+name,sha,
                digest.digest().joinToString(""){
                    "%02x".format(it.toInt() and 255)
                })
        }
    }
}
