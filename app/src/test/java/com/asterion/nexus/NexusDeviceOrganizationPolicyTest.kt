package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDeviceOrganizationPolicyTest{
    @Test fun streamCopyPrefixAndCrossProviderIdentity(){
        fun bytes(value:String)=value.byteInputStream()
        assertEquals(2L to false,NexusDeviceTreeCopy.prefixEqual(bytes("abcd"),bytes("ab")){})
        assertEquals(4L to true,NexusDeviceTreeCopy.prefixEqual(bytes("abcd"),bytes("abcd")){})
        assertEquals(0L to true,NexusDeviceTreeCopy.prefixEqual(bytes(""),bytes("")){})
        assertTrue(runCatching{NexusDeviceTreeCopy.prefixEqual(bytes("abcd"),bytes("ax")){}}.isFailure)
        assertTrue(runCatching{NexusDeviceTreeCopy.prefixEqual(bytes("ab"),bytes("abc")){}}.isFailure)
        assertFalse(NexusDeviceTreeCopy.distinctTrees("provider","provider",setOf("id"),setOf("id")))
        assertTrue(NexusDeviceTreeCopy.distinctTrees("provider","other",setOf("id"),setOf("id")))
    }

    @Test fun deleteAvailabilityRequiresProviderAuthorityAndExactFileMetadata(){
        val file=NexusDeviceOrganization.Pick("file","Chapter.cbz","application/zip",10,2)
        val flag=android.provider.DocumentsContract.Document.FLAG_SUPPORTS_DELETE
        fun available(pick:NexusDeviceOrganization.Pick,flags:Int)=
            NexusDeviceOrganization.canDelete(NexusDeviceOrganization.Doc(pick,flags))
        assertTrue(available(file,flag))
        assertFalse(available(file,0))
        assertFalse(available(file.copy(size=-1),flag))
        assertFalse(available(file.copy(modified=0),flag))
        assertFalse(available(file.copy(mime=android.provider.DocumentsContract.Document.MIME_TYPE_DIR),flag))
    }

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
