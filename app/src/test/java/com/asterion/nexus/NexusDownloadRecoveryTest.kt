package com.asterion.nexus

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadRecoveryTest {
    @Test fun folderAndAccountAreNeverConfused(){
        val privateTimestamp="/My exact private folder"
        val folder=GalleryDestinationDeferred("Destination changed",DestinationMappingRequired(privateTimestamp))
        assertEquals(NexusDownloadRequirement.FOLDER,NexusDownloadRecovery.requirement(folder))
        assertEquals(NexusDownloadRequirement.ACCOUNT,NexusDownloadRecovery.requirement(GalleryDestinationDeferred("Old session")))
        assertFalse(requireNotNull(NexusDownloadRecovery.requirement(folder)).guidance.contains(privateTimestamp))
    }
    @Test fun classifiesTypedRouteAndAndroidAdmissionWithoutLeakingTheSource(){
        val source="https://publisher.example/x?token=private"
        fun safe(requirement:NexusDownloadRequirement)=NexusDownloadRecovery.requirement(
            IOException(source,NexusDownloadBlocked(requirement,IllegalStateException(source))))
        assertTrue(requireNotNull(safe(NexusDownloadRequirement.VPN)).needsNetwork)
        val unsupported=requireNotNull(safe(NexusDownloadRequirement.VPN_ONLY_TRANSPORT))
        assertTrue(unsupported.needsNetwork)
        assertFalse(unsupported.guidance.contains(source))
        assertFalse(unsupported.guidance==NexusDownloadRequirement.VPN.guidance)
        assertFalse(requireNotNull(safe(NexusDownloadRequirement.ANDROID)).needsNetwork)
        assertFalse(requireNotNull(safe(NexusDownloadRequirement.ROUTE)).guidance.contains(source))
        assertNull(NexusDownloadRecovery.requirement(IOException("Unrelated provider text includes VPN")))
    }
}
