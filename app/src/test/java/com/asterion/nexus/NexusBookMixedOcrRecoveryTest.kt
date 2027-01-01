package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusBookMixedOcrRecoveryTest{
    private fun region(text:String,x:Double,y:Double,w:Double,h:Double)=NexusBookOcr.Region(text,x,y,w,h,0.98)
    private fun result(id:String,rows:List<NexusBookOcr.Region>)=NexusBookOcr.Result(
        rows.joinToString("\n"){it.text},id,"1",rows.size,rows.size,rows,1000,1500)

    @Test fun independentlyMatchingSplitLinesPreserveOriginalTextAndWholePageGeometry(){
        val merged=region("눈이 온다",0.10,0.20,0.40,0.03)
        val a=result("cjk",listOf(region("눈이",0.10,0.20,0.18,0.03),region("온다",0.31,0.20,0.19,0.03),
            region("本",0.6,0.4,0.05,0.05)))
        val b=result("korean",listOf(merged,region("本",0.6,0.4,0.05,0.05)))
        val combined=NexusBookOcr.reconcileMixed(a,b)
        assertEquals(2,combined.boxesDetected)
        assertEquals(2,combined.linesRecognized)
        assertEquals(merged,combined.regions.first())
        assertEquals("눈이 온다\n本",combined.text)
        assertEquals(1000,combined.sourceWidth)
        assertEquals("cjk+korean",combined.modelId)
    }
    @Test fun splittingCannotHideUnmatchedOrConflictingText(){
        val a=result("cjk",listOf(region("눈이",0.10,0.20,0.18,0.03),region("온다",0.31,0.20,0.19,0.03)))
        val changed=result("korean",listOf(region("비가 온다",0.10,0.20,0.40,0.03)))
        assertTrue(runCatching{NexusBookOcr.reconcileMixed(a,changed)}.isFailure)
        val absent=result("korean",listOf(region("눈이",0.10,0.20,0.18,0.03)))
        assertTrue(runCatching{NexusBookOcr.reconcileMixed(a,absent)}.isFailure)
        val incomplete=changed.copy(boxesDetected=2)
        assertTrue(runCatching{NexusBookOcr.reconcileMixed(a,incomplete)}.isFailure)
    }
    @Test fun ambiguousSameRegionRecoveryMustContinueToCoverBothOriginalReceipts(){
        val a=result("cjk",listOf(region("雪が降る。눈이 온다",0.1,0.2,0.4,0.03)))
        val b=result("korean",listOf(region("雪が降る。비가 온다",0.1,0.2,0.4,0.03)))
        // Both actual OCR engines in the crop must agree. The strict mode
        // cannot use the ordinary script-specific confidence preference.
        assertTrue(runCatching{NexusBookOcr.reconcileMixed(a,b,strictWording=true)}.isFailure)
        val recovered=region("雪が降る。눈이 온다",0.1,0.2,0.4,0.03)
        val matching=NexusBookOcr.reconcileMixed(a,b){listOf(recovered)}
        assertEquals(listOf(recovered),matching.regions)
        assertTrue(matching.modelVersion.contains("dual-region-reopen-v1"))
        assertTrue(runCatching{NexusBookOcr.reconcileMixed(a,b){listOf(region("눈이 온다",0.1,0.2,0.12,0.03))}}.isFailure)
    }
}
