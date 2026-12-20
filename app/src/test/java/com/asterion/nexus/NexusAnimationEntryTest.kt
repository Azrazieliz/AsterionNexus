package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAnimationEntryTest {
    @Test fun ordinaryRouteNeverAssumesMotionOrReferenceIsAnAuthorizingTask(){
        assertEquals(NexusAnimationEntry.SIGNED_TASK_UNAVAILABLE,NexusAnimationEntry.from(ordinary=true,reviewed=false))
        assertTrue(NexusAnimationEntry.SIGNED_TASK_NOTICE.contains("scene, shot directions, frame timing and exact Knowledge revisions"))
        assertTrue(NexusAnimationEntry.SIGNED_TASK_NOTICE.contains("A Motion or reference file alone is not that task."))
    }

    @Test fun ordinaryRouteDoesNotFallThroughEvenWithAReviewExtra(){
        assertEquals(NexusAnimationEntry.SIGNED_TASK_UNAVAILABLE,NexusAnimationEntry.from(ordinary=true,reviewed=true))
    }

    @Test fun explicitManualAndReviewedDirectorEntriesRemainDistinct(){
        assertEquals(NexusAnimationEntry.ADVANCED,NexusAnimationEntry.from(ordinary=false,reviewed=false))
        assertEquals(NexusAnimationEntry.REVIEWED,NexusAnimationEntry.from(ordinary=false,reviewed=true))
    }
}
