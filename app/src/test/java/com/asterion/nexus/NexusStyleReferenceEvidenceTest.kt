package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*

class NexusStyleReferenceEvidenceTest{
    @Test fun exactIndependentSourceEvidenceConditionsTypedContextWithoutScaleTransfer(){
        val sources=JSONArray()
        for(id in listOf("a","b"))sources.put(JSONObject().put("sourceRoot",id.repeat(64)).put("surveyDigest","d".repeat(64)))
        fun feature(name:String,dependent:Boolean)=JSONObject().put("metric",name).put("fitMedian",0.4)
            .put("fitRange",JSONArray(listOf(0.3,0.5))).put("sameOriginalScaleRequired",dependent)
            .put("heldComparable",true).put("heldMeasured",0.7)
        val report=JSONObject().put("schema","asterion.creator-style-reference-synthesis/2")
            .put("state","measured-conditional-style-source-statistics").put("fitOriginalGroupsDisjoint",true)
            .put("heldoutIncludedInFit",false).put("independentStyleIdentityEstablished",false).put("canonicalTruth",false)
            .put("fitSources",sources).put("heldoutRoot","c".repeat(64))
            .put("features",JSONArray().put(feature("luminanceMean",false)).put(feature("horizontalLuminanceDifference",true)))
        val context=checkNotNull(NexusStyleReferenceEvidence.context(report,JSONObject().put("revision","e".repeat(64))))
        val features=context.getJSONArray("conditionalOriginalAppearanceStatistics")
        assertEquals(1,features.length());assertEquals(0.2,features.getJSONObject(0).getDouble("heldOutsideFitRange"),1e-9)
        assertFalse(context.getBoolean("qualityAccepted"))
        report.put("heldoutRoot","a".repeat(64));assertNull(NexusStyleReferenceEvidence.context(report,JSONObject()))
    }
}
