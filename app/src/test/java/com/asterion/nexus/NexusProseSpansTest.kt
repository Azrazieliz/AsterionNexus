package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusProseSpansTest {
    @Test fun sentenceAndTokenCutsKeepLongestApprovedMatchWhole(){
        val source="彼は遠坂凛と約束した。\r\n\t星！の子を待つ。"
        val terms=mapOf("遠坂凛" to "Rin Tohsaka","凛" to "Rin","星！の子" to "Star Child")
        val seen=mutableListOf<String>()
        val output=NexusProseSpans.translate(source,terms,{it.length<=4},{false}){
            assertTrue(it.length<=4)
            seen.add(it)
            "Test"
        }
        assertTrue(seen.any{it.contains("遠坂凛")})
        assertTrue(seen.any{it.contains("星！の子")})
        assertTrue(output.contains("\r\n\t"))
        assertEquals(source.filter(Char::isLetter),seen.joinToString("").filter(Char::isLetter))
    }

    @Test fun exactOwnerTermMayExceedDecoderBudgetButCannotConsumeItsNeighbours(){
        val source="前𠮷野家後"
        val terms=mapOf("𠮷野家" to "Yoshinoya")
        val result=NexusProseSpans.translate(source,terms,{it.length<=2},{false}){
            terms[it] ?: when(it){
                "前"->"Before"
                "後"->"After"
                else->error("Split term or oversized input: "+it)
            }
        }
        assertEquals("Before Yoshinoya After",result)
        assertTrue(runCatching{NexusProseSpans.translate(source,terms,{true},{true}){it}}
            .exceptionOrNull() is InterruptedException)
    }

    @Test fun textBlockLookaheadDoesNotOwnOrHashTheNextNamesBytes(){
        val prefix="語".repeat(21844)
        val name="遠坂凛"
        val source=prefix+name+"。𠮷".repeat(900)
        val bytes=source.toByteArray()
        val out=mutableListOf<NexusTextBlocks.Block>()
        NexusTextBlocks.scan(bytes.inputStream(),bytes.size.toLong(),NexusLorePolicy.digest(source),
            {false},mapOf(name to "Rin Tohsaka")){out.add(it)}
        val parts=out.map { NexusTextBlocks.read(bytes.inputStream(),it){false} }
        assertEquals(prefix,parts.first())
        assertTrue(parts[1].startsWith(name))
        assertEquals(source,parts.joinToString(""))
        assertTrue(out.zipWithNext().all { (a,b)->a.end==b.start && a.endChar==b.startChar })
    }
}
