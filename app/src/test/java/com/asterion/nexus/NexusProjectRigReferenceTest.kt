package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusProjectRigReferenceTest {
    private val p=NexusCorpusProtocol
    private val project="36d3bacc-c758-4f90-bd42-ce2bd3cabbbc"
    private val work="27bbb0d2-479a-4bf3-a285-4bdb26196201"
    private val job="38dbb0d2-479a-4bf3-a285-4bdb26196201"
    private val namespace="48dbb0d2-479a-4bf3-a285-4bdb26196201"
    private val receiverNamespace="58dbb0d2-479a-4bf3-a285-4bdb26196201"
    private val source="a".repeat(64);private val receiver="b".repeat(64);private val revision="c".repeat(64)
    private val producer="d".repeat(64);private val receiverRevision="e".repeat(64);private val digest="f".repeat(64)
    private fun observed()=JSONObject().put("schema","asterion.e04-general-rig/1").put("sourceSha256",source).put("namespace",receiverNamespace)
        .put("revision",receiverRevision).put("restTRSPreserved",true).put("sourceGeometryUnmodified",true).put("directRigDigest",digest)
        .put("joints",JSONArray().put(JSONObject().put("node",1)))
    private fun proof():JSONObject=NexusProjectRigReference.source(project,work,job,digest,digest,
        JSONObject().put("profile","E03").put("id",job).put("file","output-0.glb").put("mime","model/gltf-binary").put("sha",source)
            .put("producer",producer).put("namespace",namespace).put("revision",revision).put("bytes",512L),
        JSONObject().put("location",2L).put("sha",source).put("bytes",512L).put("mime","model/gltf-binary"),"A person steps across a bridge.",
        NexusProjectRigReference.observation(source,receiver,receiverNamespace,receiverRevision,observed()))
    private fun take():JSONObject=JSONObject().put("project",project).put("fps",24).put("shots",JSONArray((0..1).map{n->
        JSONObject().put("id","shot-$n").put("frames",4).put("surface",JSONObject().put("profile","E03").put("generalRigStage",true)
            .put("result",job).put("file","output-0.glb").put("sha256",source).put("bytes",512L).put("producer",producer)
            .put("namespace",namespace).put("revision",revision).put("generalRigClip",digest))}))
    private fun record():JSONObject=JSONObject().put("exactTiming",true).put("shotEvidence",JSONArray((0..1).map{n->
        JSONObject().put("id","shot-$n").put("frames",4).put("rgbaSha256",digest).put("generalRig",JSONObject()
            .put("schema","nexus.e04-general-rig-layer/1").put("clip",digest).put("sha256",digest).put("renderDigest",digest)
            .put("preparedWindows",1).put("reusedPreparationWindows",0).put("clipRange",JSONArray(listOf(n*4,(n+1)*4)))
            .put("native",JSONObject().put("schema","asterion.e04-general-rig-clip/1").put("sourceSha256",source)
                .put("namespace",receiverNamespace).put("revision",receiverRevision).put("fps",24).put("frames",8)
                .put("sourceUnchanged",true).put("qualityAccepted",false).put("sha256",digest)))}))
    @Test fun rigNeedsActualInspectedSourceAndDistinctAuthority(){
        assertFalse(proof().getBoolean("externalAcquisition"));assertFalse(proof().getBoolean("ownerSelected"))
        assertTrue(NexusProjectRigReference.direction(proof()).contains("actual rig"))
        assertTrue(runCatching{NexusProjectRigReference.observation(source,receiver,receiverNamespace,receiverRevision,observed().put("joints",JSONArray()))}.isFailure)
        assertTrue(runCatching{NexusProjectRigReference.observation(source,receiver,receiverNamespace,receiverRevision,observed().put("sourceSha256",digest))}.isFailure)
    }
    @Test fun actualRenderConsumesExactNativeModelAndClock(){
        assertTrue(NexusProjectRigReference.rendered(proof(),record(),take()))
        val different=record();different.getJSONArray("shotEvidence").getJSONObject(1).getJSONObject("generalRig").getJSONObject("native").put("sourceSha256",digest)
        assertFalse(NexusProjectRigReference.rendered(proof(),different,take()))
        val timing=record();timing.getJSONArray("shotEvidence").getJSONObject(1).getJSONObject("generalRig").put("clipRange",JSONArray(listOf(0,4)))
        assertFalse(NexusProjectRigReference.rendered(proof(),timing,take()))
        val missing=record();missing.getJSONArray("shotEvidence").getJSONObject(0).remove("generalRig")
        assertFalse(NexusProjectRigReference.rendered(proof(),missing,take()))
    }
    @Test fun requestAndOwnerClaimAloneDoNotEstablishConsumption(){
        assertTrue(runCatching{NexusProjectRigReference.validate(proof().put("ownerSelected",true))}.isFailure)
        assertTrue(runCatching{NexusProjectRigReference.validate(proof().put("independentQualityAccepted",true))}.isFailure)
        assertFalse(NexusProjectRigReference.rendered(proof(),JSONObject().put("exactTiming",true),take()))
        val edited=take();edited.getJSONArray("shots").getJSONObject(0).getJSONObject("surface").put("sha256",digest)
        assertFalse(NexusProjectRigReference.rendered(proof(),record(),edited))
    }
}
