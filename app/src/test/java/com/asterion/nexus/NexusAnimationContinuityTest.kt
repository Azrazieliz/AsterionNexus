package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAnimationContinuityTest{
    private val tracker=NexusAnimationContinuity
    private fun counts(n:Int,old:Int?,linked:Int=0,support:Double?=null)=JSONObject()
        .put("qualityAccepted",false).put("canonicalWrite",false).put("regions",n).put("appearanceSupport",0)
        .put("pair",old?.let{previous->
            JSONObject().put("previous","p").put("oldRegions",previous).put("links",linked)
                .put("new",n-linked).put("lost",previous-linked).put("support",support)
                .put("peakShift",if(linked>0)0.0 else null)
                .put("weakest",if(linked>0)JSONObject().put("cosine",1.0).put("iou",1.0)else null)
        })
    @Test fun aCutBoundaryIsNotAContinuityFailureAndEmptyPredictionsAreNotPerfect(){
        val cut=tracker.start("A")
        tracker.record(cut,0,counts(0,3,support=0.0),"p",null)
        tracker.record(cut,1,counts(0,0),"p",null)
        assertEquals(2,cut.getInt("gaps"))
        assertEquals(0,cut.getInt("measured"))
        assertEquals(0L,cut.getLong("lost"))
        assertEquals(3,cut.getJSONObject("cutBoundary").getInt("lost"))
        tracker.record(cut,2,counts(2,0,support=0.0),"p",0.5)
        tracker.record(cut,3,counts(2,2,2,1.0),"p",0.0)
        assertEquals(2,cut.getInt("edge"))
        assertEquals(2,cut.getInt("measured"))
        assertEquals(2L,cut.getLong("links"))
        assertEquals(1,cut.getInt("at"))
        assertTrue(runCatching{tracker.record(cut,4,counts(2,2,2,1.0),"wrong",0.0)}.isFailure)
        assertTrue(runCatching{tracker.record(tracker.start("B"),0,
            counts(1,null).put("qualityAccepted",true),null,null)}.isFailure)
    }
    @Test fun hiddenRgbAndLinearFadesDoNotBecomeFlashWarnings(){
        val blank=byteArrayOf(0,0,0,0)
        val invisible=byteArrayOf(-1,-1,-1,0)
        val dark=byteArrayOf(0,0,0,-1)
        val grey=byteArrayOf(100,100,100,-1)
        val light=byteArrayOf(-56,-56,-56,-1)
        assertEquals(0.0,tracker.acceleration(blank,invisible,blank),0.0)
        assertEquals(0.0,tracker.acceleration(dark,grey,light),0.0)
        assertEquals(1.0,tracker.acceleration(blank,byteArrayOf(-1,-1,-1,-1),blank),0.0)
    }
}
