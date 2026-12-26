package com.asterion.nexus

import org.json.JSONObject

/** Mirrors native selection of exact independently initialized full sources.
 * This is preparation only; signed prefix receipts cannot count as learning. */
internal object NexusInitialSeedPreparation {
    fun selected(schema:String,profile:String,source:JSONObject):Boolean{
        if(schema!="asterion.initial-native-acquisition/2"||source.optString("purpose")!="initial-owned-acquisition"||source.has("nativeEvolution"))return false
        val spec=source.optJSONObject("ownedArchitecture")?:return false
        return when(profile){
            "E06"->source.optString("voiceCapacityEdition") in setOf("nexus.voice.orchestral48k.v1","nexus.voice.orchestral48k.v2")
            "E07"->spec.optInt("context_width")==1024&&((spec.optInt("width")==1536&&spec.optInt("depth")==40)||(spec.optInt("width")==2048&&spec.optInt("depth")==44))
            "E08"->source.optString("recognitionCapacityTier")=="studio"
            "E09"->source.optJSONObject("creatorProfile")?.optString("id") in setOf("nexus.creator.native-specialist-foundation.v9","nexus.creator.native-studio-construction.v10")
            else->false
        }
    }
}
