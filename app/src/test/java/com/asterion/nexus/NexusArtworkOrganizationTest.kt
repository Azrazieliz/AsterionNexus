package com.asterion.nexus

import org.junit.Test
import org.junit.Assert.*

class NexusArtworkOrganizationTest {
    @Test fun virtualHierarchyDoesNotChangePhysicalFolder(){
        val art="/Art/Artworks"
        val cosplay="/Art/Cosplay"
        assertEquals(art,NexusArtworkOrganization.physicalTarget(art,art,cosplay,"artwork"))
        assertEquals("$art/Fate/Artoria",NexusArtworkOrganization.physicalTarget("$art/Fate/Artoria",art,cosplay,"artwork"))
        assertEquals(cosplay,NexusArtworkOrganization.physicalTarget(art,art,cosplay,"cosplay"))
        assertEquals(cosplay,NexusArtworkOrganization.physicalTarget("$cosplay/Nested",art,cosplay,"cosplay"))
        assertEquals(art,NexusArtworkOrganization.physicalTarget(cosplay,art,cosplay,"artwork"))
        assertEquals("/Other",NexusArtworkOrganization.physicalTarget("/Other",art,cosplay,null))
        assertEquals("/Other",NexusArtworkOrganization.physicalTarget("/Other",null,cosplay,"artwork"))
        assertFalse(NexusArtworkOrganization.inside("/Art/Artworks-old/Fate","/Art/Artworks"))
    }
    @Test fun canonicalNameNeedsNoRepeatedRename(){
        assertEquals(7,NexusArtworkOrganization.canonicalCounter("Artoria - Fate 7.jpg","Artoria - Fate","jpg"))
        assertNull(NexusArtworkOrganization.canonicalCounter("Artoria - Fate 0.jpg","Artoria - Fate","jpg"))
        assertNull(NexusArtworkOrganization.canonicalCounter("Rin - Fate 7.jpg","Artoria - Fate","jpg"))
        assertNull(NexusArtworkOrganization.canonicalCounter("Artoria - Fate 7.png","Artoria - Fate","jpg"))
    }
    @Test fun exactCanonicalNumbering(){
        assertEquals(10,NexusArtworkOrganization.sequence(listOf("Name - Series 2.jpg","NAME - SERIES 9.JPG","Name - Series 20.png","Name - Series extra 100.jpg"),"Name - Series","jpg"))
        assertEquals(1,NexusArtworkOrganization.sequence(listOf("Other 8.jpg"),"Name - Series","jpg"))
    }
}
