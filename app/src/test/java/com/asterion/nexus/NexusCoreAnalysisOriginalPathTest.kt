package com.asterion.nexus

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NexusCoreAnalysisOriginalPathTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun exactCloudOriginalViaPlatformCacheAlias() {
        val real = folder.newFolder("actual_cache").canonicalFile
        val stage = real.resolve("remote_ai").also { check(it.mkdir()) }
        val original = stage.resolve("selected.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val alias = folder.root.resolve("app_cache_alias")
        Files.createSymbolicLink(alias.toPath(), real.toPath())
        val staged = alias.resolve("remote_ai").resolve(original.name)
        assertNotEquals(staged.absoluteFile, staged.canonicalFile) // old boundary rejected this actual staged input
        assertEquals(original, NexusCoreAnalysisNative.exactOriginalFile(alias, staged, 3))
        assertEquals(original, NexusCoreAnalysisNative.exactOriginalFile(real, original, 3))
        denied { NexusCoreAnalysisNative.exactOriginalFile(real, original, 2) }
    }

    @Test fun noSiblingLeafAliasOrRedirectedStagingRoot() {
        val cache = folder.newFolder("cache").canonicalFile
        val outside = folder.newFolder("outside").canonicalFile
        val file = outside.resolve("selected.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val redirected = cache.resolve("remote_ai")
        Files.createSymbolicLink(redirected.toPath(), outside.toPath())
        denied { NexusCoreAnalysisNative.exactOriginalFile(cache, redirected.resolve(file.name), 3) }
        Files.delete(redirected.toPath())
        check(redirected.mkdir())
        val linkedLeaf = redirected.resolve(file.name)
        Files.createSymbolicLink(linkedLeaf.toPath(), file.toPath())
        denied { NexusCoreAnalysisNative.exactOriginalFile(cache, linkedLeaf, 3) }
        val otherAlias = folder.root.resolve("other_alias")
        Files.createSymbolicLink(otherAlias.toPath(), outside.toPath())
        denied { NexusCoreAnalysisNative.exactOriginalFile(cache, otherAlias.resolve(file.name), 3) }
    }

    private fun denied(block: () -> Unit) {
        try {
            block()
            fail("unproven original path admitted")
        } catch (_: IllegalArgumentException) {
            // Expected denial at the production input boundary.
        }
    }
}
