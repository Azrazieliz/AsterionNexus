package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusVoiceAcousticInputTest {
    @Test fun projectedClockNeverReadsBeyondActualFrames(){
        assertEquals(48_000L,NexusVoiceAcousticInput.projectedFrames(96_000,96_000))
        assertEquals(47_999L,NexusVoiceAcousticInput.projectedFrames(24_000,24_000))
        val measured=listOf(0f,0.5f,-0.5f,1f)
        assertEquals(0.25f,NexusVoiceAcousticInput.project(0,4,96_000){measured[it.toInt()]},0.00001f)
        assertEquals(0.25f,NexusVoiceAcousticInput.project(1,4,96_000){measured[it.toInt()]},0.00001f)
        assertEquals(0.25f,NexusVoiceAcousticInput.project(1,4,24_000){measured[it.toInt()]},0.00001f)
        assertThrows(IllegalArgumentException::class.java){NexusVoiceAcousticInput.project(7,4,24_000){measured[it.toInt()]}}
    }
    @Test fun actualObservationEntersExistingVoiceAcousticAndCodecGraph(){
        val sha="a".repeat(64);val course=NexusCreatorCurriculum("4b9b7801-45f1-4851-b2aa-e9fb6befa260","E06","b".repeat(64),1)
        val projection=JSONObject().put("originalSha256",sha).put("observedFrames",48000L).put("observedRate",48000)
            .put("sourceFrames",44100L).put("sourceRate",44100).put("decodedSha256","c".repeat(64))
        course.add(sha){count,emit->course.voiceObserved(sha,48000L,projection,count,{}, { 0.125f },emit)}
        val request=course.request();val source=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        assertEquals("E06",request.getString("profile"));assertEquals(48000,source.getJSONObject("ownedArchitecture").getInt("sample_rate"))
        assertTrue(source.getString("acousticSampling").startsWith("verified-original-"))
        assertEquals(16,source.getJSONArray("acousticWindows").length())
        val first=source.getJSONArray("acousticWindows").getJSONObject(0)
        assertEquals(44100,first.getJSONObject("actualOriginalProjection").getInt("sourceRate"))
        val selection=first.getJSONObject("actualOriginalProjection").getJSONObject("windowSelection")
        assertEquals(first.getLong("targetStart"),selection.getLong("selectedSplit"))
        assertFalse(selection.getBoolean("claimsPhoneme"))
        val fields=request.getJSONArray("samples").getJSONObject(0).getJSONObject("fields")
        assertTrue(fields.has("acousticMedia"));assertTrue(fields.has("laterAcoustics"));assertTrue(fields.has("media"))
        assertEquals("[1,1,4096]",fields.getJSONObject("media").getJSONArray("shape").toString())
        assertEquals(fields.getJSONObject("acousticMedia").getJSONArray("values").toString(),fields.getJSONObject("media").getJSONArray("values").toString())
        assertFalse(fields.has("phones"));assertFalse(fields.has("transcript"))
    }
}
