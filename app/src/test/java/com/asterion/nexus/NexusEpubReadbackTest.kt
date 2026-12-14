package com.asterion.nexus

import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import org.junit.Assert.*
import org.junit.Test

class NexusEpubReadbackTest {
    private val source="""<html lang="ja"><head><title>名前</title></head><body>
        <p id="one">雨<em>と</em>雪</p><img src="scene.png"/><ruby>本<rt>ほん</rt></ruby></body></html>"""
    private val draft="""<html lang="en"><head><title>Name</title></head><body>
        <p id="one">Rain<em>and</em>snow</p><img src="scene.png"/><ruby>Book<rt>ほん</rt></ruby></body></html>"""

    @Test fun translatedOrderIsDomOrderEvenInsideEmphasis(){
        val doc=Jsoup.parse(source,"",Parser.xmlParser())
        assertEquals(listOf("名前","雨","と","雪","本","ほん"),
            NexusEpubReadback.inReadingOrder(doc).map{it.getWholeText()}.filter{it.isNotBlank()})
        val words=java.util.ArrayDeque(listOf("Name","Rain","and","snow","Book"))
        val result=NexusEpubReadback.inspect(draft,{words.pollFirst()})
        assertEquals(4,result.matchedInBody)
        assertEquals(NexusEpubReadback.inspect(source).shape,result.shape)
    }

    @Test fun assetAndRubyChangesAreNotJustDifferentProse(){
        val before=NexusEpubReadback.inspect(source).shape
        assertNotEquals(before,NexusEpubReadback.inspect(draft.replace("scene.png","other.png")).shape)
        assertNotEquals(before,NexusEpubReadback.inspect(draft.replace("ほん","にち")).shape)
    }

    @Test fun aHeadingIsNotBodyEvidenceAndARepeatedApprovalNeedsTwoOccurrences(){
        val title=java.util.ArrayDeque(listOf("Name"))
        assertEquals(0,NexusEpubReadback.inspect(draft,{title.pollFirst()}).matchedInBody)
        val repeated=java.util.ArrayDeque(listOf("Rain","Rain"))
        assertTrue(runCatching { NexusEpubReadback.inspect(draft,{repeated.pollFirst()}) }.isFailure)
        val reversed=java.util.ArrayDeque(listOf("snow","Rain"))
        assertTrue(runCatching { NexusEpubReadback.inspect(draft,{reversed.pollFirst()}) }.isFailure)
    }
}
