package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDeviceChoiceTest {
    @Test fun noCrossObservationRestoreForUnknownOrWeakFacts(){
        val weak=NexusDeviceChoice.key("uri","name","type",-1,500)
        assertFalse(NexusDeviceChoice.recoverable(weak))
        assertNotEquals(weak,NexusDeviceChoice.key("uri","name","type",-1,500))
        assertFalse(NexusDeviceChoice.recoverable(NexusDeviceChoice.key("uri","name","type",42,0)))
        assertFalse(NexusDeviceChoice.recoverable("content://tree/file:500:42"))
    }
    @Test fun matchingRequiresLocationAndAllDisplayedFacts(){
        val base=NexusDeviceChoice.key("uri","name","type",42,500)
        assertTrue(NexusDeviceChoice.recoverable(base))
        assertEquals(base,NexusDeviceChoice.key("uri","name","type",42,500))
        assertNotEquals(base,NexusDeviceChoice.key("uri","new","type",42,500))
        assertNotEquals(base,NexusDeviceChoice.key("uri","name","video/mp4",42,500))
        assertNotEquals(base,NexusDeviceChoice.key("alias","name","type",42,500))
        assertNotEquals(base,NexusDeviceChoice.key("urin","ame","type",42,500))
        assertNotEquals(base,NexusDeviceChoice.key("uri","name","type",43,500))
        assertNotEquals(base,NexusDeviceChoice.key("uri","name","type",42,501))
    }
}
