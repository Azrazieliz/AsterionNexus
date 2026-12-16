package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusTranslationPanelTurnsTest {
    @Test fun statusRefreshCannotSwallowATapOrOverwriteItsResult(){
        val turns=NexusTranslationPanelTurns()
        val tick=checkNotNull(turns.claim(false))
        assertNull(turns.claim(false))
        val tap=checkNotNull(turns.claim(true))
        assertFalse(turns.complete(tick))
        assertTrue(turns.ownerBusy)
        assertNull(turns.claim(false))
        assertNull(turns.claim(true))
        assertTrue(turns.complete(tap))
        assertTrue(turns.idle)
        assertFalse(turns.complete(tap))
    }

    @Test fun lateRefreshCannotReleaseANewerTurn(){
        val turns=NexusTranslationPanelTurns()
        val first=checkNotNull(turns.claim(false))
        val command=checkNotNull(turns.claim(true))
        assertTrue(turns.complete(command))
        val latest=checkNotNull(turns.claim(false))
        assertFalse(turns.complete(first))
        assertFalse(turns.idle)
        assertTrue(turns.complete(latest))
        assertTrue(turns.idle)
    }
}
