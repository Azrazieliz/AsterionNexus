package com.azrael.galleryflow

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AdaptiveSelectedDestinationTest {
    private val browser="11111111-1234-4234-8234-111111111111"
    private val upload="22222222-1234-4234-8234-222222222222"
    private val artwork=AdaptiveSelectedDestination(browser,upload,"images","/Selected/Artwork",741L)

    @Test fun exactOpaqueFolderAndBothAccountIdsSurviveColdDecode(){
        val cold=AdaptiveSelectedDestination.decode(JSONObject(artwork.encode().toString()))
        assertEquals(artwork,cold)
        assertEquals(artwork.identity(),cold.identity())
        val variants=listOf(artwork.copy(browser=upload),artwork.copy(upload=browser),
            artwork.copy(category="videos"),artwork.copy(path="/Selected/Artwork2"),artwork.copy(folder=742L))
        for (different in variants)assertNotEquals(artwork.identity(),different.identity())
        val first=GalleryRequestLedger.Request(SyncMode.BACKFILL,entityId="exact-registered",
            albumUrl="https://gallery.invalid/selected?id=1",siteSource="adaptive",destination=artwork)
        assertNotEquals(first.boundPermit(),first.copy(albumUrl="https://gallery.invalid/selected?id=2").boundPermit())
        assertNotEquals(first.boundPermit(),first.copy(destination=variants.last()).boundPermit())
    }

    @Test fun incompleteOrInvalidPinCannotActAsHistoricalUnboundRequest(){
        for(field in listOf("browser","upload","category","path","folder")){
            val incomplete=artwork.encode().apply{remove(field)}
            assertThrows(org.json.JSONException::class.java){AdaptiveSelectedDestination.decode(incomplete)}
        }
        assertThrows(IllegalArgumentException::class.java){artwork.copy(folder=0L)}
        assertThrows(IllegalArgumentException::class.java){artwork.copy(category="kyora")}
    }
}
