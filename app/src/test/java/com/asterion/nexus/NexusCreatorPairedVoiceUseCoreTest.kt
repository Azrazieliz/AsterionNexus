package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorPairedVoiceUseCoreTest {
    private val evaluate=NexusCreatorPairedVoiceUseCore
    private fun h(v:Char)=v.toString().repeat(64)
    private fun uuid(v:Char)="00000000-0000-0000-0000-"+v.toString().repeat(12)
    private fun knowledge(taught:Char='a')=JSONObject().put("profile","K05").put("namespace",uuid('f')).put("revision",h('f'))
        .put("sha256",h('f')).put("manifestChunk",h('e')).put("originalArtistIdentity",JSONObject()
            .put("schema","nexus.authored-original-artist-reference/1").put("ownerAccepted",false)
            .put("independentIdentityAccepted",false).put("externalPerformer",false).put("definition",JSONObject().put("project",uuid('a')))
            .put("sources",JSONArray(listOf(taught,'b','c').map{JSONObject().put("literalSha256",h(it))
                .put("source",JSONObject().put("sha",h(it)))})))
    private fun receipt(candidate:Boolean,singing:Boolean=false,wave:Char=if(candidate)'8' else '9'):JSONObject{
        val source=knowledge()
        val native=JSONObject().put("schema","nexus.vocal-phrases/1").put("waveSha256",h(wave))
            .put("scriptDigest",h('d')).put("seed",h('d')).put("sampleRate",48000).put("channels",1).put("pauseMs",180)
            .put("executable",h('1')).put("revision",h('2')).put("frames",100L)
            .put("phraseTimeline",JSONObject().put("count",3L)).put("knowledge",if(candidate)JSONArray().put(source)else JSONArray())
        if(singing)native.put("originalSingingPlanDigest",h('0'))else native.put("originalInitiative",uuid('b'))
        return JSONObject().put("schema","nexus.generated-content/1").put("profile","E06").put("id",uuid(if(candidate)'d' else 'c'))
            .put("project",uuid('a')).put("namespace",uuid('e')).put("revision",h('2')).put("executableSha256",h('1'))
            .put("nativeResult",native).put("files",JSONArray().put(JSONObject().put("mime","audio/wav").put("sha256",h(wave)).put("bytes",344)))
    }
    private fun measurement(candidate:JSONObject,failed:Boolean=false)=JSONObject().put("outputSha256",candidate.getJSONObject("nativeResult").getString("waveSha256"))
        .put("receiptSha256",h('4')).put("observedPhrases",3L).put("matchedPhrases",if(failed)2L else 3L)
        .put("verifiedPositiveUse",true).put("diagnosticFailure",failed)
    private fun decision(b:JSONObject,c:JSONObject,m:JSONObject,selected:Boolean,singing:Boolean=false)=JSONObject()
        .put("schema",if(singing)"nexus.authored-original-singer-use/1"else "nexus.authored-original-voice-use/1")
        .put("baseline",b.getJSONObject("nativeResult").getString("waveSha256"))
        .put("candidate",c.getJSONObject("nativeResult").getString("waveSha256")).put("knowledge",h('f')).put("manifest",h('e'))
        .put("selected",selected).put("baselineClipped",0L).put("candidateClipped",0L).put("measurement",m)
        .put("identityEstablished",false).put("ownerAccepted",false).put("independentQualityAccepted",false)
        .apply{if(singing)put("authoredScore",h('0')).put("lyrics",h('d')).put("notes",JSONObject().put("nonregressive",true).put("regressedNotes",0L))}
    private fun paired(b:JSONObject,c:JSONObject,m:JSONObject,d:JSONObject,k:JSONObject=knowledge())=
        evaluate.measure(k,b,h('3'),c,h('4'),m,d)

    @Test fun rejectedActualDiagnosticNeverBecomesPositiveEnvelopeUse(){
        val b=receipt(false);val c=receipt(true)
        val m=measurement(c,true)
        val value=checkNotNull(paired(b,c,m,decision(b,c,m,false)))
        assertFalse(value.getBoolean("verifiedPositiveUse"));assertTrue(value.getBoolean("diagnosticFailure"))
        val good=measurement(c)
        assertTrue(checkNotNull(paired(b,c,good,decision(b,c,good,true))).getBoolean("verifiedPositiveUse"))
        assertNull(paired(b,c,m,decision(b,c,m,true)))
    }
    @Test fun sameScoreFinalNoteRejectionIsActualDeficiency(){
        val b=receipt(false,true);val c=receipt(true,true);val m=measurement(c)
        val d=decision(b,c,m,false,true).put("originalNotePreservation",JSONObject().put("selected",false))
        val value=checkNotNull(paired(b,c,m,d))
        assertTrue(value.getBoolean("diagnosticFailure"));assertFalse(value.getBoolean("verifiedPositiveUse"))
        val changed=JSONObject(c.toString());changed.getJSONObject("nativeResult").put("originalSingingPlanDigest",h('5'))
        assertNull(paired(b,changed,m,d))
    }
    @Test fun heldoutOriginalAndSameProducerSeedAreRequired(){
        val b=receipt(false);val c=receipt(true);val m=measurement(c);val d=decision(b,c,m,true)
        assertNull(paired(b,c,m,d,knowledge('d')))
        c.getJSONObject("nativeResult").put("seed",h('0'))
        assertNull(paired(b,c,m,d))
    }
    @Test fun identicalOutputAndMissingBaselineEvidenceRemainUnknown(){
        val b=receipt(false);val same=receipt(true,wave='9');val m=measurement(same)
        val unknown=checkNotNull(paired(b,same,m,decision(b,same,m,true)))
        assertFalse(unknown.getBoolean("verifiedPositiveUse"));assertFalse(unknown.getBoolean("diagnosticFailure"))
        val c=receipt(true);val other=measurement(c)
        val noBaseline=checkNotNull(paired(b,c,other,decision(b,c,other,true).put("baselineClipped",JSONObject.NULL)))
        assertFalse(noBaseline.getBoolean("verifiedPositiveUse"));assertFalse(noBaseline.getBoolean("diagnosticFailure"))
    }
}
