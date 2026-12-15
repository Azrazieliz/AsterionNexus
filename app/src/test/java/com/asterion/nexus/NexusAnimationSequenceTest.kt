package com.asterion.nexus

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class NexusAnimationSequenceTest {
    @Test fun changingAFrameOutsideSelectionStillInvalidatesItsIndexedPage(){
        val codec=NexusAnimationFrames(2,2,7,30)
        val file=File.createTempFile("take-strip-", ".apng").canonicalFile
        val frames=List(codec.count){n->ByteArray(codec.stride){(n+1).toByte()}}
        try{
            val proof=codec.write(file){out->frames.forEach(out::frame)}
            val onePage=NexusAnimationStrip.index(codec,file,proof,2,4,128){}
            val pairs=NexusAnimationStrip.index(codec,file,proof,2,4,256){}
            val single=NexusAnimationStrip.index(codec,file,proof,0,1,128){}
            for(i in listOf(3,0,1,2)){
                val old=onePage.frame(i,true){}
                val current=pairs.frame(i,true){}
                assertArrayEquals(frames[i+2],current.rgba)
                assertArrayEquals(old.rgba,current.rgba)
                assertArrayEquals(checkNotNull(old.png),checkNotNull(current.png))
            }
            assertArrayEquals(frames.first(),single.frame(0){}.rgba)
            assertThrows(IllegalArgumentException::class.java){onePage.frame(4){}}
            assertThrows(IllegalArgumentException::class.java){NexusAnimationStrip.index(codec,file,ByteArray(32),2,4){}}
            val stamp=file.lastModified()
            codec.write(file){out->frames.forEachIndexed{n,b->out.frame(if(n==5)frames[4] else b)}}
            file.setLastModified(stamp)
            assertTrue(runCatching{onePage.frame(0){}}.isFailure)
            file.appendBytes(byteArrayOf(1))
            assertTrue(runCatching{NexusAnimationStrip.index(codec,file,proof,0,1,128){}}.isFailure)
        }finally{file.delete()}
    }

    @Test fun exactClockAndActualRgbaAreBothRequired(){
        val movie=NexusAnimationFrames(11,7,5,24)
        val frames=List(5){i->ByteArray(movie.stride){j->(i*7+j*3).toByte()}}
        val expected=MessageDigest.getInstance("SHA-256")
        val file=File.createTempFile("take-", ".apng")
        try{
            val hash=movie.write(file){writer->frames.forEach{expected.update(it);writer.frame(it)}}
            assertArrayEquals(expected.digest(),hash)
            movie.readback(file,hash){}
            movie.open(file,hash).use{reader->
                frames.forEach{assertArrayEquals(it,reader.next())}
                reader.finish()
            }
            assertTrue(runCatching{movie.open(file,hash).use{it.next();it.finish()}}.isFailure)
            assertTrue(runCatching{NexusAnimationFrames(11,7,5,25).readback(file,hash){}}.isFailure)
            assertTrue(runCatching{movie.readback(file,ByteArray(32)){}}.isFailure)
            file.appendBytes(byteArrayOf(1))
            assertTrue(runCatching{movie.readback(file,hash){}}.isFailure)
            assertTrue(runCatching{movie.write(file){it.frame(frames.first())}}.isFailure)
        }finally{file.delete()}
    }

    @Test fun encodedAdmissionObservesExactBytesBeforeEachChunkIsWritten(){
        val codec=NexusAnimationFrames(3,2,2,24)
        val image=ByteArray(codec.stride)
        val file=File.createTempFile("take-budget-", ".apng")
        try{
            val amounts=mutableListOf<Long>()
            codec.write(file,{amounts.add(it)}){it.frame(image);it.frame(image)}
            assertEquals(file.length(),amounts.last())
            assertTrue(amounts.zipWithNext().all{(a,b)->a<b})
            assertThrows(IllegalArgumentException::class.java){
                codec.write(file,{n->require(n<amounts.last())}){it.frame(image);it.frame(image)}
            }
            assertTrue(file.length()<amounts.last())
        }finally{file.delete()}
    }

    @Test fun exactArtistEditionsRemainBoundAcrossAReopenedPlan(){
        val art=E04Artwork("E01","6ca458df-4233-4441-a5fe-7d4be6d9148f","output-0.png",201L,"a".repeat(64),
            "94279369-dd64-4ac0-a6b8-8cb22c352eb7","b".repeat(64),"c".repeat(64))
        val closing=art.copy(profile="E02",result="2be03364-8dcd-4c5c-b67c-d06f6b6f9c9b",sha="d".repeat(64))
        val shot=E04Shot(instruction="Turn",keyIn=art,keyOut=closing)
        val take=E04Take("one",name="A",shots=listOf(shot),reference=art)
        assertEquals(take,E04Take.read(take.json()))
        assertThrows(IllegalArgumentException::class.java){shot.copy(keyIn=null).check()}
        assertThrows(IllegalArgumentException::class.java){shot.copy(frames=1).check()}
        assertThrows(IllegalArgumentException::class.java){art.copy(profile="E07")}
        assertThrows(IllegalArgumentException::class.java){art.copy(file="../source.png")}
    }

    @Test fun cutRevisionsDoNotReassignShotIds(){
        val a=E04Shot(instruction="Opening",frames=17)
        val b=E04Shot(instruction="Response",frames=14)
        val original=E04Take("one",name="A",shots=listOf(a,b))
        val parent=NexusCorpusProtocol.digest(original.json())
        val edit=original.copy(parent=parent,shots=listOf(a,b.copy(to=b.to.dropLast(1)+60.0)))
        val reopened=E04Take.read(edit.json())
        val targeted=edit.copy(reviseOnly=b.id)
        targeted.checkTarget(original)
        assertTrue(runCatching{targeted.copy(reviseOnly=a.id).checkTarget(original)}.isFailure)
        assertTrue(runCatching{targeted.copy(fps=60).checkTarget(original)}.isFailure)
        assertTrue(runCatching{targeted.copy(shots=listOf(a,b.copy(frames=8))).checkTarget(original)}.isFailure)
        assertTrue(runCatching{targeted.copy(shots=listOf(b,a)).checkTarget(original)}.isFailure)
        assertEquals(31,reopened.check())
        assertEquals(a,reopened.shots[0]);assertEquals(b.id,reopened.shots[1].id)
        assertEquals(parent,reopened.parent);assertNotEquals(parent,NexusCorpusProtocol.digest(reopened.json()))
        assertTrue(runCatching{original.copy(shots=listOf(a,a)).check()}.isFailure)
        assertTrue(runCatching{original.copy(fps=0).check()}.isFailure)
        assertTrue(runCatching{original.copy(shots=listOf(a.copy(frames=Int.MAX_VALUE),b)).check()}.isFailure)
    }
}
