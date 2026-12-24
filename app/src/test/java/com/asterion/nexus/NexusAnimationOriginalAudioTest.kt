package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NexusAnimationOriginalAudioTest {
    @Test fun exactExistingPcm16SamplesAreExpandedWithoutInventingSamples(){
        val file=File.createTempFile("e04-audio-test-",".pcm")
        try{val raw=ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putShort(Short.MIN_VALUE).putShort(-1).putShort(0).putShort(Short.MAX_VALUE);raw.flip()
            RandomAccessFile(file,"rw").use{out->assertEquals(2,NexusAnimationOriginalAudio.append24(out,raw,16,2,{}))}
            assertArrayEquals(byteArrayOf(0,0,-128,0,-1,-1,0,0,0,0,-1,127),file.readBytes())
        }finally{file.delete()}
    }
    @Test fun actualPcm24IsByteForByteRetained(){
        val file=File.createTempFile("e04-audio-test-",".pcm");val bytes=byteArrayOf(3,5,-11,-1,-1,127)
        try{RandomAccessFile(file,"rw").use{out->assertEquals(2,NexusAnimationOriginalAudio.append24(out,ByteBuffer.wrap(bytes),24,1,{}))};assertArrayEquals(bytes,file.readBytes())}finally{file.delete()}
    }
}
