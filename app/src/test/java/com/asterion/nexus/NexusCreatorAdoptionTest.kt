package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorAdoptionTest {
    private val ns="12345678-9abc-4def-8123-456789abcdef"
    private val cns="12345678-9abc-4def-8123-456789abcdee"
    private val rev="a".repeat(64)
    private val sha="b".repeat(64)
    private val crev="c".repeat(64)
    private val csha="d".repeat(64)
    private fun bound(ns:String,rev:String,sha:String,kind:String,profile:String)=JSONObject()
        .put("kind",kind).put("key",sha).put("sha256",sha).put("namespace",ns).put("profile",profile)
        .put("revision",rev).put("bytes",256)
    private fun registry(pin:JSONObject)=JSONObject().put("a",JSONObject().put("source",pin)
        .put("operation","produce/document").put("executionAuthorized",true).put("dependencies",JSONArray()))
    private fun consumer()=NexusCreatorAdoption.consumer(registry(bound(cns,crev,csha,"integrated","E07")))
    private fun receipt():JSONObject{
        val case=JSONObject().put("complete",true).put("task","a-case").put("comparisonDigest","e".repeat(64))
            .put("consumer",JSONObject().put("namespace",cns).put("revision",crev).put("operation","produce/document")
                .put("dependencies",JSONArray()))
            .put("referenceComparison",JSONObject().put("minimumGain",0.15).put("weakestMeanGain",0.2)
                .put("meetsFloor",true).put("regressions",0))
            .put("observedContrasts",JSONArray().put(JSONObject().put("control","predecessor").put("completedOutputChanged",true)))
        val downstream=JSONObject().put("protocol","asterion.creator-downstream-qualification/1").put("complete",true)
            .put("candidate",JSONObject().put("namespace",ns).put("revision",rev).put("sha256",sha))
            .put("independentWitness","downstream_mechanism_utility").put("outputChangeImpliesGain",false)
            .put("unmatchedAttempts",0).put("matchedComparisons",3).put("changedOutputs",3)
            .put("cases",JSONArray().put(case)).put("referenceCases",JSONObject().put("required",1).put("metFloor",1).put("incomplete",0))
        val review=JSONObject().put("candidateRevision",rev).put("candidateSha256",sha)
            .put("independent",true).put("actualExecution",true).put("downstream",downstream)
            .put("witnesses",JSONObject().put("downstream_mechanism_utility",JSONObject().put("verdict","true")))
        return JSONObject().put("published",true).put("publicationReadbackVerified",true).put("phase","complete")
            .put("status","independently_admitted_native_file").put("namespace",ns).put("revision",rev)
            .put("publishedSha256",sha).put("verification",review)
    }
    private fun JSONObject.report()=getJSONObject("verification").getJSONObject("downstream")
    private fun JSONObject.case()=report().getJSONArray("cases").getJSONObject(0)
    @Test fun exactImprovingPublicationPasses(){
        val proof=NexusCreatorAdoption.proof(receipt(),ns,rev,sha,consumer())
        assertEquals(1,proof.referenceCases)
        assertTrue(proof.consumer.matches(NexusPrivateReviewSource.Binding("integrated",csha,cns,"E07",crev,csha,256)))
        assertFalse(proof.consumer.matches(NexusPrivateReviewSource.Binding("integrated",csha,cns,"E07",rev,csha,256)))
        val base=bound(ns,crev,csha,"knowledge","K01")
        assertEquals(256L,NexusCreatorAdoption.requireBase(registry(base),ns,"K01",crev,csha))
        assertTrue(runCatching{NexusCreatorAdoption.requireBase(registry(base),ns,"K01",rev,csha)}.isFailure)
        assertTrue(runCatching{NexusCreatorAdoption.requireBase(registry(base).put("other",JSONObject()),ns,"K01",crev,csha)}.isFailure)
    }
    @Test fun rejectsDraftsMismatchedConsumerAndChangedOutputsWithoutGain(){
        val failed=listOf(
            receipt().put("published",false),
            receipt().put("status","independently_readmitted_unchanged_file"),
            receipt().apply{getJSONObject("verification").put("independent",false)},
            receipt().apply{report().put("unmatchedAttempts",1)},
            receipt().apply{report().remove("referenceCases")},
            receipt().apply{case().getJSONObject("referenceComparison").put("weakestMeanGain",0.02)},
            receipt().apply{case().getJSONObject("referenceComparison").put("regressions",1)},
            receipt().apply{case().getJSONObject("consumer").put("revision",rev)},
            receipt().apply{case().getJSONArray("observedContrasts").getJSONObject(0).put("completedOutputChanged",false)},
            receipt().apply{report().getJSONObject("candidate").put("sha256",csha)})
        for(row in failed)assertTrue(runCatching{NexusCreatorAdoption.proof(row,ns,rev,sha,consumer())}.isFailure)
    }
}
