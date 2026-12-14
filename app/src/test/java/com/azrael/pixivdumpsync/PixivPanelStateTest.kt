package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class PixivPanelStateTest {
    @Test fun controlsRequireTheSameVisibleRunEvenForTheSameOwner(){
        SyncControl.forceFinish()
        try{
            val first=checkNotNull(SyncControl.tryStartLease(SyncMode.LIVE,false,"123"))
            assertNull(SyncControl.activeFor("456"))
            assertFalse(SyncControl.controlIfCurrent("456",first){fail("Wrong account")})
            SyncControl.finishLease(first,"Done")
            val second=checkNotNull(SyncControl.tryStartLease(SyncMode.BACKFILL,false,"123"))
            assertFalse(SyncControl.controlIfCurrent("123",first){fail("Stale control")})
            assertTrue(SyncControl.controlIfCurrent("123",second){SyncControl.pause()})
            assertTrue(checkNotNull(SyncControl.activeFor("123")).second.paused)
        }finally{SyncControl.forceFinish()}
    }

    @Test fun accountBindingIsRecheckedBeforeDisclosureOrOffsetRestoration(){
        val state=AsterionAccountPanels.PixivPanelState().apply{
            bind("123")
            feedExpanded=true;artistExpanded="456";accountExpanded=true
            position=480;page=2
        }
        val restored=AsterionAccountPanels.PixivPanelState.restore(state.save())
        restored.bind("123")
        assertEquals(480,restored.position)
        assertTrue(restored.feedExpanded)
        assertTrue(restored.accountExpanded)
        assertEquals("456",restored.artistExpanded)
        for(account in listOf("789",null)){
            val changed=AsterionAccountPanels.PixivPanelState.restore(state.save())
            changed.bind(account)
            assertFalse(changed.accountExpanded)
            assertFalse(changed.feedExpanded)
            assertNull(changed.artistExpanded)
            assertEquals(0,changed.position)
            assertEquals(-1,changed.page)
        }
    }
}
