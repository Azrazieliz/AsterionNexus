package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusImageEnrollmentSuccessorTest {
    private val ns="b5dd8ec0-e57d-4822-b25d-49d5cb13c62f"
    private val parent="1".repeat(64);private val next="2".repeat(64);private val oldSha="3".repeat(64);private val newSha="4".repeat(64)
    private val fields=listOf("maximum_nodes","maximum_parameters","maximum_tensor_elements","maximum_total_elements")
    private fun limits(max:Long)=JSONObject().also{j->fields.forEach{j.put(it,max)}}
    private fun receipt():JSONObject {
        val old=limits(128);val widened=limits(9007199254740991L)
        val marker=JSONObject().put("profile","E01").put("parentRevision",parent).put("parentManifestChunk","5".repeat(64))
            .put("profileRecord","6".repeat(64)).put("mechanismRecord","7".repeat(64)).put("oldEnrollmentRecord","8".repeat(64)).put("newEnrollmentRecord","9".repeat(64))
            .put("oldLimits",old).put("newLimits",widened).put("sourceTopologyUnchanged",true).put("numericalAllocation",false).put("checkpointTransferred",false)
        return JSONObject().put("schema","asterion.verified-image-source-enrollment/1").put("profile","E01").put("namespace",ns)
            .put("parentRevision",parent).put("successorRevision",next).put("parentManifestChunk","5".repeat(64)).put("successorManifestChunk","a".repeat(64))
            .put("enrollment",marker).put("actualSourceTopologyUnchanged",true).put("checkpointTransferred",false)
    }
    @Test fun exactPrivateSuccessorBindsBothFileDigestsAndSignedRevision(){
        val b=NexusImageEnrollmentSuccessor.binding("E01",ns,parent,oldSha,next,newSha,receipt(),limits(128))
        assertTrue(NexusImageEnrollmentSuccessor.matches(b,"E01",ns,parent,oldSha,next,newSha))
        assertFalse(NexusImageEnrollmentSuccessor.matches(b,"E01",ns,parent,newSha,next,newSha))
        assertFalse(NexusImageEnrollmentSuccessor.matches(b,"E02",ns,parent,oldSha,next,newSha))
        assertFalse(NexusImageEnrollmentSuccessor.matches(b,"E01",ns,next,oldSha,parent,newSha))
        b.getJSONObject("nativeReceipt").put("checkpointTransferred",true)
        assertFalse(NexusImageEnrollmentSuccessor.matches(b,"E01",ns,parent,oldSha,next,newSha))
    }
    @Test fun sourceFieldsCannotChangeAlongWithEnrollment(){
        val s=NexusArtworkTrainingSetup.Source("a","c","p","m",limits(40),JSONObject().put("kind","adamw"),JSONObject(),JSONObject(),JSONArray(listOf(4,512,512)),enrollmentLimits=limits(128))
        val grown=s.copy(enrollmentLimits=limits(9007199254740991L))
        assertTrue(NexusImageEnrollmentSuccessor.sameSource(s,grown))
        assertFalse(NexusImageEnrollmentSuccessor.sameSource(s,grown.copy(metadata="new")))
        assertFalse(NexusImageEnrollmentSuccessor.sameSource(s,grown.copy(optimizer=JSONObject().put("kind","sgd"))))
        val wrong=receipt().also{it.getJSONObject("enrollment").getJSONObject("newLimits").put("maximum_nodes",7)}
        assertTrue(runCatching{NexusImageEnrollmentSuccessor.binding("E01",ns,parent,oldSha,next,newSha,wrong,limits(128))}.isFailure)
    }
}
