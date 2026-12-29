package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class NexusArtworkStructuralLatticeTest{
    @Test fun wholeProjectionUsesActualVisibleAlphaAndTransparentPadding(){
        val g=NexusArtworkLattice.Geometry(2,2,1,1,1,2,2,expanded=true)
        val file=File.createTempFile("parent-structure",".rgba")
        try{
            // 3x3 visible red; fourth row/column are a zero-coverage
            // padded frame, never filled by replicating the border.
            val original=ByteArray(3*3*4){i->if(i%4==0||i%4==3)255.toByte()else 0}
            file.writeBytes(original)
            val hash=NexusCorpusProtocol.hex(java.security.MessageDigest.getInstance("SHA-256").digest(original))
            val projected=NexusArtworkStructuralLattice.projectParent(file,g,3,3,hash){}
            assertArrayEquals(byteArrayOf(-1,0,0,-1,-1,0,0,-128,-1,0,0,-128,-1,0,0,64),projected)
        }finally{file.delete()}
    }

    @Test fun streamedDecodedOverlapIsMeasuredAndMaterialCoverageRemainsExact(){
        val g=NexusArtworkLattice.Geometry(3,1,1,2,1,1,1)
        val parent=File.createTempFile("parent-structure",".rgba")
        val target=File.createTempFile("candidate-structure",".rgba")
        try{
            parent.writeBytes(byteArrayOf(0,0,0,-1,0,0,0,-128,0,0,0,-1))
            val windows=listOf(byteArrayOf(-1,0,0,-1,-1,0,0,-128),byteArrayOf(0,0,-1,-128,0,0,-1,-1))
            val result=NexusArtworkStructuralLattice.compose(g,3,1,true,parent,target,{}){index,y,row->
                assertEquals(0,y);windows[index].copyInto(row)
            }
            assertEquals(1L,result.getJSONObject("nativeWindowOverlap").getLong("overlapContributions"))
            assertTrue(result.getJSONObject("nativeWindowOverlap").getDouble("linearRgbDisagreementRms")>0)
            assertEquals(0L,result.getLong("changedAlphaSamples"));assertEquals(-128,target.readBytes()[7].toInt())
            assertThrows(IllegalArgumentException::class.java){
                NexusArtworkStructuralLattice.compose(g,3,1,true,parent,target,{}){index,_,row->
                    windows[index].copyInto(row);row[3]=0
                }
            }
        }finally{parent.delete();target.delete()}
    }

    @Test fun sharedStructureNeverReplacesProtectedAlternatives(){
        val phase=NexusArtworkPlan.Phase.IDENTITY_GEOMETRY
        assertTrue(NexusArtworkStructuralLattice.eligible(phase,1,false,false,false))
        assertFalse(NexusArtworkStructuralLattice.eligible(phase,0,false,false,false))
        assertFalse(NexusArtworkStructuralLattice.eligible(phase,1,true,false,false))
        assertFalse(NexusArtworkStructuralLattice.eligible(phase,1,false,true,false))
        assertFalse(NexusArtworkStructuralLattice.eligible(phase,1,false,false,true))
        assertFalse(NexusArtworkStructuralLattice.eligible(NexusArtworkPlan.Phase.FINE_CONSTRUCTION,1,false,false,false))
    }
}
