package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVoiceDialoguePlanTest{
    @Test fun exactLabelsAreNotSpokenAndFragmentedTurnsRetainActorClock(){
        val turns=NexusVoiceDialoguePlan.parse("A: Hello 世界.\nB: I heard you.\nA: Back again.")
        val fragments=NexusVoiceDialoguePlan.expand(turns,"Hello\n世界.\nI heard you.\nBack again.")
        assertEquals(listOf("A","A","B","A"),fragments.map{it.speaker})
        assertEquals(listOf(0,0,1,2),fragments.map{it.turn})
        assertEquals(listOf(false,true,false,false),fragments.map{it.continued})
        assertEquals(0L,NexusVoiceDialoguePlan.elapsed(null,500L))
        assertEquals(720L,NexusVoiceDialoguePlan.elapsed(280L,1000L))
        assertThrows(IllegalArgumentException::class.java){NexusVoiceDialoguePlan.expand(turns,"Hello\nchanged\nI heard you.\nBack again.")}
        assertThrows(IllegalArgumentException::class.java){NexusVoiceDialoguePlan.parse("One voice only.")}
    }
}
