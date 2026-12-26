package com.asterion.nexus

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NexusAnimationSoundTest {
    @get:Rule val folder=TemporaryFolder()
    private val source=E04Sound("E05",UUID.randomUUID().toString(),"output-0.wav","a".repeat(64),56L,
        UUID.randomUUID().toString(),"b".repeat(64),"c".repeat(64),24000,1,4)
    @Test fun explicitTrimAndExtensionUseTheSameNonIntegralClockAsTheMix(){
        val original=source.copy(samples=82631,bytes=44L+3L*82631)
        val cue=E04Cue(original,frame=37,start=1033)
        for(fps in listOf(23,24,29,60,119)){
            val needed=Math.toIntExact(cue.neededFrames(fps,48000))
            val limit=cue.fittingEnd(needed-1,fps,48000)
            assertTrue(limit in (cue.start+1) until cue.end)
            cue.copy(end=limit).place(needed-1,fps,48000)
            assertThrows(IllegalArgumentException::class.java){cue.copy(end=limit+1).place(needed-1,fps,48000)}
            cue.place(needed,fps,48000)
            assertEquals(cue.end,cue.fittingEnd(needed,fps,48000))
            assertEquals(original.samples,cue.end)
        }
    }
    private fun mix(cue:E04Cue):ByteBuffer{
        val wav=folder.newFile()
        wav.writeBytes(NexusArrangement.header(4,24000,1)+byteArrayOf(0,0,0, 0,0,64, 0,0,0, 0,0,-64))
        val out=ByteArrayOutputStream()
        val placement=cue.place(3,29,48000)
        val hash=NexusAnimationSound.render(listOf(placement),mapOf(source to wav),48000,
            E04Cue.tick(3,29,48000),{}){bytes,n->out.write(bytes,0,n)}
        assertEquals(hash,NexusAnimationSequence.sha(out.toByteArray()))
        return ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
    }
    @Test fun hybridMasterUsesActualVoiceSamplesWithoutAlteringTheVoiceStem(){
        val n=48_000;val music=source.copy(rate=48_000,samples=n,bytes=44L+3L*n)
        val voice=music.copy(profile="E06",result=UUID.randomUUID().toString(),sha="d".repeat(64))
        fun wave(value:(Int)->Int)=folder.newFile().also{file->file.outputStream().use{out->
            out.write(NexusArrangement.header(n,48_000,1));repeat(n){i->val sample=value(i);out.write(byteArrayOf(sample.toByte(),(sample shr 8).toByte(),(sample shr 16).toByte()))}
        }}
        val a=wave{1_048_576};val z=wave{if(it in 12_000 until 36_000)2_097_152 else 0}
        val m=E04Cue.Placement(E04Cue(music,0,gain=1.0),0,n.toLong());val v=E04Cue.Placement(E04Cue(voice,0,gain=1.0),0,n.toLong())
        val files=mapOf(music to a,voice to z)
        fun render(rows:List<E04Cue.Placement>,space:Boolean):ByteArray{
            val out=ByteArrayOutputStream();NexusAnimationSound.render24(rows,files,48_000,n.toLong(),{},space){data,count->out.write(data,0,count)};return out.toByteArray()
        }
        fun frame(bytes:ByteArray,i:Int):Int{val at=i*6;return (bytes[at].toInt() and 255) or ((bytes[at+1].toInt() and 255) shl 8) or (bytes[at+2].toInt() shl 16)}
        val original=render(listOf(m,v),false);val balanced=render(listOf(m,v),true)
        assertEquals(frame(original,5000),frame(balanced,5000));assertTrue(frame(balanced,30_000) in 2_097_153 until frame(original,30_000))
        assertArrayEquals(render(listOf(v),false),render(listOf(v),true))
        assertEquals(44L+3L*n,a.length());assertEquals(44L+3L*n,z.length())
    }
    @Test fun nonIntegralFrameClockHasNoAccumulatedDrift(){
        assertEquals(2_068_966L,E04Cue.tick(1250,29,48000))
        val cue=E04Cue(source,frame=1,gain=1.0)
        val first=cue.place(3,29,48000).first.toInt()
        assertEquals(1656,first)
        val bytes=mix(cue)
        for((i,expected) in listOf(0,8192,16384,8192,0,-8192,-16384,-16384).withIndex()){
            assertEquals(expected,bytes.getShort((first+i)*4).toInt())
            assertEquals(expected,bytes.getShort((first+i)*4+2).toInt())
        }
        assertEquals(0,bytes.getInt((first+8)*4))
        assertEquals(0,bytes.getInt((first-1)*4))
    }
    @Test fun authoredFadesReachExactRenderedEdgesAfterResampling(){
        val cue=E04Cue(source,frame=1,gain=1.0,fadeIn=2,fadeOut=2)
        val position=cue.place(3,29,48000)
        assertEquals(position.first+4,position.fadeInEnd)
        assertEquals(position.fadeInEnd,position.fadeOutStart)
        assertEquals(0.0,position.envelope(position.first),0.0)
        assertEquals(0.0,position.envelope(position.until-1),0.0)
        val data=mix(cue)
        assertEquals(10923,data.getShort((position.first.toInt()+2)*4).toInt())
        assertEquals(0,data.getShort((position.until.toInt()-1)*4).toInt())
        assertEquals(cue,E04Cue.read(cue.json()))
        assertFalse(cue.copy(fadeIn=0,fadeOut=0).json().has("fadeInSamples"))
        assertThrows(IllegalArgumentException::class.java){cue.copy(fadeIn=3).place(3,29,48000)}
        assertThrows(IllegalArgumentException::class.java){cue.copy(fadeIn=1).place(3,29,48000)}
    }
    @Test fun cueEnergyUsesTheExactFadedQuantizedSamplesAcrossCuts(){
        val cue=E04Cue(source,frame=1,gain=1.0,fadeIn=2,fadeOut=2)
        val placement=cue.place(3,29,48000)
        val wav=folder.newFile()
        wav.writeBytes(NexusArrangement.header(4,24000,1)+byteArrayOf(0,0,0, 0,0,64, 0,0,0, 0,0,-64))
        val movie=mix(cue)
        var sum=0L
        while(movie.hasRemaining()){val x=movie.short.toLong();sum+=x*x}
        assertTrue(sum>0L)
        val full=E04Pulse.power(placement,wav,0,3,29,48000){}
        assertArrayEquals(longArrayOf(0,sum,0),full)
        val tail=E04Pulse.power(placement,wav,1,2,29,48000){}
        assertArrayEquals(full.copyOfRange(1,3),tail)
        val linked=E04Pulse(cue.id,"hinge",-30)
        assertFalse(linked.overlap(placement,0,1,29,48000))
        assertTrue(linked.overlap(placement,1,1,29,48000))
        assertEquals(linked,E04Pulse.read(linked.json()))
        assertThrows(IllegalArgumentException::class.java){linked.copy(reference=0)}
        assertThrows(IllegalArgumentException::class.java){linked.copy(channel="opacity")}
    }
    @Test fun intervalConsentAndEditionAreNotInherited(){
        val cue=E04Cue(source,frame=1)
        val take=E04Take("one",name="A",shots=listOf(E04Shot(instruction="Turn")),cues=listOf(cue))
        val pin=NexusPrivateReviewSource.Binding("integrated","1".repeat(64),source.namespace,"E04","2".repeat(64),"1".repeat(64),201)
        val grant=NexusDirectorReview.gate(pin,take)
        assertNotNull(grant)
        assertEquals(take,E04Take.read(take.json()))
        assertNotEquals(grant,NexusDirectorReview.gate(pin,take.copy(cues=listOf(cue.copy(frame=2)))))
        assertNotEquals(grant,NexusDirectorReview.gate(pin.copy(revision="3".repeat(64)),take))
        assertThrows(IllegalArgumentException::class.java){cue.copy(end=7).place(4,24,48000)}
        assertThrows(IllegalArgumentException::class.java){cue.copy(frame=4).place(4,24,48000)}
        assertThrows(IllegalArgumentException::class.java){cue.copy(role="dialogue").place(4,24,48000)}
        assertThrows(IllegalArgumentException::class.java){source.copy(profile="E04")}
    }
}
