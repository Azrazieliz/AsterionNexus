package com.asterion.nexus

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class NexusAudioStudioTimingTest {
    @Test fun durationClockUsesActualRateAndRoundsOnlyAtSampleBoundary(){
        assertEquals(48_000L,NexusAudioStudioTiming.targetFrames(1_000_000L,48_000))
        assertEquals(22_050L,NexusAudioStudioTiming.targetFrames(500_000L,44_100))
        assertEquals(1L,NexusAudioStudioTiming.targetFrames(21L,48_000))
    }
    @Test fun boundedPhaseMatchedFitWriteCompleteClockAndRealSamples(){
        val source=File.createTempFile("audio-clock-source",".wav")
        val output=File.createTempFile("audio-clock-result",".wav")
        val rate=8000;val frames=3200;val channels=1
        try{
            RandomAccessFile(source,"rw").use{wave->
                wave.write(NexusArrangement.header(frames,rate,channels))
                for(i in 0 until frames){
                    val v=(sin(i*2*PI*173/rate)*2_000_000).roundToInt()
                    wave.write(v);wave.write(v shr 8);wave.write(v shr 16)
                }
            }
            for(target in listOf(1601L,4567L)){
                RandomAccessFile(source,"r").use{inWave->RandomAccessFile(output,"rw").use{outWave->
                    NexusAudioStudioTiming.render(inWave,outWave,frames.toLong(),target,rate,channels){}
                    NexusSoundWaveContainer.verify(outWave,target,channels,1,NexusArrangement.header(target.toInt(),rate,channels))
                    assertEquals(NexusSoundWaveContainer.alignedBytes(target,channels),outWave.length())
                    outWave.seek(44)
                    val b=ByteArray((target*3).toInt());outWave.readFully(b)
                    assertTrue(b.any{it!=0.toByte()});assertTrue(b.takeLast(120).any{it!=0.toByte()})
                }}
            }
        }finally{source.delete();output.delete()}
    }
}
