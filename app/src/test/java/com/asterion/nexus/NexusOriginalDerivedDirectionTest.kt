package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusOriginalDerivedDirectionTest {
    @Test fun literalVoiceIsExactAuthoredExcerptNotAnInstruction(){
        val literal="雪 falls.\nThe gate opens. 😀"
        assertEquals(literal,NexusOriginalInitiative.derivedDirection("E06",literal))
    }
    @Test fun musicUsesDirectionOnlyAndExplicitlyAvoidsPriorScore(){
        val direction="Reflective chamber texture with sparse rhythm."
        val brief=NexusOriginalInitiative.derivedDirection("E05",direction)
        assertTrue(brief.endsWith(direction))
        assertTrue(brief.contains("Do not reproduce its score"))
        assertTrue(runCatching{NexusOriginalInitiative.derivedDirection("E07",direction)}.isFailure)
        assertTrue(runCatching{NexusOriginalInitiative.derivedDirection("E01"," ")}.isFailure)
    }
}
