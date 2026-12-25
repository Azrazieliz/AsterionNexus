package com.asterion.nexus

import org.json.JSONObject

/** A retained musical study and independently demonstrated vocal competence
 * are different facts. A partial Artist is still readable and its supported
 * musical or scoped vocal operations remain selectable. */
internal object NexusArtistKnowledgeStatus {
    fun label(row:JSONObject):String {
        require(row.optString("profile") == "K05")
        val voice=row.optJSONObject("artistVocalAvailability")
        if(voice==null){
            return when {
                row.optBoolean("visual") -> "Musical comparison study · vocal package not acquired"
                row.optBoolean("artistVoiceAvailable") -> "Vocal operator retained · package coverage not yet reverified"
                else -> "Vocal package not established"
            }
        }
        val count=voice.optInt("sampleCount")
        val operation=voice.optBoolean("identityRealizationAvailable")
        return when {
            voice.optBoolean("constructionComplete") && operation && count>0 ->
                "Vocal package acquired · independent vocal quality not yet accepted"
            operation -> "Scoped vocal operator · vocal package incomplete ($count recordings)"
            count>0 -> "Vocal recordings retained ($count) · identity mechanism not acquired"
            else -> "Vocal package incomplete · evidence missing"
        }
    }
}
