package com.asterion.nexus

import org.json.JSONObject

/** A retained musical study and independently demonstrated vocal competence
 * are different facts. A partial Artist is still readable and its supported
 * musical or scoped vocal operations remain selectable. */
internal object NexusArtistKnowledgeStatus {
    internal fun capabilities(structure:JSONObject,revision:String,manifest:String):JSONObject{
        require(structure.getString("profile")=="K05"&&structure.getString("revision")==revision&&
            structure.getString("state")=="structurally-admissible"&&NexusCorpusProtocol.sha.matches(manifest))
        val voice=structure.getJSONObject("vocalAvailability")
        return JSONObject().put("artistCapabilitiesManifest",manifest)
            .put("artistVocalAvailability",voice).put("artistVoiceAvailable",voice.getBoolean("identityRealizationAvailable"))
            .put("artistIncompleteCapabilities",structure.getJSONArray("incompleteCapabilities"))
    }
    internal fun merge(row:JSONObject,capability:JSONObject){
        require(row.getString("profile")=="K05"&&row.getString("manifestChunk")==capability.getString("artistCapabilitiesManifest"))
        for(field in listOf("artistCapabilitiesManifest","artistVocalAvailability","artistVoiceAvailable","artistIncompleteCapabilities"))
            row.put(field,capability.get(field))
    }
    fun hasOperator(row:JSONObject)=row.optString("profile")=="K05"&&
        row.optString("artistCapabilitiesManifest").let{it.isNotBlank()&&it==row.optString("manifestChunk")}&&
        row.optBoolean("artistVoiceAvailable")&&row.optJSONObject("artistVocalAvailability")?.optBoolean("identityRealizationAvailable")==true
    fun hasEnvelope(row:JSONObject)=hasOperator(row)&&row.optJSONObject("artistVocalAvailability")?.let{
        it.optBoolean("playbackAvailable")&&it.optInt("attributedSampleCount")>=2
    }==true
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
