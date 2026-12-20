package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusTranslationPanelTurnsTest {
    @Test fun passiveResultCannotReplaceControlsUntilTheDispatchedTapHasRun(){
        val turns=NexusTranslationPanelTurns()
        val refresh=checkNotNull(turns.claim(false))
        turns.beginContact()
        assertTrue(turns.complete(refresh))
        assertFalse(turns.mayRender(refresh))
        val afterClick=turns.releaseAfterDispatch()
        assertTrue(turns.touching)
        val owner=checkNotNull(turns.claim(true))
        assertTrue(turns.mayRender(owner))
        afterClick()
        assertFalse(turns.touching)
        assertTrue(turns.complete(owner))
        assertTrue(turns.mayRender(checkNotNull(turns.claim(false))))
    }

    @Test fun anOlderReleaseCannotUnfenceANewerTouch(){
        val turns=NexusTranslationPanelTurns()
        turns.beginContact()
        val olderRelease=turns.releaseAfterDispatch()
        turns.beginContact()
        olderRelease()
        assertTrue(turns.touching)
        turns.releaseAfterDispatch().invoke()
        assertFalse(turns.touching)
    }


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
