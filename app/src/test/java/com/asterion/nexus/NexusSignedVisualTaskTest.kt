package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSignedVisualTaskTest{
    private val source="12345678-1000-4000-8000-012345678901"
    private val producer="12345678-2000-4000-8000-012345678901"
    private val issuer="12345678-3000-4000-8000-012345678901"
    private val target=JSONObject().put("profile","E02").put("namespace",producer)
        .put("revision","a".repeat(64)).put("sha256","b".repeat(64))
    private val carrier=JSONObject().put("profile","K02").put("namespace",source)
        .put("revision","1".repeat(64)).put("sha256","2".repeat(64)).put("bytes",3065L)
        .put("manifestChunk","3".repeat(64))
    private val id=source+":12345678-4000-4000-8000-012345678901"
    private val plan=JSONObject().put("instruction","Keep the full façade").put("width",512).put("height",384).put("seed","12")
    private val response=JSONObject().put("schema","nexus.signed-task-readback/1").put("carrier",carrier)
        .put("task",id).put("taskDigest","c".repeat(64))
        .put("body",JSONObject().put("schema","nexus.signed-task/1").put("purpose","run")
            .put("project","").put("issuer",issuer).put("receiver",target).put("sources",JSONArray()).put("request",plan)
            .put("carrier",JSONObject().put("profile","K02").put("namespace",source).put("object",id)))
    @Test fun exactVerifiedTaskStaysBoundToFullSourceAndReceiver() {
        val task=NexusSignedVisualTask.readback(response,carrier,target,null)
        assertSame(plan,task.input)
        assertEquals(512,task.input.getInt("width"))
        assertEquals(id,task.identity.getString("task"))
        assertEquals(issuer,task.identity.getString("issuer"))
        assertEquals(3065L,task.identity.getJSONObject("carrier").getLong("bytes"))
    }
    @Test fun wrongCarrierProjectReceiverOrIssuerRefused(){
        for((field,value) in listOf("bytes" to 3066L,"revision" to "4".repeat(64),"manifestChunk" to "5".repeat(64))){
            assertThrows(IllegalArgumentException::class.java){
                NexusSignedVisualTask.readback(response,JSONObject(carrier.toString()).put(field,value),target,null)
            }
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusSignedVisualTask.readback(response,carrier,target,"12345678-5000-4000-8000-012345678901")
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusSignedVisualTask.readback(response,carrier,JSONObject(target.toString()).put("profile","E01"),null)
        }
        for (different in listOf(source,producer)){
            val impostor=JSONObject(response.toString())
            impostor.getJSONObject("body").put("issuer",different)
            assertThrows(IllegalArgumentException::class.java){NexusSignedVisualTask.readback(impostor,carrier,target,null)}
        }
    }
    @Test fun inferredExtraOrReorderedConditioningRefused(){
        val first=JSONObject(carrier.toString()).put("role","conditioning")
        val second=JSONObject(first.toString()).put("profile","K03").put("namespace",producer).put("sha256","4".repeat(64))
        val exact=JSONArray(listOf(first,second))
        NexusSignedVisualTask.checkConditioning(exact,exact)
        assertThrows(IllegalArgumentException::class.java){
            NexusSignedVisualTask.checkConditioning(JSONArray(listOf(first)),exact)
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusSignedVisualTask.checkConditioning(exact,JSONArray(listOf(second,first)))
        }
    }
}
