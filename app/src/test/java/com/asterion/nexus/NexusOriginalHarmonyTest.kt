package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class NexusOriginalHarmonyTest {
    @Test fun distinctLowerCountervoiceIsNotFixedPitchTransposition(){
        // Original abstract interval fixture, not a known song.
        val lead=listOf(60,65,62,69,67,63,71,68).map{
            NexusOriginalHarmony.Note(440.0*2.0.pow((it-69)/12.0),100)
        }
        val harmony=NexusOriginalHarmony.lower(lead)
        assertEquals(lead.size,harmony.size)
        assertTrue(harmony.indices.all{harmony[it]<lead[it].hz})
        assertTrue(harmony.indices.map{(12*log2(lead[it].hz/harmony[it])).roundToInt()}.toSet().size>1)
        assertEquals(harmony,NexusOriginalHarmony.lower(lead))
    }
}
