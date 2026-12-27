package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusCreatorArtistVoiceUseCoreTest{
    private val p=NexusCorpusProtocol
    @Test fun retainedVoiceUsesActualPhraseAndFinalWaveBindingNotIdentity(){
        val pin=NexusPrivateReviewSource.Binding("knowledge","key","namespace","K05","a".repeat(64),"b".repeat(64),99)
        val source=JSONObject().put("profile","K05").put("namespace",pin.namespace).put("revision",pin.revision)
            .put("sha256",pin.sha).put("manifestChunk","c".repeat(64)).put("bytes",pin.bytes)
        val knowledge=JSONArray().put(p.copy(source).put("model",JSONObject().put("periodicLaw","asterion.knowledge-vocal-periodic-envelope/1")
            .put("periodicTarget",JSONArray(listOf(-0.4,JSONObject.NULL,-1.4,-2.0)))))
        val proof=JSONObject().put("policy",NexusVoiceArtistEnvelope.POLICY).put("source",source)
            .put("wavSha256","1".repeat(64)).put("pcmSha256","2".repeat(64)).put("modelDigest","3".repeat(64))
            .put("frames",1200).put("channels",1).put("sampleRate",16000).put("supportedBands",3)
            .put("sourceStabilityToleranceLogAmplitude",kotlin.math.ln(2.0)).put("withinSourceStabilityTolerance",3)
            .put("outsideSourceStabilityTolerance",0).put("verifiedPositiveUse",true).put("diagnosticFailure",false)
            .put("axes",JSONArray().put(JSONObject().put("band",0).put("absoluteLogAmplitudeError",0.1))
                .put(JSONObject().put("band",2).put("absoluteLogAmplitudeError",0.2)).put(JSONObject().put("band",3).put("absoluteLogAmplitudeError",0.3)))
            .put("sourceAudioReused",false).put("claimsIdentity",false).put("productionQualityAccepted",false).put("causalUtilityEstablished",false)
        val row=JSONObject().put("artistVoiceEnvelopeObservation",proof).put("startFrame",0).put("timeline",JSONObject().put("end",1200))
            .put("channels",1).put("sampleRate",16000).put("wavSha256",proof.getString("wavSha256")).put("pcmDigest","4".repeat(64))
        val summary=NexusVoiceArtistEnvelope.Summary(source,knowledge);summary.append(row)
        val wave="5".repeat(64);val index="6".repeat(64);val chain="7".repeat(64)
        val timeline=JSONObject().put("schema","nexus.voice-timeline/1").put("indexSha256",index).put("chain",chain).put("count",1)
        val measured=summary.finish(wave,timeline)!!
        val result=JSONObject().put("schema","nexus.vocal-phrases/1").put("artistVoiceEnvelopePolicy",NexusVoiceArtistEnvelope.POLICY)
            .put("artistVoiceEnvelopeSummary",measured).put("waveSha256",wave).put("chain",chain).put("frames",1200)
            .put("phraseTimeline",timeline).put("knowledge",knowledge)
        val receipt=JSONObject().put("profile","E06").put("qualityAccepted",false).put("nativeResult",result)
            .put("files",JSONArray().put(JSONObject().put("mime","audio/wav").put("sha256",wave).put("bytes",3644)))
        val actual=NexusCreatorArtistVoiceUseCore.measure(pin,"c".repeat(64),receipt,"d".repeat(64))!!
        assertTrue(actual.getBoolean("verifiedPositiveUse"));assertFalse(actual.getBoolean("claimsIdentity"))
        assertNull(NexusCreatorArtistVoiceUseCore.measure(pin,"e".repeat(64),receipt,"d".repeat(64)))
        measured.put("waveSha256","8".repeat(64))
        assertNull(NexusCreatorArtistVoiceUseCore.measure(pin,"c".repeat(64),receipt,"d".repeat(64)))
    }
}
