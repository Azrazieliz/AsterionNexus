package com.azrael.pixivdumpsync

import com.asterion.nexus.NexusCloudPublication
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class DirectPublicationHandoffTest{
    @Test fun reissuedTransportKeepsItsOriginalSelectionButAnotherLocatorDoesNot(){
        val job=DirectRetryVault.Request(3,"https://example.org/image.png?q=opaque","Images",
            "image.png",null,0,0,true,UUID.randomUUID().toString(),UUID.randomUUID().toString(),"/Images")
        assertEquals(job.origin(),job.copy(id=8,attempts=2).origin())
        assertNotEquals(job.origin(),job.copy(url=job.url+"2").origin())
        assertNotEquals(job.origin(),job.copy(selection=UUID.randomUUID().toString()).origin())
        assertFalse(job.origin().contains("opaque"))
        assertTrue(runCatching{job.copy(selection=null).origin()}.isFailure)
    }
    @Test fun migratedBooleanOrInvalidExtentCannotReleaseTemporaryBytes(){
        val saved=DirectPublicationHandoff(15,"a".repeat(64),179L,"b".repeat(64),234L)
        assertEquals(saved,DirectPublicationHandoff.decode(saved.encode()))
        assertNull(DirectPublicationHandoff.decode("STAGED"))
        assertNull(DirectPublicationHandoff.decode(saved.encode()+"|extra"))
        assertNull(DirectPublicationHandoff.decode(saved.encode().replace("|179|","|0|")))
    }
    @Test fun equalLengthDifferentReadbackIsNotAReceipt(){
        val digest="b".repeat(64)
        val proof=NduRemoteReceipt("/Books/file.epub",150L,75L,"a".repeat(32),502,
            readbackSha256=digest,readbackAt=501)
        assertTrue(NexusCloudPublication.publicationProven(proof,digest,150))
        assertFalse(NexusCloudPublication.publicationProven(proof,"c".repeat(64),150))
        assertFalse(NexusCloudPublication.publicationProven(proof.copy(readbackAt=0),digest,150))
        assertFalse(NexusCloudPublication.publicationProven(proof,digest,149))
    }
}
