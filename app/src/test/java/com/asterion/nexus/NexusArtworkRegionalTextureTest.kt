package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusArtworkRegionalTextureTest{
    private fun region(id:String,gain:Double,weight:Double=100.0):JSONObject{
        val bounds=listOf(0.0,0.0,0.5,0.5)
        val scope=NexusArtworkRegionalTexture.Scope(id,"authored-character-aperture",bounds,"a".repeat(64))
        val texture=JSONObject().put("schema","nexus.artwork-texture-evidence/1").put("width",20).put("height",20)
            .put("visibleDirectionWeight",weight).put("coherentFineGradient",gain)
            .put("isolatedFineGradient",0.0).put("adjacentReversal",0.0).put("coherentFraction",0.9)
        return JSONObject().put("scope",scope.wire()).put("originalPixelAperture",JSONArray(listOf(0,0,20,20))).put("texture",texture)
    }
    private fun receipt(vararg rows:JSONObject,state:String="actual-full-resolution")=JSONObject()
        .put("schema",NexusArtworkRegionalTexture.SCHEMA).put("scopeDigest","c".repeat(64)).put("state",state).put("regions",JSONArray(rows.toList()))

    @Test fun noRegionalGainBuysLossInAnotherAperture(){
        val parent=receipt(region("a",0.02),region("b",0.02))
        assertEquals(false,NexusArtworkRegionalTexture.compare(parent,receipt(region("a",0.03),region("b",0.01))))
        assertEquals(true,NexusArtworkRegionalTexture.compare(parent,receipt(region("a",0.03),region("b",0.02))))
        assertNull(NexusArtworkRegionalTexture.compare(parent,parent))
    }

    @Test fun missingOrUnmatchedParentEvidenceIsNotGain(){
        val parent=receipt(region("a",0.02))
        assertEquals(false,NexusArtworkRegionalTexture.compare(parent,receipt(state="resource-deferred")))
        assertEquals(false,NexusArtworkRegionalTexture.compare(parent,receipt(region("a",0.03,80.0))))
        assertNull(NexusArtworkRegionalTexture.compare(receipt(state="resource-deferred"),parent))
    }
}
