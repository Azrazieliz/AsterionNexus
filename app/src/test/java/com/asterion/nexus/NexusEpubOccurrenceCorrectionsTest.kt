package com.asterion.nexus

import org.junit.Test
import org.junit.Assert.*

class NexusEpubOccurrenceCorrectionsTest {
    private val edit=NexusEpubOccurrenceCorrections.Edit(1L,"chapter.xhtml","雪が降る。","Snow is falling.","address")
    @Test fun exactWholeSourceNodeMayCarryPriorWording(){
        NexusEpubOccurrenceCorrections.validateMember(listOf(edit)){accept->
            accept("Other passage.");accept("  雪が降る。\n");accept("別の文。")
        }
    }
    @Test fun repeatedOrSubstringOnlyOccurrencesRemainUnresolved(){
        assertTrue(runCatching{NexusEpubOccurrenceCorrections.validateMember(listOf(edit)){accept->
            accept(edit.original);accept(edit.original)
        }}.isFailure)
        assertTrue(runCatching{NexusEpubOccurrenceCorrections.validateMember(listOf(edit)){accept->
            accept("今日、"+edit.original)
        }}.isFailure)
        assertTrue(runCatching{NexusEpubOccurrenceCorrections.validateMember(listOf(edit)){accept->accept("別の文。")}}.isFailure)
    }
}
