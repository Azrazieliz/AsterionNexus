package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files

class NexusGifEditionEvidenceTest {
    private fun encoded(codes:List<Pair<Int,Int>>):ByteArray {
        var value=0;var bits=0;val out=ByteArrayOutputStream()
        for((code,width) in codes){
            value=value or (code shl bits);bits+=width
            while(bits>=8){out.write(value and 255);value=value ushr 8;bits-=8}
        }
        if(bits>0)out.write(value)
        return out.toByteArray()
    }
    private fun gif(old:Boolean,delay:Int=13,disposal:Int=1,loop:Int=2,palette:Int=255,other:Boolean=false):ByteArray {
        val out=ByteArrayOutputStream()
        fun bytes(vararg v:Int){for(n in v)out.write(n)}
        out.write("GIF89a".toByteArray())
        bytes(4,0,1,0,128,0,0,0,0,0,palette,255,255)
        bytes(0x21,0xff,11);out.write("NETSCAPE2.0".toByteArray());bytes(3,1,loop,0,0)
        repeat(2){frame->
            bytes(0x21,0xf9,4,(disposal shl 2) or 1,delay+frame,0,0,0)
            bytes(0x2c,0,0,0,0,4,0,1,0,0,2)
            val a=if(other&&frame==1)1 else 0
            // Alternate valid LZW encodings for the same index sequences.
            // Compact stream crosses the 3→4 bit dictionary width boundary.
            val payload=if(old)encoded(listOf(4,0,4,1,4,0,4,1,5).map{it to 3})
                else encoded(listOf(4 to 3,a to 3,1 to 3,0 to 3,1 to 4,5 to 4))
            if(old)for(n in payload)bytes(1,n.toInt() and 255)
            else{bytes(payload.size);out.write(payload)}
            bytes(0)
        }
        bytes(0x3b)
        return out.toByteArray()
    }
    private fun <T> files(a:ByteArray,b:ByteArray,run:(java.io.File,java.io.File)->T):T {
        val dir=Files.createTempDirectory("gif-edition-test").toFile()
        try{
            val old=dir.resolve("prior.gif").apply{writeBytes(a)}
            val next=dir.resolve("next.gif").apply{writeBytes(b)}
            return run(old,next)
        }finally{dir.deleteRecursively()}
    }
    @Test fun exactAnimatedPixelsAndMetadataAllowOnlySmallerEncoding(){
        files(gif(true),gif(false)){old,next->
            val proof=NexusGifEditionEvidence.improvement(old,next){false}
            assertNotNull(proof);assertEquals(2L,proof!!.frames);assertEquals(27L,proof.delayCentiseconds)
            assertEquals(4,proof.width);assertEquals(1,proof.height)
            assertNull(NexusGifEditionEvidence.improvement(next,old){false})
        }
    }
    @Test fun distinctFramesTimingDisposalPaletteAndLoopNeverRetire(){
        for(candidate in listOf(gif(false,delay=12),gif(false,disposal=2),gif(false,loop=1),
            gif(false,palette=100),gif(false,other=true))){
            files(gif(true),candidate){old,next->assertNull(NexusGifEditionEvidence.improvement(old,next){false})}
        }
    }
    @Test fun malformedOrPartialAnimatedStreamDoesNotQualify(){
        files(gif(true),gif(false).dropLast(1).toByteArray()){old,next->
            assertThrows(Exception::class.java){NexusGifEditionEvidence.improvement(old,next){false}}
        }
    }
}
