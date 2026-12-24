package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusLayeredSoundTest{
    private fun direction(title:String,elapsed:Boolean=true,seconds:String="0.5",
                          sections:String="",artist:String?=null)=NexusSoundDirectionStore.Direction(
        title,"authored direction",sections,elapsed,seconds,"120","4","1","exact-seed",artist,false,false)
    private val layout=NexusSoundEstimate.Edition(48_000,2,16_384,4096,384,512,null,true)
    @Test fun retainExactAuthoredLayersAndTiming(){
        val layers=listOf(NexusLayeredSound.Layer(direction("A"),0,0.5),
            NexusLayeredSound.Layer(direction("B",false,sections="section"),125_000,0.3))
        val plan=NexusLayeredSound.Plan("a".repeat(64),"b".repeat(64),"project",layers)
        assertEquals(plan,NexusLayeredSound.Plan.read(plan.wire()))
        assertEquals(6_000L,NexusSampleClock.startFrame(plan.layers[1].startUs,48_000))
    }
    @Test fun preflightUsesActualEditionClockAndDoesNotInventDirection(){
        val elapsed=NexusLayeredSound.prepare(NexusLayeredSound.Layer(direction("A"),0,0.5),layout,true)
        assertEquals(24_000L,elapsed.frames)
        assertEquals(500_000L,elapsed.durationUs)
        assertEquals(listOf("authored direction"),elapsed.lines)
        val music=NexusLayeredSound.prepare(NexusLayeredSound.Layer(direction("B",false,sections="one\ntwo"),0,0.5),layout,true)
        assertNull(music.durationUs)
        assertEquals(192_000L,music.frames)
        assertEquals(listOf("one","two"),music.lines)
    }
    @Test fun malformedOrMissingDirectionCannotSilentlyBecomeLayer(){
        assertThrows(IllegalArgumentException::class.java){
            NexusLayeredSound.prepare(NexusLayeredSound.Layer(direction("A").copy(brief=""),0,0.5),layout,true)
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusLayeredSound.prepare(NexusLayeredSound.Layer(direction("A",seconds="0"),0,0.5),layout,true)
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusLayeredSound.Plan("a".repeat(64),"b".repeat(64),"project",listOf(
                NexusLayeredSound.Layer(direction("A"),0,0.5)))
        }
    }
}
