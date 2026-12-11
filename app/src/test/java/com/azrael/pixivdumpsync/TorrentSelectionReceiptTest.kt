package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class TorrentSelectionReceiptTest {
    private val id="d".repeat(24)
    private val choice=TorrentSelectionReceipt(id,"Games",10,"0,3,9","none")

    @Test fun chooserRestoresButCannotTreatAnotherChoiceAsAcknowledged(){
        assertEquals(choice,TorrentSelectionReceipt.decode(choice.encode()))
        assertEquals(listOf(0,3,9),choice.chosen)
        assertTrue(choice.matches(id,choice.token()))
        assertFalse(choice.matches("e".repeat(24),choice.token()))
        assertFalse(choice.matches(id,choice.copy(indices="3,9").token()))
        assertFalse(choice.matches(id,choice.copy(folder="Books").token()))
        assertFalse(choice.matches(id,TorrentSelectionReceipt(id,"Games",10,"0,3,9","none").token()))
        assertFalse(choice.matches(id,null))
        assertTrue(runCatching{TorrentSelectionReceipt.decode(choice.encode()+"\n")}.isFailure)
    }

    @Test fun laterDiscardOrActiveWorkerBlocksPromotionOfStaleChoice(){
        choice.requireAdmission(id,choice.token(),"none",false)
        assertTrue(runCatching{choice.requireAdmission(id,choice.token(),"cancelled",false)}.isFailure)
        assertTrue(runCatching{choice.requireAdmission(id,choice.token(),"none",true)}.isFailure)
        assertTrue(runCatching{choice.requireAdmission(id,"stale","none",false)}.isFailure)
        val explicit=choice.copy(cancellation="cancelled")
        explicit.requireAdmission(id,explicit.token(),"cancelled",false)
        assertTrue(runCatching{explicit.requireAdmission(id,explicit.token(),"none",false)}.isFailure)
    }

    @Test fun fileIndicesAreBoundedOrderedAndUnique(){
        for(invalid in listOf("",",","1,","0,0","4,3","-1","10","+1","01","2 3")){
            assertTrue(invalid,runCatching{choice.copy(indices=invalid)}.isFailure)
        }
        assertTrue(runCatching{choice.copy(folder="Other")}.isFailure)
        val full=choice.copy(count=20_000,indices=(0 until 20_000).joinToString(","))
        assertEquals(20_000,TorrentSelectionReceipt.decode(full.encode()).chosen.size)
        assertEquals(64,full.token().length)
    }
}
