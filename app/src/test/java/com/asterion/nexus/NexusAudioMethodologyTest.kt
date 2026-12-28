package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAudioMethodologyTest {
    @Test fun ordinaryAudioDirectionsRetainOptionalExactMethodology(){
        val hash="d".repeat(64)
        val sound=NexusSoundDirectionStore.Direction("Original","Sound","",true,"2","120","4","1","seed",null,false,false,hash)
        val voice=NexusVoiceDirections.Direction("a".repeat(64),"b".repeat(64),"project","Original phrase",true,
            "seed",0,16,null,false,methodologySha=hash)
        assertEquals(sound,NexusSoundDirectionStore.from(sound.wire()))
        assertEquals(voice,NexusVoiceDirections.from(voice.wire()))
        assertFalse(sound.copy(methodologySha=null).wire().has("methodologySha"))
        assertFalse(voice.copy(methodologySha=null).wire().has("methodologySha"))
    }
    @Test fun reopeningRequiresSameMethodologyAndExactWave(){
        val authority=JSONObject().put("sha256","c".repeat(64))
        val wave="a".repeat(64)
        val row=JSONObject().put("waveSha256",wave).put("audioMethodology",authority)
            .put("audioMethodologyExecution",JSONObject().put("schema",NexusAudioMethodology.POLICY)
                .put("authority",authority).put("waveSha256",wave).put("independentlyAccepted",false))
        NexusAudioMethodology.verify(row,authority)
        assertThrows(IllegalArgumentException::class.java){
            NexusAudioMethodology.verify(row,JSONObject().put("sha256","b".repeat(64)))
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusAudioMethodology.verify(row.put("waveSha256","b".repeat(64)),authority)
        }
    }
}
