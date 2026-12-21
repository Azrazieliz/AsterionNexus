package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSignedWritingContractTest {
    private val p=NexusCorpusProtocol
    private val publisher="11111111-1111-4111-8111-111111111111"
    private val producer="22222222-2222-4222-8222-222222222222"
    private val issuer="33333333-3333-4333-8333-333333333333"
    private val objectId="$publisher:44444444-4444-4444-8444-444444444444"
    private val receiver=JSONObject().put("profile","E07").put("namespace",producer)
        .put("revision","2".repeat(64)).put("sha256","3".repeat(64))
    private val carrier=JSONObject().put("profile","K02").put("namespace",publisher)
        .put("revision","4".repeat(64)).put("sha256","5".repeat(64)).put("bytes",4000).put("manifestChunk","6".repeat(64))
    private fun reply(directions:JSONArray=JSONArray(),sources:JSONArray=JSONArray()):JSONObject{
        val request=JSONObject().put("instruction","  春の場面。 🌱\nSans le modifier.  ").put("continuations",directions)
        val body=JSONObject().put("schema","nexus.signed-task/1").put("purpose","run").put("issuer",issuer)
            .put("epoch",4).put("notBefore",16).put("expiresAt",24).put("project","")
            .put("receiver",p.copy(receiver)).put("carrier",JSONObject().put("profile","K02")
                .put("namespace",publisher).put("object",objectId))
            .put("sources",sources).put("request",request)
        return JSONObject().put("schema","nexus.signed-task-readback/1").put("carrier",p.copy(carrier))
            .put("body",body).put("task",objectId).put("taskDigest","7".repeat(64))
    }
    private fun read(result:JSONObject=reply(),now:Long=20)=NexusSignedWritingContract.fromNative(result,carrier,receiver,"",now)

    @Test fun preservesExactUnicodeAndOrderedContinuationsIncludingOnePassage(){
        val approved=read(reply(JSONArray(listOf("Du texte.","改訂なし。","🔒"))))
        assertEquals("  春の場面。 🌱\nSans le modifier.  ",approved.opening)
        assertEquals(listOf("Du texte.","改訂なし。","🔒"),approved.continuations)
        assertEquals(objectId,approved.provenance().getString("task"))
        assertTrue(p.same(approved.provenance().getJSONObject("carrier"),carrier))
        assertTrue(read().continuations.isEmpty())
    }

    @Test fun rejectsManualOverrideOrWrongAccountPackageProjectReceiverAndRole(){
        for (mutate in listOf<(JSONObject)->Unit>(
            { it.getJSONObject("body").getJSONObject("request").put("text","ad hoc") },
            { it.getJSONObject("body").getJSONObject("request").put("parent","latest") },
            { it.getJSONObject("body").getJSONObject("request").put("instruction","\u0000unsafe") },
            { it.getJSONObject("body").getJSONObject("request").put("continuations",JSONArray().put(5)) },
            { it.getJSONObject("body").put("purpose","inspect") },
            { it.getJSONObject("body").put("issuer",publisher) },
            { it.getJSONObject("body").getJSONObject("receiver").put("revision","f".repeat(64)) },
            { it.getJSONObject("body").put("project","another-project") },
            { it.getJSONObject("carrier").put("manifestChunk","e".repeat(64)) },
            { it.put("task",objectId.substringAfter(':')) }
        )) assertThrows(Exception::class.java){read(reply().also(mutate))}
    }

    @Test fun expiredOrNotYetValidRequestCannotRelaunchFromExistingChoice(){
        val selected=read()
        selected.requireCurrent(23)
        assertThrows(IllegalArgumentException::class.java){selected.requireCurrent(24)}
        assertThrows(IllegalArgumentException::class.java){selected.requireCurrent(15)}
        assertThrows(IllegalArgumentException::class.java){read(now=24)}
        assertThrows(IllegalArgumentException::class.java){read(now=15)}
    }

    @Test fun requiresAllConditioningRevisionsInTheirAuthorizedOrder(){
        val first=p.copy(carrier).put("role","conditioning").put("namespace","55555555-5555-4555-8555-555555555555")
        val second=p.copy(first).put("namespace","66666666-6666-4666-8666-666666666666").put("sha256","a".repeat(64))
        val selected=read(reply(sources=JSONArray(listOf(first,second))))
        selected.requireSources(listOf(first,second))
        assertThrows(IllegalArgumentException::class.java){selected.requireSources(listOf(second,first))}
        assertThrows(IllegalArgumentException::class.java){selected.requireSources(listOf(first))}
        assertThrows(IllegalArgumentException::class.java){read().requireSources(listOf(first))}
        assertThrows(IllegalArgumentException::class.java){selected.requireSources(listOf(p.copy(first).put("bytes",4001),second))}
        assertThrows(IllegalArgumentException::class.java){read(reply(sources=JSONArray(listOf(p.copy(first).put("role","other")))))}
    }

    @Test fun identicalOutputBytesUnderAnAlternateSignedRevisionCannotReopenAsThisResult(){
        val scope=JSONObject().put("schema","nexus.writing-sequence/1").put("plan","p").put("signedTask",read().provenance())
        val retained=p.copy(scope).put("literalSha256",p.digest("始まり\n\nLa suite."))
        NexusWritingRetainedCapture.matchScope(scope,retained)
        val other=p.copy(retained).apply {getJSONObject("signedTask").getJSONObject("carrier").put("revision","8".repeat(64))}
        assertThrows(IllegalArgumentException::class.java){NexusWritingRetainedCapture.matchScope(scope,other)}
        assertThrows(IllegalArgumentException::class.java){NexusWritingRetainedCapture.matchScope(scope,p.copy(retained).apply{remove("signedTask")})}
        assertNotEquals(NexusWritingRetainedCapture.basis(retained),NexusWritingRetainedCapture.basis(other))
    }
}
