package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NexusAnimationPreviewPcmTest {
    @get:Rule val folder=TemporaryFolder()

    @Test fun oneAuthoredFrameAtAnOddStartNeedsNoPaddedAudio(){
        val rate=44100
        val fps=24
        val start=E04Cue.tick(1,fps,rate)
        val end=E04Cue.tick(2,fps,rate)
        assertEquals(1837L,end-start)
        val offset=216L
        val frames=9000L
        val selected=NexusAnimationPreviewPcm(start,end-start,offset,frames)
        val whole=ByteArray((offset+frames*4+77).toInt()){(it*31).toByte()}
        val movie=folder.newFile().also{it.writeBytes(whole)}
        val staticBytes=checkNotNull(selected.staticBytes(4096))
        assertEquals((end-start).toInt()*4,staticBytes)
        val byteStart=(offset+4*start).toInt()
        val byteEnd=(offset+4*end).toInt()
        selected.open(movie).use{
            assertArrayEquals(whole.copyOfRange(byteStart,byteEnd),ByteArray(staticBytes).also(it::readFully))
            assertEquals(byteEnd.toLong(),it.filePointer)
        }
    }

    @Test fun streamRejoinsOnlyAtTheActuallyAcceptedPrefix(){
        val trackStart=90L
        val first=31L
        val trackFrames=11000L
        val selected=NexusAnimationPreviewPcm(first,10000,trackStart,trackFrames)
        assertNull(selected.staticBytes(4096))
        assertEquals(40000,selected.staticBytes(10000))
        val whole=ByteArray((trackStart+trackFrames*4+51).toInt()){(it*43).toByte()}
        val movie=folder.newFile().also{it.writeBytes(whole)}
        val written=173*4
        val begin=(trackStart+4*first).toInt()
        val prime=selected.open(movie).use{read->ByteArray(written).also(read::readFully)}
        val tail=selected.open(movie,written.toLong()).use{read->
            ByteArray(selected.bytes.toInt()-written).also(read::readFully)
        }
        assertArrayEquals(whole.copyOfRange(begin,begin+selected.bytes.toInt()),prime+tail)
        assertThrows(IllegalArgumentException::class.java){selected.open(movie,written.toLong()+1).close()}
        movie.writeBytes(whole.copyOf((trackStart+trackFrames*4-1).toInt()))
        assertThrows(IllegalArgumentException::class.java){selected.open(movie).close()}
        assertThrows(IllegalArgumentException::class.java){NexusAnimationPreviewPcm(3000,10000,trackStart,trackFrames)}
    }

    @Test fun lastSilentFrameAndTheLastLoopOwnTheirCompleteIntervals(){
        assertEquals(83L,NexusAnimationPreviewPcm.milliseconds(2,24))
        assertEquals(125L,NexusAnimationPreviewPcm.milliseconds(3,24,true))
        assertEquals(250L,NexusAnimationPreviewPcm.milliseconds(2*3,24,true))
        assertEquals(41L,NexusAnimationPreviewPcm.milliseconds(1,24))
        assertEquals(42L,NexusAnimationPreviewPcm.milliseconds(1,24,true))
    }
}
