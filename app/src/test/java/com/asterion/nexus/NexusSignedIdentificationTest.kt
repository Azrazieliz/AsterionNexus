package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSignedIdentificationTest {
    private val knowledge="10000000-0000-4000-8000-000000000001"
    private val receiverNs="20000000-0000-4000-8000-000000000002"
    private val issuer="30000000-0000-4000-8000-000000000003"
    private val project="40000000-0000-4000-8000-000000000004"
    private val receiver=NexusPrivateReviewSource.Binding("integrated","fixture-receiver",receiverNs,"E08","a".repeat(64),"b".repeat(64),100)
    private val original=JSONObject().put("object",knowledge+":original").put("sha256","c".repeat(64))
        .put("bytes",68).put("mime","image/png")
    private val descriptor=JSONObject().put("path","/private/task.asterion").put("profile","K01").put("namespace",knowledge)
        .put("revision","d".repeat(64)).put("sha256","e".repeat(64)).put("manifestChunk","f".repeat(64)).put("bytes",4096)
    private val id=knowledge+":task"
    private fun response(edition:NexusPrivateReviewSource.Binding=receiver):JSONObject {
        val body=JSONObject().put("schema","nexus.signed-task/1").put("purpose","run").put("project",project)
            .put("issuer",issuer).put("notBefore",10).put("expiresAt",100).put("sources",JSONArray())
            .put("carrier",JSONObject().put("profile","K01").put("namespace",knowledge).put("object",id))
            .put("receiver",JSONObject().put("profile","E08").put("namespace",receiverNs)
                .put("revision",edition.revision).put("sha256",edition.sha))
            .put("request",JSONObject().put("instruction","Locate visible evidence").put("original",JSONObject(original.toString())))
        val carrier=JSONObject(descriptor.toString()).apply{remove("path")}
        return JSONObject().put("schema","nexus.signed-task-readback/1").put("carrier",carrier).put("body",body)
            .put("task",id).put("taskDigest","0".repeat(64))
    }
    private fun read(value:JSONObject,now:Long=50)=NexusSignedIdentification.parse(value,descriptor,receiver,project,now)
    private fun rejected(block:()->Unit){try{block();fail("Accepted a different task")}catch(_:IllegalArgumentException){}}
    @Test fun exactTaskBindsSavedOriginalWithoutPersistingTheInstruction(){
        val task=read(response())
        assertEquals(68,task.original.bytes.toInt())
        assertEquals(original.getString("sha256"),task.receipt().getString("originalSha256"))
        assertEquals(receiver.sha,task.receipt().getString("receiverSha256"))
        assertFalse(task.receipt().toString().contains("Locate visible evidence"))
    }
    @Test fun rejectExpiredAndEarlyOrChangedReceiver(){
        rejected{read(response(),100)}
        rejected{read(response(),9)}
        rejected{read(response().apply{getJSONObject("body").getJSONObject("receiver").put("revision","1".repeat(64))})}
    }
    @Test fun rejectChangedProjectCarrierAndUnapprovedAdditionalCharacterEvidence(){
        rejected{read(response().apply{getJSONObject("body").put("project","")})}
        rejected{read(response().apply{getJSONObject("carrier").put("manifestChunk","1".repeat(64))})}
        rejected{read(response().apply{getJSONObject("body").getJSONArray("sources").put(JSONObject())})}
    }
    @Test fun rejectForeignObjectAndMime(){
        rejected{read(response().apply{getJSONObject("body").getJSONObject("request").getJSONObject("original").put("object",receiverNs+":copy")})}
        rejected{read(response().apply{getJSONObject("body").getJSONObject("request").getJSONObject("original").put("mime","text/plain")})}
    }
    @Test fun savedCharacterMustMatchTheCompleteNativeCarrierBeforeTaskRead(){
        val pin=NexusPrivateReviewSource.Binding("first","9".repeat(64),knowledge,"K01",
            descriptor.getString("revision"),descriptor.getString("sha256"),descriptor.getLong("bytes"))
        val selected=NexusSignedCarrierStage.RetainedChoice(pin,descriptor.getString("manifestChunk"),project,"Character")
        selected.checkCarrier(descriptor)
        for((field,other) in listOf("profile" to "K02","namespace" to receiverNs,"revision" to "1".repeat(64),
            "sha256" to "2".repeat(64),"bytes" to 4097L,"manifestChunk" to "3".repeat(64))){
            rejected{selected.checkCarrier(JSONObject(descriptor.toString()).put(field,other))}
        }
    }

    @Test fun independentlyPromotedReceiverUsesItsOwnApprovalNotPredecessorOrTrial(){
        val next=receiver.copy(key="1".repeat(64),revision="2".repeat(64),sha="1".repeat(64))
        val predecessorTask=response()
        fun readExact(active:NexusPrivateReviewSource.Binding?,trial:Boolean,requested:NexusPrivateReviewSource.Binding,
                      candidate:JSONObject):NexusSignedIdentification.Task{
            NexusIntegratedExecutables.requireOrdinaryProducer(active,trial,requested)
            return NexusSignedIdentification.parse(candidate,descriptor,requested,project,50)
        }
        fun superseded(block:()->Unit){
            try{block();fail("Used a stale or unapproved receiver")}catch(_:NexusIntegratedExecutables.OrdinaryEditionChanged){}
        }
        val previouslySaved=readExact(receiver,false,receiver,predecessorTask).receipt()
        superseded{readExact(next,true,next,response(next))}
        superseded{readExact(next,false,receiver,predecessorTask)}
        superseded{readExact(null,false,receiver,predecessorTask)}
        rejected{readExact(next,false,next,predecessorTask)}
        val newTask=readExact(next,false,next,response(next))
        assertEquals(next.sha,newTask.receipt().getString("receiverSha256"))
        assertEquals(receiver.sha,previouslySaved.getString("receiverSha256"))
        // Explicit accepted rollback never retargets the successor's approval.
        superseded{readExact(receiver,false,next,response(next))}
        assertEquals(receiver.sha,readExact(receiver,false,receiver,predecessorTask).receiverSha)
    }

}
