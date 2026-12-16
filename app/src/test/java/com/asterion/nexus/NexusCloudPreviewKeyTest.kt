package com.asterion.nexus

import com.openlocal.office.core.FgCloudRevision
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class NexusCloudPreviewKeyTest {
    private val version=FgCloudRevision.Selection("/gallery/episode.mp4",7L,400L,1700000000L)

    @Test fun standaloneAndFolderResolveSameThumbnailWithoutIndex(){
        val standalone=NexusCloudPreviewKey.select(version.path,version,400L,-1L,0L,"")
        assertEquals(NexusCloudPreviewKey(400L,1700000000000L,"7"),standalone)
        assertEquals(standalone,NexusCloudPreviewKey.select(version.path,version,400L,400L,1700000000L,"7"))
        assertFalse(standalone.accepts(400L,1700000000L,"8"))
        assertFalse(standalone.accepts(400L,1700000001L,"7"))
    }

    @Test fun retainedDigestChangesIdentityEvenUnderTheSameObjectAndClock(){
        fun key(md5:String?)=NexusCloudPreviewKey.select(version.path,
            FgCloudRevision.Selection(version.path,version.objectId,version.size,version.modified,md5),
            400L,-1L,0L,"")
        val first=key("a".repeat(32))
        assertEquals("a".repeat(32),first.checksum)
        assertNotEquals(first,key(null))
        assertNotEquals(first,key("b".repeat(32)))
    }

    @Test fun rejectConflictingBoundSelection(){
        fun select(path:String=version.path,size:Long=400L,time:Long=0L,id:String="") =
            NexusCloudPreviewKey.select(path,version,400L,size,time,id)
        assertThrows(IOException::class.java){select(path="/other")}
        assertThrows(IOException::class.java){select(size=401L)}
        assertThrows(IOException::class.java){select(id="8")}
        assertThrows(IOException::class.java){select(time=1700000001L)}
    }

    @Test fun legacyIndexMayFillOnlyCompatibleFields(){
        val partial=NexusCloudPreviewKey.select(version.path,null,400L,-1L,0L,"7")
        assertFalse(partial.accepts(400L,1700000000L,"8"))
        assertFalse(partial.accepts(401L,1700000000L,"7"))
        assertTrue(partial.accepts(400L,1700000000L,"7"))
    }
}
