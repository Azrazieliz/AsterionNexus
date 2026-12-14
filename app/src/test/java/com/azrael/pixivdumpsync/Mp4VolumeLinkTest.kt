package com.azrael.pixivdumpsync

import com.asterion.nexus.NexusBookChoice
import com.asterion.nexus.NexusCloudOperations
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class Mp4VolumeLinkTest {
    private val scope = "12345678-1111-1111-2222-333333333333"
    private val book = NexusBookChoice(111, "c".repeat(64), "巻１.epub", "application/epub+zip",
        1_234_567L, "cloud-verified", scope,
        NexusCloudOperations.Remote(scope, 80, "/Books/巻１.epub", 1_234_567L, "4".repeat(32)))

    @Test fun linkedLocationIsLosslessAndScopeIsMandatory() {
        val encoded = Mp4VolumeLink.encode(book)
        assertEquals(book, Mp4VolumeLink.decode(encoded))
        val missing = JSONObject(encoded).apply { remove("scoped") }
        assertTrue(runCatching { Mp4VolumeLink.decode(missing.toString()) }.isFailure)
        val different = JSONObject(encoded).apply { getJSONObject("scoped").put("account", "a".repeat(36)) }
        assertTrue(runCatching { Mp4VolumeLink.decode(different.toString()) }.isFailure)
        val truncated = JSONObject(encoded).apply { getJSONObject("scoped").put("bytes", 88) }
        assertTrue(runCatching { Mp4VolumeLink.decode(truncated.toString()) }.isFailure)
    }

    @Test fun localCopyDoesNotAcquireRemoteAuthority() {
        val local = book.copy(kind = "downloader/books", account = "device", remote = null)
        assertEquals(local, Mp4VolumeLink.decode(Mp4VolumeLink.encode(local)))
    }
}
