package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSignedCreatorTaskTest {
    private val source="10000000-0000-4000-8000-000000000001"
    private val owner="20000000-0000-4000-8000-000000000002"
    private val issuer="30000000-0000-4000-8000-000000000003"
    private val project="40000000-0000-4000-8000-000000000004"
    private val pin=NexusPrivateReviewSource.Binding("integrated","a".repeat(64),owner,"E09","b".repeat(64),"a".repeat(64),4096)
    private val carrier=JSONObject().put("path","/private/fixture.asterion").put("profile","K03")
        .put("namespace",source).put("revision","c".repeat(64)).put("sha256","d".repeat(64)).put("bytes",16384)
        .put("manifestChunk","e".repeat(64))
    private fun response(type:String, count:Int):JSONObject{
        val evidence=JSONArray()
        repeat(count){i->evidence.put(JSONObject().put("object","$source:image-$i")
            .put("sha256",i.toString(16).padStart(64,'0')).put("bytes",128).put("mime",if(type=="K05")"audio/wav" else "image/png"))}
        val request=JSONObject().put("derivative",type).put("instruction","Observe the retained examples").put("originals",evidence)
        if(type=="K05")request.put("artist","Authorized credit")
        if(type=="K06")request.put("fps",24)
        val id="$source:task"
        val body=JSONObject().put("schema","nexus.signed-task/1").put("purpose","run").put("issuer",issuer)
            .put("epoch",1).put("notBefore",10).put("expiresAt",100).put("project",project)
            .put("carrier",JSONObject().put("profile","K03").put("namespace",source).put("object",id))
            .put("receiver",JSONObject().put("profile","E09").put("namespace",owner).put("revision",pin.revision).put("sha256",pin.sha))
            .put("sources",JSONArray()).put("request",request)
        return JSONObject().put("schema","nexus.signed-task-readback/1").put("carrier",JSONObject(carrier.toString()).apply{remove("path")})
            .put("body",body).put("task",id).put("taskDigest","f".repeat(64))
    }
    private fun read(row:JSONObject,now:Long=50)=NexusSignedCreatorTask.parse(row,carrier,pin,project,now)
    @Test fun allFivePrivateDerivativeRoutesKeepTheirExactOrderedTypedInputs(){
        for((type,count) in listOf("K02" to 6,"K03" to 3,"K04" to 3,"K05" to 6,"K06" to 4)){
            val exact=read(response(type,count))
            assertEquals(type,exact.derivative)
            assertEquals((0 until count).map{"$source:image-$it"},exact.originals.map{it.objectId})
            assertFalse(exact.receipt().has("instruction"))
            assertTrue(exact.receipt().has("orderedOriginalPinsSha256"))
        }
        assertEquals(24,read(response("K06",4)).fps)
        assertEquals("Authorized credit",read(response("K05",6)).artist)
    }
    @Test fun taskCannotChooseTargetsUseOtherEvidenceOrWriteK01OrK07(){
        for((type,count) in listOf("K01" to 3,"K02" to 7,"K03" to 2,"K04" to 2,"K05" to 5,"K06" to 3,"K07" to 4))
            assertThrows(IllegalArgumentException::class.java){read(response(type,count))}
        val target=response("K03",3)
        target.getJSONObject("body").getJSONObject("request").put("target",owner)
        assertThrows(IllegalArgumentException::class.java){read(target)}
        val other=response("K03",3)
        other.getJSONObject("body").getJSONArray("sources").put(JSONObject())
        assertThrows(IllegalArgumentException::class.java){read(other)}
        val duplicated=response("K05",6)
        val sources=duplicated.getJSONObject("body").getJSONObject("request").getJSONArray("originals")
        sources.getJSONObject(1).put("sha256",sources.getJSONObject(0).getString("sha256"))
        assertThrows(IllegalArgumentException::class.java){read(duplicated)}
        assertThrows(IllegalArgumentException::class.java){read(response("K03",3),100)}
    }
}
