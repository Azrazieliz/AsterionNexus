package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDeviceOrganizationPolicyTest{
    @Test fun namesAndCollisions(){
        assertFalse(NexusDeviceOrganization.validName("../file"))
        assertFalse(NexusDeviceOrganization.validName(".."))
        assertFalse(NexusDeviceOrganization.validName("folder\\file"))
        assertTrue(NexusDeviceOrganization.validName("chapter 1.cbz"))
        val existing=listOf(NexusDeviceOrganization.Pick("one","Chapter.cbz","application/zip",10,2))
        assertTrue(NexusDeviceOrganization.collision("chapter.cbz",existing))
        assertFalse(NexusDeviceOrganization.collision("chapter.cbz",existing,"one"))
    }
}
