package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusArtworkLearnedPreferenceTest {
    @Test fun independentlyHeldOutIdentityCohortsMustBeatMeanBaseline(){
        val examples=(0..4).flatMap{group->(0..3).map{point->
            val x=(group*4+point)/20.0
            NexusArtworkPreference.Example(JSONArray(listOf("cohort-$group")).toString(),15+70*x,doubleArrayOf(1.0,x))
        }}
        val actual=NexusArtworkPreference.evaluate(examples,2,"numeric-reference-fixture")
        assertEquals("held-out-owner-preference-prediction",actual.getString("state"))
        assertTrue(actual.getDouble("heldOutMae")<actual.getDouble("baselineMae"))
        val connected=examples.mapIndexed{i,row->row.copy(group=JSONArray(listOf("same-character","work-$i")).toString())}
        assertEquals("unqualified",NexusArtworkPreference.evaluate(connected,2,"numeric-reference-fixture").getString("state"))
        val many=(0 until 40).map{i->val x=i/40.0
            NexusArtworkPreference.Example(JSONArray(listOf("cohort-$i")).toString(),15+70*x,doubleArrayOf(1.0,x))}
        val grouped=NexusArtworkPreference.evaluate(many,2,"numeric-reference-fixture")
        assertEquals("held-out-owner-preference-prediction",grouped.getString("state"))
        assertEquals(5,grouped.getInt("heldOutFolds"))
    }
    @Test fun learnedVisualPreferenceIsBoundToExactProducerHeadAndRaster(){
        val revision="a".repeat(64);val head="actual-head"
        val shape=JSONArray(listOf(1,1,2,2))
        val model=JSONObject().put("schema","nexus.e01-learned-visual-preference/signed-rating-1")
            .put("state","held-out-owner-preference-prediction").put("revision",revision).put("head",head)
            .put("latentShape",shape).put("heldOutMae",1.0)
            .put("coefficients",JSONArray(List(19){i->if(i==1)50.0 else 0.0}))
        fun sample(value:Double,producer:String=revision,sourceHead:String=head):JSONObject{
            val hash="b".repeat(64)
            return JSONObject().put("rgbaSha256",hash).put("latentPreference",JSONObject()
                .put("schema","asterion.artwork-learned-preference-features/1").put("fullRasterSha256",hash)
                .put("projectionRgbaSha256","c".repeat(64)).put("revision",producer).put("artworkHead",sourceHead)
                .put("nativeLatentShape",shape).put("artisticAcceptance","unreviewed")
                .put("features",JSONArray(List(18){i->if(i==0)value else 0.0})))
        }
        assertTrue(NexusArtworkPreference.prefer(model,JSONObject(),sample(.1),JSONObject(),sample(.8)))
        assertFalse(NexusArtworkPreference.prefer(JSONObject(model.toString()).put("schema","nexus.e01-learned-visual-preference/1"),JSONObject(),sample(.1),JSONObject(),sample(.8)))
        assertFalse(NexusArtworkPreference.prefer(model,JSONObject(),sample(.1),JSONObject(),sample(.8,sourceHead="other-head")))
        assertFalse(NexusArtworkPreference.prefer(model,JSONObject(),sample(.1),JSONObject(),sample(.8,producer="e".repeat(64))))
        assertFalse(NexusArtworkPreference.prefer(model,JSONObject(),sample(.1),JSONObject(),sample(.11)))
    }
}
