package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusOriginalRangeTest {
    @Test fun fillsShortReadsAtExactOffsets(){
        val positions=mutableListOf<Long>()
        val starts=mutableListOf<Int>()
        var checks=0
        val count=NexusOriginalRange.readFully(100,9,16,{checks++}){start,length,offset->
            positions.add(offset);starts.add(start);minOf(length,4)
        }
        assertEquals(9,count)
        assertEquals(listOf(100L,104L,108L),positions)
        assertEquals(listOf(0,4,8),starts)
        assertEquals(4,checks)
    }
    @Test fun rejectsTruncationAndInvalidProgress(){
        for(n in listOf(0,-1,6)){
            val error=runCatching{NexusOriginalRange.readFully(0,5,5,{}){_,_,_->n}}.exceptionOrNull()
            assertTrue(error is NexusCorpusProtocol.Denied)
        }
    }
    @Test fun checksRevocationBeforeReturningBytes(){
        var checks=0
        val error=runCatching{
            NexusOriginalRange.readFully(0,5,5,{if(++checks==2)throw SecurityException("revoked")}){_,length,_->length}
        }.exceptionOrNull()
        assertTrue(error is SecurityException)
    }
    @Test fun rejectsOffsetOverflowBeforeRead(){
        val error=runCatching{
            NexusOriginalRange.readFully(Long.MAX_VALUE,2,2,{}){_,_,_->error("unexpected read")}
        }.exceptionOrNull()
        assertTrue(error is NexusCorpusProtocol.Denied)
    }
}
