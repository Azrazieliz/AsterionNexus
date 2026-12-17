package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVisualLibraryReserveTest {
    @Test fun onlyIndependentRegisteredLocalPngCanEnterReservePicker() {
        val teaching="a".repeat(64)
        val unrelated="b".repeat(64)
        fun row(sha:String=unrelated,mime:String="image/png",source:String="local-import",id:Long=42L,length:Long=120L)=
            NexusRegistry.Item(id,sha,"Reference.png",mime,source,"device",length)
        fun allows(item:NexusRegistry.Item)=NexusVisualLessonLibrary.reserveCandidate(item,teaching)
        assertTrue(allows(row()))
        assertFalse(allows(row(sha=teaching))) // Another location does not make the teaching bytes independent.
        assertFalse(allows(row(mime="image/jpeg")))
        assertFalse(allows(row(source="cloud-verified")))
        assertFalse(allows(row(source="nexus-derivative")))
        assertFalse(allows(row(id=0L)))
        assertFalse(allows(row(length=0L)))
    }
}
