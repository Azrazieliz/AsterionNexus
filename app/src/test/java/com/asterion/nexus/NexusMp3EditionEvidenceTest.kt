package com.asterion.nexus

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class NexusMp3EditionEvidenceTest {
    // Synthetic MPEG frame-shaped bytes, not a recording. The production
    // path separately requires an actual MediaExtractor playable reopen.
    private fun frames(change:Boolean=false):ByteArray {
        val length=417 // MPEG1 Layer III, 128kbps, 44.1kHz, no padding
        return ByteArray(length*3).also{b->
            repeat(3){n->
                val start=n*length
                b[start]=0xff.toByte();b[start+1]=0xfb.toByte();b[start+2]=0x90.toByte();b[start+3]=0x64
                for(i in 4 until length)b[start+i]=(i+n).toByte()
            }
            if(change)b[length+51]=(b[length+51].toInt() xor 1).toByte()
        }
    }
    private fun id3(text:String?,padding:Int):ByteArray{
        val value=text?.let{byteArrayOf(3)+it.toByteArray(Charsets.UTF_8)}
        val body=(value?.let{byteArrayOf(84,73,84,50,0,0,0,it.size.toByte(),0,0)+it}?:byteArrayOf())+ByteArray(padding)
        check(body.size<128)
        return byteArrayOf(73,68,51,4,0,0,0,0,0,body.size.toByte())+body
    }
    private fun withPair(a:ByteArray,b:ByteArray,block:(File,File)->Unit){
        val x=File.createTempFile("mp3-proof-a",".fixture");val y=File.createTempFile("mp3-proof-b",".fixture")
        try{x.writeBytes(a);y.writeBytes(b);block(x,y)}finally{x.delete();y.delete()}
    }
    @Test fun exactAudioCanKeepRicherAuthoredTagsDespiteLargerExtent(){
        withPair(frames(),id3("authored title",0)+frames()){a,b->
            val result=checkNotNull(NexusMp3EditionEvidence.compare(a,b){false})
            assertTrue(result.donorFirst)
            assertTrue(result.survivor.bytes>result.prior.bytes)
            assertEquals(3L,result.survivor.frames)
            assertEquals(3456L,result.survivor.samples)
            assertEquals(result.survivor.digest,result.prior.digest)
            assertNull(result.prior.id3v2);assertNotNull(result.survivor.id3v2)
        }
    }
    @Test fun sameAuthoredFramesWithVerifiedPaddingCanKeepSmallerFile(){
        withPair(id3("same title",31)+frames(),id3("same title",3)+frames()){a,b->
            val result=checkNotNull(NexusMp3EditionEvidence.compare(a,b){false})
            assertTrue(result.donorFirst);assertEquals(result.prior.id3v2,result.survivor.id3v2)
            assertTrue(result.survivor.bytes<result.prior.bytes)
        }
    }
    @Test fun conflictingMetadataAndDifferentEncodedAudioNeverBecomeEquivalent(){
        withPair(id3("title A",0)+frames(),id3("title B",0)+frames()){a,b->
            assertNull(NexusMp3EditionEvidence.compare(a,b){false})
        }
        withPair(frames(),id3("title",0)+frames(true)){a,b->
            assertNull(NexusMp3EditionEvidence.compare(a,b){false})
        }
    }
    @Test fun truncationUnknownTrailerAndNonzeroPaddingAreNotCompleteProof(){
        val data=frames()
        withPair(data.copyOf(data.size-1),id3("title",0)+data){a,b->
            assertNull(NexusMp3EditionEvidence.compare(a,b){false})
        }
        withPair(data+byteArrayOf(1,2,3),id3("title",0)+data){a,b->
            assertNull(NexusMp3EditionEvidence.compare(a,b){false})
        }
        val invalid=id3("title",3).also{it[it.lastIndex]=1}
        withPair(invalid+data,data){a,b->assertNull(NexusMp3EditionEvidence.compare(a,b){false})}
    }
    @Test fun separateTagVersionsAndTrailingMetadataRemainIndependent(){
        val tagA=id3("title",0)
        val tagB=tagA.copyOf().also{it[3]=3}
        val tail=ByteArray(128).also{it[0]=84;it[1]=65;it[2]=71;it[3]=1}
        withPair(tagA+frames(),tagB+frames()){a,b->assertNull(NexusMp3EditionEvidence.compare(a,b){false})}
        withPair(frames()+tail,id3("title",0)+frames()){a,b->
            assertNull(NexusMp3EditionEvidence.compare(a,b){false})
        }
        withPair(frames(),frames()+tail){a,b->
            val result=checkNotNull(NexusMp3EditionEvidence.compare(a,b){false})
            assertTrue(result.donorFirst);assertNotNull(result.survivor.id3v1)
        }
    }
}
