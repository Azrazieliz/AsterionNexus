package com.asterion.nexus

import kotlin.math.*
import org.junit.Test
import org.junit.Assert.*

class NexusDecodedSceneAgreementTest {
    private val rate=NexusDecodedSceneAgreement.RATE
    private fun voice(seed:Long):FloatArray{
        val random=java.util.Random(seed)
        return FloatArray(28*rate){i->
            val t=i.toDouble()/rate
            ((sin(2*PI*(101*t+3*t*t))+0.4*sin(2*PI*(173*t+0.9*t*t)))*
                (0.18+0.09*sin(t*4))+random.nextGaussian()*0.03).toFloat()
        }
    }
    @Test fun delayedGainAdjustedAndReencodedSoundMatches(){
        val a=voice(7);val delay=24
        val b=FloatArray(a.size){i->if(i>=delay)a[i-delay]*0.72f+(i%7-3)*0.0001f else 0f}
        val result=NexusDecodedSceneAgreement.audio(a,b)!!
        assertEquals(delay,result.lagSamples)
        assertTrue(result.minimum>=0.94&&result.activeBlocks>=12)
    }
    @Test fun changedNarrativeAudioAndMissingBlocksAreRejected(){
        val a=voice(7);val b=a.copyOf()
        for(i in 12*rate until 13*rate)b[i]=-b[i]
        assertNull(NexusDecodedSceneAgreement.audio(a,b))
        val missing=a.copyOf();missing[10*rate]=Float.NaN
        assertNull(NexusDecodedSceneAgreement.audio(a,missing))
    }
    @Test fun silenceAndPeriodicAmbiguousSoundAreNotEvidence(){
        val a=FloatArray(28*rate)
        assertNull(NexusDecodedSceneAgreement.audio(a,a))
        val tone=FloatArray(28*rate){i->(0.2*sin(2*PI*200*i/rate)).toFloat()}
        assertNull(NexusDecodedSceneAgreement.audio(tone,tone))
    }
    @Test fun localVisualDifferencesCannotHideInAFrameMean(){
        val a=IntArray(576){0xff888888.toInt()}
        val b=a.copyOf()
        for(i in 0 until 80)b[i]=0xffaaaaaa.toInt()
        assertNull(NexusDecodedSceneAgreement.visual(a,b))
        assertTrue(NexusDecodedSceneAgreement.visual(a,IntArray(576){0xff898988.toInt()})!=null)
    }
}
