package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorPreflightTest {
    private val ref="e".repeat(64)
    private fun pin(profile:String,bytes:Long=900,key:String=ref)=
        NexusPrivateReviewSource.Binding("knowledge",key,"scope-"+key.take(4),profile,ref,key,bytes)

    @Test fun neverSubstituteAnotherEditionOrCountK07(){
        val k1=pin("K01")
        val two=pin("K02",key="a".repeat(64))
        val other=pin("K02",key="b".repeat(64))
        val r=NexusCreatorPreflight.referenceChoices(listOf(k1,two,other,pin("K07")))
        assertEquals((1..6).map{"K0"+it},r.keys.toList())
        assertEquals(listOf(k1),r["K01"])
        assertEquals(listOf(two,other),r["K02"])
        assertTrue(r.getValue("K06").isEmpty())
        assertFalse(r.containsKey("K07"))
    }

    private fun capabilities(p:NexusPrivateReviewSource.Binding)=JSONObject()
        .put("authority","Authorized").put("profile",p.profile).put("namespace",p.namespace).put("revision",p.revision)
        .put("preservedBaselineSha256",p.sha).put("compute",false).put("edit",false).put("tasks",false)
    private fun closure(p:NexusPrivateReviewSource.Binding)=JSONObject().put("complete",true)
        .put("closure",JSONObject().put("complete",true).put("closureDigest",ref).put("chunks",1))
        .put("report",JSONObject().put("authority","authorized-for-observation").put("profile",p.profile)
            .put("namespace",p.namespace).put("revision",p.revision).put("ignoredTailBytes",0L)
            .put("physicalBytes",p.bytes).put("committedBytes",p.bytes).put("mechanismsExecuted",false)
            .put("signedManifestChunk",ref))

    @Test fun requiresAuthenticatedBytesAndReadOnlyNativeClosure(){
        val p=pin("K03")
        val structural=JSONObject().put("state","structurally-admissible")
            .put("profile",p.profile).put("revision",p.revision).put("scope","content-and-native-action-bindings")
        assertEquals(ref,NexusCreatorPreflight.referenceProof(p,ref,capabilities(p),closure(p),structural).closure)
        val invalid=listOf("compute" to true,"tasks" to true,"authority" to "unsigned",
            "preservedBaselineSha256" to "bad","profile" to "K04")
        for((key,value) in invalid)assertTrue(runCatching{NexusCreatorPreflight.referenceProof(p,ref,
            capabilities(p).put(key,value),closure(p),structural)}.isFailure)
        val bad=closure(p)
        bad.getJSONObject("report").put("physicalBytes",p.bytes+1)
        assertTrue(runCatching{NexusCreatorPreflight.referenceProof(p,ref,capabilities(p),bad,structural)}.isFailure)
        assertTrue(runCatching{NexusCreatorPreflight.referenceProof(p,ref,capabilities(p),closure(p),JSONObject())}.isFailure)
        val incomplete=JSONObject(structural.toString()).put("state","incomplete")
        assertTrue(runCatching{NexusCreatorPreflight.referenceProof(p,ref,capabilities(p),closure(p),incomplete)}
            .exceptionOrNull() is NexusCreatorPreflight.IncompleteDerivative)
        assertFalse(runCatching{NexusCreatorPreflight.referenceProof(p,ref,
            capabilities(p).put("authority","Unsigned"),closure(p),incomplete)}
            .exceptionOrNull() is NexusCreatorPreflight.IncompleteDerivative)
    }
}
