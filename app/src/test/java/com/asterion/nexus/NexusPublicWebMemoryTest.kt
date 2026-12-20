package com.asterion.nexus

import com.azrael.pixivdumpsync.KeywordSources
import com.azrael.pixivdumpsync.PublicWebProblem
import com.azrael.pixivdumpsync.RankedHit
import org.junit.Assert.*
import org.junit.Test

class NexusPublicWebMemoryTest {
    private val query="public astronomy"
    private fun hit(url:String)=RankedHit("Astronomy observation",url,"Public web index")

    @Test fun reenteringSearchKeepsOnlyTheExactRowsAndTheFailedOrdinal() {
        val first="https://publisher.example/guide?chapter=1&chapter=2"
        val second="https://publisher.example/guide?chapter=2&chapter=1"
        val action=NexusPublicWebAction(query,4,31L)
        val page=KeywordSources.GeneralWebPage(listOf(hit(first),hit(second)),null,true)
        val rows=action.merge(emptyList(),page).toMutableList()
        val memory=NexusPublicWebMemory()
        memory.save(NexusPublicWebMemory.Snapshot(query,rows,action.after(page),
            PublicWebProblem.INCOMPLETE_CONTINUATION,"Previous results retained",1,true))
        rows.clear() // The caller's display list is not the retained search state.
        assertNull(memory.restore(query,0,9))
        assertNull(memory.restore("public Astronomy",8,9))
        assertNull(memory.restore("",8,9))
        val restored=checkNotNull(memory.restore("  $query  ",8,9))
        assertEquals(listOf(first,second),restored.rows.map{it.web})
        assertEquals(NexusPublicWebAction(query,9,31L,true),restored.next)
        assertEquals(PublicWebProblem.INCOMPLETE_CONTINUATION,restored.problem)
        assertTrue(restored.failed)
        memory.clear()
        assertNull(memory.restore(query,8,9))
    }

    @Test fun completedSearchDoesNotInventAReplayAndPrivateRowsCannotBeRetained() {
        val memory=NexusPublicWebMemory()
        val row=NexusUnifiedEntry("Retained publisher article","","Public web index",area="WEB",kind="public_web",
            web="https://www.publisher.example/")
        val exact=NexusPublicWebMemory.Snapshot(query,listOf(row),null,null,"One result",1,false)
        memory.save(exact)
        val retained=checkNotNull(memory.restore(query,8,0))
        assertEquals(exact,retained)
        assertNull(retained.next)
        assertThrows(IllegalArgumentException::class.java){
            memory.save(exact.copy(rows=listOf(row.copy(area="Library",kind="local"))))
        }
        assertThrows(IllegalArgumentException::class.java){
            memory.save(exact.copy(query="see content://device/document"))
        }
        assertThrows(IllegalArgumentException::class.java){
            memory.save(exact.copy(next=NexusPublicWebAction("changed query",0,31,true)))
        }
        assertEquals(exact,memory.restore(query,8,0))
        assertNull(NexusPublicWebMemory().restore(query,8,0)) // Activity/process owner is different.
    }
}
