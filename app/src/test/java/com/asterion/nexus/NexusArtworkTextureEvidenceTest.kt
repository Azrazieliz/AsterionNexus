package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class NexusArtworkTextureEvidenceTest {
    private fun evidence(w:Int=96,h:Int=96, seam:Int?=null, pixel:(Int,Int)->IntArray):org.json.JSONObject{
        val columns=BooleanArray(w);seam?.let{columns[it]=true}
        val observer=NexusArtworkTextureEvidence(w,h,columns,BooleanArray(h))
        for(y in 0 until h){
            val row=ByteArray(w*4)
            for(x in 0 until w){val p=pixel(x,y);for(c in 0..3)row[x*4+c]=p[c].toByte()}
            observer.append(row)
        }
        return observer.receipt()
    }
    private fun mono(v:Int,alpha:Int=255)=intArrayOf(v,v,v,alpha)
    @Test fun highResolutionContinuousFineLinesCanImproveTextureWithoutSeams(){
        val flat=evidence{_,_->mono(120)}
        val lines=evidence{x,_->mono(if(x%12<2)72 else 150)}
        assertEquals(0.0,flat.getDouble("coherentFineGradient"),0.0)
        assertTrue(lines.getDouble("coherentFineGradient")>0)
        assertEquals(true,NexusArtworkTextureEvidence.compare(flat,lines))
    }
    @Test fun uncorrelatedNoiseIsNotAValidTextureImprovement(){
        val flat=evidence{_,_->mono(120)}
        val random=Random(72)
        val noise=evidence{_,_->mono(random.nextInt(68,173))}
        assertTrue(noise.getDouble("isolatedFineGradient")>noise.getDouble("coherentFineGradient"))
        assertEquals(false,NexusArtworkTextureEvidence.compare(flat,noise))
    }
    @Test fun hiddenColorsAndUncomparableSupportDoNotCount(){
        val hidden=evidence{x,_->mono(x%256,0)}
        assertEquals(0L,hidden.getLong("observedDirections"))
        assertTrue(hidden.isNull("coherentFineGradient"))
        val flat=evidence{_,_->mono(120)}
        assertNull(NexusArtworkTextureEvidence.compare(flat,hidden))
    }
    @Test fun aNativeTileBoundaryIsNotMistakenForFineDetail(){
        val withoutBoundary=evidence{x,_->mono(if(x<48)80 else 176)}
        val actualBoundary=evidence(seam=48){x,_->mono(if(x<48)80 else 176)}
        assertTrue(withoutBoundary.getDouble("coherentFineGradient")>0)
        assertEquals(0.0,actualBoundary.getDouble("coherentFineGradient"),0.0)
    }
}
