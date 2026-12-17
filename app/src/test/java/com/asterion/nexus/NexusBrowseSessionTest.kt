package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusBrowseSessionTest {
    @Test fun reconnectNeverMistakesAMissingOrUnreadableDirectoryForAnAccount(){
        fun step(found:List<String>?,failed:Boolean=false)=NexusSavedReconnectStep.from(found,failed)
        assertEquals(NexusSavedReconnectStep.READING,step(null))
        assertEquals(NexusSavedReconnectStep.RETRY,step(null,true))
        assertEquals(NexusSavedReconnectStep.RETRY,step(listOf("saved"),true))
        assertEquals(NexusSavedReconnectStep.EMPTY,step(emptyList()))
        assertEquals(NexusSavedReconnectStep.RETRY,step(listOf("", "saved")))
        assertEquals(NexusSavedReconnectStep.RETRY,step(listOf("same","same")))
    }

    @Test fun onlyAUniqueExistingSlotCanProceedWithoutAnAccountChoice(){
        assertEquals(NexusSavedReconnectStep.VERIFY_ONLY_ACCOUNT,
            NexusSavedReconnectStep.from(listOf("saved-browser-slot"),false))
        assertEquals(NexusSavedReconnectStep.CHOOSE_ACCOUNT,
            NexusSavedReconnectStep.from(listOf("original","another"),false))
    }

    @Test fun nonRootFailureDoesNotOfferUnneededSignIn(){
        assertFalse(BrowseCoverage.needsSession("1 folder page(s) awaiting retry · Folder unavailable (-9); root access verified"))
        assertFalse(BrowseCoverage.needsSession("TeraBox directory listing error code 20 (unknown)"))
        assertTrue(BrowseCoverage.needsSession("TeraBox directory listing error code -9 (session may have expired)"))
    }
    @Test fun directoryChecksDoNotRenewBaselineOrInventFreshness(){
        val first=BrowseCoverage().update(JSONObject().put("baseline_at_ms",1000L).put("pending_pages",4L))
        val next=first.update(JSONObject().put("root_checked_at_ms",2000L).put("blocked_pages",1L).put("retry_at_ms",4000L))
        val caption=next.caption(3000L)
        assertEquals(1000L,next.baseline)
        assertTrue(caption.contains("Root checked"))
        assertTrue(caption.contains("4 pending"))
        assertTrue(caption.contains("1 blocked"))
        assertTrue(caption.contains("Retry after"))
        assertFalse(next.caption(5000L).contains("Retry after"))
        assertTrue(BrowseCoverage().caption(3000L).contains("Partial index"))
    }
}
