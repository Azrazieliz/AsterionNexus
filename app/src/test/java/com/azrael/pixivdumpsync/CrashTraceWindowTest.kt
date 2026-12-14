package com.azrael.pixivdumpsync

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.Reader
import java.io.PrintWriter

class CrashTraceWindowTest {
    @Test fun readingStopsAtTheActualRequestedExtent() {
        var supplied=0
        val platformTrace=object:Reader(){
            override fun read(out:CharArray,off:Int,len:Int):Int{
                supplied+=len
                require(supplied<=12519)
                out.fill('a',off,off+len)
                return len
            }
            override fun close()=Unit
        }
        assertEquals(12519,CrashTraceWindow.read(platformTrace,12519).length)
        assertEquals(12519,supplied)
    }

    @Test fun writerCannotAccumulateAnUnboundedExceptionString() {
        val buffer=CrashTraceWindow.Capture(11)
        val writer=PrintWriter(buffer)
        writer.print("native path")
        repeat(80){writer.print("another stack frame")}
        assertEquals("native path",buffer.toString())
    }
}
