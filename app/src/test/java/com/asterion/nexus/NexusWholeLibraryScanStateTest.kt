package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusWholeLibraryScanStateTest {
    private val epoch = "a".repeat(64)
    private fun omitted(duplicates:Long=0,cloud:Long=0,generated:Long=0,unsupported:Long=0,
                        unavailable:Long=0) =
        NexusWholeLibraryWire.Omissions(duplicates,cloud,generated,unsupported,unavailable)

    @Test fun anInterruptedScanKeepsOnlyCommittedSourcesAndOneHighWater() {
        val starting=NexusWholeLibraryScanState.begin(epoch,200)
        val committed=starting.advance(80,4,2,3000,omitted(duplicates=1,cloud=1),ends=false)
        // Preparing an uncommitted next page does not alter the previous cursor.
        committed.advance(120,2,1,6000,omitted(unsupported=1),ends=false)
        assertEquals(80L,committed.afterLocation)
        assertEquals(2L,committed.eligible)
        assertEquals(4L,committed.considered)
        assertTrue(committed.sameCapture(epoch,200))
        assertFalse(committed.sameCapture(epoch,201))
        assertFalse(committed.sameCapture("b".repeat(64),200))

        val restored=committed.advance(175,4,1,9000,omitted(generated=1,unsupported=1,unavailable=1),ends=true)
        assertTrue(restored.exhausted)
        assertEquals(200L,restored.afterLocation)
        assertEquals(3L,restored.eligible)
        assertEquals(12000L,restored.sourceBytes)
        assertEquals(8L,restored.considered)
        assertEquals(omitted(1,1,1,1,1),restored.omissions)
        assertThrows(IllegalArgumentException::class.java) {
            restored.advance(200,0,0,0,omitted(),ends=true)
        }
    }

    @Test fun gapsAndExhaustionCannotIntroduceCountedOrOutOfScopeRows() {
        val state=NexusWholeLibraryScanState.begin(epoch,100)
        val next=state.advance(63,1,1,1024,omitted(),ends=false)
        val exhausted=next.advance(63,0,0,0,omitted(),ends=true)
        assertEquals(100L,exhausted.afterLocation)
        assertEquals(1L,exhausted.considered)
        assertTrue(exhausted.exhausted)
        assertThrows(IllegalArgumentException::class.java) {
            next.advance(101,1,1,5,omitted(),ends=true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            next.advance(63,1,1,5,omitted(),ends=false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            next.advance(64,2,2,5,omitted(),ends=false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            next.advance(65,1,0,5,omitted(cloud=1),ends=false)
        }
    }
}
