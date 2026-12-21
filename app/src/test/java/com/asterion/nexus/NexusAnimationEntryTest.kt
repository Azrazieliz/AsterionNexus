package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAnimationEntryTest {
    @Test fun ordinaryRouteNeverAssumesMotionOrReferenceIsAnAuthorizingTask(){
        assertEquals(NexusAnimationEntry.SIGNED_TASK,NexusAnimationEntry.from(ordinary=true,reviewed=false))
        assertTrue(NexusAnimationEntry.SIGNED_TASK_NOTICE.contains("scene, authored frames, and corresponding Knowledge and audio"))
        assertTrue(NexusAnimationEntry.SIGNED_TASK_NOTICE.contains("A Motion file alone cannot start a render."))
    }

    @Test fun ordinaryRouteDoesNotFallThroughEvenWithAReviewExtra(){
        assertEquals(NexusAnimationEntry.SIGNED_TASK,NexusAnimationEntry.from(ordinary=true,reviewed=true))
    }

    @Test fun explicitManualAndReviewedDirectorEntriesRemainDistinct(){
        assertEquals(NexusAnimationEntry.ADVANCED,NexusAnimationEntry.from(ordinary=false,reviewed=false))
        assertEquals(NexusAnimationEntry.REVIEWED,NexusAnimationEntry.from(ordinary=false,reviewed=true))
    }
    @Test fun currentClaimAndExactWorkspaceAreRequired() {
        val scope = NexusAnimationEntry.Companion::approved
        assertTrue(scope("brief","receiver","workspace","brief","receiver","workspace",true))
        assertFalse(scope("brief","receiver","workspace","other","receiver","workspace",true))
        assertFalse(scope("brief","receiver","workspace","brief","new-receiver","workspace",true))
        assertFalse(scope("brief","receiver","workspace","brief","receiver","other",true))
        assertFalse(scope("brief","receiver","","brief","receiver","",true))
        assertFalse(scope("brief","receiver","workspace","brief","receiver","workspace",false))
    }
}
