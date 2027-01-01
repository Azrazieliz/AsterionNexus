package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCertifiedComicAdmissionTest {
    @Test fun directCertifiedIdentityBindsExactSourceAndRevisionAndDoesNotInventReviewDraft(){
        val source="a".repeat(64)
        val revision="mixed-certified-v1:"+"b".repeat(64)+":lore-v1:policy:scoped-native:comic-authority-v1:"+"c".repeat(64)+":passages-v1:mul:0"
        val identity=NexusRegistry.certifiedComicIdentity(source,revision)
        assertTrue(identity.matches(Regex("comic-auto-release-v1:[0-9a-f]{64}")))
        assertEquals(identity,NexusRegistry.certifiedComicIdentity(source,revision))
        assertNotEquals(identity,NexusRegistry.certifiedComicIdentity("d".repeat(64),revision))
        assertNotEquals(identity,NexusRegistry.certifiedComicIdentity(source,revision.replace("c".repeat(64),"e".repeat(64))))
        assertTrue(runCatching{NexusRegistry.certifiedComicIdentity(source,"legacy-review-revision")}.isFailure)
    }
    @Test fun publishedCertifiedComicUsesExistingExactLocationAndOrdinaryZipContract(){
        val name="Story — English.zip"
        assertTrue(NexusCloudPublication.editionRoute(NexusComicRelease.KIND,"application/zip","comics",7L,7L,7L,name,name))
        assertFalse(NexusCloudPublication.editionRoute(NexusComicRelease.KIND,"application/zip","comics",7L,8L,7L,name,name))
        assertFalse(NexusCloudPublication.editionRoute(NexusComicRelease.KIND,"application/zip","comics",7L,7L,7L,name,"Story.cbz"))
        assertFalse(NexusCloudPublication.editionRoute(NexusComicRelease.KIND,"application/zip","books",7L,7L,7L,name,name))
        assertFalse(NexusCloudPublication.editionRoute("nexus-translation","application/zip","comics",7L,7L,7L,name,name))
    }
}
