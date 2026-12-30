package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

class NexusWritingLibrarySamplesTest {
    @Test fun consecutiveWindowsResumeExactOriginalWithoutDuplicatingTargets(){
        val text="青い扉。The witness waited by the sea.\n".repeat(350)
        val file=File.createTempFile("e07-actual-original",".txt")
        try{
            file.writeText(text)
            RandomAccessFile(file,"r").use{work->
                val first=NexusWritingLibrarySamples.windows(work,0){}
                val second=NexusWritingLibrarySamples.windows(work,first.last().next){}
                assertEquals(first.last().next,second.first().offset)
                assertEquals(0L,first.first().offset);assertTrue(first.first().prefix.isEmpty())
                assertEquals(1,first.first().fields().getJSONObject("brief_tokens").getJSONArray("values").getInt(0))
                val legacy=NexusWritingLibrarySamples.windows(work,0,includeOpening=false){}
                assertEquals("青".toByteArray().size.toLong(),legacy.first().offset)
                for(w in first+second){assertArrayEquals(file.readBytes().copyOfRange(w.offset.toInt(),w.next.toInt()),w.target);assertTrue(String(w.target,Charsets.UTF_8).toByteArray().contentEquals(w.target))}
                val fields=first.first().fields();assertEquals(1024,fields.getJSONObject("brief_tokens").getJSONArray("values").length());assertEquals(256,fields.getJSONObject("targets").getJSONArray("values").length())
                assertEquals((first.first().target[0].toInt() and 255)+8,fields.getJSONObject("targets").getJSONArray("values").getInt(0))
            }
        }finally{file.delete()}
    }
    @Test fun singleScalarWorkActuallyHasOneOpeningTarget(){
        val file=File.createTempFile("e07-opening",".txt")
        try{
            for(text in listOf("a","雪","😀")){
                file.writeText(text)
                RandomAccessFile(file,"r").use{work->
                    val w=NexusWritingLibrarySamples.windows(work,0){}.single()
                    assertTrue(w.end);assertEquals(0L,w.offset);assertArrayEquals(text.toByteArray(),w.target)
                    assertEquals(2,w.fields().getJSONObject("targets").getJSONArray("values").getInt(w.target.size))
                    assertTrue(NexusWritingLibrarySamples.windows(work,0,includeOpening=false){}.isEmpty())
                }
            }
        }finally{file.delete()}
    }
}
