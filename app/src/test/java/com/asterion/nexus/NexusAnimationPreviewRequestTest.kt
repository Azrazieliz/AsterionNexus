package com.asterion.nexus

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class NexusAnimationPreviewRequestTest {
    @Test fun missingOrMutedSoundNeverSilentlyChangesNormalTakeOrCutPlayback(){
        val take=NexusAnimationPreviewRequest()
        val shot=NexusAnimationPreviewRequest(shot=1)
        val missing=IOException("Retained MOV unavailable")
        val muted=IllegalStateException("Audio is muted")
        for(request in listOf(take,shot)){
            assertSame(missing,runCatching{request.soundtrack(true){throw missing}}.exceptionOrNull())
            assertSame(muted,runCatching{request.soundtrack(true){throw muted}}.exceptionOrNull())
            assertEquals("verified exact movie",request.soundtrack(true){"verified exact movie"})
            assertNull(request.soundtrack(false){error("A silent take has no movie")})
        }
        assertFalse(take.mayCreditCut(3L))
        assertFalse(shot.mayCreditCut(0L))
        assertTrue(shot.mayCreditCut(3L))
    }

    @Test fun picturesOnlyDecodesEveryExactRetainedFrameWithoutMovingTheAudioGate(){
        val pictures=NexusAnimationPreviewRequest(picturesOnly=true)
        assertFalse(pictures.mayCreditCut(3L))
        assertTrue(runCatching{NexusAnimationPreviewRequest(shot=1,picturesOnly=true)}.isFailure)
        val file=File.createTempFile("nexus-e04-pictures-",".apng")
        try{
            val clock=NexusAnimationFrames(3,2,7,29)
            val frames=List(clock.count){n->ByteArray(clock.stride){i->(n*39+i*17).toByte()}}
            val ordered=clock.write(file){writer->frames.forEach(writer::frame)}
            val encoded=MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            assertNull(pictures.soundtrack(true){error("Explicit pictures only cannot read or start audio")})
            clock.open(file,ordered).use{reader->
                frames.forEach{assertArrayEquals(it,reader.next())}
                reader.finish()
            }
            assertArrayEquals(encoded,MessageDigest.getInstance("SHA-256").digest(file.readBytes()))
            val intervals=(0L..clock.count.toLong()).map{NexusAnimationPreviewPcm.milliseconds(it,clock.fps,it==7L)}
            assertEquals(listOf(0L,34L,68L,103L,137L,172L,206L,242L),intervals)
            val wrongProof=ordered.clone().also{it[0]=(it[0].toInt() xor 1).toByte()}
            assertTrue(runCatching{clock.readback(file,wrongProof){}}.isFailure)
        }finally{file.delete()}
    }
}
