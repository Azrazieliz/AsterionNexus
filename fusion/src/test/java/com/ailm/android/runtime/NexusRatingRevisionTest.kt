package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class NexusRatingRevisionTest {
    private val source=StandaloneRuntime.NexusRatingSource(
        "content://provider/a",128L,41L,null,"scope","/image",44L,"ab".repeat(16))

    @Test fun acquiringFirstFingerprintDoesNotRetargetTheOpenMetadata() {
        val known=source.copy(sha256="cd".repeat(32))
        assertTrue(source.matchesRevision(known))
        assertTrue(known.matchesRevision(known))
        assertFalse(known.matchesRevision(source))
        assertFalse(known.matchesRevision(known.copy(sha256="ef".repeat(32))))
    }

    @Test fun identicalBytesCannotAuthorizeAReplacementOrRevokedSource() {
        val known=source.copy(sha256="cd".repeat(32))
        assertFalse(known.matchesRevision(null))
        for(other in listOf(known.copy(uri="content://provider/b"), known.copy(bytes=129L),
            known.copy(modified=42L), known.copy(account="other"), known.copy(path="/other"),
            known.copy(remoteId=45L), known.copy(checksum="aa".repeat(16)))) {
            assertFalse(known.matchesRevision(other))
            assertFalse(source.matchesRevision(other))
        }
    }
}
