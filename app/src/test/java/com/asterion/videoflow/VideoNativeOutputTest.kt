package com.asterion.videoflow

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class VideoNativeOutputTest {
    @Test fun exactM4vIsKeptEvenWhenALargerObsoleteMp4Exists(){
        val dir=Files.createTempDirectory("selected-native-video").toFile()
        try{
            File(dir,"old.mp4").writeBytes(ByteArray(4096))
            val current=File(dir,"actual.m4v").apply{writeBytes(ByteArray(512){(it%127).toByte()})}
            val receipt=File(dir,current.name+".receipt")
            NativeMediaReceipt.write(current,receipt)
            val chosen=VideoNativeOutput.capture(dir,current,receiptRequired=true)
            assertEquals(current,chosen.requireCurrent(dir))
            assertEquals(512L,chosen.bytes)
            assertEquals(receipt.readText().trim().substringAfter('|'),chosen.sha256)
            current.delete()
            assertTrue(runCatching{chosen.requireCurrent(dir)}.isFailure)
            assertTrue(File(dir,"old.mp4").isFile)
        }finally{dir.deleteRecursively()}
    }

    @Test fun nativeHttpHandoffNeedsItsOwnExactReceipt(){
        val dir=Files.createTempDirectory("native-receipt").toFile()
        try{
            val file=File(dir,"movie.webm").apply{writeBytes(ByteArray(513))}
            assertTrue(runCatching{VideoNativeOutput.capture(dir,file,receiptRequired=true)}.isFailure)
            File(dir,file.name+".receipt").writeText("512|"+ "a".repeat(64)+"\n")
            assertTrue(runCatching{VideoNativeOutput.capture(dir,file,receiptRequired=true)}.isFailure)
            val untrusted=File(dir,"child").apply{mkdir()}
            assertTrue(runCatching{VideoNativeOutput.capture(untrusted,file,receiptRequired=false)}.isFailure)
        }finally{dir.deleteRecursively()}
    }
}
