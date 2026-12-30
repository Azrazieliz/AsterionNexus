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
    @Test fun unspacedOriginalScriptStillRetainsSubstantialRepetitionEvidence(){
        val text=(0 until 96).joinToString(""){i->String(Character.toChars(0x4e00+i))}
        val changed=text.take(86)+"新しい結末"
        assertTrue(NexusOriginalNovelty.substantiallyRepeated(NexusOriginalNovelty.signature(text),NexusOriginalNovelty.signature(changed)))
        val different=(0 until 96).joinToString(""){i->String(Character.toChars(0x5200+i))}
        assertFalse(NexusOriginalNovelty.substantiallyRepeated(NexusOriginalNovelty.signature(text),NexusOriginalNovelty.signature(different)))
    }
}
