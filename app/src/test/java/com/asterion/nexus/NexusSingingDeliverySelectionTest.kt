package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

class NexusSingingDeliverySelectionTest {
    private val s=NexusSingingDeliverySelection
    private fun note(id:String,first:Long,z:Long,nonzero:Long,clipped:Long=0)=NexusSingingDeliverySelection.Pcm(
        NexusSingingDeliverySelection.Span(id,first,z),nonzero,clipped)
    private fun pitch(i:Int,hz:Double?,read:Long=10L*i+2)=NexusSingingDeliverySelection.Pitch(0,i,10L*i,10L*i+10,100.0,hz,
        hz?.let{read},hz?.let{read+4})
    private fun evidence(notes:List<NexusSingingDeliverySelection.Pcm>,pitch:List<NexusSingingDeliverySelection.Pitch> = emptyList(),
                         dynamics:List<JSONObject?> = emptyList())=NexusSingingDeliverySelection.Evidence(notes,pitch,dynamics,48000,1,30)

    @Test fun actualPcmSilenceMeasuredOnlyInsideAuthoredNoteSpans(){
        val file=File.createTempFile("asterion-note-delivery",".pcm")
        try{
            RandomAccessFile(file,"rw").use{wave->
                wave.write(ByteArray(44))
                // No musical output: simple numeric PCM extent fixture.
                fun sample(v:Int){wave.write(v and 255);wave.write(v shr 8 and 255);wave.write(v shr 16 and 255)}
                for(v in listOf(0,0,0,0,0,8388607,1,0))sample(v)
                val notes=s.observePcm(wave,1,8,listOf(NexusSingingDeliverySelection.Span("a",0,2),
                    NexusSingingDeliverySelection.Span("b",5,8)),{})
                assertEquals(0L,notes[0].nonzero)
                assertEquals(2L,notes[1].nonzero)
                assertEquals(1L,notes[1].clipped)
            }
        }finally{file.delete()}
    }
    @Test fun restoringOneSilentNoteCannotSilenceAnotherOrIncreaseClipping(){
        val prior=evidence(listOf(note("a",0,10,0),note("b",20,30,9)))
        val worse=evidence(listOf(note("a",0,10,9),note("b",20,30,0)))
        val clipped=evidence(listOf(note("a",0,10,9,1),note("b",20,30,9)))
        val improved=evidence(listOf(note("a",0,10,9),note("b",20,30,9)))
        assertFalse(s.compare(prior,worse).getBoolean("selected"))
        assertFalse(s.compare(prior,clipped).getBoolean("selected"))
        assertTrue(s.compare(prior,improved).getBoolean("selected"))
        assertFalse(s.compare(improved,improved).getBoolean("selected"))
        assertTrue(s.compare(improved,improved,requireGain=false).getBoolean("selected"))
    }
    @Test fun improveMeasuredMistunedPitchWithoutTradingAnotherSupportedNote(){
        val n=listOf(note("a",0,10,9),note("b",10,20,9))
        val prior=evidence(n,listOf(pitch(0,110.0),pitch(1,100.0)))
        assertTrue(prior.needsRepair)
        assertFalse(s.compare(prior,evidence(n,listOf(pitch(0,100.0),pitch(1,null)))).getBoolean("selected"))
        assertFalse(s.compare(prior,evidence(n,listOf(pitch(0,100.0,3),pitch(1,100.0)))).getBoolean("selected"))
        assertFalse(s.compare(prior,evidence(n,listOf(pitch(0,100.0),pitch(1,108.0)))).getBoolean("selected"))
        assertTrue(s.compare(prior,evidence(n,listOf(pitch(0,100.0),pitch(1,100.0)))).getBoolean("selected"))
    }
    @Test fun actualRelativeDynamicsSupportIsNotAnOptionalTrade(){
        fun fit(relative:Double,error:Double)=JSONObject().put("policy",NexusVoiceScoreDynamics.POLICY)
            .put("targetDigest","a".repeat(64)).put("wavSha256","b".repeat(64))
            .put("claimsAbsoluteDynamics",false).put("claimsRegister",false).put("claimsEffort",false).put("claimsMusicalQuality",false)
            .put("requestedComparisons",1).put("observed",JSONArray().put(JSONObject().put("segments",JSONArray(listOf(0,1)))
                .put("requestedDelta",.5).put("relativeRms",relative).put("measuredDbDifference",3.0).put("rankError",error))).put("error",error)
        val a=evidence(listOf(note("a",0,10,0)),dynamics=listOf(fit(.5,0.0)))
        val b=listOf(note("a",0,10,8))
        assertFalse(s.compare(a,evidence(b,dynamics=listOf(null))).getBoolean("selected"))
        assertFalse(s.compare(a,evidence(b,dynamics=listOf(fit(-.5,1.0)))).getBoolean("selected"))
        assertTrue(s.compare(a,evidence(b,dynamics=listOf(fit(.4,0.0)))).getBoolean("selected"))
        val bad=evidence(b,dynamics=listOf(fit(-.5,1.0)))
        assertTrue(bad.needsRepair)
        assertTrue(s.compare(bad,evidence(b,dynamics=listOf(fit(.4,0.0)))).getBoolean("selected"))
    }
}
