package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class NexusArtworkTextureResidualTest {
    private fun rgba(w:Int,h:Int,pixel:(Int,Int)->IntArray)=ByteArray(w*h*4).also{raw->
        for(y in 0 until h)for(x in 0 until w){val p=pixel(x,y);for(c in 0..3)raw[(y*w+x)*4+c]=p[c].toByte()}
    }
    private fun mono(v:Int,a:Int=255)=intArrayOf(v,v,v,a)
    private fun compose(w:Int,h:Int,scale:Int,parent:ByteArray,candidate:ByteArray):Pair<ByteArray,org.json.JSONObject>{
        val dir=Files.createTempDirectory("nexus-texture-anchor").toFile()
        try{
            val p=File(dir,"original.rgba").also{it.writeBytes(parent)};val c=File(dir,"candidate.rgba").also{it.writeBytes(candidate)};val out=File(dir,"anchored.rgba")
            val proof=NexusArtworkTextureResidual.compose(p,c,out,w,h,scale)
            assertArrayEquals(parent,p.readBytes());assertArrayEquals(candidate,c.readBytes())
            return Pair(out.readBytes(),proof)
        }finally{dir.deleteRecursively()}
    }
    private fun code(raw:ByteArray,at:Int)=raw[at].toInt() and 255
    private fun exactAnchor(parent:ByteArray,result:ByteArray,w:Int,h:Int,scale:Int){
        for(by in 0 until h step scale)for(bx in 0 until w step scale)for(c in 0..2){var old=0L;var new=0L
            for(y in by until minOf(h,by+scale))for(x in bx until minOf(w,bx+scale)){
                val at=(y*w+x)*4;val alpha=code(parent,at+3);assertEquals(alpha,code(result,at+3))
                old+=alpha.toLong()*code(parent,at+c);new+=alpha.toLong()*code(result,at+c)
                if(alpha==0)assertEquals(parent[at+c],result[at+c])
            }
            assertEquals("cell $bx,$by channel $c",old,new)
        }
    }
    @Test fun acquiredFineResidualCanChangeFineStructureWithoutChangingAnyCoarseEncodedSum(){
        val w=35;val h=21;val scale=2
        val parent=rgba(w,h){_,_->mono(120)};val candidate=rgba(w,h){x,_->mono(if(x%2==0)110 else 130)}
        val (result,proof)=compose(w,h,scale,parent,candidate)
        exactAnchor(parent,result,w,h,scale)
        assertTrue(proof.getLong("changedPixels")>0)
        assertTrue(proof.getBoolean("premultipliedEncodedCoarseSumsPreservedExactly"))
        assertTrue(proof.getDouble("maximumObservedLinearCoarseError")<=proof.getDouble("maximumObservedOneCodeAllowance")+1e-12)
    }
    @Test fun fullColorShiftWithoutFineResidualCannotReplaceParent(){
        val w=19;val h=13;val parent=rgba(w,h){_,_->mono(90)};val candidate=rgba(w,h){_,_->mono(220)}
        val (result,proof)=compose(w,h,3,parent,candidate)
        assertArrayEquals(parent,result);assertEquals(0L,proof.getLong("changedPixels"))
    }
    @Test fun largerAuthoredReductionUsesExactConservationWithOddEdgeCells(){
        val w=41;val h=27;val scale=8
        val parent=rgba(w,h){x,y->mono(122+(x+y)%3)}
        val candidate=rgba(w,h){x,y->mono(if((x+y)%4<2)113 else 131)}
        val (result,proof)=compose(w,h,scale,parent,candidate)
        exactAnchor(parent,result,w,h,scale)
        assertTrue(proof.getLong("changedPixels")>0)
        assertEquals(24L,proof.getLong("coarseCells"))
    }
    @Test fun partialAlphaAndMissingCandidateSupportRemainExactlyAnchored(){
        val w=17;val h=13;val scale=3
        val parent=rgba(w,h){x,y->mono(if(x%3==0)123 else 120,when{x%3==0&&y%3==0->0;x%3==2->96;else->170})}
        val candidate=rgba(w,h){x,y->mono(if((x+y)%2==0)112 else 128,if(x%5==0)0 else 170)}
        val (result,proof)=compose(w,h,scale,parent,candidate)
        exactAnchor(parent,result,w,h,scale)
        for(at in candidate.indices step 4)if(code(candidate,at+3)==0)for(c in 0..3)assertEquals(parent[at+c],result[at+c])
        assertTrue(proof.getBoolean("alphaPreservedExactly"))
    }
}
