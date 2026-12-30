package com.asterion.nexus

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.*
import org.junit.Test

class NexusApngEditionEvidenceTest {
    private fun fixture(split:Boolean,delay:Int=1,second:Int=7,plays:Int=0,poster:Boolean=false):ByteArray {
        var seq=0
        val bytes=ByteArrayOutputStream()
        val out=DataOutputStream(bytes)
        fun chunk(name:String,payload:ByteArray){
            val tag=name.toByteArray();val crc=CRC32();crc.update(tag);crc.update(payload)
            out.writeInt(payload.size);out.write(tag);out.write(payload);out.writeInt(crc.value.toInt())
        }
        fun int(n:Int)=ByteBuffer.allocate(4).putInt(n).array()
        fun frame(v:Int):ByteArray=ByteArrayOutputStream().also{stream->
            DeflaterOutputStream(stream).use{it.write(byteArrayOf(0,v.toByte(),3,4,(-1).toByte()))}
        }.toByteArray()
        fun data(name:String,raw:ByteArray){
            val pieces=if(split)raw.asList().chunked(3).map{it.toByteArray()}else listOf(raw)
            for(part in pieces)chunk(name,if(name=="fdAT")int(seq++)+part else part)
        }
        fun control(d:Int)=chunk("fcTL",ByteBuffer.allocate(26).putInt(seq++).putInt(1).putInt(1)
            .putInt(0).putInt(0).putShort(d.toShort()).putShort(100).put(0).put(0).array())
        out.write(byteArrayOf(-119,80,78,71,13,10,26,10))
        chunk("IHDR",ByteBuffer.allocate(13).putInt(1).putInt(1).put(8).put(6).put(0).put(0).put(0).array())
        chunk("acTL",int(2)+int(plays));chunk("tEXt","Title\u0000Example".toByteArray())
        if(poster)data("IDAT",frame(9))
        control(delay);data(if(poster)"fdAT" else "IDAT",frame(1))
        control(2);data("fdAT",frame(second));chunk("IEND",byteArrayOf())
        return bytes.toByteArray()
    }
    private fun compare(a:ByteArray,b:ByteArray):NexusApngEditionEvidence.Proof?{
        val old=File.createTempFile("apng-","-old");val next=File.createTempFile("apng-","-next")
        try{old.writeBytes(a);next.writeBytes(b);return NexusApngEditionEvidence.improvement(old,next){false}}
        finally{old.delete();next.delete()}
    }
    @Test fun exactFrameStreamsAndPoster(){for(poster in listOf(false,true)){
        val v=compare(fixture(true,poster=poster),fixture(false,poster=poster))
        assertNotNull(v);assertEquals(2L,v!!.frames);assertEquals(1,v.width)
    }}
    @Test fun changedTimingPixelsLoopAndTrailerHeld(){
        val prior=fixture(true)
        assertNull(compare(prior,fixture(false,delay=3)));assertNull(compare(prior,fixture(false,second=5)))
        assertNull(compare(prior,fixture(false,plays=1)));assertNull(compare(prior,fixture(false)+byteArrayOf(0)))
        val damaged=fixture(false);damaged[damaged.lastIndex-1]=(-1).toByte();assertNull(compare(prior,damaged))
    }
}
