package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusBookChoiceTest {
    private val sha = "1".repeat(64)
    private val scope = "01234567-1111-2222-3333-012345678901"
    private val original = NexusBookChoice(42, sha, "Volume.epub", "application/epub+zip", 2048,
        "cloud-verified", scope, NexusCloudOperations.Remote(scope, 17, "/Volume.epub", 2048, "a".repeat(32)))

    @Test fun formatIsNotGuessedFromTheTitle() {
        assertFalse(NexusBookChoice.accepts("EPUB", "application/zip"))
        assertFalse(NexusBookChoice.accepts("ZIP", "application/epub+zip"))
        assertTrue(NexusBookChoice.accepts("ZIP", "application/vnd.comicbook+zip"))
        assertFalse(NexusBookChoice.accepts("ZIP", "application/pdf"))
    }

    @Test fun requireExactLocationAndEdition() {
        fun item(id: Long = 42, hash: String = sha, account: String = scope, size: Long = 2048) =
            NexusRegistry.Item(id, hash, "Volume.epub", "application/epub+zip", "cloud-verified", account, size)
        assertTrue(original.matches(item()))
        assertFalse(original.matches(item(id = 51)))
        assertFalse(original.matches(item(hash = "2".repeat(64))))
        assertFalse(original.matches(item(account = "other")))
        assertFalse(original.matches(item(size = 2047)))
        val remote = requireNotNull(original.remote)
        assertNotEquals(original, original.copy(remote = remote.copy(fsId = 18)))
        assertNotEquals(original, original.copy(remote = remote.copy(md5 = "")))
        assertNotEquals(original, original.copy(remote = remote.copy(path = "/Moved.epub")))
    }
}
