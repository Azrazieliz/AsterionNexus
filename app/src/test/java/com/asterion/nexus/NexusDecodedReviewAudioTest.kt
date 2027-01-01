package com.asterion.nexus

import org.junit.Test
import org.junit.Assert.*
import kotlin.random.Random

class NexusDecodedReviewAudioTest {
    @Test fun matchingNonMusicalWindowsSurviveGainAndCodecDelay(){
        val random=Random(77);val a=FloatArray(8000){random.nextFloat()*.4f-.2f}
        val b=FloatArray(a.size){i->if(i>=17)a[i-17]*.8f else 0f}
        assertNotNull(NexusDecodedReviewAudio.compare(a,b))
    }
    @Test fun alteredAndSilentWindowsNeverBecomeMatchingEvidence(){
        val random=Random(19);val a=FloatArray(8000){random.nextFloat()*.4f-.2f}
        val b=FloatArray(a.size){random.nextFloat()*.4f-.2f}
        assertNull(NexusDecodedReviewAudio.compare(a,b))
        assertNull(NexusDecodedReviewAudio.compare(FloatArray(8000),FloatArray(8000)))
        val damaged=a.copyOf();for(i in 2000..5000)damaged[i]=Float.NaN
        assertNull(NexusDecodedReviewAudio.compare(a,damaged))
    }
}
