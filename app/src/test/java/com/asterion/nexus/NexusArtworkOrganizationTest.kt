package com.asterion.nexus

import org.junit.Test
import org.junit.Assert.*

class NexusArtworkOrganizationTest {
    @Test fun anOldRunCannotResumeFromTheSamePathOrAReplacementFolder(){
        val original=NexusArtworkOrganization.Settings("/Inbox","/Art",true,"approved",71,73)
        assertTrue(original.admits(original,71,73))
        assertFalse(original.admits(original.copy(ticket="reapproved"),71,73))
        assertFalse(original.admits(original,71,75))
        assertFalse(original.admits(original,79,73))
        assertFalse(original.admits(original.copy(enabled=false),71,73))
        val legacy=original.copy(ticket="")
        assertFalse(legacy.admits(legacy,71,73))
    }
    @Test fun sameBytesAreNotAuthorityForAnotherObject(){
        val account="41ae752d-d354-433b-9252-f8c522ecd980"
        val path="/Inbox/01.jpg"
        val id=9007199254740993L
        val checksum="c".repeat(32)
        val sha="d".repeat(64)
        val uri="selected"
        val version=com.openlocal.office.core.FgCloudRevision.Selection(path,id,9123,1700000012000L,checksum)
        val remote=NexusCloudOperations.Remote(account,id,path,9123,checksum)
        val source=com.ailm.android.runtime.StandaloneRuntime.NexusRatingSource(
            uri,9123L,version.modified,sha,account,path,id,checksum)
        fun allowed(evidence:com.ailm.android.runtime.StandaloneRuntime.NexusRatingSource)=
            NexusArtworkOrganization.matchesCatalogue(evidence,uri,sha,remote,version)
        assertTrue(allowed(source))
        assertFalse(allowed(source.copy(remoteId=id-1)))
        assertFalse(allowed(source.copy(remoteId=null)))
        assertFalse(allowed(source.copy(modified=version.modified-1000L)))
        assertFalse(allowed(source.copy(checksum=null)))
        assertFalse(allowed(source.copy(path="/Other/01.jpg")))
        assertFalse(allowed(source.copy(sha256="e".repeat(64))))
        assertFalse(allowed(source.copy(account=null)))
    }
    @Test fun exactIngressBoundary(){
        assertTrue(NexusArtworkOrganization.inside("/Art/Incoming/Example.jpg","/Art/Incoming"))
        assertFalse(NexusArtworkOrganization.inside("/Art/Incoming-old/Example.jpg","/Art/Incoming"))
        assertFalse(NexusArtworkOrganization.inside("/Art/Incoming","/Art/Incoming"))
        assertFalse(NexusArtworkOrganization.inside("/Art/Incoming/Example.jpg","/"))
        NexusArtworkOrganization.validateRoots("/Art/Incoming","/Art")
    }
    @Test fun rejectNestedDestinationAndTraversal(){
        for((a,b) in listOf("/Art/Incoming" to "/Art/Incoming/Sorted","/Art" to "/Art","/Art/../Incoming" to "/Art","/" to "/Art")){
            try{NexusArtworkOrganization.validateRoots(a,b);fail("Invalid root admitted")}catch(expected:IllegalArgumentException){}
        }
    }
    @Test fun exactCanonicalNumbering(){
        assertEquals(10,NexusArtworkOrganization.sequence(listOf("Name - Series 2.jpg","NAME - SERIES 9.JPG","Name - Series 20.png","Name - Series extra 100.jpg"),"Name - Series","jpg"))
        assertEquals(1,NexusArtworkOrganization.sequence(listOf("Other 8.jpg"),"Name - Series","jpg"))
    }
}
