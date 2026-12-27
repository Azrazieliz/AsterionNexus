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
    @Test fun actualPlannerFailureSplitsMixedScriptAndPreservesActorLineRouting(){
        val raw="Helloالسلام\n次の言葉World"
        val seen=mutableListOf<Pair<Int,String>>()
        val plan=NexusVoicePhrasePlan.measuredDraftByLine(raw){line,text->
            seen+=line to text
            val latin=text.any{it in 'A'..'Z'||it in 'a'..'z'}
            val nonLatin=text.any{it.code>127}
            !(latin&&nonLatin)
        }
        assertEquals(listOf("Hello","السلام","次の言葉","World"),plan.text.lines())
        assertTrue(seen.contains(0 to "Hello")&&seen.contains(0 to "السلام"))
        assertTrue(seen.contains(1 to "次の言葉")&&seen.contains(1 to "World"))
        assertEquals(raw.replace("\n",""),plan.text.replace("\n",""))
    }
}
