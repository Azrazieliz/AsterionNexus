package com.asterion.nexus

import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile

class NexusAnimationRigClipTest{
    @get:Rule val folder=TemporaryFolder()
    @Test fun shapeCursorsRespectTheTwoDifferentGrids(){
        val old=E04ClipLayout(3,2)
        assertTrue(old.offset(1,1)==28L&&old.offset(3,0)==108L)
        val shape=E04ClipLayout(3,2,7)
        assertTrue(shape.offset(3,1)==112L&&shape.offset(4,0)==120L)
        assertTrue(shape.offset(4,6)==192L&&shape.offset(5,0)==204L&&shape.offset(6,0)==288L)
        assertTrue(runCatching{shape.offset(2,3)}.isFailure)
        assertTrue(runCatching{shape.offset(4,7)}.isFailure)
        assertTrue(runCatching{shape.offset(6,1)}.isFailure)
    }
    @Test fun weightOnlyMotionNeedsAHeldEndpointActualExtremaAndUnitNormals(){
        val layout=E04ClipLayout(3,0,3)
        val curve=E04Sculpt(0,0.5,listOf(0.0,0.1,0.0),listOf(E04ShapeKey(1,1.0)))
        val shape=E04ShapeClip(layout,curve,true,0L,72L,listOf(0f,0.1f,0f))
        RandomAccessFile(folder.newFile(),"rw").use{file->
            fun value(x:Float)=file.writeInt(Integer.reverseBytes(x.toRawBits()))
            fun row(a:Float,b:Float,c:Float){value(a);value(b);value(c)}
            fun write(finalWeight:Float=1f,center:Float=0.1f,normal:Float=0f){
                file.seek(0)
                row(0f,0f,0f);row(2f,0f,0f);row(0f,0f,2f)
                repeat(3){row(0f,1f,0f)}
                row(0f,0.5f,1f);row(0f,1f,finalWeight)
                row(0f,center,0f);repeat(2){row(0f,0f,0f)}
                repeat(3){row(0f,normal,0f)}
            }
            fun observe()=NexusAnimationRigClip.observeLanes(file,72L,2,2,0,shape){}
            write();observe()
            write(finalWeight=0f);assertTrue(runCatching{observe()}.isFailure)
            write(center=0.05f);assertTrue(runCatching{observe()}.isFailure)
            write(normal=-1f);assertTrue(runCatching{observe()}.isFailure)
        }
    }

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
