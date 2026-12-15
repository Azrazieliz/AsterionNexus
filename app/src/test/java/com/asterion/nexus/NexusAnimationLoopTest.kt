package com.asterion.nexus

import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NexusAnimationLoopTest{
    @get:Rule val folder=TemporaryFolder()
    @Test fun overlapNeverConsumesTheWholeShot(){
        assertEquals(7,E04Repeat(7,0).count)
        assertEquals(6,E04Repeat(7,1).count)
        assertEquals(4,E04Repeat(7,3).count)
        assertEquals(3,E04Repeat(7,3).start)
        for(cut in listOf(0 to 0,2 to 1,8 to 2,8 to 4,9 to -1)){
            assertTrue(runCatching{E04Repeat(cut.first,cut.second)}.isFailure)
        }
    }
    @Test fun transparentChromaDoesNotInflateTheMetricButIsNotAnExactDuplicate(){
        val clear=E04Boundary()
        clear.observe(byteArrayOf(63,2,1,0))
        clear.observe(byteArrayOf(0,100,30,0))
        clear.observe(byteArrayOf(1,5,5,0))
        assertFalse(clear.identical())
        assertEquals(0.0,clear.finish(3).getDouble("wrapRms"),0.0)
        val moving=E04Boundary()
        moving.observe(byteArrayOf(0,0,0,-1))
        moving.observe(byteArrayOf(127,127,127,-1))
        moving.observe(byteArrayOf(-1,-1,-1,-1))
        assertTrue(moving.finish(3).getDouble("wrapRms")>0.8)
        assertTrue(moving.finish(3).getDouble("wrapBendRms")>1.0)
    }
    @Test fun exactPrefixCanResumeWithoutReplayingOrChangingOrdinal(){
        val codec=NexusAnimationFrames(2,1,4,24,true)
        val raw=List(4){frame->ByteArray(8){i->(31*frame+i).toByte()}}
        val file=folder.newFile("stage.apng")
        val full=folder.newFile("reference.apng")
        val expected=codec.write(full){out->raw.forEach{out.frame(it)}}
        var boundary=0L
        val blank=NexusAnimationFrames.Resume(0,0,{},{},{through,n,sync->
            if(through==2){sync();boundary=n;throw IOException("pause")}
        })
        assertTrue(runCatching{codec.resume(file,{},blank){out->raw.forEach{out.frame(it)}}}.isFailure)
        assertEquals(boundary,file.length())
        var seen=0
        val sealed=NexusAnimationFrames.Resume(2,boundary,{assertArrayEquals(raw[seen++],it)},
            {assertEquals(2,seen)},{_,_,_->})
        val digest=codec.resume(file,{},sealed){out->raw.drop(2).forEach{out.frame(it)}}
        assertEquals(4,seen)
        assertArrayEquals(expected,digest)
        assertArrayEquals(full.readBytes(),file.readBytes())
        codec.readback(file,expected){}
        assertTrue(runCatching{NexusAnimationFrames(2,1,4,24).readback(file,expected){}}.isFailure)
    }
}
