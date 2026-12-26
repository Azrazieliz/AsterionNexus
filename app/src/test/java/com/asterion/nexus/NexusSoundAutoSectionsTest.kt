package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusSoundAutoSectionsTest{
    @Test fun exactTotalDurationAndUnevenBarClockRemainOwned(){
        val seconds=24L*60;val rate=48_000
        val total=seconds*rate
        val ends=NexusSoundAutoSections.elapsed(total,rate)
        assertEquals(150,ends.size);assertEquals(total,ends.last())
        assertTrue(ends.asList().zipWithNext().all{it.first<it.second})
        val bpm=123;val beats=7;val bars=13
        val final=(bars.toLong()*beats*60*rate+bpm/2)/bpm
        val musical=NexusSoundAutoSections.musical(final,rate,bpm,beats,bars)
        assertEquals(4,musical.size);assertEquals(final,musical.last())
        assertEquals((3L*beats*60*rate+bpm/2)/bpm,musical.first())
    }
    private fun samples(n:Int,level:(Int)->Double):ByteArray{
        val out=ByteArray(n*3)
        for(i in 0 until n){val v=(level(i)*8388608.0).toInt()
            for(k in 0..2)out[3*i+k]=(v shr (8*k)).toByte()
        }
        return out
    }
    @Test fun nativeObservableLevelAndDynamicsRecurExactlyAcrossInterruptedWindowReplay(){
        val ends=longArrayOf(120,240)
        val goals=listOf("Sound, moderate level, rising dynamics","Sound, moderate level, falling dynamics")
        val audio=samples(240){i->when(i){in 0..59->0.1;in 60..179->0.4;else->0.1}}
        fun render(chunks:List<Int>):String{
            val feedback=NexusSoundSectionFeedback(ends,1000,1,goals)
            var cursor=0
            for(n in chunks){feedback.append(cursor.toLong(),audio.copyOfRange(cursor*3,(cursor+n)*3)){};cursor+=n}
            val result=feedback.complete();val observed=result.getJSONArray("sections")
            assertEquals(2,observed.length())
            for(i in 0..1){assertTrue(observed.getJSONObject(i).getBoolean("dynamicsMatched"));assertTrue(observed.getJSONObject(i).getBoolean("levelMatched"))}
            assertEquals(240L,result.getLong("actualSampleFrames"))
            assertFalse(result.getBoolean("claimsMusicalQuality"))
            return NexusCorpusProtocol.canonical(result)
        }
        assertEquals(render(listOf(120,120)),render(listOf(17,43,60,31,59,30)))
    }
}
