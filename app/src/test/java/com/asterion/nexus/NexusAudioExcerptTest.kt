package com.asterion.nexus

import com.asterion.nexus.NexusAudioExcerpt.Kind
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.junit.Test

class NexusAudioExcerptTest {
    private fun wave(rate:Int,frames:Int,first:Int=0):ByteArray {
        val raw=ByteBuffer.allocate(44+4*frames).order(ByteOrder.LITTLE_ENDIAN)
        raw.put("RIFF".toByteArray()).putInt(raw.capacity()-8).put("WAVEfmt ".toByteArray()).putInt(16)
        raw.putShort(1).putShort(2).putInt(rate).putInt(rate*4).putShort(4).putShort(16)
        raw.put("data".toByteArray()).putInt(frames*4)
        repeat(frames){i->
            raw.putShort(((first+i)*17).toShort()).putShort((1-(first+i)*13).toShort())
        }
        return raw.array()
    }
    private fun digest(raw:ByteArray)=NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(raw))

    @Test fun exactSelectedInterleavedSamplesAcrossReadsAndWholeSourcePin(){
        val raw=wave(16000,20000)
        val interval=NexusAudioExcerpt.range(Kind.SOUND,"1000",true,"")
        val small=object:ByteArrayInputStream(raw){
            override fun read(b:ByteArray,off:Int,len:Int)=super.read(b,off,minOf(len,37))
        }
        val capture=NexusAudioExcerpt.select(small,interval)
        val expected=wave(16000,2048,16000)
        check(capture.wave().contentEquals(expected))
        check(capture.sha==digest(expected)&&capture.originalSha==digest(raw)&&capture.originalBytes==raw.size.toLong())
        check(interval.first==16000L&&interval.end==18048L&&capture.pcmPeak>0)
        val changed=raw.copyOf().apply{this[44]=1}
        val moved=NexusAudioExcerpt.select(changed.inputStream(),interval)
        check(moved.sha==capture.sha&&moved.originalSha!=capture.originalSha)
        check(runCatching{capture.verify(moved)}.isFailure)
    }

    @Test fun explicitSpeechLengthAndNoTailPaddingOrConversion(){
        val raw=wave(8000,2400)
        val speech=NexusAudioExcerpt.range(Kind.SPEECH,"2200",false,"200")
        check(NexusAudioExcerpt.select(raw.inputStream(),speech).wave().contentEquals(wave(8000,200,2200)))
        val sung=NexusAudioExcerpt.range(Kind.SINGING,"108",true,"")
        check(sung.first==864L&&sung.end==2400L)
        check(NexusAudioExcerpt.select(raw.inputStream(),sung).wave().contentEquals(wave(8000,1536,864)))
        check(runCatching{NexusAudioExcerpt.select(raw.inputStream(),sung.copy(first=865))}.isFailure)
        check(runCatching{NexusAudioExcerpt.select(wave(16000,2400).inputStream(),sung)}.isFailure)
        check(runCatching{NexusAudioExcerpt.select((raw+1.toByte()).inputStream(),sung)}.isFailure)
        check(runCatching{NexusAudioExcerpt.select(raw.copyOf(raw.size-1).inputStream(),sung)}.isFailure)
        check(runCatching{NexusAudioExcerpt.range(Kind.SPEECH,"0",false,"1537")}.isFailure)
        check(runCatching{NexusAudioExcerpt.range(Kind.SOUND,Long.MAX_VALUE.toString(),true,"")}.isFailure)
        check(runCatching{NexusAudioExcerpt.Range(Kind.SOUND,0L,2047)}.isFailure)
        check(runCatching{NexusAudioExcerpt.select(wave(16000,2048).inputStream(),NexusAudioExcerpt.Range(Kind.SOUND,0L,2048))}.isFailure)
    }
}
