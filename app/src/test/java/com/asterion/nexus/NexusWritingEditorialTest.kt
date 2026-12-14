package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusWritingEditorialTest {
    private fun passage(section:Int,complete:Boolean)=E04Writing.Passage(section,10L*(section-1),8,"a".repeat(64),complete)
    private val open=NexusWritingEditorial.Status(emptySet(),false)
    @Test fun incompleteSectionsCannotApproveAnEdition() {
        val sections=listOf(passage(1,true),passage(2,false))
        val approved=NexusWritingEditorial.transition(open,sections,0,NexusWritingEditorial.Action.ACCEPT_SECTION)
        assertThrows(IllegalArgumentException::class.java){
            NexusWritingEditorial.transition(approved,sections,1,NexusWritingEditorial.Action.ACCEPT_SECTION)
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusWritingEditorial.transition(approved,sections,0,NexusWritingEditorial.Action.ACCEPT_DRAFT)
        }
    }
    @Test fun reopeningOneSectionWithdrawsOnlyThatDraftsAcceptance() {
        val sections=listOf(passage(1,true),passage(2,true))
        val ready=NexusWritingEditorial.Status(setOf(0,1),false)
        val accepted=NexusWritingEditorial.transition(ready,sections,1,NexusWritingEditorial.Action.ACCEPT_DRAFT)
        assertTrue(accepted.accepted)
        val reopened=NexusWritingEditorial.transition(accepted,sections,1,NexusWritingEditorial.Action.REOPEN_SECTION)
        assertEquals(NexusWritingEditorial.Status(setOf(0),false),reopened)
    }
}
