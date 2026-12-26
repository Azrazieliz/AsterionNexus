package com.asterion.nexus
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
class NexusArtworkMatchedCompositionTest {
    private val plan=NexusArtworkPlan()
    private fun record(edge:Double=.2):JSONObject{
        val review=JSONObject().put("errors",JSONObject().put("identity/a",.1).put("relation/a",.1)).put("ambiguous",JSONArray())
            .put("observedResolution",JSONArray(listOf(12,12))).put("scales",JSONArray(listOf(.2,.2,.2))).put("saturationBoundary",.01)
        return JSONObject().put("width",100).put("height",100).put("seed","s").put("brief","original")
            .put("artworkHead","main").put("artworkPlan",plan.wire()).put("artworkConstruction",JSONObject())
            .put("artworkKnowledgeEvidence",JSONArray()).put("rules",JSONArray()).put("scene",JSONObject())
            .put("artworkRawWinner",JSONObject().put("rasterSha256","a".repeat(64)))
            .put("artworkFullRaster",JSONObject().put("pixels",10000).put("visible",10000).put("observedEdges",100).put("boundaryExcess",edge).put("clippedVisibleFraction",0))
            .put("review",review)
            .put("artworkPhases",JSONArray(NexusArtworkPlan.Phase.entries.map{phase->JSONObject().put("phase",phase.wire).put("winnerRasterSha256","a".repeat(64))}))
    }
    @Test fun exactGlobalPreservationAndReferenceEvidenceRequired(){
        val before=record();val after=record(.1)
        assertTrue(NexusArtworkMatchedComposition.exact(before,after))
        assertTrue(NexusArtworkMatchedComposition.assess(before,after,plan,0,0,true,true).getBoolean("clearMeasuredPreservationGain"))
        assertFalse(NexusArtworkMatchedComposition.assess(before,after,plan,null,0,true,true).getBoolean("clearMeasuredPreservationGain"))
        assertFalse(NexusArtworkMatchedComposition.assess(before,after,plan,1,0,true,true).getBoolean("clearMeasuredPreservationGain"))
        after.getJSONObject("artworkRawWinner").put("rasterSha256","b".repeat(64))
        assertFalse(NexusArtworkMatchedComposition.assess(before,after,plan,0,0,true,true).getBoolean("clearMeasuredPreservationGain"))
        after.put("seed","changed")
        assertFalse(NexusArtworkMatchedComposition.exact(before,after))
    }
}
