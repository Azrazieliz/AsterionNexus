package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class NexusCreatorLearningPriorityTest {
    private val roles=listOf("constructor","image","audio")
    private fun samples(vararg stages:Int)=JSONArray(stages.map{JSONObject().put("stage","stage-$it")})
    @Test fun comparesRelativeRegressionRatherThanRawLossMagnitude(){
        assertEquals("audio",NexusCreatorLearningPriority.choose(roles,samples(0,0,1,2),
            JSONArray(listOf(100.0,100.0,10000.0,1.0)),JSONArray(listOf(70.0,100.0,10001.0,2.0))))
        assertEquals("constructor",NexusCreatorLearningPriority.choose(roles,samples(0,0,1,2),
            JSONArray(listOf(1.0,10.0,4.0,4.0)),JSONArray(listOf(2.0,1.0,4.0,4.0))))
        assertNull(NexusCreatorLearningPriority.choose(roles,samples(0,1),JSONArray(listOf(1.0,2.0)),JSONArray(listOf(2.0,4.0))))
        assertNull(NexusCreatorLearningPriority.choose(roles,samples(0,1),JSONArray(listOf(2.0,2.0)),JSONArray(listOf(1.0,2.0))))
    }
    @Test fun independentRelativePlateauCanProposeGrowthEvenWhenEveryRoleImproves(){
        val roles=listOf("constructor","image","audio")
        assertEquals("constructor",NexusCreatorLearningPriority.weakestProgress(roles,samples(0,1,2),
            JSONArray(listOf(10.0,10000.0,0.001)),JSONArray(listOf(9.8,5000.0,0.0007))))
        assertNull(NexusCreatorLearningPriority.weakestProgress(roles,samples(0,1),
            JSONArray(listOf(2.0,4.0)),JSONArray(listOf(1.0,2.0))))
    }
    @Test fun targetedStudyRequiresRepeatedWeaknessOnDisjointActualWorks(){
        fun observation(role:String,comparison:String,source:String,work:String)=JSONObject()
            .put("role",role).put("comparisonSha256",comparison.repeat(64))
            .put("sealedSources",JSONArray(listOf(source.repeat(64))))
            .put("sealedWorks",JSONArray(listOf(work.repeat(64))))
        val first=observation("image","a","b","c")
        assertTrue(NexusCreatorLearningPriority.repeatedDisjointWeakness(first,observation("image","d","e","f")))
        assertFalse(NexusCreatorLearningPriority.repeatedDisjointWeakness(first,observation("audio","d","e","f")))
        assertFalse(NexusCreatorLearningPriority.repeatedDisjointWeakness(first,observation("image","d","b","f")))
        assertFalse(NexusCreatorLearningPriority.repeatedDisjointWeakness(first,observation("image","d","e","c")))
        assertFalse(NexusCreatorLearningPriority.repeatedDisjointWeakness(first,observation("image","a","e","f")))
    }
    @Test fun anotherIdentityDoesNotMakeAnUnsuccessfulInterventionNew(){
        fun plan(id:String,width:Int)=JSONObject().put("schema","asterion.native-component-expansion-plan/1")
            .put("components",JSONArray().put(JSONObject().put("id",id).put("graph","source-text").put("edge","feature").put("width",width)))
        assertTrue(NexusCreatorLearningPriority.sameStructuralExperiment(plan("one",512),plan("two",512)))
        assertFalse(NexusCreatorLearningPriority.sameStructuralExperiment(plan("one",512),plan("one",1024)))
        assertTrue(NexusCreatorLearningPriority.sameStructuralExperiment(null,null))
    }
    @Test fun actualCreatorGraphsHaveExclusiveParametersAndNewCourseKeepsExactStageRoster(){
        val file=listOf(File("src/main/assets/asterion/creator-graphs-v4.json"),File("app/src/main/assets/asterion/creator-graphs-v4.json")).first{it.isFile}
        val seed=JSONObject(file.readText())
        val stage=seed.getJSONArray("stages")
        val actual=(0 until stage.length()).map{stage.getJSONObject(it).getString("entry")}
        val request=JSONObject().put("proposal",JSONObject().put("architecture",seed.getJSONObject("architecture"))
            .put("acquisition",JSONObject().put("stages",stage))).put("authority",JSONObject().put("learningAllowed",true).put("sealedTruth",false))
        assertTrue(NexusCreatorLearningPriority.independent(request,actual,"source-image"))
        assertFalse(NexusCreatorLearningPriority.independent(request,actual,"native-construction"))
        val plan=checkNotNull(NexusCreatorLearningPriority.neutralPlan(request,"native-construction","e".repeat(64)))
        val branch=plan.getJSONArray("components").getJSONObject(0)
        assertEquals("native-construction",branch.getString("graph"));assertEquals(64,branch.getInt("width"))
        assertEquals("value/00000151",branch.getString("edge"))
        NexusCreatorLearningPriority.apply(request,"source-image",actual,16)
        assertEquals("source-image",request.getJSONObject("authority").getString("refinementFocus"))
        val weights=(0 until stage.length()).map{stage.getJSONObject(it).getInt("weight")}
        assertEquals(16,weights.sum());assertEquals(9,weights[actual.indexOf("source-image")])
        assertEquals(actual,(0 until stage.length()).map{stage.getJSONObject(it).getString("entry")})
        assertTrue(weights.filterIndexed{i,_->actual[i]!="source-image"}.all{it==1})
    }
}
