package com.asterion.nexus

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class NexusOriginalVoiceCorrectionTest {
    private fun wave(dir:File,name:String,values:List<Int>):File=File(dir,name).apply{
        outputStream().use{out->out.write(ByteArray(44));values.forEach{n->
            out.write(n and 255);out.write((n shr 8) and 255);out.write((n shr 16) and 255)
        }}
    }
    @Test fun actualPcmBoundaryAndSilenceOnlyImproveAgainstMeasuredAlternative(){
        val dir=java.nio.file.Files.createTempDirectory("voice-correction").toFile()
        try{
            val silent=NexusOriginalVoiceCorrection.measure(wave(dir,"silent",listOf(0,0)),44L,2L,1){}
            val clipped=NexusOriginalVoiceCorrection.measure(wave(dir,"clip",listOf(8388607,-8388608,0)),44L,3L,1){}
            val actual=NexusOriginalVoiceCorrection.measure(wave(dir,"actual",listOf(400000,-400000,0)),44L,3L,1){}
            assertEquals(0L,silent.nonzero);assertEquals(2L,clipped.clipped);assertEquals(0L,actual.clipped)
            assertTrue(NexusOriginalVoiceCorrection.improves(silent,actual))
            assertTrue(NexusOriginalVoiceCorrection.improves(clipped,actual))
            assertFalse(NexusOriginalVoiceCorrection.improves(clipped,silent))
            assertFalse(NexusOriginalVoiceCorrection.improves(actual,clipped))
            assertFalse(NexusOriginalVoiceCorrection.improves(silent,silent))
        }finally{dir.deleteRecursively()}
    }
}
