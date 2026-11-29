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
}
