package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

class NexusVoiceLabFeedbackTest{
    @Test fun deliveredDiscrepanciesChooseAnIndependentExerciseRatherThanPositiveFailureReplay(){
        val d=NexusVoiceLabFeedback.Accumulator()
        d.observe(JSONObject("""{"scoreDynamicsFit":{"policy":"asterion.voice-relative-score-dynamics-readback/1","error":1.0},"articulationFit":{"policy":"asterion.voice-acoustic-articulation-readback/1","phoneEditDistance":3}}"""))
        val actual=d.result()
        assertTrue(NexusVoiceLabFeedback.knownFailure(actual))
        assertEquals("dynamic-envelope",NexusVoiceLabFeedback.acousticFocus(listOf(actual)))
        val roles=NexusVoiceLabFeedback.roles(listOf(actual))
        assertEquals(1,roles.getInt("performance"));assertEquals(1,roles.getInt("phonology/acoustic-alignment"))
        val unresolved=NexusVoiceLabFeedback.Accumulator().also{
            it.observe(JSONObject("""{"articulationFit":{"policy":"asterion.voice-acoustic-articulation-readback/1","phoneEditDistance":1}}"""))
        }.result()
        assertFalse(NexusVoiceLabFeedback.knownFailure(unresolved));assertNull(NexusVoiceLabFeedback.acousticFocus(listOf(unresolved)))
    }
    @Test fun independentlyAuthoredDynamicHoldoutIsNotTheConstructionSignal(){
        fun levels(raw:ByteArray):Pair<Double,Double>{
            val b=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);b.position(44)
            var a=0.0;var z=0.0
            for(i in 0 until NexusVoiceLabSignals.RATE){val v=b.short/32768.0;if(i<NexusVoiceLabSignals.RATE/2)a+=v*v else z+=v*v}
            return sqrt(a/(NexusVoiceLabSignals.RATE/2)) to sqrt(z/(NexusVoiceLabSignals.RATE/2))
        }
        val fit=NexusVoiceLabSignals.waveform("dynamic-envelope","test-round")
        val held=NexusVoiceLabSignals.waveform("dynamic-envelope-holdout","test-round")
        assertFalse(fit.contentEquals(held));assertTrue(fit.contentEquals(NexusVoiceLabSignals.waveform("dynamic-envelope","test-round")))
        val(a,z)=levels(fit);val(x,y)=levels(held)
        assertTrue(z>a);assertTrue(x>y)
    }
}
