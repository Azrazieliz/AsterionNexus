package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDeviceRootLabelTest{
    @Test fun cameraFoldersHaveDistinctParentVolumeAndLocation(){
        val labels=listOf("primary:DCIM/Camera","primary:Pictures/Camera","1ACF-B7E7:DCIM/Camera").map{
            NexusDeviceRootLabel.describe("com.android.externalstorage.documents",it,"tree/$it")
        }
        assertTrue(labels.all{it.title=="Camera"})
        assertEquals("Internal storage / DCIM",labels.first().detail)
        assertEquals(3,labels.map{it.detail}.distinct().size)
        assertEquals(3,labels.map{it.key}.distinct().size)
    }
    @Test fun privateLocatorIsNotADisplayNameAndControlsCannotForgeAnotherRow(){
        val opaque="https://example.test/Camera?private=value"
        val label=NexusDeviceRootLabel.describe("other.files",opaque,"tree/$opaque")
        assertFalse(label.full.contains("private"))
        assertFalse(label.full.contains("example.test"))
        assertEquals("Camera\\u000a\\u202eNext",NexusDeviceRootLabel.literal("Camera\n\u202eNext"))
        assertNotEquals(NexusDeviceRootLabel.literal("Camera\n"),NexusDeviceRootLabel.literal("Camera\\u000a"))
        assertNotEquals(label.key,NexusDeviceRootLabel.describe("other.files",opaque,"tree/$opaque/2").key)
    }
}
