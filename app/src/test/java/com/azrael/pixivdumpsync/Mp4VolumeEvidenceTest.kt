package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class Mp4VolumeEvidenceTest {
    @Test fun claimsAndUnconfirmedHintsDoNotCompleteAnEdition() {
        for (state in RounderInventoryIndex.Presence.entries) {
            assertFalse(Mp4VolumeDispatcher.mayAdvance(state, true))
            assertEquals(state == RounderInventoryIndex.Presence.VERIFIED, Mp4VolumeDispatcher.mayAdvance(state, false))
        }
    }

    @Test fun existingTransfersRemainOwnedWhileOrphanReservationsExpire() {
        val lease = CrossSourceDedup.Claim("active", null, 100)
        val boundary = 100 + 2 * 60 * 60 * 1000L
        assertTrue(lease.activeAt(boundary - 1))
        assertFalse(lease.activeAt(boundary))
        assertTrue(lease.copy(managerId = 99).activeAt(boundary))
        assertFalse(lease.copy(state = "complete", managerId = 99).activeAt(boundary))
    }
}
