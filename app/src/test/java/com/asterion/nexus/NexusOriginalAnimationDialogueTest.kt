package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class NexusOriginalAnimationDialogueTest {
    @get:Rule val folder=TemporaryFolder()
    private val p=NexusCorpusProtocol
    private val dialogue=NexusOriginalAnimationDialogue
    private val id="10000000-0000-0000-0000-000000000001"
    private val project="10000000-0000-0000-0000-000000000002"
    private val work="10000000-0000-0000-0000-000000000003"
    private val sound=E04Sound("E06",id,"output-0.wav",p.digest("source"),44L+3L*8001,id,p.digest("revision"),p.digest("producer"),8000,1,8001)
    private val phrases=listOf(0 to 2000,2500 to 4000,4500 to 8001)
    private fun clock():JSONObject{
        val words=listOf("First.","Then.","End.");val script=words.joinToString("\n")
        val source=JSONObject().put("profile","E06").put("mime","audio/wav").put("id",id).put("file",sound.file).put("sha",sound.sha)
            .put("bytes",sound.bytes).put("namespace",sound.namespace).put("revision",sound.revision).put("producer",sound.producer)
        return JSONObject().put("schema",dialogue.SCHEMA).put("project",project).put("work",work).put("original",source)
            .put("script",script).put("scriptSha256",p.digest(script)).put("receiptSha256",p.digest("receipt")).put("sound",sound.json())
            .put("phrases",JSONArray(phrases.mapIndexed{i,(first,end)->JSONObject().put("first",first).put("end",end).put("text",words[i])
                .put("phraseReceipt",p.digest("phrase $i")).put("pcmSha256",p.digest("pcm $i"))}))
            .put("ownerApproved",false).put("independentQualityAccepted",false)
    }
    @Test fun nonIntegralDurationPreservesFullSourceAndExactPhraseCuts(){
        val value=clock();val fps=29
        assertEquals(30,dialogue.frames(value,fps))
        val shots=dialogue.shots(value,fps){1}
        assertEquals(listOf(10,7,13),shots.map{it.frames})
        assertEquals(30,shots.sumOf{it.frames})
        val merged=dialogue.shots(value,fps){12}
        assertEquals(listOf(17,13),merged.map{it.frames})
        assertTrue(merged[0].instruction.contains("First.")&&merged[0].instruction.contains("Then."))
        val cue=dialogue.cue(value);assertEquals(cue,dialogue.cue(value))
        assertEquals(sound.samples,cue.end);assertEquals(0,cue.frame)
        val placement=cue.place(30,fps,48000)
        assertEquals(48006L,placement.until);assertTrue(placement.until<=E04Cue.tick(30,fps,48000))
        assertThrows(IllegalArgumentException::class.java){dialogue.validate(value.put("script","other"))}
    }
    @Test fun exactMixerReadbackRejectsSilentPhraseDespiteCompleteClock(){
        val value=clock()
        fun fixture(silent:Int?)=folder.newFile().also{file->file.outputStream().use{out->
            // Neutral sample-level synthetic test, never a voice or musical work.
            out.write(ByteArray(44));repeat(sound.samples){index->val phrase=phrases.indexOfFirst{index in it.first until it.second}
                out.write(if(phrase>=0&&phrase!=silent)byteArrayOf(0,0,32)else byteArrayOf(0,0,0))}
        }}
        val full=dialogue.measure(value,fixture(null),29,48000,{})
        assertEquals(3,full.getJSONArray("audibleFramesByPhrase").length())
        assertTrue((0 until 3).all{full.getJSONArray("audibleFramesByPhrase").getLong(it)>0})
        assertEquals(E04Cue.tick(30,29,48000),full.getLong("audioFrames"));assertTrue(p.sha.matches(full.getString("pcmSha256")))
        assertThrows(IllegalArgumentException::class.java){dialogue.measure(value,fixture(1),29,48000,{})}
    }
}
