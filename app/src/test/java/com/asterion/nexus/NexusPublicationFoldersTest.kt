package com.asterion.nexus
import org.junit.Test
import org.junit.Assert.*
class NexusPublicationFoldersTest {
    @Test fun noInventedDonorRoot(){
        val categories=listOf("images","kuroha","kyora","x","comics","books","videos","games","assets","koikatsu","torrents","creators","originals")
        assertTrue(categories.flatMap{NexusPublicationFolders.knownCandidates(it)}.none{it.startsWith("/Nocturne")})
        assertEquals(listOf("/Images"),NexusPublicationFolders.knownCandidates("images"))
        assertTrue(NexusPublicationFolders.knownCandidates("originals").isEmpty())
    }

    @Test fun genericMediaUsesOnlyTheRequestedExistingFolderName(){
        val observed=listOf("/Media/Video","/Media/Vidéos","/Media/Anime","/Media/Films",
            "/Art/Images","/Art/Artworks","/Old/Videos")
        assertEquals("/Media/Video",NexusPublicationFolders.adaptiveCandidate("videos",observed))
        assertEquals("/Art/Images",NexusPublicationFolders.adaptiveCandidate("images",observed))
        assertNull(NexusPublicationFolders.adaptiveCandidate("videos",observed-"/Media/Video"))
        assertNull(NexusPublicationFolders.adaptiveCandidate("images",observed-"/Art/Images"))
        assertNull(NexusPublicationFolders.adaptiveCandidate("images",observed+"/Library/Images"))
        assertFalse(NexusPublicationFolders.cacheMatchesCategory("images","/Art/Artworks"))
        assertFalse(NexusPublicationFolders.cacheMatchesCategory("videos","/Videos"))
        assertTrue(NexusPublicationFolders.cacheMatchesCategory("images","/Art/Images"))
        assertTrue(NexusPublicationFolders.cacheMatchesCategory("kuroha","/Art/Artworks"))
    }
    @Test fun autoMappingUsesObservedHierarchyAndSingularNames(){
        assertEquals("/Art/Artworks",NexusPublicationFolders.adaptiveCandidate("kuroha",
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
        val observed=listOf("/Old/Video","/Media/Video")
        assertEquals("/Media/Video",NexusPublicationFolders.verifiedCandidate("videos",observed,true){
            it=="/Media/Video"
        })
        assertThrows(DestinationMappingRequired::class.java){
            NexusPublicationFolders.verifiedCandidate("videos",observed,true){it in observed}
        }
    }
    @Test fun knownOwnerFolderDoesNotRequireFullCatalogue(){
        assertEquals("/Images",NexusPublicationFolders.verifiedCandidate("images",emptyList(),false){
            it=="/Images"
        })
        assertEquals("/Video",NexusPublicationFolders.verifiedCandidate("videos",emptyList(),false){
            it=="/Video"
        })
        assertThrows(DestinationMappingPending::class.java){
            NexusPublicationFolders.verifiedCandidate("videos",listOf("/Unknown/Video"),false){
                it=="/Unknown/Video"
            }
        }
        assertThrows(java.io.IOException::class.java){
            NexusPublicationFolders.verifiedCandidate("videos",listOf("/Video"),true){
                throw java.io.IOException("Unavailable")
            }
        }
    }
    @Test fun adaptiveFolderDoesNotGuessOrChooseProviderFolder(){
        assertNull(NexusPublicationFolders.adaptiveCandidate("videos",
            listOf("/A/Video","/B/Video")))
        assertNull(NexusPublicationFolders.adaptiveCandidate("videos",
            listOf("/Downloads/Provider A","/Provider B","/Art/Artworks")))
    }
}
