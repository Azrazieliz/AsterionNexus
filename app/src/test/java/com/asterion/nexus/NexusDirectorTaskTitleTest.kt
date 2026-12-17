package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDirectorTaskTitleTest {
    private val source=NexusDirectorTaskTitle.find("owned",listOf("other" to "Other project","owned" to "Saved Project"))
    private val take=E04Take(project="owned",shots=listOf(E04Shot(instruction="A cloud crosses the sky.")))

    @Test fun exactExistingProjectSuppliesOnlyAnOrdinaryNewTakeTitle(){
        val selected=NexusDirectorTaskTitle.forDraft(take,source,true,null,false)
        assertEquals("Saved Project",selected?.name)
        val ready=take.copy(name=checkNotNull(selected).name)
        assertEquals(take,ready.copy(name=""))
        assertEquals(24,ready.check())
        assertEquals(24,ready.fps)
    }

    @Test fun noNamingFallbackForOtherOrAmbiguousProjects(){
        assertNull(NexusDirectorTaskTitle.find("",listOf("owned" to "Saved Project")))
        assertNull(NexusDirectorTaskTitle.find("missing",listOf("owned" to "Saved Project")))
        assertNull(NexusDirectorTaskTitle.find("owned",listOf("owned" to "Saved Project","owned" to "Another title")))
        assertNull(NexusDirectorTaskTitle.find("owned",listOf("owned" to " ")))
        assertNull(NexusDirectorTaskTitle.forDraft(take.copy(project="other"),source,true,null,false))
    }

    @Test fun neverNamesReviewedReopenedOrAlreadyEditedWork(){
        assertNull(NexusDirectorTaskTitle.forDraft(take,source,false,null,false))
        assertNull(NexusDirectorTaskTitle.forDraft(take,source,true,"saved",false))
        assertNull(NexusDirectorTaskTitle.forDraft(take,source,true,null,true))
        assertNull(NexusDirectorTaskTitle.forDraft(take.copy(name="Owner's original name"),source,true,null,false))
        assertNull(NexusDirectorTaskTitle.forDraft(take.copy(parent="earlier"),source,true,null,false))
        assertNull(NexusDirectorTaskTitle.forDraft(take.copy(brief="external"),source,true,null,false))
    }
}
