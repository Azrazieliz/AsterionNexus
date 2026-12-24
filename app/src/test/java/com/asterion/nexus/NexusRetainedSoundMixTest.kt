package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusRetainedSoundMixTest {
    private fun pin(profile:String,rate:Int,samples:Int,sha:String)=E04Sound(profile,
        "4b9b7801-45f1-4851-b2aa-e9fb6befa260","output-0.wav",
        sha.repeat(64),44+6L*samples,"ea8d5be5-70d0-491b-8ee8-f07ae98fab39",
        "b".repeat(64),"c".repeat(64),rate,2,samples)
    @Test fun alignDifferentSampleRatesWithoutChangingExistingMaterial(){
        val sound=pin("E05",48_000,48_000,"a")
        val voice=pin("E06",16_000,8_000,"d")
        val clock=NexusRetainedSoundMix.timeline(listOf(
            NexusRetainedSoundMix.Layer(sound,0,0.5),
            NexusRetainedSoundMix.Layer(voice,250_000,0.5)))
        assertEquals(48_000,clock.rate)
        assertEquals(48_000L,clock.frames)
        assertEquals(12_000L,clock.placements[1].first)
        assertEquals(36_000L,clock.placements[1].until)
    }
    @Test fun repeatedExistingEffectKeepsExactRequestedOffset(){
        val sound=pin("E05",48_000,4800,"a")
        val clock=NexusRetainedSoundMix.timeline(listOf(
            NexusRetainedSoundMix.Layer(sound),NexusRetainedSoundMix.Layer(sound,1_000_000,0.0)))
        assertEquals(52_800L,clock.frames)
        assertEquals(48_000L,clock.placements[1].first)
        assertEquals(0.0,clock.placements[1].cue.gain,0.0)
    }
}
