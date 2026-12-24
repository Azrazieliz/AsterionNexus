package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusArtworkLatticeTest {
    @Test fun intersectingWindowsIntegrateOneStateAtBothHeunTimes(){
        val g=NexusArtworkLattice.Geometry(3,2,1,2,2,1,1)
        val seen=mutableListOf<Pair<Float,FloatArray>>()
        val accepted=mutableListOf<NexusArtworkLattice.State>()
        val final=NexusArtworkLattice.solve(g,1,NexusArtworkLattice.State(0,FloatArray(g.count)),{},accepted::add){tile,values,time->
            seen.add(time to values.copyOf())
            FloatArray(values.size){i->values[i]+(if(tile.x==0)1f else 3f)}
        }
        assertEquals(4,seen.size)
        assertEquals(listOf(0f,0f,1f,1f),seen.map{it.first})
        assertArrayEquals(floatArrayOf(1f,2f,1f,2f),seen[2].second,1e-6f)
        assertArrayEquals(floatArrayOf(2f,3f,2f,3f),seen[3].second,1e-6f)
        assertArrayEquals(floatArrayOf(1.5f,3f,4.5f,1.5f,3f,4.5f),final.values,1e-6f)
        assertEquals(1,accepted.single().step)
    }
    @Test fun resumedCompleteStepProducesIdenticalFinalSharedState(){
        val g=NexusArtworkLattice.Geometry(3,3,2,2,2,1,1)
        val start=NexusArtworkLattice.State(0,NexusArtworkLattice.noise(g,"a".repeat(64),{}))
        var middle:NexusArtworkLattice.State?=null
        val evaluate:(NexusArtworkLattice.Tile,FloatArray,Float)->FloatArray={tile,values,time->
            FloatArray(values.size){i->values[i]*.125f+time+tile.x*.2f+tile.y*.3f}
        }
        val whole=NexusArtworkLattice.solve(g,4,start,{}, {if(it.step==2)middle=it},evaluate)
        val resumed=NexusArtworkLattice.solve(g,4,checkNotNull(middle),{},{},evaluate)
        assertArrayEquals(whole.values,resumed.values,0f)
        assertEquals(4,resumed.step)
    }
    @Test fun compactFloatWireKeepsExactFiniteSamples(){
        val actual=floatArrayOf(-0f,1.25f,-300.5f,Float.MIN_VALUE,Float.MAX_VALUE)
        val decoded=NexusArtworkLattice.parse(NexusArtworkLattice.wire(actual),actual.size)
        assertArrayEquals(actual.map{it.toRawBits()}.toIntArray(),decoded.map{it.toRawBits()}.toIntArray())
        try{NexusArtworkLattice.parse("0000c07f",1);fail("non-finite sample admitted")}catch(_:IllegalArgumentException){}
    }
    @Test fun overlappingDecodeDoesNotBleedHiddenColour(){
        val g=NexusArtworkLattice.Geometry(3,2,1,2,2,1,1)
        val decoded=NexusArtworkLattice.decode(g,FloatArray(g.count),{}){tile,_->
            ByteArray(16){i->when(i%4){
                0->if(tile.x==0)255.toByte()else 0
                1->if(tile.x==1)255.toByte()else 0
                3->if(tile.x==0)255.toByte()else 0
                else->0
            }}
        }
        assertEquals(255,decoded[4].toInt() and 255);assertEquals(0,decoded[5].toInt() and 255)
        assertEquals(128,decoded[7].toInt() and 255);assertEquals(0,decoded[11].toInt() and 255)
    }
    @Test fun coarseGeometryPreservesActualAspectAndCanUseFourAlignedWindows(){
        val g=checkNotNull(NexusArtworkLattice.geometry(2048,1024,512,512,64,64,16))
        assertEquals(2,g.tiles.size);assertEquals(896,g.frameW);assertEquals(512,g.frameH)
        assertTrue(g.tiles.all{it.x*g.px%g.px==0&&it.y*g.py%g.py==0})
        assertEquals(null,NexusArtworkLattice.geometry(128,128,512,512,64,64,16))
        assertEquals(null,NexusArtworkLattice.geometry(2048,1024,511,512,64,64,16))
    }
}
