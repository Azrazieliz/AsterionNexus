package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorIndependentOperationTest {
    private fun artist()=JSONObject("""{"arrangement":{"instruments":{"voice":{"articulationModels":{"attack":{"tailSeconds":0.125,"channels":[{"delaySeconds":0.25},{"delaySeconds":0.125}],"evidence":["original-attack"]}}},"drums":{"sourceBoundary":{"operation":"artist.articulate","renderTailSeconds":{"numerator":1,"denominator":4},"evidence":["original-boundary"]}}}}}""")
    private fun result()=JSONObject("""{"scope":"owned-era-source-support-upper-bound","renderTailSeconds":{"numerator":3,"denominator":8},"evidence":[{"instrument":"voice","articulation":"attack","tail":[1,8],"channelDelay":[1,4],"evidence":["original-attack"]},{"instrument":"drums","sourceBoundary":{"operation":"artist.articulate","renderTailSeconds":{"numerator":1,"denominator":4},"evidence":["original-boundary"]}}]}""")
    @Test fun exactArtistExtentsAndIndependentSourceRoster(){
        assertTrue(NexusCreatorArtistExtent.compare(artist(),result()))
        val wrong=result().put("renderTailSeconds",JSONObject().put("numerator",1).put("denominator",4))
        assertFalse(NexusCreatorArtistExtent.compare(artist(),wrong))
        val wrongProvenance=result();wrongProvenance.getJSONArray("evidence").getJSONObject(0).put("evidence",JSONArray(listOf("different-source")))
        assertFalse(NexusCreatorArtistExtent.compare(artist(),wrongProvenance))
        assertFalse(NexusCreatorArtistExtent.applicable(JSONObject()))
    }
    private fun driver()=JSONObject("""{"basis":"periodic-cubic","period":[1,1],"controls":[[0],[1],[0],[-1]],"target":"point","frame":"screen","units":"fraction","effect":"displacement"}""")
    @Test fun offGridMotionDerivationAndWrongConstantClosure(){
        val observed=NexusCreatorMotionQualification.sample(driver(),0.125)!!
        assertEquals(0.625,observed.position.single(),1e-12)
        assertEquals(5.0,observed.velocity.single(),1e-12)
        fun response(value:Double,velocity:Double)=JSONObject().put("receiverModified",false).put("time",0.125).put("drivers",JSONArray().put(
            JSONObject().put("id","cycle").put("target","point").put("frame","screen").put("units","fraction").put("effect","displacement")
                .put("value",JSONArray(listOf(value))).put("derivative",JSONArray(listOf(velocity)))))
        assertTrue(NexusCreatorMotionQualification.compare(driver(),"cycle",0.125,response(0.625,5.0)))
        assertFalse(NexusCreatorMotionQualification.compare(driver(),"cycle",0.125,response(0.0,0.0)))
        assertFalse(NexusCreatorMotionQualification.compare(driver(),"cycle",0.125,response(0.625,0.0)))
    }
    @Test fun operationTestOfDifferentLoweredSourceDoesNotQualifyDecoderTarget(){
        val data=JSONObject().put("motion",JSONObject().put("drivers",JSONObject().put("cycle",driver())))
        val receipt=JSONObject().put("testedOperationSource",NexusCreatorDomainTrials.sourceProjection("K06",data))
            .put("domainOperationTests",JSONObject().put("tests",JSONArray().put(JSONObject().put("operation","motion.evaluate").put("passed",true))))
        assertTrue(NexusCreatorDomainTrials.matchesTestedSource("K06",JSONObject().put("data",data),receipt))
        val prior=JSONObject(data.toString());prior.getJSONObject("motion").getJSONObject("drivers").getJSONObject("cycle")
            .put("controls",JSONArray(listOf(listOf(0),listOf(0),listOf(0),listOf(0))))
        assertFalse(NexusCreatorDomainTrials.matchesTestedSource("K06",JSONObject().put("data",prior),receipt))
    }
}
