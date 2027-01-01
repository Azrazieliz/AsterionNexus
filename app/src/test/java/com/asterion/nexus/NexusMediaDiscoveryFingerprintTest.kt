package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class NexusMediaDiscoveryFingerprintTest {
    @Test fun decodedFrameKeysIgnoreUniformBrightnessButRejectBlankFrames(){
        val frame=IntArray(32*18){i->
            val cell=(i/32/3)*8+i%32/4
            val value=35+((cell*37+cell*cell*13)%170)
            (255 shl 24) or (value shl 16) or (value shl 8) or value
        }
        val shifted=frame.map{pixel->val v=(pixel and 255)+25;(255 shl 24) or (v shl 16) or (v shl 8) or v}.toIntArray()
        val keys=NexusMediaDiscoveryFingerprint.video(frame)
        assertTrue(keys.size>=2)
        assertEquals(keys,NexusMediaDiscoveryFingerprint.video(shifted))
        assertTrue(NexusMediaDiscoveryFingerprint.video(IntArray(32*18){0xff101010.toInt()}).isEmpty())
    }
    @Test fun decodedSoundKeysSurviveGainWithoutTreatingSilenceAsCandidate(){
        val signal=FloatArray(16000){i->
            val window=i/1000;val amplitude=(1+(window*7)%13)/15.0
            (amplitude*sin(i*(.14+.025*window))*.5).toFloat()
        }
        val keys=NexusMediaDiscoveryFingerprint.audio(signal)
        assertTrue(keys.size>=2)
        assertEquals(keys,NexusMediaDiscoveryFingerprint.audio(signal.map{it*.75f}.toFloatArray()))
        assertTrue(NexusMediaDiscoveryFingerprint.audio(FloatArray(16000)).isEmpty())
        assertTrue(NexusMediaDiscoveryFingerprint.audio(FloatArray(16000){Float.NaN}).isEmpty())
    }
}
