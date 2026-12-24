package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVoiceProsodyObservationTest{
    @Test fun unresolvedSilenceNeverInventsPitchOrIdentity(){
        val silent=NexusVoiceProsodyObservation.measure(FloatArray(128),48000)
        assertEquals("unresolved-periodicity",silent.getString("state"))
        assertTrue(silent.isNull("frequencyHz"));assertFalse(silent.getBoolean("claimsVocalIdentity"))
        assertEquals(0.0,silent.getDouble("rms"),0.0)
    }
    @Test fun exactAmplitudeStatisticsOnScalarFixture(){
        val observed=NexusVoiceProsodyObservation.measure(floatArrayOf(-0.5f,0.5f,-0.5f,0.5f),48000)
        assertEquals(0.5,observed.getDouble("rms"),0.0)
        assertEquals(0.5,observed.getDouble("peak"),0.0)
        assertEquals(3,observed.getInt("zeroCrossings"))
        assertTrue(observed.isNull("frequencyHz"))
    }
}
