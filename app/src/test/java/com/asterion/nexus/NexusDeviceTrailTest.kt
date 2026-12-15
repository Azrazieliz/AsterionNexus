package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDeviceTrailTest {
    @Test fun opaqueParentsLabelsAndConnectionStayTogetherOnLongBackChains(){
        val root=NexusDeviceTrail("content://tree","first",listOf("root"),listOf("Pictures"))
        var path=root
        repeat(128){index->
            path=path.child(path.ids.last()+"/part-$index","📸 é $index")
        }
        assertFalse(NexusFolderSelectionPolicy.fitsParcel(path.record()))
        val restored=checkNotNull(NexusDeviceTrail.read(path.record()))
        assertEquals(path,restored)
        assertEquals(root,restored.through(1))
        assertNull(restored.through(0))
        assertNotEquals(path.record(),path.copy(connection="reconnected").record())
    }
    @Test fun incompleteCyclicOrUnboundPathsAreNotResumed(){
        assertNull(NexusDeviceTrail.read(listOf("tree","","root","Pictures")))
        assertNull(NexusDeviceTrail.read(listOf("tree","first","root")))
        assertNull(NexusDeviceTrail.read(listOf("tree","first","root","root","Pictures","Pictures")))
        assertNull(NexusDeviceTrail.read(emptyList()))
    }
}
