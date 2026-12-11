package com.ailm.android.runtime

import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class NexusMetadataFolderTest {
    private fun encoded(path:String)=Base64.getUrlEncoder().withoutPadding().encodeToString(path.toByteArray())
    @Test fun cloudSourceKeepsDecodedParentNotMachineIdentity(){
        val path=encoded("/Pinned artwork/海/blue.png")
        val scope="aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        for(id in listOf("tb2:$path.128","tb3:$scope:$path.128~44~1760000000000","tb:/Pinned artwork/海/blue.png")){
            assertEquals("TeraBox · /Pinned artwork/海",FolderUriUtils.cloudParent(id))
        }
        assertEquals("TeraBox · /",FolderUriUtils.cloudParent("tb2:${encoded("/a.png")}.1"))
    }

    @Test fun neverShowOpaqueOrEscapingFolderIdentifiers(){
        for(id in listOf("tb3:other:~.56","tb:/../x.png","tb:/folder/","content://other",
            "tb2:${encoded("not a path")}.2")){
            assertNull(FolderUriUtils.cloudParent(id))
        }
    }
}
