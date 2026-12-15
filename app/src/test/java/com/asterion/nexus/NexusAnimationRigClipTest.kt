package com.asterion.nexus

import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile

class NexusAnimationRigClipTest{
    @get:Rule val folder=TemporaryFolder()
    @Test fun checksStepPlacementQuatUnitsMovingPoseAndHeldTerminal(){
        val file=folder.newFile()
        RandomAccessFile(file,"rw").use{stream->
            fun word(value:Float)=stream.writeInt(Integer.reverseBytes(value.toRawBits()))
            fun row(z:Float,w:Float){word(0f);word(0f);word(z);word(w)}
            fun sample(middle:Float=0.5f,z:Float=1f,w:Float=0f,held:Boolean=true){
                stream.setLength(0);stream.seek(0)
                word(0f);word(middle);word(1f)
                row(0f,1f);row(z,w)
                if(held)row(z,w)else row(0f,1f)
            }
            fun check()=NexusAnimationRigClip.observeLanes(stream,0L,2,2,1){}
            sample();check()
            sample(middle=0.50000006f);assertTrue(runCatching{check()}.isFailure)
            sample(middle=0.25f);assertTrue(runCatching{check()}.isFailure)
            sample(z=1f,w=1f);assertTrue(runCatching{check()}.isFailure)
            sample(held=false);assertTrue(runCatching{check()}.isFailure)
            sample(z=0f,w=-1f);assertTrue(runCatching{check()}.isFailure)
            sample();stream.setLength(stream.length()-1)
            assertTrue(runCatching{check()}.isFailure)
        }
    }
}
