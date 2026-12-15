package com.asterion.nexus

import org.junit.Assert.assertEquals
import org.junit.Test

class NexusDeviceFolderLayoutTest {
    @Test fun aMatchedNameAloneCannotConvertAMixedShelfIntoABookOrVideoFolder(){
        val types=NexusFolderPolicy.PhysicalLayout.entries
        val video="/Visits/Clip.mp4" to "video/mp4"
        val study="/Visits/Clay.glb" to "model/gltf-binary"
        val first=NexusFolderPolicy.physicalLayout("/Visits",listOf(video),2)
        assertEquals(NexusFolderPolicy.PhysicalLayout.VIDEOS,first)
        val later=NexusFolderPolicy.physicalLayout("/Visits",listOf(video,study),2)
        assertEquals(NexusFolderPolicy.PhysicalLayout.MIXED,NexusFolderPolicy.stableLayout(first,later,true))
        assertEquals(later,NexusFolderPolicy.stableLayout(later,first,true))
        for(layout in types)assertEquals(layout,NexusFolderPolicy.stableLayout(layout,later,false))
        assertEquals(NexusFolderPolicy.PhysicalLayout.COMPACT,
            NexusFolderPolicy.physicalLayout("/Visits",listOf(study,"/Visits/Voice.wav" to "audio/wav"),0))
        assertEquals(NexusFolderPolicy.PhysicalLayout.BOOKS,
            NexusFolderPolicy.physicalLayout("/Books/Issue",listOf("/Books/Issue/A.pdf" to "application/pdf"),1))
    }
}
