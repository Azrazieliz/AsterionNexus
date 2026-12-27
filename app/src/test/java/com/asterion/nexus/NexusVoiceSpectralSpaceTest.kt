package com.asterion.nexus

import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class NexusVoiceSpectralSpaceTest {
    @Test fun independentAccompanimentIsOnlyReducedWhereItCompetesWithVoice(){
        val rate=24000
        fun energy(accompaniment:Double,voice:Double):Double{
            val mixer=NexusVoiceSpectralSpace(rate);var sum=0.0
            for(i in 0 until rate*2){
                val a=0.20*sin(2*PI*accompaniment*i/rate)
                val v=0.22*sin(2*PI*voice*i/rate)
                mixer.mix(a,a,v,v)
                if(i>=rate)sum+=(mixer.left-v)*(mixer.left-v)
            }
            return sum/rate
        }
        assertTrue(energy(1000.0,1000.0)<energy(75.0,1000.0)*0.85)
        val neutral=NexusVoiceSpectralSpace(rate)
        repeat(100){neutral.mix(0.21,-0.37,0.0,0.0);assertEquals(0.21,neutral.left,0.0);assertEquals(-0.37,neutral.right,0.0)}
    }
}
