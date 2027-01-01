package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusVoiceWorkflowTest {
    @Test fun exactDirectionRetainsTextAndSelectedVoice(){
        val plan=NexusVoiceDirections.Direction("a".repeat(64),"b".repeat(64),"project","One | two\nSecond line",true,"seed",120,256,"c".repeat(64),false)
        assertEquals(plan,NexusVoiceDirections.from(plan.wire()))
        assertEquals("One | two",NexusVoiceScript.rows(plan.script,plan.literal).first().getString("text"))
        assertEquals(null,NexusVoiceDirections.from(plan.copy(character=null).wire()).character)
    }
    @Test fun artistVoiceMustBeActualRetainedVocalKnowledge(){
        val row=JSONObject().put("profile","K05").put("project","project").put("artistVoiceAvailable",true)
            .put("manifestChunk","a".repeat(64)).put("artistCapabilitiesManifest","a".repeat(64))
            .put("artistVocalAvailability",JSONObject().put("identityRealizationAvailable",true))
        assertTrue(NexusVoiceArtists.accepts(row,"project"))
        assertFalse(NexusVoiceArtists.accepts(row,"other"))
        assertFalse(NexusVoiceArtists.accepts(row.put("artistVoiceAvailable",false),"project"))
        assertTrue(NexusVoiceArtists.accepts(row.put("artistVoiceAvailable",true).put("visual",true),"project"))
        assertTrue(NexusVoiceArtists.accepts(row.put("incomplete",true),"project"))
        assertFalse(NexusVoiceArtists.accepts(row.put("manifestChunk","b".repeat(64)),"project"))
    }
    @Test fun trainDispatchesOnlyUniqueAlreadyPreparedNativeAcquisition(){
        val train=NexusVoiceTraining
        assertEquals(NexusVoiceTraining.Action.DISPATCH,train.decision(1,0,0,0,false,false))
        assertEquals(NexusVoiceTraining.Action.RESUME,train.decision(0,1,0,0,false,false))
        assertEquals(NexusVoiceTraining.Action.REVIEW,train.decision(0,2,0,0,false,false))
        assertEquals(NexusVoiceTraining.Action.REVIEW,train.decision(2,0,0,0,false,false))
        assertEquals(NexusVoiceTraining.Action.REVIEW,train.decision(1,0,0,0,true,false))
        assertEquals(NexusVoiceTraining.Action.REVIEW,train.decision(0,0,1,0,false,false))
        assertEquals(NexusVoiceTraining.Action.PREPARE,train.decision(0,0,0,0,false,true))
        assertEquals(NexusVoiceTraining.Action.NEED_SUPERVISION,train.decision(0,0,0,0,false,false))
    }
    @Test fun dialoguePlacementRetainsFullSourceClockAndGap(){
        assertEquals(listOf(0L,620_000L,1_073_334L),NexusVoiceSequence.starts(listOf(24_000L to 48_000,16_000L to 48_000,8_000L to 8_000),120))
        assertThrows(IllegalArgumentException::class.java){NexusVoiceSequence.starts(listOf(1L to 0),0)}
    }
    @Test fun artistNeedsTheActualVocalCooperationSlot(){
        val slot=JSONObject().put("semanticRole","asterion:voice/performance").put("requiredAlternatives",org.json.JSONArray().put(JSONObject().put("profile","K05").put("operation","artist.voice")))
        val card=JSONObject().put("cooperationSlots",org.json.JSONArray().put(slot))
        assertTrue(NexusVoiceArtists.supportsArtistVoice(card))
        slot.put("semanticRole","asterion:sound/performance")
        assertFalse(NexusVoiceArtists.supportsArtistVoice(card))
        assertFalse(NexusVoiceArtists.supportsArtistVoice(JSONObject()))
    }
    @Test fun characterSourceRequiresExactPublishedCapabilityAndNativeReadback(){
        val row=JSONObject().put("profile","K01").put("project","project").put("namespace","character")
            .put("revision","r").put("sha256","s").put("manifestChunk","m").put("vocalEvidence",true)
        assertFalse(NexusVoiceArtists.acceptsOrdinary(row,"project")) // recordings alone
        val capability=JSONObject().put("schema","nexus.knowledge-capabilities/1")
        for(key in listOf("profile","namespace","revision","sha256","manifestChunk"))capability.put(key,row.get(key))
        capability.put("exports",org.json.JSONArray(listOf("character.voice")))
        row.put("signedCapabilities",capability)
        assertTrue(NexusVoiceArtists.acceptsOrdinary(row,"project"))
        assertFalse(NexusVoiceArtists.acceptsOrdinary(row,"other"))
        val source=JSONObject().put("profile","K01");val exact=JSONObject().put("source",source)
        val proof=JSONObject().put("policy",NexusVoiceArtists.OWNED_POLICY).put("source",source)
            .put("operation","character.voice").put("mode","articulatory-source-filter").put("sampleRate",48000).put("frames",120)
            .put("wavSha256","a").put("boundNativeInvocation",true).put("sourceWaveformReplayed",false)
            .put("claimsIdentity",false).put("claimsIntelligibility",false).put("claimsIndependentQuality",false)
        val output=JSONObject().put("ownedVocalArticulation",proof).put("wavSha256","a")
        NexusVoiceArtists.verifyOrdinary(output,exact,48000,120)
        proof.put("operation","artist.voice")
        assertThrows(IllegalArgumentException::class.java){NexusVoiceArtists.verifyOrdinary(output,exact,48000,120)}
        row.put("manifestChunk","stale")
        assertFalse(NexusVoiceArtists.acceptsOrdinary(row,"project"))
    }
}
