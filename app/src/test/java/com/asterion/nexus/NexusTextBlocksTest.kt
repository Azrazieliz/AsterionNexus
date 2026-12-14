package com.asterion.nexus

import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test

class NexusTextBlocksTest {
    private fun blocks(text:String):List<NexusTextBlocks.Block>{
        val bytes=text.toByteArray()
        val out=mutableListOf<NexusTextBlocks.Block>()
        val count=NexusTextBlocks.scan(bytes.inputStream(),bytes.size.toLong(),NexusLorePolicy.digest(text),{false}){out.add(it)}
        assertEquals(count,out.last().after)
        assertEquals(0,out.first().first)
        assertEquals(0L,out.first().start)
        assertEquals(bytes.size.toLong(),out.last().end)
        assertEquals(text.length.toLong(),out.last().endChar)
        for((a,b)in out.zipWithNext()){
            assertEquals(a.after,b.first)
            assertEquals(a.end,b.start)
            assertEquals(a.endChar,b.startChar)
        }
        return out
    }
    @Test fun aLongLineDoesNotSplitUnicodeOrCrLf(){
        for(source in listOf("a".repeat(65535)+"🪷日本語\r\n끝\n","あ".repeat(21845)+"\r\n語\n")){
            val ranges=blocks(source)
            assertTrue(ranges.size>1)
            val chunks=ranges.map{NexusTextBlocks.read(source.byteInputStream(),it){false}}
            assertEquals(source,chunks.joinToString(""))
            assertFalse(chunks.first().endsWith('\r'))
        }
    }
    @Test fun wholeLinesRetainTheirOldOrdinalAndSeparators(){
        val source="\n\r\n韓国\n"+"例\n".repeat(200_002)
        val ranges=blocks(source)
        assertEquals(200_005,ranges.last().after)
        assertTrue(ranges.none{it.split})
        val last=ranges.last()
        val input=object:ByteArrayInputStream(source.toByteArray()){
            override fun skip(n:Long)=super.skip(minOf(n,75L))
        }
        val data=NexusTextBlocks.read(input,last){false}
        assertEquals(source.substring(last.startChar.toInt()),data)
    }
    @Test fun aChangedRangeOrIncompleteScanCannotBeUsed(){
        val text="漢字\r\n끝"
        val block=blocks(text).single()
        assertTrue(runCatching{NexusTextBlocks.read("漢語\r\n끝".byteInputStream(),block){false}}.isFailure)
        assertTrue(runCatching{NexusTextBlocks.read(text.byteInputStream(),block){true}}.exceptionOrNull() is InterruptedException)
        assertTrue(runCatching{NexusTextBlocks.scan(text.byteInputStream(),block.end,"0".repeat(64),{false}){}}.isFailure)
        assertTrue(runCatching{NexusTextBlocks.scan(byteArrayOf(0xe3.toByte()).inputStream(),1,"0".repeat(64),{false}){}}.isFailure)
    }
}
