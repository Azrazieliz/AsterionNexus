package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusIdentificationRetainedTest {
    private val namespace="11111111-1111-4111-8111-111111111111"
    private val revision="a".repeat(64)
    private val original="b".repeat(64)
    private val sourceNamespace="22222222-2222-4222-8222-222222222222"
    private val sourceRevision="d".repeat(64)
    private val actual=namespace+":44444444-4444-4444-8444-444444444444"
    private val construction=namespace+":33333333-3333-4333-8333-333333333333"
    private fun handle(id:String,type:String?=null)=JSONObject().put("object",id)
        .put("namespace",namespace).put("revision",revision).put("type",type)
    private fun report()=JSONObject().put("sourceSha256",original)
        .put("namespace",namespace).put("revision",revision).put("construction",construction)
        .put("state","unaccepted-candidate").put("published",false).put("qualityAccepted",false).put("canonicalWrite",false)
        .put("evidenceRoute",JSONObject().put("schema","asterion.identification-route/1").put("operation","produce/identification")
            .put("namespace",namespace).put("revision",revision).put("canonicalWrite",false))
        .put("objects",JSONArray().put(handle(construction,"owned:E08-construction")).put(handle(actual,NexusIdentificationRetained.TYPE)))
        .put("outputs",JSONArray().put(handle(actual)))
    private fun record()=JSONObject().put("id",actual).put("type",NexusIdentificationRetained.TYPE)
        .put("payload",JSONObject().put("schema","asterion.initial-recognition-observation/1")
            .put("source_revision",revision).put("observationRole","native-observation")
            .put("canonical_write",false).put("empiricalAcceptance","pending")
            .put("source",JSONObject().put("sha256",original).put("namespace",sourceNamespace).put("revision",sourceRevision)
                .put("object",sourceNamespace+":77777777-7777-4777-8777-777777777777").put("size",2048).put("mime","image/webp")))

    @Test fun exactPublicResultIsSelectedRegardlessOfConstructionOrder(){
        val response=report()
        val primary=checkNotNull(NexusIdentificationRetained.primary(response,namespace,revision))
        assertEquals(1,primary.page)
        assertEquals(actual,primary.objectId)
        val selected=NexusIdentificationRetained.source(primary,record())
        assertEquals(original,selected.getString("sha256"))
        assertEquals(sourceNamespace,selected.getString("namespace"))
        assertEquals(sourceRevision,selected.getString("revision"))
        val reversed=response.put("objects",JSONArray().put(handle(actual,NexusIdentificationRetained.TYPE))
            .put(handle(construction,"owned:E08-construction")))
        assertEquals(0,NexusIdentificationRetained.primary(reversed,namespace,revision)?.page)
    }

    @Test fun alternativesDuplicatesAndChangedOriginalNeverBorrowTheDeclaredOutput(){
        assertThrows(IllegalArgumentException::class.java){
            NexusIdentificationRetained.primary(report().put("outputs",JSONArray().put(handle(construction))),namespace,revision)
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusIdentificationRetained.primary(report().put("outputs",JSONArray().put(handle(actual)).put(handle(construction))),namespace,revision)
        }
        val duplicate=report().apply{getJSONArray("objects").put(handle(actual,NexusIdentificationRetained.TYPE))}
        assertThrows(IllegalStateException::class.java){NexusIdentificationRetained.primary(duplicate,namespace,revision)}
        val other=record().apply{getJSONObject("payload").getJSONObject("source").put("sha256","c".repeat(64))}
        assertThrows(IllegalArgumentException::class.java){
            NexusIdentificationRetained.source(checkNotNull(NexusIdentificationRetained.primary(report(),namespace,revision)),other)
        }
        assertNull(NexusIdentificationRetained.primary(JSONObject(),namespace,revision))
    }
}
