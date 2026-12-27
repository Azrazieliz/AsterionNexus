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
        val whole=NexusArtworkLattice.solve(g,4,start,{}, {if(it.step==2)middle=it},evaluate=evaluate)
        val resumed=NexusArtworkLattice.solve(g,4,checkNotNull(middle),{},{},evaluate=evaluate)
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
    @Test fun wholeFrameOverviewUsesActualSameStateAndConservesLocalFineDifferences(){
        val g=NexusArtworkLattice.Geometry(5,3,1,4,2,1,1)
        val initial=FloatArray(g.count){it.toFloat()}
        val wide=NexusArtworkLattice.overview(g,initial,{})
        assertEquals(initial.average(),wide.average(),1e-6)
        val original=initial.copyOf()
        val corrected=NexusArtworkLattice.globalBand(g,initial.copyOf(),FloatArray(g.nativeCount){12f},{})
        assertEquals(12.0,corrected.average(),1e-6)
        for(i in 1 until corrected.size)assertEquals(original[i]-original[0],corrected[i]-corrected[0],1e-6f)
        val observed=mutableListOf<Pair<Float,FloatArray>>()
        val final=NexusArtworkLattice.solve(g,1,NexusArtworkLattice.State(0,FloatArray(g.count)),{},{},
            overviewVelocity={v,t->observed.add(t to v.copyOf());FloatArray(v.size){if(t==0f)2f else 4f}}){_,v,_->FloatArray(v.size){1f}}
        assertEquals(listOf(0f,1f),observed.map{it.first})
        assertArrayEquals(FloatArray(g.nativeCount){2f},observed[1].second,0f)
        assertArrayEquals(FloatArray(g.count){3f},final.values,0f)
    }
    @Test fun wholeFrameBandUsesExactOddMacroApertures(){
        val g=NexusArtworkLattice.Geometry(9,5,1,6,4,1,1)
        val local=FloatArray(g.count){(it%g.w).toFloat()}
        val wide=FloatArray(g.nativeCount){if(it%g.tw<3)2f else 8f}
        val result=NexusArtworkLattice.globalBand(g,local.copyOf(),wide,{})
        // Two disjoint native macro apertures map to global columns [0,4),[4,9).
        // The boundary at normalized 4/9 is fractional in the overview.
        for(y in 0 until g.h){
            assertEquals(2.0,(0 until 4).map{result[y*g.w+it]}.average(),1e-6)
            assertEquals(7.4,(4 until 9).map{result[y*g.w+it]}.average(),2e-6)
            for(x in 1..3)assertEquals(1f,result[y*g.w+x]-result[y*g.w+x-1],1e-6f)
            for(x in 5..8)assertEquals(1f,result[y*g.w+x]-result[y*g.w+x-1],1e-6f)
        }
    }
    @Test fun independentDetailOverlapReceivesSameStateAndFixedBaseAcrossHeunSteps(){
        val base=NexusArtworkLattice.Geometry(5,3,2,4,2,16,16)
        val detail=base.copy(channels=192)
        val fixed=FloatArray(base.count){it.toFloat()*0.01f}
        val states=mutableMapOf<Pair<Float,NexusArtworkLattice.Tile>,FloatArray>()
        val out=NexusArtworkLattice.solve(detail,1,NexusArtworkLattice.State(0,FloatArray(detail.count)),{},{}){tile,v,t->
            states[t to tile]=v.copyOf()
            val condition=base.slice(fixed,tile)
            FloatArray(v.size){i->v[i]*.125f+condition[i%condition.size]+tile.x}
        }
        assertEquals(base.tiles,detail.tiles)
        val left=detail.tiles.first();val right=detail.tiles[1]
        // Same spatial coordinate is identical before and after the predictor
        // even though local velocity hypotheses differ by the native aperture.
        for(time in listOf(0f,1f)){
            val a=states.getValue(time to left);val b=states.getValue(time to right)
            for(c in 0 until detail.channels)assertEquals(a[c*detail.th*detail.tw+right.x],b[c*detail.th*detail.tw],0f)
        }
        val a=detail.slice(out.values,left);val b=detail.slice(out.values,right)
        for(c in 0 until detail.channels)assertEquals(a[c*detail.th*detail.tw+right.x],b[c*detail.th*detail.tw],0f)
    }
}
