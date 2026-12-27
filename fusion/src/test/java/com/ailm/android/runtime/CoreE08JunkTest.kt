package com.ailm.android.runtime

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CoreE08JunkTest {
    @Test fun explicitOfferButNotWatermarkOrUnfamiliarSubject(){
        assertNotNull(CoreE08Junk.textSuggestion("Subscribe to view the full set • exclusive photos"))
        assertNotNull(CoreE08Junk.textSuggestion("Shop now • special offer • 20% off"))
        for(text in listOf("artist.example.com", "preview", "subscribe", "discount", "unknown character", "NSFW", "low rating"))
            assertNull(text,CoreE08Junk.textSuggestion(text))
    }
    @Test fun acceptedImageWideJunkObservationDoesNotConfuseSubjectOrRating(){
        fun evidence(name:String,scope:String)=JSONObject().put("acceptedTags",JSONArray().put(
            JSONObject().put("name",name).put("scope",scope).put("confidence",0.9)))
        assertNotNull(CoreE08Junk.observed(evidence("advertisement","illustration")))
        assertNotNull(CoreE08Junk.observed(evidence("placeholder image","illustration")))
        assertNull(CoreE08Junk.observed(evidence("advertisement","character_observed")))
        assertNull(CoreE08Junk.observed(evidence("NSFW","content_rating")))
        assertNull(CoreE08Junk.observed(evidence("unknown character","illustration")))
        assertNull(CoreE08Junk.observed(evidence("watermark","illustration")))
    }
}
