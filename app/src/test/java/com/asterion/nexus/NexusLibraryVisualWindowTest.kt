package com.asterion.nexus

import com.asterion.nexus.NexusVisualStill.Purpose
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

class NexusLibraryVisualWindowTest {
    private fun chunk(type:String,content:ByteArray):ByteArray{
        val tagged=type.toByteArray(Charsets.US_ASCII)+content
        return ByteBuffer.allocate(content.size+12).putInt(content.size).put(tagged)
            .putInt(CRC32().also{it.update(tagged)}.value.toInt()).array()
    }

    private fun png(width:Int,height:Int):ByteArray{
        val pixels=ByteArrayOutputStream()
        DeflaterOutputStream(pixels).use{zip->
            for(y in 0 until height){
                zip.write(0)
                val row=ByteArray(width*4)
                for(x in 0 until width){
                    row[x*4]=(x+3*y).toByte()
                    row[x*4+1]=(x/11+y).toByte()
                    row[x*4+2]=(x*7+y*13).toByte()
                    row[x*4+3]=255.toByte()
                }
                zip.write(row)
            }
        }
        val header=ByteArrayOutputStream().also{out->DataOutputStream(out).use{
            it.writeInt(width);it.writeInt(height)
            it.write(byteArrayOf(8,6,0,0,0))
        }}.toByteArray()
        return ByteBuffer.allocate(8).putLong(0x89504e470d0a1a0aUL.toLong()).array()+
            chunk("IHDR",header)+chunk("IDAT",pixels.toByteArray())+chunk("IEND",byteArrayOf())
    }

    private fun sha(bytes:ByteArray)=NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun fingerprint(image:ByteArray,purpose:Purpose,declared:Long=image.size.toLong(),check:()->Unit={}):String =
        NexusVisualStill.fingerprint(declared,purpose,check){start,out,offset,requested->
            val from=start.toInt()
            val n=minOf(93,requested,image.size-from).coerceAtLeast(0)
            image.copyInto(out,offset,from,from+n)
            n
        }

    @Test fun exactExistingApprovalCanReadSmallOrNarrowPngAtNativePixelExtent(){
        for((width,height) in listOf(8 to 8,8192 to 11,9 to 1200,16 to 16)){
            val original=png(width,height)
            assertEquals(sha(original),fingerprint(original,Purpose.LIBRARY_COMPONENT))
            val tiles=NexusLibraryLearningExecution.tiles(width,height,16)
            assertTrue(tiles.all{(left,top,right,bottom)->
                right-left==8&&bottom-top==8&&left>=0&&top>=0&&right<=width&&bottom<=height
            })
            if(width>1000)assertTrue(tiles.maxOf{it.first()}-tiles.minOf{it.first()}>width/2)
        }
    }

    @Test fun legacyGuidedAndHeldOutRulesDoNotBecomeLibraryRules(){
        val exact=png(12,9)
        assertThrows(NexusVisualLesson.Problem::class.java){ fingerprint(exact,Purpose.PICTURE) }
        assertThrows(NexusVisualLesson.Problem::class.java){ fingerprint(exact,Purpose.RESERVE) }
        assertThrows(NexusVisualLesson.Problem::class.java){ fingerprint(png(7,450),Purpose.LIBRARY_COMPONENT) }
        assertThrows(NexusVisualLesson.Problem::class.java){ fingerprint(png(450,7),Purpose.LIBRARY_COMPONENT) }
        assertEquals(sha(exact),fingerprint(exact,Purpose.RECHECK))
    }

    @Test fun libraryStillReadRejectsCorruptAnimatedAndIncompleteOriginals(){
        val exact=png(9,12)
        val prefix=exact.copyOf(exact.size-12)
        val anim=prefix+chunk("acTL",ByteBuffer.allocate(8).putInt(2).putInt(0).array())+exact.takeLast(12).toByteArray()
        for(bad in listOf(anim,exact+byteArrayOf(1),exact.copyOf(exact.size-1),
            exact.copyOf().also{it[45]=(it[45].toInt() xor 1).toByte()}, "not an original".toByteArray())){
            assertThrows(NexusVisualLesson.Problem::class.java){ fingerprint(bad,Purpose.LIBRARY_COMPONENT) }
        }
        assertThrows(NexusVisualLesson.Problem::class.java){
            fingerprint(exact+byteArrayOf(1),Purpose.LIBRARY_COMPONENT,exact.size.toLong())
        }
        var checks=0
        assertThrows(InterruptedIOException::class.java){
            fingerprint(exact,Purpose.LIBRARY_COMPONENT){if(++checks>2)throw InterruptedIOException("stopped")}
        }
    }
}
