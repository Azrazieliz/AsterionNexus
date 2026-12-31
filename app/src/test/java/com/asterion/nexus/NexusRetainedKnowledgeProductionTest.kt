package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusRetainedKnowledgeProductionTest {
    private val namespace="ea8d5be5-70d0-491b-8ee8-f07ae98fab39"
    private val revision="a".repeat(64)
    private val sha="b".repeat(64)
    private val manifest="c".repeat(64)
    private fun pin()=NexusPrivateReviewSource.Binding("knowledge",sha,namespace,"K02",revision,sha,1234L)
    private fun knowledge():JSONObject{
        val row=JSONObject().put("profile","K02").put("namespace",namespace).put("revision",revision)
            .put("sha256",sha).put("bytes",1234L).put("manifestChunk",manifest)
            .put("opening",JSONObject().put("maximumStoreBytes",1_000_000L))
        val capabilities=JSONObject().put("schema","nexus.knowledge-capabilities/1")
        for(key in listOf("namespace","revision","profile","sha256","manifestChunk"))capabilities.put(key,row.get(key))
        capabilities.put("fields",JSONObject().put("sourceProcedureInspected",true))
            .put("exports",JSONArray(listOf("methodology.construct","methodology.validate","methodology.produce-task")))
        return row.put("signedCapabilities",capabilities)
    }
    @Test fun exactRetainedOpeningFencesBytesAndAuthorityWithoutPublicGrant(){
        val row=knowledge()
        val fingerprint=NexusNativeAcquisitionJobs.retainedProductionPin(pin(),row)
        assertEquals(sha,fingerprint.getString("sha256"))
        assertEquals(manifest,fingerprint.getString("manifest"))
        assertFalse(fingerprint.has("grantUri"))
        val changed=JSONObject(row.toString()).put("opening",JSONObject().put("maximumStoreBytes",2_000_000L))
        assertNotEquals(fingerprint.getString("admissionDigest"),NexusNativeAcquisitionJobs.retainedProductionPin(pin(),changed).getString("admissionDigest"))
        assertThrows(IllegalArgumentException::class.java){
            NexusNativeAcquisitionJobs.retainedProductionPin(pin(),JSONObject(row.toString()).put("sha256","d".repeat(64)))
        }
    }
    private fun record(opening:JSONObject,dependencies:List<String>,selection:Set<Pair<String,String>>)=JSONObject()
        .put("receiverUri","content://owner.native-review/k02").put("retainedOpening",opening)
        .put("productionProject","original-project").put("state","paused").put("mode","advance")
        .put("dependencies",JSONArray(dependencies)).put("lazyCatalog",true)
        .put("catalogSelection",NexusNativeAcquisitionJobs.catalogWire(selection))
    @Test fun oldTaskKeepsExactSourcesWhenNewEditionJoinsCatalogue(){
        val old=setOf(namespace to revision)
        val current=old+(namespace to "f".repeat(64))
        val opening=NexusNativeAcquisitionJobs.retainedProductionPin(pin(),knowledge())
        val prior=record(opening,listOf("content://owner.native-review/old"),old)
        val next=record(opening,listOf("content://owner.native-review/old","content://owner.native-review/new"),current)
        NexusNativeAcquisitionJobs.retainProductionRoster(prior,next)
        assertEquals(1,next.getJSONArray("dependencies").length())
        assertEquals(old,NexusNativeAcquisitionJobs.catalogSelection(next.getJSONArray("catalogSelection")))
        val tampered=record(JSONObject(opening.toString()).put("admissionDigest","f".repeat(64)),emptyList(),emptySet())
        assertThrows(IllegalArgumentException::class.java){NexusNativeAcquisitionJobs.retainProductionRoster(prior,tampered)}
        assertThrows(IllegalArgumentException::class.java){NexusNativeAcquisitionJobs.retainProductionRoster(
            JSONObject(prior.toString()).put("mode","cancel"),next)}
    }
    @Test fun catalogueRejectsDuplicateExactSource(){
        val row=JSONArray().put(namespace).put(revision)
        assertThrows(IllegalArgumentException::class.java){
            NexusNativeAcquisitionJobs.catalogSelection(JSONArray().put(row).put(row))
        }
    }
}
