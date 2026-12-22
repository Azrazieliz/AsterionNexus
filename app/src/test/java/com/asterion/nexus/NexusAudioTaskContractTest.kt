package com.asterion.nexus

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class NexusAudioTaskContractTest {
    private val source="10000000-0000-4000-8000-000000000001"
    private val receiver="10000000-0000-4000-8000-000000000002"
    private val issuer="10000000-0000-4000-8000-000000000003"
    private val voice="10000000-0000-4000-8000-000000000004"
    private val task="$source:10000000-0000-4000-8000-000000000005"
    private val hash="a".repeat(64)
    private fun fixture(tool:String):JSONObject{
        val profile=if(tool=="E05")"K05" else "K01"
        fun pin(profile:String,namespace:String)=JSONObject().put("profile",profile).put("namespace",namespace)
            .put("revision",hash).put("sha256",hash).put("bytes",1950L).put("manifestChunk",hash)
        val inputs=if(tool=="E05")JSONObject().put("instruction","Two wind phrases")
            .put("score",JSONArray(listOf("Low response","Higher close"))).put("bpm",84).put("beats",3).put("bars",2).put("seed","s")
        else JSONObject().put("phrases",JSONArray(listOf("North | east.","End here."))).put("pauseMs",180).put("seed","v")
        val sources=if(tool=="E05")JSONArray() else JSONArray().put(pin("K01",voice).put("role","voice-evidence"))
        val body=JSONObject().put("schema","nexus.signed-task/1").put("purpose","run").put("issuer",issuer)
            .put("epoch",3).put("notBefore",10).put("expiresAt",20).put("project","")
            .put("carrier",JSONObject().put("profile",profile).put("namespace",source).put("object",task))
            .put("receiver",pin(tool,receiver).apply{remove("bytes");remove("manifestChunk")})
            .put("request",inputs).put("sources",sources)
        return JSONObject().put("schema","nexus.signed-task-readback/1").put("carrier",pin(profile,source))
            .put("task",task).put("taskDigest",hash).put("body",body)
    }
    private fun read(raw:JSONObject,now:Long=15L,project:String=""):NexusAudioTaskContract.Verified{
        val pin=raw.getJSONObject("body").getJSONObject("receiver")
        val tool=NexusAudioTaskContract.Receiver(pin.getString("profile"),pin.getString("namespace"),
            pin.getString("revision"),pin.getString("sha256"))
        return NexusAudioTaskContract.read(raw,NexusAudioTaskContract.Source.read(raw.getJSONObject("carrier")),tool,project,now)
    }
    @Test fun exactSoundReadbackHasOrderedScoreAndExplicitClock(){
        val exact=read(fixture("E05"))
        val plan=exact.plan as NexusAudioTaskContract.Plan.Sound
        assertEquals(listOf("Low response","Higher close"),plan.score)
        assertEquals(listOf(84,3,2),listOf(plan.bpm,plan.beats,plan.bars))
        assertEquals("s",plan.seed)
        assertEquals(hash,exact.witness().getString("taskDigest"))
        assertFalse(exact.witness().getJSONObject("carrier").has("path"))
    }
    @Test fun soundCanBindOneExactSeparatelyAuthorizedArtist(){
        val raw=fixture("E05")
        val sources=raw.getJSONObject("body").getJSONArray("sources")
        val artist=JSONObject(raw.getJSONObject("carrier").toString()).put("namespace",voice).put("role","conditioning")
        sources.put(artist)
        val bound=read(raw)
        assertEquals(voice,bound.artist?.namespace)
        assertEquals(hash,bound.witness().getJSONObject("artistCondition").getString("sha256"))
        for(change in listOf<(JSONObject)->Unit>(
            {it.put("namespace",source)},{it.put("profile","K01")},{it.put("role","voice-evidence")}
        )){
            val rejected=JSONObject(raw.toString())
            change(rejected.getJSONObject("body").getJSONArray("sources").getJSONObject(0))
            assertTrue(runCatching{read(rejected)}.isFailure)
        }
        sources.put(JSONObject(artist.toString()).put("namespace",issuer))
        assertTrue(runCatching{read(raw)}.isFailure)
    }
    @Test fun literalVoiceIncludesSeparateExactVocalPin(){
        val exact=read(fixture("E06"))
        val plan=exact.plan as NexusAudioTaskContract.Plan.Voice
        val rows=NexusVoiceScript.rows(plan.script,true)
        assertEquals(listOf("North | east.","End here."),rows.map{it.getString("text")})
        assertTrue(rows.all{it.getJSONArray("phones").length()==0})
        assertEquals(180,plan.pauseMs)
        assertEquals(voice,exact.witness().getJSONObject("voiceEvidence").getString("namespace"))
    }
    @Test fun rejectReferenceOnlyMissingSeedAndUnsupportedAlternativeNotation(){
        for(change in listOf<(JSONObject)->Unit>(
            {it.remove("seed")},{it.put("bpm",84.5)},{it.put("score",JSONArray(listOf("Low | High")))},
            {it.put("score",JSONArray(listOf("Lossy trim ")))},{it.put("voice","Other")},{it.put("score",JSONArray())}
        )){
            val raw=fixture("E05");change(raw.getJSONObject("body").getJSONObject("request"))
            assertTrue(runCatching{read(raw)}.isFailure)
        }
        assertTrue(runCatching{read(fixture("E05").apply{remove("body")})}.isFailure)
    }
    @Test fun rejectExpiryProjectAndVoiceSubstitution(){
        for(now in listOf(9L,20L))assertTrue(runCatching{read(fixture("E06"),now)}.isFailure)
        assertTrue(runCatching{read(fixture("E06"),project=voice)}.isFailure)
        for(change in listOf<(JSONObject)->Unit>(
            {it.put("sources",JSONArray())},
            {it.getJSONArray("sources").getJSONObject(0).put("namespace",source)},
            {it.getJSONArray("sources").getJSONObject(0).put("role","conditioning")},
            {it.getJSONObject("request").put("phrases",JSONArray(listOf("X\nY")))},
            {it.getJSONObject("request").put("speaker","Unknown")}
        )){
            val raw=fixture("E06");change(raw.getJSONObject("body"))
            assertTrue(runCatching{read(raw)}.isFailure)
        }
    }
    @Test fun actualNativeDualControlReadbacksKeepClockAndEvidence(){
        val dir=System.getenv("NEXUS_AUDIO_NATIVE_FIXTURES")
        assumeTrue(dir!=null)
        val sound=read(JSONObject(File(dir,"ephemeral-e05-native-readback.json").readText()))
        val voice=read(JSONObject(File(dir,"ephemeral-e06-native-readback.json").readText()))
        val score=sound.plan as NexusAudioTaskContract.Plan.Sound
        val speech=voice.plan as NexusAudioTaskContract.Plan.Voice
        assertEquals(84,score.bpm);assertEquals(2,score.score.size)
        assertEquals(180,speech.pauseMs);assertEquals("North | east.",speech.phrases.first())
        assertNotNull(voice.voice)
        assertEquals(4106L,checkNotNull(voice.voice).bytes)
    }
}
