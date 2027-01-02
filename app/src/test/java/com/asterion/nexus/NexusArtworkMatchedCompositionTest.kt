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

    private fun continuous(edge:Double=.2,texture:String="e",parent:String="d"):JSONObject{
        val record=record(edge)
        record.remove("artworkRawWinner")
        val sh={x:String->x.repeat(64)}
        val results=listOf("a","b","c",texture,texture)
        val rows=JSONArray(NexusArtworkPlan.Phase.entries.mapIndexed{i,phase->
            JSONObject().put("phase",phase.wire).put("rasterSha256",sh(results[i])).also{row->
                if(i>0)row.put("parentRasterSha256",sh(if(i==1)"9" else results[i-1]))
                    .put("state",if(i==4)"retained-preceding-state" else "constructed")
                if(i==3)row.put("construction",JSONObject().put("rasterSha256",sh(texture))
                    .put("fullRaster",JSONObject().put("rgbaSha256",sh(texture)).put("nativePreTextureRasterSha256",sh(parent)))
                    .put("integratedTexture",JSONObject().put("parentRasterSha256",sh(parent)).put("resultRasterSha256",sh(texture)).put("continuousFineConstruction",true)))
            }
        })
        return record.put("artworkCreationProtocol","continuous/1").put(NexusArtworkCoherence.FIELD,NexusArtworkCoherence.SCHEMA)
            .put("artworkPhases",rows).also{it.getJSONObject("artworkFullRaster").put("rgbaSha256",sh(texture))}
    }
    @Test fun continuousExactTexturePrefixWithoutInventedWinner(){
        val a=continuous();val z=continuous(.1,"f")
        assertTrue(NexusArtworkMatchedComposition.exact(a,z))
        assertEquals("b".repeat(64),NexusArtworkMatchedComposition.physicalParent(a))
        val result=NexusArtworkMatchedComposition.assess(a,z,plan,0,0,true,true)
        assertTrue(result.getBoolean("clearMeasuredPreservationGain"))
        assertFalse(result.getBoolean("allFiveRawPhasesIdentical"))
        assertFalse(result.getBoolean("allFiveContinuousPhasesIdentical"))
        assertTrue(result.getBoolean("sameRawComposition"))
        val confounded=continuous(.1,"f","8")
        assertFalse(NexusArtworkMatchedComposition.assess(a,confounded,plan,0,0,true,true).getBoolean("sameRawComposition"))
        z.getJSONArray("artworkPhases").getJSONObject(4).put("state","constructed")
        assertFalse(NexusArtworkMatchedComposition.assess(a,z,plan,0,0,true,true).getBoolean("sameRawComposition"))
    }
    @Test fun continuousVersionAndChainMustMatch(){
        val a=continuous();val z=continuous(.1,"f")
        assertFalse(NexusArtworkMatchedComposition.exact(record(),a))
        z.remove(NexusArtworkCoherence.FIELD)
        assertFalse(NexusArtworkMatchedComposition.exact(a,z))
        z.put(NexusArtworkCoherence.FIELD,NexusArtworkCoherence.SCHEMA)
        z.put(NexusCanvasProjection.TRANSFER_FIELD,NexusCanvasProjection.LINEAR)
        assertFalse(NexusArtworkMatchedComposition.exact(a,z))
        z.remove(NexusCanvasProjection.TRANSFER_FIELD)
        z.getJSONArray("artworkPhases").getJSONObject(2).put("parentRasterSha256","8".repeat(64))
        assertFalse(NexusArtworkMatchedComposition.exact(a,z))
        assertNull(NexusArtworkMatchedComposition.physicalParent(z))
        val tampered=continuous(.1,"f")
        tampered.getJSONArray("artworkPhases").getJSONObject(3).getJSONObject("construction").getJSONObject("integratedTexture").put("resultRasterSha256","7".repeat(64))
        assertFalse(NexusArtworkMatchedComposition.assess(a,tampered,plan,0,0,true,true).getBoolean("sameRawComposition"))
    }
}
