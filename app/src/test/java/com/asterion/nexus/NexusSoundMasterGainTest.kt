package com.asterion.nexus

import java.io.ByteArrayOutputStream
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NexusSoundMasterGainTest {
    @get:Rule val folder=TemporaryFolder()
    @Test fun actualOverlappingOriginalStemsAreMasteredWithoutFlatteningOrChangingClock(){
        val frames=4608;val rate=16000
        val a=E04Sound("E05",UUID.randomUUID().toString(),"output-0.wav","a".repeat(64),44L+3L*frames,
            UUID.randomUUID().toString(),"b".repeat(64),"c".repeat(64),rate,1,frames)
        val z=a.copy(profile="E06",result=UUID.randomUUID().toString(),sha="d".repeat(64))
        fun wave(value:(Int)->Int)=folder.newFile().also{file->file.outputStream().use{out->
            out.write(NexusArrangement.header(frames,rate,1))
            repeat(frames){i->val x=value(i);out.write(byteArrayOf(x.toByte(),(x shr 8).toByte(),(x shr 16).toByte()))}
        }}
        // Generic numeric sound; different values on each side of the mixer's
        // internal block boundary catch a restarted mastering state.
        val one=wave{if(it<1024)2_097_152 else 6_291_456}
        val two=wave{if(it<2048)2_097_152 else 4_194_304}
        val originalOne=one.readBytes();val originalTwo=two.readBytes()
        val m=E04Cue.Placement(E04Cue(a,0,gain=1.0),0,frames.toLong())
        val v=E04Cue.Placement(E04Cue(z,0,gain=1.0),0,frames.toLong())
        val rows=listOf(m,v);val files=mapOf(a to one,z to two)
        assertThrows(IllegalArgumentException::class.java){
            NexusAnimationSound.render24(rows,files,rate,frames.toLong(),{}){_,_->}
        }
        val peak=NexusAnimationSound.peak24(rows,files,rate,frames.toLong(),{},false,false)
        assertEquals(1.25,peak,0.0)
        val trim=NexusSoundMasterGain.gain(peak);assertEquals(0.8,trim,1e-14)
        val out=ByteArrayOutputStream()
        NexusAnimationSound.renderMaster24(rows,files,rate,frames.toLong(),{},false,false,trim){data,n->out.write(data,0,n)}
        val bytes=out.toByteArray()
        assertEquals(frames*6,bytes.size)
        fun sample(i:Int):Int{val p=i*6;return (bytes[p].toInt() and 255) or ((bytes[p+1].toInt() and 255) shl 8) or (bytes[p+2].toInt() shl 16)}
        assertEquals(3_355_443,sample(12));assertEquals(6_710_886,sample(1200))
        assertEquals(8_388_607,sample(4095));assertEquals(sample(4095),sample(4096))
        assertArrayEquals(originalOne,one.readBytes());assertArrayEquals(originalTwo,two.readBytes())
    }
    @Test fun noMasterTrimForAlreadyBoundedMix(){
        assertFalse(NexusSoundMasterGain.surveyRequired(listOf(0.4,0.6),false))
        assertTrue(NexusSoundMasterGain.surveyRequired(listOf(0.4,0.6),true))
        assertTrue(NexusSoundMasterGain.surveyRequired(listOf(0.7,0.6),false))
        assertEquals(1.0,NexusSoundMasterGain.gain(0.92),0.0)
    }
}
