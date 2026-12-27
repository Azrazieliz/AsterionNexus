package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCharacterLocalAppearanceEvidenceTest {
    @Test fun exactFeatureBindingRetainsDifferentOriginalAppearancesWithoutIdentityReplacement(){
        val a="a".repeat(64);val z="b".repeat(64);val h="c".repeat(64)
        val roster=JSONArray(listOf(a,z,h).map{JSONObject().put("source",it)})
        val feature=JSONObject().put("id","feature/1").put("canonicalLabel","pendant")
            .put("properties",JSONObject().put("color","silver"))
        val features=JSONArray().put(feature)
        fun alternative(v:String,root:String)=JSONObject().put("value",v)
            .put("sourceSupport",JSONArray().put(JSONObject().put("sourceRoot",root)))
        val observation=JSONObject().put("role","color").put("fitAlternatives",JSONArray()
            .put(alternative("silver",a)).put(alternative("gold",z))).put("heldValue","blue")
            .put("state","fit-variation").put("identityInvariantEstablished",false)
        val region=JSONObject().put("regionLabel","pendant").put("observations",JSONArray().put(observation))
            .put("heldSourceAperture",JSONObject().put("root",h))
        val report=JSONObject().put("schema","asterion.creator-character-local-appearance/2")
            .put("fitOriginals",JSONArray(listOf(a,z))).put("withheldOriginal",h)
            .put("keyedObjectsIndependentOfArrayOrder",true).put("fitPredictionsExcludeHoldout",true)
            .put("sameIdentityEstablished",false).put("canonicalTruth",false).put("regions",JSONArray().put(region))
        val context=checkNotNull(NexusCharacterLocalAppearanceEvidence.context(report,features,roster,JSONObject()))
        val bound=context.getJSONArray("featureSupport").getJSONObject(0)
        assertEquals("feature/1",bound.getString("feature"))
        assertEquals("blue",bound.getJSONArray("observedAppearanceAlternatives").getJSONObject(0).getString("heldObservedValue"))
        assertEquals("silver",feature.getJSONObject("properties").getString("color"))
        features.put(JSONObject(feature.toString()).put("id","feature/2"))
        assertNull(NexusCharacterLocalAppearanceEvidence.context(report,features,roster,JSONObject()))
    }
}
