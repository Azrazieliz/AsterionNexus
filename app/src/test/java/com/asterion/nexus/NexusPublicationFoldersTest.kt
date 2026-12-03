package com.asterion.nexus
import org.junit.Test
import org.junit.Assert.*
class NexusPublicationFoldersTest {
    @Test fun noInventedDonorRoot(){
        val categories=listOf("images","kuroha","kyora","x","comics","books","videos","games","assets","koikatsu","torrents","creators","originals")
        assertTrue(categories.flatMap{NexusPublicationFolders.knownCandidates(it)}.none{it.startsWith("/Nocturne")})
        assertEquals(listOf("/Art/Artworks"),NexusPublicationFolders.knownCandidates("images"))
        assertTrue(NexusPublicationFolders.knownCandidates("originals").isEmpty())
    }

    @Test fun adaptiveFolderUsesExistingGeneralVideoCollection(){
        assertEquals("/Media/Vidéos",NexusPublicationFolders.adaptiveCandidate("videos",
            listOf("/Media/Vidéos","/Media/Anime","/Books","/Provider")))
        assertEquals("/Media/Films",NexusPublicationFolders.adaptiveCandidate("videos",
            listOf("/Media/Films","/Art/Artworks")))
    }
    @Test fun adaptiveFolderDoesNotGuessOrChooseProviderFolder(){
        assertNull(NexusPublicationFolders.adaptiveCandidate("videos",
            listOf("/A/Videos","/B/Videos")))
        assertNull(NexusPublicationFolders.adaptiveCandidate("videos",
            listOf("/Downloads/Provider A","/Provider B","/Art/Artworks")))
    }
}
