package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorArtistUseCoreTest {
    private val h="a".repeat(64)
    private val manifest="b".repeat(64)
    private val wave="c".repeat(64)
    private val pin=NexusPrivateReviewSource.Binding("knowledge",h,"fictional-artist","K05",h,h,100)
    private fun source()=JSONObject().put("profile","K05").put("namespace",pin.namespace)
        .put("revision",pin.revision).put("sha256",pin.sha).put("manifestChunk",manifest)
    private fun receipt():JSONObject{
        val linked=JSONObject().put("schema","nexus.sound-artist-macro-realization-summary/1").put("source",source())
            .put("knowledgeDigest",h).put("grammarPolicies",JSONArray(listOf("asterion.artist-acoustic-transition-grammar/1")))
            .put("observedMacroFrames",120).put("lastMeasuredThrough",480).put("completedForecasts",3)
            .put("matchedForecasts",2).put("contradictedForecastsRequiringLocalReplan",1).put("totalAxisDistance",2)
            .put("independentMusicalQualityAccepted",false).put("causalUtilityEstablished",false)
        val result=JSONObject().put("schema","nexus.sound-arrangement/3").put("frames",600).put("waveSha256",wave)
            .put("rules",JSONArray(listOf(source()))).put("artistMacroRealizationSummary",linked)
            .put("macroRealizationSummary",JSONObject().put("completedForecasts",4).put("matchedForecasts",2)
                .put("contradictedForecastsRequiringLocalReplan",2).put("totalAxisDistance",5))
        return JSONObject().put("profile","E05").put("qualityAccepted",false).put("nativeResult",result)
            .put("files",JSONArray(listOf(JSONObject().put("mime","audio/wav").put("sha256",wave).put("bytes",3600))))
    }
    @Test fun countsOnlyActualArtistLinkedCompletedForecastsWithoutQualityClaim(){
        val result=checkNotNull(NexusCreatorArtistUseCore.measure(pin,manifest,receipt(),h))
        assertEquals(3L,result.getLong("completedArtistForecasts"))
        assertTrue(result.getBoolean("verifiedPositiveUse"))
        assertTrue(result.getBoolean("diagnosticFailure"))
        assertFalse(result.getBoolean("productionQualityAccepted"))
        assertFalse(result.getBoolean("causalUtilityEstablished"))
    }
    @Test fun excludesIncompleteOrMismatchedArtistEvidence(){
        val bad=receipt();bad.getJSONObject("nativeResult").getJSONObject("artistMacroRealizationSummary")
            .put("lastMeasuredThrough",240)
        assertNull(NexusCreatorArtistUseCore.measure(pin,manifest,bad,h))
        val wrong=receipt();wrong.getJSONObject("nativeResult").getJSONObject("artistMacroRealizationSummary")
            .getJSONObject("source").put("sha256",manifest)
        assertNull(NexusCreatorArtistUseCore.measure(pin,manifest,wrong,h))
    }
}
