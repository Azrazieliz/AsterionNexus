package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusOriginalNoveltyTest {
    @Test fun permitsChunkedUnicodeAndSubstantiallyRecycledLiteralDetection(){
        val text=(0 until 500).joinToString(" "){ "token$it" }
        val original=NexusOriginalNovelty.signature(text)
        val chunked=NexusOriginalNovelty.Sketch()
        text.chunked(13).forEach(chunked::consume)
        assertEquals(original,chunked.finish())
        val changed=text.replace("token250","changed")
        assertTrue(NexusOriginalNovelty.substantiallyRepeated(original,NexusOriginalNovelty.signature(changed)))
        val independent=(0 until 500).joinToString(" "){ "other$it" }
        assertFalse(NexusOriginalNovelty.substantiallyRepeated(original,NexusOriginalNovelty.signature(independent)))
        assertNull(NexusOriginalNovelty.overlap(NexusOriginalNovelty.signature("a familiar short phrase"),original))
    }
}
