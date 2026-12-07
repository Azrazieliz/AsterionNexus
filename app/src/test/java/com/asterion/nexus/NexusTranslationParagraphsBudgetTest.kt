package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
class NexusTranslationParagraphsBudgetTest{
    @Test fun oversizedUnpunctuatedSentenceIsFullyCovered(){
        val text="日本語".repeat(151)+"𠮷"
        val calls=mutableListOf<String>()
        val output=NexusTranslationParagraphs.inferBounded(text,{it.codePointCount(0,it.length)<=40}){part->
            assertTrue(part.codePointCount(0,part.length)<=40)
            calls.add(part);part
        }
        assertEquals(text,calls.joinToString(""))
        assertEquals(text,output.replace(" ",""))
    }
    @Test fun originalLineBreaksAndNonCjkLinesSurvive(){
        val source="English\r\n日本語。\n한국어"
        val result=NexusTranslationParagraphs.translate(source,{true}){"Translated"}
        assertEquals("English\r\nTranslated\nTranslated",result)
    }
}
