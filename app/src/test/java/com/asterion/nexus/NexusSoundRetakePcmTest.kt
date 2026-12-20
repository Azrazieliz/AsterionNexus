package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class NexusSoundRetakePcmTest{
    @get:Rule val folder=TemporaryFolder()
    private val frames=28029 // exact 4-section 137 BPM clock at 16 kHz
    private val clock=NexusSoundRetakePcm(frames,16000,1)
    private val originalHeader=NexusArrangement.header(frames,16000,1)
    private val source=ByteArray(frames*3){i->(i*59+i/7).toByte()}
    private val replacement=byteArrayOf(21,54,-8)
    private val index=733*3
    private val start=44L+index
    private val end=start+3L
    private fun sha(bytes:ByteArray)=NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun witness(bytes:Long,extent:Long)=JSONObject().put("schema","nexus.sound-retake-prefix/1")
        .put("work","retake").put("bytes",bytes).put("extent",extent)

    @Test fun legacyOddRiffRetakeProducesValidNewContainerWithoutShiftingAnySamples(){
        val pcm=source.clone().apply{replacement.copyInto(this,index)}
        val before=folder.newFile().also{it.writeBytes(originalHeader+source)}
        val edited=folder.newFile()
        // The prior production splice copied the header and exact sample
        // tail from the base. This is a real one-byte RIFF misalignment.
        val oldSplice=folder.newFile().also{it.writeBytes(originalHeader+pcm)}
        assertEquals(1,oldSplice.length()%2)
        assertThrows(IllegalArgumentException::class.java){
            RandomAccessFile(oldSplice,"r").use{NexusSoundWaveContainer.verify(it,frames.toLong(),1,1,originalHeader)}
        }
        RandomAccessFile(edited,"rw").use{
            val cursor=clock.cursor(null,"retake",before.length(),0)
            clock.start(it,cursor){}
            it.write(pcm)
            clock.finish(it,cursor,{n->assertEquals(1,n)}){}
        }
        RandomAccessFile(before,"r").use{a->RandomAccessFile(edited,"r").use{b->
            clock.compare(a,b,null,1,start,end,sha(replacement)){}
        }}
        val bytes=edited.readBytes()
        assertEquals(clock.extent,bytes.size.toLong())
        assertArrayEquals(pcm,bytes.copyOfRange(44,bytes.lastIndex))
        assertEquals(0,bytes.last().toInt())
        val header=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(bytes.size-8,header.getInt(4))
        assertEquals(pcm.size,header.getInt(40))
        assertArrayEquals(originalHeader+source,before.readBytes())
        // Neither the corrected header nor a changed protected sample can
        // be counted as the requested local substitution.
        val originalWithPad=folder.newFile().also{it.writeBytes(clock.header+source+byteArrayOf(0))}
        for(candidate in listOf(originalWithPad,edited.also{
            val changed=bytes.clone();changed[44]=1;it.writeBytes(changed)
        }))RandomAccessFile(before,"r").use{a->RandomAccessFile(candidate,"r").use{b->
            assertThrows(IllegalArgumentException::class.java){clock.compare(a,b,null,1,start,end,sha(replacement)){}}
        }}
    }

    @Test fun anInterruptedLegacyCursorCanReopenOnlyTheTwoExactHeaders(){
        val partial=folder.newFile()
        val limit=44+12
        val before=(originalHeader+source).copyOf(limit)
        val old=witness(limit.toLong(),clock.pcmEnd)
        partial.writeBytes(before)
        RandomAccessFile(partial,"rw").use{out->
            val cursor=clock.cursor(old,"retake",clock.pcmEnd,out.length())
            assertTrue(cursor.legacy)
            var checks=0
            assertThrows(CancellationException::class.java){
                clock.start(out,cursor){if(++checks==2)throw CancellationException()}
            }
            assertArrayEquals(before,partial.readBytes())
            clock.start(out,cursor){}
            assertArrayEquals(clock.header+source.copyOf(12),partial.readBytes())
            clock.start(out,cursor){}
            assertEquals(44L,out.filePointer)
            assertThrows(IllegalArgumentException::class.java){clock.cursor(old,"wrong",clock.pcmEnd,out.length())}
            out.seek(4);out.write(71)
            assertThrows(IllegalArgumentException::class.java){clock.start(out,cursor){}}
        }
    }

    @Test fun aTerminalResumeDoesNotDuplicateOrAcceptAChangedPad(){
        val partial=folder.newFile().also{it.writeBytes(clock.header+source+byteArrayOf(0))}
        val done=witness(clock.extent,clock.extent)
        RandomAccessFile(partial,"rw").use{out->
            val cursor=clock.cursor(done,"retake",clock.pcmEnd,out.length())
            assertFalse(cursor.legacy)
            clock.start(out,cursor){}
            out.seek(clock.pcmEnd)
            clock.finish(out,cursor,{error("The structural byte is already present")}){}
            assertEquals(clock.extent,out.length())
            out.seek(clock.pcmEnd);out.writeByte(9);out.seek(clock.pcmEnd)
            assertThrows(IllegalArgumentException::class.java){clock.finish(out,cursor,{}){}}
        }
    }
}
