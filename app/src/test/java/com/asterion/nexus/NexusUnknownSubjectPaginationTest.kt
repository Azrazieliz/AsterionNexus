package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusUnknownSubjectPaginationTest {
    private val p=NexusUnknownSubjectPagination
    @Test fun staleRankedGroupsCannotOccupyRequestedResultSlots(){
        // Two tied ranks, invalid cap/current-source checks, then valid
        // lower-ranked groups. Advance with the exact descending-count and
        // ascending-ID ordering used by cohorts, not an accepted-row count.
        val ids=listOf(8L to "a",8L to "b",7L to "c",7L to "d",6L to "e")
        val page=p.scan(null,2,20,batch=2,load={key:NexusUnknownSubjectPagination.GroupKey?,size->
            ids.filter{(count,id)->key==null||count<key.count||count==key.count&&id>key.id}.take(size)
                .map{(count,id)->NexusUnknownSubjectPagination.Row(NexusUnknownSubjectPagination.GroupKey(count,id),id)}
        },admit={id->id.takeIf{it in setOf("d","e")}})
        assertEquals(listOf("d","e"),page.values)
        assertEquals(5,page.inspected)
        assertEquals(NexusUnknownSubjectPagination.GroupKey(6,"e"),page.after)
    }
    @Test fun budgetContinuationAdvancesEvenWhenEveryExaminedPairIsStale(){
        val ids=(1L..10L).reversed().toList()
        fun scan(after:Long?,limit:Int,budget:Int)=p.scan(after,limit,budget,batch=2,load={before,size->
            ids.filter{before==null||it<before}.take(size).map{NexusUnknownSubjectPagination.Row(it,it)}
        },admit={row->row.takeIf{it<=3L}})
        val first=scan(null,2,4)
        assertTrue(first.values.isEmpty());assertFalse(first.exhausted);assertEquals(7L,first.after)
        val second=scan(first.after,2,4)
        assertEquals(listOf(3L),second.values);assertFalse(second.exhausted);assertEquals(3L,second.after)
        val third=scan(second.after,1,4)
        assertEquals(listOf(2L),third.values);assertEquals(2L,third.after)
        val exhausted=scan(third.after,2,4)
        assertEquals(listOf(1L),exhausted.values);assertTrue(exhausted.exhausted)
    }
    @Test fun zeroRemainingWorkReturnsResumablePairStart(){
        val page=p.scan<Long,Long,Long>(null,2,0,load={_,_->error("No remaining work")},admit={it})
        assertFalse(page.exhausted);assertNull(page.after);assertEquals(0,page.inspected)
    }
}
