package com.asterion.nexus

import java.io.ByteArrayInputStream
import java.io.InterruptedIOException
import org.junit.Assert.*
import org.junit.Test

class NexusReaderBooksTest {
    @Test fun exactBytesExposeEofOnlyAfterRecheckingAndSealing(){
        var commits=0
        val input=NexusReaderBooks.Bounded(ByteArrayInputStream(byteArrayOf(1,-1,3)),3,{},{}){commits++}
        assertEquals(1,input.read())
        val rest=ByteArray(2)
        assertEquals(2,input.read(rest))
        assertArrayEquals(byteArrayOf(-1,3),rest)
        assertEquals(0,commits)
        assertEquals(-1,input.read())
        assertEquals(-1,input.read(rest))
        assertEquals(1,commits)
    }
    @Test fun changedLengthDoesNotCommit(){
        for(expected in listOf(1L,3L)){
            var committed=false
            val input=NexusReaderBooks.Bounded(ByteArrayInputStream(byteArrayOf(1,2)),expected,{},{}){committed=true}
            assertTrue(runCatching{input.readBytes()}.isFailure)
            assertFalse(committed)
        }
    }
    @Test fun lossOfAuthorityInLastReadIsNotAValidEof(){
        var active=true
        var committed=false
        val source=object:ByteArrayInputStream(byteArrayOf(42)){
            override fun read(dst:ByteArray,off:Int,len:Int):Int{
                val read=super.read(dst,off,len)
                if(read<0)active=false
                return read
            }
        }
        val input=NexusReaderBooks.Bounded(source,1,{if(!active)throw InterruptedIOException()},{}){committed=true}
        assertEquals(42,input.read())
        assertTrue(runCatching{input.read()}.exceptionOrNull() is InterruptedIOException)
        assertFalse(committed)
    }
}
