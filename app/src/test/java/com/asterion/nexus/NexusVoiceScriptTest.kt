package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVoiceScriptTest {
    @Test fun ordinaryWordsNeverBecomeVoiceControls(){
        val text="en | literal — 日本語 | 1 | 440/480"
        val plain=NexusVoiceScript.rows(text,literal=true).single()
        assertEquals(text,plain.getString("text"))
        assertEquals("",plain.getString("language"))
        assertEquals(0,plain.getJSONArray("phones").length())
        assertEquals(0,plain.getJSONArray("notes").length())

        val controlled=NexusVoiceScript.rows(text,literal=false).single()
        assertEquals("literal — 日本語",controlled.getString("text"))
        assertEquals("en",controlled.getString("language"))
        assertEquals(1,controlled.getJSONArray("phones").getInt(0))
        assertEquals(480,controlled.getJSONArray("notes").getJSONObject(0).getInt("samples"))
    }

    @Test fun ordinaryBreakSuggestionsKeepBarPunctuationAndNativeLiteralRows(){
        val text="First | line. Next | line."
        val draft=NexusVoicePhrasePlan.draft(text,14,literalText=true)
        assertEquals(1,draft.created)
        assertEquals(listOf("First | line.","Next | line."),
            NexusVoiceScript.rows(draft.text,literal=true).map{it.getString("text")})
        assertEquals("|||",NexusVoiceScript.rows("|||",literal=true).single().getString("text"))
    }

    @Test fun fullPerformanceDoesNotStopAtOldTextOrPhraseCeilings(){
        val text=(0 until 1800).joinToString("\n"){i->"Phrase $i "+("complete original words ".repeat(5)).trim()}
        assertTrue(text.toByteArray(Charsets.UTF_8).size>131072)
        val rows=NexusVoiceScript.rows(text,true)
        assertEquals(1800,rows.size)
        assertEquals(text.lines().last(),rows.last().getString("text"))
        val plan=NexusVoicePhrasePlan.draft(text,1000,literalText=true)
        assertEquals(text,plan.text)
        val measured=NexusVoicePhrasePlan.measuredDraft(text){true}
        assertEquals(text,measured.text)
        assertEquals(0,measured.created)
    }

    @Test fun onlyChangedInterpretationUsesANewRetainedWorkIdentity(){
        assertNull(NexusVoiceScript.interpretation("Normal speech.",literal=true))
        assertNull(NexusVoiceScript.interpretation("en | Speech | 1",literal=false))
        assertEquals("literal-v1",NexusVoiceScript.interpretation("en | Speech | 1",literal=true))
        assertEquals(NexusVoiceScript.rows("Without control punctuation.",literal=false).single().toString(),
            NexusVoiceScript.rows("Without control punctuation.",literal=true).single().toString())
    }
}
