package com.asterion.nexus

import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class NexusE04RetainedPicturesTest {
    /** Read this codec's actual unfiltered RGBA rows without a Desktop JDK API. */
    private fun readExportedPng(bytes:ByteArray,width:Int,height:Int):ByteArray {
        val input=java.io.DataInputStream(bytes.inputStream())
        assertArrayEquals(byteArrayOf(-119,80,78,71,13,10,26,10),ByteArray(8).also(input::readFully))
        assertEquals(13,input.readInt())
        assertEquals(0x49484452,input.readInt()) // IHDR
        assertEquals(width,input.readInt())
        assertEquals(height,input.readInt())
        assertArrayEquals(byteArrayOf(8,6,0,0,0),ByteArray(5).also(input::readFully))
        input.readInt() // IHDR CRC, independently checked by the retained reader.
        val count=input.readInt()
        assertTrue(count>0&&count<=input.available()-20)
        assertEquals(0x49444154,input.readInt()) // IDAT
        val compressed=ByteArray(count).also(input::readFully)
        input.readInt() // IDAT CRC.
        assertEquals(0,input.readInt())
        assertEquals(0x49454e44,input.readInt()) // IEND
        input.readInt()
        assertEquals(-1,input.read())
        val result=ByteArray(width*height*4)
        java.io.DataInputStream(java.util.zip.InflaterInputStream(compressed.inputStream())).use{rows->
            for(y in 0 until height){
                assertEquals(0,rows.read())
                rows.readFully(result,y*width*4,width*4)
            }
            assertEquals(-1,rows.read())
        }
        return result
    }

    @Test fun nonIntegralFramePeriodKeepsEveryRationalEndpoint(){
        val clock=NexusE04RetainedPictures(4,4,50,24,{byteArrayOf(1)},{},{})
        assertArrayEquals(longArrayOf(0,41667,83333,125000,2041667),
            listOf(0L,1L,2L,3L,49L).map(clock::at).toLongArray())
        assertEquals(2083333L,clock.durationUs)
        assertTrue(runCatching{clock.at(50)}.exceptionOrNull() is IOException)
    }

    @Test fun actualRetainedApngProvidesOnePngPerFrameAndExactEnd(){
        val codec=NexusAnimationFrames(3,2,3,24)
        val pictures=List(3){n->ByteArray(codec.stride){i->if(i%4==3)-1 else (n*70+i).toByte()}}
        val file=File.createTempFile("retained-e04-", ".apng")
        try{
            val proof=codec.write(file){w->pictures.forEach(w::frame)}
            codec.open(file,proof).use{reader->
                var complete=false
                var rechecks=0
                val source=NexusE04RetainedPictures(codec.w,codec.h,codec.count,codec.fps,{
                    var png:ByteArray?=null
                    reader.next{png=it}
                    checkNotNull(png)
                },{
                    reader.finish()
                    complete=true
                },{rechecks++})
                assertTrue(runCatching{source.nextPng(1)}.isFailure)
                assertTrue(runCatching{source.finishPictures()}.isFailure)
                for(i in 0L..2L){
                    val png=source.nextPng(i)
                    assertArrayEquals(pictures[i.toInt()],readExportedPng(png,3,2))
                }
                source.finishPictures()
                assertTrue(complete)
                assertEquals(125000L,source.durationUs)
                source.verifyUnchanged()
                assertEquals(1,rechecks)
                assertTrue(runCatching{source.nextPng(3)}.isFailure)
            }
        }finally{file.delete()}
    }

    @Test fun mismatchedOrderedPictureProofNeverCompletesTheSource(){
        val codec=NexusAnimationFrames(2,2,1,25)
        val file=File.createTempFile("retained-e04-", ".apng")
        try{
            codec.write(file){it.frame(ByteArray(codec.stride){42})}
            codec.open(file,ByteArray(32)).use{reader->
                val source=NexusE04RetainedPictures(codec.w,codec.h,1,25,{
                    var png:ByteArray?=null
                    reader.next{png=it}
                    checkNotNull(png)
                },reader::finish,{})
                source.nextPng(0)
                assertTrue(runCatching{source.finishPictures()}.isFailure)
                assertTrue(runCatching{source.verifyUnchanged()}.isFailure)
            }
        }finally{file.delete()}
    }
}
