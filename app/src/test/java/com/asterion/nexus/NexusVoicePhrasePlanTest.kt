package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVoicePhrasePlanTest {
    @Test fun splitsLongDialogueWithoutInventingOrLosingPunctuation(){
        val draft=NexusVoicePhrasePlan.draft("en | First line. Next line. Final line.",14)
        assertEquals(2,draft.created)
        assertEquals(listOf("en | First line.","en | Next line.","en | Final line."),draft.text.lines())
    }
    @Test fun preservesExplicitCorrectionsAndDoesNotCutASurrogateOrWord(){
        val original="en | Hello | 1 2"
        assertEquals(original,NexusVoicePhrasePlan.draft(original,8).text)
        assertThrows(IllegalArgumentException::class.java){NexusVoicePhrasePlan.draft(original,2)}
        assertThrows(IllegalArgumentException::class.java){NexusVoicePhrasePlan.draft("🇯🇵",3)}
        assertThrows(IllegalArgumentException::class.java){NexusVoicePhrasePlan.draft("evidenced",3)}
        val japanese=NexusVoicePhrasePlan.draft("ja | 最初。次。",10)
        assertEquals(listOf("ja | 最初。","ja | 次。"),japanese.text.lines())
    }
}
