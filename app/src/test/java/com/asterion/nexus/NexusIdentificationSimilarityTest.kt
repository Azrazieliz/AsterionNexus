package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusIdentificationSimilarityTest{
    private val revision="a".repeat(64)
    private fun example(source:String,brief:Int,values:List<Double>)=JSONObject()
        .put("schema","asterion.initial-recognition-observation/1").put("source_revision",revision)
        .put("observationRole","native-observation").put("canonical_write",false)
        .put("source",JSONObject().put("sha256",source.repeat(64)))
        .put("briefTokens",JSONArray(listOf(brief)))
        .put("observations",JSONObject().put("features",JSONObject()
            .put("shape",JSONArray(listOf(1,2,2))).put("values",JSONArray(values))))

    @Test fun compareActualFeaturesAndNeverTreatADifferentBriefAsEquivalent(){
        fun read(source:String,brief:Int,input:List<Double>)=
            checkNotNull(NexusIdentificationSimilarity.descriptor(example(source,brief,input),revision))
        val first=read("b",1,listOf(1.0,0.0,2.0,0.0))
        val reverse=read("c",1,listOf(2.0,0.0,1.0,0.0))
        val changed=read("d",1,listOf(-1.0,0.0,-2.0,0.0))
        assertEquals(1.0,checkNotNull(NexusIdentificationSimilarity.score(first,reverse)),1e-10)
        assertTrue(checkNotNull(NexusIdentificationSimilarity.score(first,changed))<0.0)
        assertNull(NexusIdentificationSimilarity.score(first,read("c",2,listOf(2.0,0.0,1.0,0.0))))
        assertNull(NexusIdentificationSimilarity.score(first,first))
        assertNull(NexusIdentificationSimilarity.descriptor(example("b",1,listOf(1.0,2.0)),revision))
    }
}
