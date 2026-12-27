package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusOriginalPixelSurveyTest {
    @Test fun directionalStructureMeasuresActualNeighborCovariance(){
        val a=NexusOriginalPixelSurvey.Accumulator(3,3,true)
        for(y in 0..2)a.accept(IntArray(3){x->val v=20*(x+y);0xff000000.toInt() or (v shl 16) or (v shl 8) or v},y)
        val cells=a.finish().getJSONObject("directionalStructure").getJSONArray("cells")
        assertEquals(4L,(0 until cells.length()).sumOf{cells.getJSONArray(it).getLong(0)})
        for(k in 1..3)assertEquals(1600L,(0 until cells.length()).sumOf{cells.getJSONArray(it).getLong(k)})
    }
    @Test fun everyOriginalPixelIncludingLastPartialRegionAndAlphaIsObserved(){
        val w=513;val h=257
        val survey=NexusOriginalPixelSurvey.Accumulator(w,h)
        for(y in 0 until h){
            val row=IntArray(w){0xff000000.toInt()}
            if(y==h-1)row[w-1]=0x80ffffff.toInt()
            survey.accept(row,y)
        }
        val report=survey.finish();val cells=report.getJSONArray("cells")
        assertTrue(report.getBoolean("completeNativeResolution"))
        assertEquals(w.toLong()*h,report.getLong("pixels"))
        assertEquals(w.toLong()*h,(0 until cells.length()).sumOf{cells.getJSONArray(it).getLong(0)})
        val last=cells.getJSONArray(255)
        assertEquals(255L,last.getLong(2));assertEquals(255L,last.getLong(4));assertEquals(255L,last.getLong(5))
        assertEquals(1L,last.getLong(8))
        assertEquals(255L*w*h-127L,(0 until cells.length()).sumOf{cells.getJSONArray(it).getLong(1)})
    }
    @Test fun partialOrOutOfOrderCoverageCannotClaimCompletion(){
        val survey=NexusOriginalPixelSurvey.Accumulator(2,2)
        assertThrows(IllegalArgumentException::class.java){survey.accept(intArrayOf(0,0),1)}
        survey.accept(intArrayOf(0,0),0)
        assertThrows(IllegalArgumentException::class.java){survey.finish()}
        survey.accept(intArrayOf(0,0),1)
        assertEquals(4L,survey.finish().getLong("pixels"))
    }
}
