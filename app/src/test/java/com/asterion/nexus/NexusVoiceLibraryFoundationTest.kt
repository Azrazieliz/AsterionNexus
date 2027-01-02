package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusVoiceLibraryFoundationTest{
    @Test fun storageReservationUsesActualNativeGraphWriteExtents() {
        val root=listOf(java.io.File("src/main/assets"),java.io.File("app/src/main/assets")).first{it.exists()}
        val spectral=JSONObject(java.io.File(root,"asterion/voice-studio-spectral-lab.json").readText())
        val plan=NexusVoiceLibraryFoundation.storagePlan(spectral)
        assertEquals(42_986_689L,plan.masterValues)
        assertEquals(42_986_689L,plan.trainableValues)
        assertEquals(29_178_024L,plan.forwardValues)
        assertEquals(78_662_475L,plan.reverseValues)
        assertEquals(16_355L,plan.objectiveValues)
        assertEquals(0L,plan.aliasMergeValues)
        assertEquals(859_733_780L,plan.parameterBankBytes)
        assertEquals(3_438_935_120L,plan.optimizerSliceBytes)
        assertEquals(7_283_501_524L,plan.immutableSliceBytes)
        assertEquals(2_517_199_200L,plan.spillPassBytes)
        assertEquals(67_108_864L,plan.sampleWireBytes)
        assertEquals(9_867_809_588L,plan.minimumGrant)
        assertEquals(plan.minimumGrant,NexusVoiceLibraryFoundation.minimumStorage(spectral))
        // The previous two-bank estimate admitted the exact failing 2 GiB
        // host output grant; cumulative writes must be screened separately.
        assertTrue(plan.parameterBankBytes*2<2L.shl(30))
        assertTrue(plan.minimumGrant>2L.shl(30))
        val causal=JSONObject(java.io.File(root,"asterion/voice-studio-acoustic-lab.json").readText())
        assertEquals(9_844_575_124L,NexusVoiceLibraryFoundation.minimumStorage(causal))
    }
    @Test fun exactClockThresholdsMatchTheRetainedComponentTensors(){
        val base=NexusCreatorCurriculum("4b9b7801-45f1-4851-b2aa-e9fb6befa260","E06","b".repeat(64),1)
        val studio=NexusCreatorCurriculum("4b9b7801-45f1-4851-b2aa-e9fb6befa260","E06","b".repeat(64),1,JSONObject())
        assertEquals(32L,base.requiredAcousticFrames())
        assertEquals(2L*4096+2,studio.requiredAcousticFrames())
    }
    @Test fun studioCourseRetainsTheExactGraphTypedNumericKinds() {
        val root=listOf(java.io.File("src/main/assets"),java.io.File("app/src/main/assets")).first{it.exists()}
        val template=JSONObject(java.io.File(root,"asterion/voice-studio-spectral-lab.json").readText())
        val original=template.getJSONObject("architecture").getJSONObject("programs").getJSONObject("voice.waveform-continuation")
        val scale=original.getJSONArray("nodes").getJSONObject(102).getJSONObject("attrs").get("scale")
        assertTrue(scale is Number && scale.toString()=="1000.0")
        val sha="a".repeat(64);val frames=16384L
        val course=NexusCreatorCurriculum("4b9b7801-45f1-4851-b2aa-e9fb6befa260","E06","b".repeat(64),1,template)
        val projection=JSONObject().put("originalSha256",sha).put("observedFrames",frames).put("observedRate",48000)
        // Numerical fixture checks only the exact signed graph reproduction.
        course.add(sha){count,emit->course.voiceObserved(sha,frames,projection,count,{}, {i->((i%31)-15)/32f},emit)}
        val request=course.request()
        assertTrue(NexusSymbolicRequest.studioVoiceComponent(request))
        assertEquals(NexusVoiceLibraryFoundation.minimumStorage(template),NexusVoiceLibraryFoundation.minimumStorageForRequest(request))
        val graph=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("programs").getJSONObject("voice.waveform-continuation")
        assertArrayEquals(NexusSymbolicRequest.value(original),NexusSymbolicRequest.value(graph))
        // Same typed writer used by actual runComponent after staging.
        val sample=request.getJSONArray("samples").getJSONObject(0)
        val pin=NexusSymbolicRequest.sample(request,sample)
        request.put("schema",NexusCreatorSpans.SCHEMA).put("samples",JSONArray().put(JSONObject()
            .put("stage",sample.getString("stage")).put("evidence",sample.getJSONArray("evidence"))
            .put("sampleSha256",pin.sha).put("sampleBytes",pin.bytes)))
        val reopened=JSONObject(NexusSymbolicRequest.encodeComponent(request,emptySet()).toString(Charsets.UTF_8))
        val signedGraph=reopened.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("programs").getJSONObject("voice.waveform-continuation")
        assertArrayEquals(NexusSymbolicRequest.value(original),NexusSymbolicRequest.value(signedGraph))
        // Unrelated historical component serialization is deliberately unchanged.
        reopened.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").remove("voiceCapacityEdition")
        assertFalse(NexusSymbolicRequest.studioVoiceComponent(reopened))
        assertArrayEquals(NexusCorpusProtocol.utf8(NexusCorpusProtocol.canonical(reopened)),NexusSymbolicRequest.encodeComponent(reopened,emptySet()))
    }
    @Test fun selectedPairsCoverNewAcousticPatternsInsteadOfOnlyHighLevel(){
        // Deterministic nonmusical numeric observation, no recorded work.
        val read:(Long)->Float={at->if(at<4000L){if(at%2L==0L)0.8f else -0.8f}
            else if(at%2L==0L)0.06f else -0.06f}
        val loud=NexusVoiceWindowSelection.chooseDiverse(300L,2000L,256,1,0,emptyList(),read=read)
        val diverse=NexusVoiceWindowSelection.chooseDiverse(300L,7000L,256,1,0,listOf(loud.descriptor),read=read)
        assertTrue(diverse.split>4000L+256L)
        assertTrue(diverse.descriptor.rms<loud.descriptor.rms)
        assertFalse(diverse.witness.getBoolean("claimsPhoneme"))
        assertEquals(1,diverse.witness.getInt("priorSelectedCount"))
    }
}
