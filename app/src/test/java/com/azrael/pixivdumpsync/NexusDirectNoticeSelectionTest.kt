package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class NexusDirectNoticeSelectionTest {
    @Test fun oldNoticeSurvivesThePhaseLimitWithoutChangingItsSizeOrBorrowingAnotherJob(){
        val rows=(150 downTo 1).map{"nexus-direct:$it"}
        fun board(pin:String?):List<String>{
            val pinned=NexusQueueRowLimiter.preferExact(rows,pin){it}
            return NexusQueueRowLimiter.boundedByPhaseAndSource(pinned,{it},{"DONE"},{"Direct original"})
        }
        assertEquals(rows.take(100),board(null))
        assertEquals(board(null),board("not-retained"))
        assertEquals(100,board("nexus-direct:1").size)
        assertEquals("nexus-direct:1",board("nexus-direct:1").first())
        assertEquals(1,board("nexus-direct:1").count{it=="nexus-direct:1"})
        assertFalse(board("nexus-direct:2").contains("nexus-direct:1"))
    }
}
