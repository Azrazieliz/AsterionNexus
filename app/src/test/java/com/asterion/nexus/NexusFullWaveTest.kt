package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class NexusFullWaveTest {
    private fun <T> wave(frames:Int,block:(Int,Int)->Int,read:(File)->T):T {
        val wav=File.createTempFile("nexus-audio-observation",".wav")
        return try{
            val b=ByteBuffer.allocate(44+frames*4).order(ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()).putInt(36+frames*4).put("WAVEfmt ".toByteArray()).putInt(16)
                .putShort(1).putShort(2).putInt(8000).putInt(32000).putShort(4).putShort(16)
                .put("data".toByteArray()).putInt(frames*4)
            for(i in 0 until frames)for(channel in 0..1)b.putShort(block(i,channel).toShort())
            wav.writeBytes(b.array())
            read(wav)
        }finally{wav.delete()}
    }
    @Test fun wholeWaveSeesTransientOutsideSampledPreviewAndCountsBothChannels(){
        wave(24000,{i,ch->if(i==0&&ch==1)-32768 else 0}){file->
            assertEquals(0f,NexusResultSamples.wave(file){}.peaks.max(),0f)
            val full=NexusResultSamples.fullWave(file,128,{})
            assertEquals(24000L,full.framesPerChannel)
            assertEquals(1L,full.fullScaleSamples)
            assertEquals(1f,full.wave.peaks.first(),0f)
            assertTrue(full.rms.first()>0f)
            assertEquals(0f,full.rms.last(),0f)
        }
    }
    @Test fun measuredToneDoesNotLetOppositeChannelsCancel(){
        wave(8000,{i,ch-> (sin(2*PI*1000*i/8000)*16000*(if(ch==0)1 else -1)).toInt()}){file->
            val result=NexusResultSamples.spectrum(file,500){}
            val band=result.tones.maxBy{it.dbfs}
            assertEquals(1000,band.hz)
            assertTrue(band.dbfs in -7.0..-5.0)
            assertTrue(result.fromMs<500&&result.untilMs>500)
        }
    }
}
