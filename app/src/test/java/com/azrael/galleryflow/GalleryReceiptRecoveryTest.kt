package com.azrael.galleryflow

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class GalleryReceiptRecoveryTest {
    private val retained = GalleryTransferJournal.Receipt("original.jpg", "image/jpeg", 17L, "a".repeat(64))

    @Test fun exactVerifiedReceiptSurvivesUnavailableCloudWithoutFetching() {
        val receipt = GalleryReceiptRecovery.resume(
            recover = { retained },
            beforeFetch = { error("Live folder checked for a completed original") },
            fetch = { error("Publisher contacted for a completed original") }
        )
        assertSame(retained, receipt)
    }

    @Test fun incompleteReceiptMustVerifyFolderBeforeAnyPublisherCall() {
        val order = mutableListOf<String>()
        val refused = IOException("Exact folder unavailable")
        val error = assertThrows(IOException::class.java) {
            GalleryReceiptRecovery.resume(
                recover = { order += "local"; null },
                beforeFetch = { order += "folder"; throw refused },
                fetch = { order += "publisher"; retained }
            )
        }
        assertSame(refused, error)
        assertEquals(listOf("local", "folder"), order)
    }

    @Test fun leaseRevocationDuringReceiptVerificationDoesNotFallThroughToNetwork() {
        val revoked = InterruptedException("Local authorization revoked")
        val error = assertThrows(InterruptedException::class.java) {
            GalleryReceiptRecovery.resume(
                recover = { throw revoked },
                beforeFetch = { error("Folder checked after local authorization was revoked") },
                fetch = { retained }
            )
        }
        assertSame(revoked, error)
    }

    @Test fun matchingIllustratedArchiveMustRehashBeforeLocalHandoff() {
        val plan = GalleryReceiptRecovery.IllustratedArchive("selected", "current", 2, 128L, "a".repeat(64))
        assertEquals(plan.sha256, GalleryReceiptRecovery.reopenIllustrated(
            plan, "selected", "current", 2, false, 128L
        ) { plan.sha256 })
        assertNull(GalleryReceiptRecovery.reopenIllustrated(
            plan, "selected", "current", 2, false, 128L
        ) { "b".repeat(64) })
    }

    @Test fun differentOrUnboundIllustratedArchiveIsNotOpenedForValidatorPinnedPages() {
        val plan = GalleryReceiptRecovery.IllustratedArchive("selected", "old", 2, 128L, "a".repeat(64))
        val notRead: () -> String = { error("Unrelated archive was read") }
        assertNull(GalleryReceiptRecovery.reopenIllustrated(plan, "selected", "current", 2, false, 128L, notRead))
        assertNull(GalleryReceiptRecovery.reopenIllustrated(plan.copy(binding = null), "selected", "current",
            2, false, 128L, notRead))
        assertNull(GalleryReceiptRecovery.reopenIllustrated(plan, "selected", "old", 3, true, 128L, notRead))
        assertNull(GalleryReceiptRecovery.reopenIllustrated(plan, "selected", "old", 2, true, 127L, notRead))
        assertEquals(plan.sha256, GalleryReceiptRecovery.reopenIllustrated(plan.copy(binding = null), "selected", "old",
            2, true, 128L) { plan.sha256 })
    }
}
