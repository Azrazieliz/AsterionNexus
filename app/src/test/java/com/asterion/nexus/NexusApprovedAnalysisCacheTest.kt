package com.asterion.nexus

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class NexusApprovedAnalysisCacheTest {
    private val source="test-only cached bytes".toByteArray()
    private val sha=MessageDigest.getInstance("SHA-256").digest(source).joinToString("") { "%02x".format(it) }

    private fun withDest(run:(File)->Unit) {
        val dir=Files.createTempDirectory("analysis-recovery-test-").toFile().canonicalFile
        try { run(File(dir,sha+".asterion")) } finally { dir.deleteRecursively() }
    }

    private fun restore(dest:File, bytes:ByteArray=source, current:()->Unit={},
                        verify:(File)->Unit={}, publish:(()->Unit)->Boolean={ it(); true }) =
        NexusApprovedAnalysisCache.restore(dest,sha,source.size.toLong(),
            { consume -> bytes.inputStream().use(consume) },current,verify,publish)

    @Test fun exactVerifiedCopySurvivesReopenWithoutChangingInput() = withDest { dest ->
        dest.writeText("old")
        var verified=false
        restore(dest,verify={ candidate ->
            assertNotEquals(dest,candidate)
            assertArrayEquals(source,candidate.readBytes())
            assertEquals("old",dest.readText())
            verified=true
        },publish={ swap -> assertTrue(verified); swap(); true })
        assertArrayEquals(source,File(dest.path).readBytes())
        assertEquals(listOf(dest.name),dest.parentFile.list()!!.toList())
    }

    @Test fun wrongEditionAndGrantRejectionNeverOverwriteRetainedBytes() = withDest { dest ->
        dest.writeText("previous")
        val mismatch=source.copyOf().apply { set(0,0) }
        var reachedVerifier=false
        assertTrue(runCatching { restore(dest,mismatch,verify={reachedVerifier=true}) }.isFailure)
        assertFalse(reachedVerifier)
        assertTrue(runCatching { restore(dest,verify={throw SecurityException("rejected")}) }.isFailure)
        assertEquals("previous",dest.readText())
        assertEquals(listOf(dest.name),dest.parentFile.list()!!.toList())
    }

    @Test fun withdrawalBetweenValidationAndPublicationCannotRestoreOldChoice() = withDest { dest ->
        var current=true
        assertTrue(runCatching { restore(dest,current={check(current)},publish={ swap ->
            current=false
            swap()
            true
        }) }.isFailure)
        assertFalse(dest.exists())
        assertTrue(dest.parentFile.list()!!.isEmpty())
    }

    @Test fun staleGenerationCannotPublishEvenAnOtherwiseAcceptedFile() = withDest { dest ->
        assertTrue(runCatching { restore(dest,publish={false}) }.isFailure)
        assertFalse(dest.exists())
        assertTrue(dest.parentFile.list()!!.isEmpty())
    }
}
