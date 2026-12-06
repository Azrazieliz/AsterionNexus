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
    @Test fun autoMappingUsesObservedHierarchyAndSingularNames(){
        assertEquals("/Art/Artworks",NexusPublicationFolders.adaptiveCandidate("images",
            listOf("/Other/Artworks","/Art/Artworks")))
        assertEquals("/Apps/Koikatsu",NexusPublicationFolders.adaptiveCandidate("koikatsu",
            listOf("/Apps/Koikatsu","/Assets/Koikatsu")))
        assertEquals("/Books/Light Novel",NexusPublicationFolders.adaptiveCandidate("books",
            listOf("/Books/Light Novel","/Books/Manga")))
        assertEquals("/Music",NexusPublicationFolders.adaptiveCandidate("audio",
            listOf("/Music","/Art/Artworks")))
        assertNull(NexusPublicationFolders.adaptiveCandidate("audio",listOf("/Media/Music","/Music")))
        assertEquals("/Media/Foo..Bar",com.azrael.pixivdumpsync.NduSettings.validateDirectory("/Media/Foo..Bar"))
        assertThrows(IllegalArgumentException::class.java){com.azrael.pixivdumpsync.NduSettings.validateDirectory("/Media/../Other")}
    }
    @Test fun removesOnlyConfirmedMissingCandidatesBeforeSelection(){
        val observed=listOf("/Old/Videos","/Media/Videos")
        assertEquals("/Media/Videos",NexusPublicationFolders.verifiedCandidate("videos",observed,true){
            it=="/Media/Videos"
        })
        assertThrows(DestinationMappingRequired::class.java){
            NexusPublicationFolders.verifiedCandidate("videos",observed,true){it in observed}
        }
    }
    @Test fun knownOwnerFolderDoesNotRequireFullCatalogue(){
        assertEquals("/Art/Artworks",NexusPublicationFolders.verifiedCandidate("images",emptyList(),false){
            it=="/Art/Artworks"
        })
        assertEquals("/Videos",NexusPublicationFolders.verifiedCandidate("videos",emptyList(),false){
            it=="/Videos"
        })
        assertThrows(DestinationMappingPending::class.java){
            NexusPublicationFolders.verifiedCandidate("videos",listOf("/Unknown/Videos"),false){
                it=="/Unknown/Videos"
            }
        }
        assertThrows(java.io.IOException::class.java){
            NexusPublicationFolders.verifiedCandidate("videos",listOf("/Videos"),true){
                throw java.io.IOException("Unavailable")
            }
        }
    }
    @Test fun adaptiveFolderDoesNotGuessOrChooseProviderFolder(){
        assertNull(NexusPublicationFolders.adaptiveCandidate("videos",
            listOf("/A/Videos","/B/Videos")))
        assertNull(NexusPublicationFolders.adaptiveCandidate("videos",
            listOf("/Downloads/Provider A","/Provider B","/Art/Artworks")))
    }
}
