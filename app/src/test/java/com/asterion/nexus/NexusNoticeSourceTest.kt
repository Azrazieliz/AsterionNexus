package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusNoticeSourceTest {
    @Test fun routeIdentityIsDistinctAndNeverParsedAsAnOperation(){
        val sources=NexusNoticeSource.entries
        assertEquals(sources.size,sources.map{it.address}.distinct().size)
        for(source in sources){
            assertEquals(source,NexusNoticeSource.forAddress(source.address))
            assertEquals(source,NexusNoticeSource.forFilter(source.filter))
            source.ledger?.let{assertEquals(source,NexusNoticeSource.forLedger(it))}
        }
        assertNull(NexusNoticeSource.forAddress("nexus-download:history"))
        assertNull(NexusNoticeSource.forAddress("nexus-download:source:VIDEO:restart"))
        assertNull(NexusNoticeSource.forAddress("nexus-download:source:PIXIV?owner=1"))
    }
    @Test fun projectionsDoNotAttributePublicationToAcquisition(){
        assertTrue(NexusNoticeSource.COMICS.matches("Comic ZIP",false))
        assertTrue(NexusNoticeSource.VIDEO.matches("Video engine",false))
        assertFalse(NexusNoticeSource.X.matches("Pixiv",false))
        assertFalse(NexusNoticeSource.CLOUD.matches("TeraBox downloads",true))
        assertTrue(NexusNoticeSource.UPLOADS.matches("TeraBox · Library",true))
        assertFalse(NexusNoticeSource.UPLOADS.matches("TeraBox downloads",false))
    }
}
