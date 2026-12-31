package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusSpeechShapeTest{
    @Test fun exactPhoneWeightsFollowSamplesAndActorRatherThanLoudness(){
        val sound=E04Sound("E06","00000000-0000-0000-0000-000000000001","output-0.wav","a".repeat(64),44+3L*8000,
            "00000000-0000-0000-0000-000000000002","b".repeat(64),"c".repeat(64),8000,1,8000)
        val cue=E04Cue(sound,1,start=1000,end=7000)
        val placement=cue.place(10,4,8000)
        val spans=listOf(NexusSpeechShape.Span("A",1,1000,3000),NexusSpeechShape.Span("A",2,3000,4000),
            NexusSpeechShape.Span("B",1,4000,5000),NexusSpeechShape.Span("A",1,5000,7000))
        val mapping=mapOf(1L to 1.0,2L to 0.0)
        val expected=doubleArrayOf(0.0,1.0,0.0,1.0,0.0)
        assertArrayEquals(expected,NexusSpeechShape.weights(spans,placement,"A",mapping,0,5,4,8000),1e-12)
        assertArrayEquals(doubleArrayOf(0.0,0.0,0.5,0.0,0.0),NexusSpeechShape.weights(spans,placement,"B",mapping,0,5,4,8000),1e-12)
        assertArrayEquals(expected.copyOfRange(2,4),NexusSpeechShape.weights(spans,placement,"A",mapping,2,2,4,8000),1e-12)
    }
}
