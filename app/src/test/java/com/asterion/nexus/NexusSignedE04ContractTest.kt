package com.asterion.nexus

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class NexusSignedE04ContractTest{
    private val source="10000000-0000-4000-8000-000000000001"
    private val receiver="10000000-0000-4000-8000-000000000002"
    private val issuer="10000000-0000-4000-8000-000000000003"
    private val condition="10000000-0000-4000-8000-000000000004"
    private val task="$source:10000000-0000-4000-8000-000000000005"
    private val sha="a".repeat(64)
    private fun pin(profile:String,ns:String)=JSONObject().put("profile",profile).put("namespace",ns)
        .put("revision",sha).put("sha256",sha).put("bytes",1400L).put("manifestChunk",sha)
    private fun fixture():JSONObject{
        val take=E04Take("",sequence="10000000-0000-4000-8000-000000000006",name="A frame-exact cut",
            fps=29,seed="exact-seed",shots=listOf(E04Shot(id="10000000-0000-4000-8000-000000000007",
                instruction="Hold the frame",frames=7,ease=false)))
        val carrier=pin("K06",source)
        val body=JSONObject().put("schema","nexus.signed-task/1").put("purpose","run").put("issuer",issuer)
            .put("epoch",3).put("notBefore",10).put("expiresAt",20).put("project","")
            .put("carrier",JSONObject().put("profile","K06").put("namespace",source).put("object",task))
            .put("receiver",pin("E04",receiver).apply{remove("bytes");remove("manifestChunk")})
            .put("request",take.json()).put("sources",JSONArray())
        return JSONObject().put("schema","nexus.signed-task-readback/1").put("carrier",carrier)
            .put("task",task).put("taskDigest",sha).put("body",body)
    }
    private fun parse(r:JSONObject,now:Long=15L,project:String="")=
        NexusSignedE04Contract.read(r,NexusCorpusProtocol.copy(r.getJSONObject("carrier")).put("path","/private/fixture.asterion"),
            r.getJSONObject("body").getJSONObject("receiver"),project,now)
    @Test fun exactFramePlanReceiptAndResumeWitness(){
        val exact=parse(fixture())
        val take=exact.take()
        assertEquals(29,take.fps);assertEquals(7,take.check())
        assertEquals("Hold the frame",take.shots.single().instruction)
        assertEquals(take,E04Take.read(take.json()))
        val record=JSONObject().put("signedTask",exact.evidence())
        NexusSignedE04Contract.publication(take,record)
        assertTrue(runCatching{NexusSignedE04Contract.publication(take,JSONObject())}.isFailure)
        record.getJSONObject("signedTask").put("taskDigest","f".repeat(64))
        assertTrue(runCatching{NexusSignedE04Contract.publication(take,record)}.isFailure)
        assertTrue(runCatching{NexusSignedE04Contract.publication(take.copy(signedTask=null),record)}.isFailure)
    }
    @Test fun unchangedCueClockKeepsAuthoredSilenceAndSource(){
        val v=fixture()
        val role=pin("K06",condition).put("role","conditioning")
        val audio=E04Sound("E05",condition,"output-0.wav",sha,7244,receiver,sha,sha,48000,1,2400)
        val cue=E04Cue(audio,frame=1,id="10000000-0000-4000-8000-000000000009")
        val body=v.getJSONObject("body")
        body.put("sources",JSONArray().put(role))
        body.getJSONObject("request").put("knowledge",JSONArray().put(sha))
            .put("motionClock",E04Take.MOTION_CLOCK).put("cues",JSONArray().put(cue.json()))
        val exact=parse(v)
        val take=exact.take()
        assertEquals(cue,take.cues.single())
        assertEquals(1656L,cue.place(7,29,48000).first)
        assertEquals(4056L,cue.place(7,29,48000).until)
        val duration=E04Cue.tick(take.check(),take.fps,take.mixRate)
        assertEquals(11587L,duration)
        val input=File.createTempFile("signed-e04-cue-", ".wav")
        try{
            // Synthetic held PCM24; actual E04 mixing uses the admitted
            // cue, frame clock and unchanged selection, not these offsets.
            val raw=ByteArray(audio.bytes.toInt())
            repeat(audio.samples){i->raw[44+3*i+2]=0x40.toByte()}
            input.writeBytes(raw)
            val pcm=java.io.ByteArrayOutputStream()
            val mixed=take.cues.map{it.place(take.check(),take.fps,take.mixRate)}
            val digest=NexusAnimationSound.render(mixed,mapOf(audio to input),take.mixRate,duration,{}){data,n->
                pcm.write(data,0,n)
            }
            val mixedBytes=pcm.toByteArray()
            val expected=ByteArray((duration*4L).toInt())
            for(sample in 1656 until 4056){expected[4*sample+1]=32;expected[4*sample+3]=32}
            assertArrayEquals(expected,mixedBytes)
            assertEquals(NexusCorpusProtocol.hex(java.security.MessageDigest.getInstance("SHA-256").digest(expected)),digest)
        }finally{input.delete()}
        exact.closure(listOf(NexusCorpusProtocol.copy(role).apply{remove("role");remove("bytes")}))
        assertTrue(runCatching{exact.closure(emptyList())}.isFailure)
        assertTrue(runCatching{exact.closure(listOf(NexusCorpusProtocol.copy(role).put("manifestChunk","f".repeat(64))))}.isFailure)
    }
    @Test fun rejectsMissingPlanHiddenFieldProjectAndControlScope(){
        for(change in listOf<(JSONObject)->Unit>(
            {it.remove("fps")},{it.put("fps",29.5)},{it.put("name","")},
            {it.put("brief",sha)},{it.put("signedTask",sha)},{it.put("unknown","do not silently discard")},
            {it.getJSONArray("shots").getJSONObject(0).put("frames",7.5)}
        )){
            val raw=fixture();change(raw.getJSONObject("body").getJSONObject("request"))
            assertTrue(runCatching{parse(raw)}.isFailure)
        }
        assertTrue(runCatching{parse(fixture(),now=20)}.isFailure)
        assertTrue(runCatching{parse(fixture(),project=condition)}.isFailure)
    }
    @Test fun actualDualControlNativeReadbackReopensThroughTypedPlan(){
        val dir=System.getenv("NEXUS_AUDIO_NATIVE_FIXTURES")
        assumeTrue(dir!=null)
        val exact=parse(JSONObject(File(dir,"ephemeral-e04-native-readback.json").readText()))
        val take=exact.take()
        assertEquals(29,take.fps);assertEquals(7,take.check());assertEquals("One held view",take.shots.single().instruction)
        val codec=NexusAnimationFrames(18,12,take.check(),take.fps)
        val file=File.createTempFile("signed-e04-clock-", ".apng")
        try{
            val proof=codec.write(file){w->repeat(codec.count){f->w.frame(ByteArray(codec.stride){i->(f*3+i).toByte()})}}
            codec.readback(file,proof){}
            assertTrue(runCatching{NexusAnimationFrames(18,12,take.check(),30).readback(file,proof){}}.isFailure)
        }finally{file.delete()}
    }
}
