package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class NexusNeutralVoiceDatasetTest{
    private fun root()=listOf(File("src/main/assets/asterion/neutral-voice"),File("app/src/main/assets/asterion/neutral-voice")).first{it.isDirectory}
    private fun rows()=NexusNeutralVoiceDataset.parse(File(root(),"manifest.json").readBytes())
    @Test fun exactPublicOriginalsSourceAndHeldSpeakerRostersAreDisjoint(){
        val all=rows();assertEquals(12,all.size);val fit=all.filter{it.role=="construction"};val held=all.filter{it.role=="sealed"}
        assertEquals(8,fit.size);assertEquals(4,held.size);assertEquals(2,fit.map{it.family()}.toSet().size);assertEquals(2,held.map{it.family()}.toSet().size)
        assertTrue(fit.map{it.family()}.toSet().intersect(held.map{it.family()}.toSet()).isEmpty())
        for(source in all){val file=File(root(),source.file);assertEquals(source.bytes,file.length());assertEquals(source.sha,NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(file.readBytes())))}
        val wrong=File(root(),"manifest.json").readBytes().also{it[5]=(it[5].toInt() xor 1).toByte()}
        try{NexusNeutralVoiceDataset.parse(wrong);fail("Changed source manifest accepted")}catch(_:IllegalArgumentException){}
    }
    @Test fun unrelatedExerciseLiftCannotHidePublicHeldSpeechOrSpeakerRegression(){
        val selected=JSONArray();for(s in rows().filter{it.role=="sealed"})selected.put(JSONObject().put(NexusNeutralVoiceDataset.FIELD,s.wire())
            .put("publicRole","sealed").put("publicCorpusSha256",NexusNeutralVoiceDataset.SHA).put("work",s.family()).put("sha256",s.sha))
        selected.put(JSONObject().put("work","synthetic-exercise"))
        val before=JSONArray(List(16){1.0});val noSpeechLift=JSONArray(List(16){if(it>=13)0.1 else 1.0});val improved=JSONArray(List(16){0.9})
        val a=checkNotNull(NexusNeutralVoiceDataset.qualification(selected,before,noSpeechLift));assertFalse(a.getBoolean("improved"));assertEquals(13,a.getInt("samples"))
        val b=checkNotNull(NexusNeutralVoiceDataset.qualification(selected,before,improved));assertTrue(b.getBoolean("improved"));assertEquals(2,b.getInt("speakerGroups"));assertFalse(b.getBoolean("claimsPronunciation"))
        val regression=JSONArray(List(16){if(it in 7..12)1.1 else 0.1});assertFalse(checkNotNull(NexusNeutralVoiceDataset.qualification(selected,before,regression)).getBoolean("speakerNonRegression"))
    }
}
