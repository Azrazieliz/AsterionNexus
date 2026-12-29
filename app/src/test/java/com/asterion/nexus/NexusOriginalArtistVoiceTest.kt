package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusOriginalArtistVoiceTest {
    private val p=NexusCorpusProtocol
    private val voice=NexusOriginalArtistVoice
    private val project="10000000-0000-0000-0000-000000000001"
    private val root="10000000-0000-0000-0000-000000000002"
    private val definition=voice.identity(project,root,"Original exploration")
    private fun observation(n:Int,route:String="one",literal:String="text $n",audio:String="wave $n")=JSONObject()
        .put("schema",voice.SOURCE).put("definition",definition).put("work","20000000-0000-0000-0000-${n.toString().padStart(12,'0')}")
        .put("literalSha256",p.digest(literal)).put("route",p.digest(route)).put("source",JSONObject().put("profile","E06").put("sha",p.digest(audio)))
        .put("ownerAccepted",false).put("independentIdentityAccepted",false).put("receiptSha256",p.digest("receipt $n"))
        .put("pcmChain",p.digest("chain $n")).put("actualFrames",100L).put("phraseCount",1)
    @Test fun distinctActualWorkTextAndOutputRequired(){
        val a=observation(1);val b=observation(2);val c=observation(3)
        assertEquals(3,voice.cohort(definition,listOf(a,b,c)).size)
        assertTrue(voice.cohort(definition,listOf(a,b,observation(3,literal="text 1"))).isEmpty())
        assertTrue(voice.cohort(definition,listOf(a,b,observation(3,audio="wave 2"))).isEmpty())
        assertTrue(voice.cohort(definition,listOf(a,b,observation(3,route="two"))).isEmpty())
        assertTrue(voice.cohort(definition,listOf(a,b,observation(3).put("ownerAccepted",true))).isEmpty())
        assertTrue(voice.cohort(definition,listOf(a,b,observation(3).put("actualFrames",0))).isEmpty())
        val proof=voice.proof(definition,listOf(a,b,c))
        voice.validateProof(proof)
        assertFalse(proof.getBoolean("externalPerformer")); assertFalse(proof.getBoolean("independentIdentityAccepted"))
    }
    @Test fun conditionedOrCopiedEvidenceIsNotAdmitted(){
        val script=p.digest("own words");val wave=p.digest("original output")
        val exact=JSONObject().put("schema","nexus.vocal-phrases/1").put("originalInitiative",root)
            .put("scriptDigest",script).put("waveSha256",wave).put("knowledge",org.json.JSONArray())
        assertTrue(voice.admissible(exact,root,script,wave))
        for(key in listOf("ownedVocalArticulation","originalSingingPlanDigest","nativeRetakeSources","listeningReference","signedTask","measuredProduction"))
            assertFalse(voice.admissible(p.copy(exact).put(key,true),root,script,wave))
        assertFalse(voice.admissible(p.copy(exact).put("knowledge",org.json.JSONArray().put(JSONObject())),root,script,wave))
        assertFalse(voice.admissible(exact,project,script,wave))
    }
    @Test fun heldOutSingingMustPreserveActuallyMeasuredNotes(){
        fun take(hz:Double?)=JSONObject().put("originalSingingPlan",JSONObject().put("plan","independently authored"))
            .put("noteObservations",org.json.JSONArray().put(JSONObject().put("targetHz",440.0)
                .put("state",if(hz==null)"unresolved"else "periodic").put("observedHz",hz?:JSONObject.NULL)))
        val first=listOf(take(439.0),take(440.0));val next=listOf(take(440.0),take(440.0))
        assertTrue(voice.noteNonRegression(first,next).getBoolean("nonregressive"))
        assertFalse(voice.noteNonRegression(first,listOf(take(440.0),take(450.0))).getBoolean("nonregressive"))
        assertFalse(voice.noteNonRegression(first,listOf(take(440.0),take(null))).getBoolean("nonregressive"))
        assertFalse(voice.noteNonRegression(listOf(take(null)),listOf(take(440.0))).getBoolean("nonregressive"))
    }
}
