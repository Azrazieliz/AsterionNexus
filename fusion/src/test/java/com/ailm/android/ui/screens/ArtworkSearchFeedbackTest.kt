package com.ailm.android.ui.screens

import org.junit.Assert.*
import org.junit.Test

class ArtworkSearchFeedbackTest {
    private fun read(indexed:Int,pending:Int=0,semantic:Boolean=false,hasResults:Boolean=false)=
        ArtworkSearchFeedback.from(mapOf("indexed" to indexed,"pending_accounts" to pending),
            semantic,busy=false,hasResults=hasResults)!!

    @Test fun initialLoadDoesNotShowAnEmptyResultOrRecovery(){
        assertNull(ArtworkSearchFeedback.from(emptyMap(),semantic=false,busy=true,hasResults=false))
        val retry=ArtworkSearchFeedback.from(emptyMap(),semantic=false,busy=false,hasResults=false)!!
        assertTrue(retry.offerRecovery)
        assertFalse(retry.label.contains("No matches"))
    }

    @Test fun incompleteAccountCoverageIsNotACompleteMissOrAWorkerHeartbeat(){
        for(indexed in listOf(0,200)){
            val partial=read(indexed,2)
            assertTrue(partial.label.contains("2 accounts incomplete"))
            assertTrue(partial.offerRecovery)
            assertFalse(partial.label.contains("still indexing"))
            assertFalse(partial.label.contains("Try broader"))
        }
        assertTrue(read(0).offerRecovery)
        assertTrue(read(0).label.contains("Library folders"))
    }

    @Test fun onlyFinishedNonemptyCoverageOffersFilterAdvice(){
        assertFalse(read(3).offerRecovery)
        assertTrue(read(3).label.contains("Try broader"))
        assertTrue(read(3,semantic=true).label.contains("No ranked matches"))
        assertFalse(read(3,1,hasResults=true).offerRecovery)
        assertFalse(read(3,1,hasResults=true).label.contains("No matches"))
        assertFalse(read(0,hasResults=true).label.contains("No accessible artwork"))
    }
}
