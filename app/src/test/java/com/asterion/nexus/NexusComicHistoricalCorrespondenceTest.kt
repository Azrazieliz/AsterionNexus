package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusComicHistoricalCorrespondenceTest {
    private fun region(key:Int,source:String,left:Int,top:Int,right:Int,bottom:Int)=NexusComicHistoricalCorrespondence.Region(
        key.toString().padStart(64,'0'),(key+20).toString().padStart(64,'0'),source,NexusComicReviewPolicy.Bounds(left,top,right,bottom))

    @Test fun oldWordingAndOrderBindUniqueCurrentInkDespiteChangedLineGeometryAndIds(){
        val first=region(1,"雪が降る",10,20,110,60);val second=region(2,"雪が降る",10,200,110,240)
        val nowFirst=region(3,"雪が降る",12,19,109,61);val nowSecond=region(4,"雪が降る",10,202,111,241)
        val result=checkNotNull(NexusComicHistoricalCorrespondence.bind(listOf(nowFirst,nowSecond),
            listOf(NexusComicHistoricalCorrespondence.Edit(second,"Snow is falling")),listOf(31L to listOf(second,first))))
        assertEquals(mapOf(nowSecond.key to "Snow is falling"),result.wording)
        assertEquals(listOf(nowSecond.dialogue,nowFirst.dialogue),result.order!!.keys)
        assertEquals(31L,result.order.event)
        assertEquals(1,result.historicalWordings)
        assertEquals(1,result.historicalOrders)
    }
    @Test fun noWinnerMayBeGuessedForAmbiguousOrChangedSourceRegions(){
        val old=region(1,"雪が降る",10,20,110,60)
        val edit=NexusComicHistoricalCorrespondence.Edit(old,"Snow falls")
        val a=region(2,"雪が降る",11,21,111,61)
        val b=region(3,"雪が降る",9,19,109,59)
        assertNull(NexusComicHistoricalCorrespondence.bind(listOf(a,b),listOf(edit),emptyList()))
        assertNull(NexusComicHistoricalCorrespondence.bind(listOf(a.copy(source="雨が降る")),listOf(edit),emptyList()))
        assertNull(NexusComicHistoricalCorrespondence.bind(listOf(a.copy(bounds=NexusComicReviewPolicy.Bounds(10,20,110,33))),listOf(edit),emptyList()))
        assertNull(NexusComicHistoricalCorrespondence.bind(listOf(a),listOf(edit,edit),emptyList()))
    }
    @Test fun globallyUniqueHistoricalRosterRecoversLocallyAmbiguousRegion(){
        val oldA=region(1,"雪",10,20,110,60);val oldB=region(2,"雪",35,20,135,60)
        val currentA=region(3,"雪",0,20,100,60);val currentB=region(4,"雪",20,20,120,60)
        val edit=NexusComicHistoricalCorrespondence.Edit(oldA,"Snow")
        assertNull(NexusComicHistoricalCorrespondence.bind(listOf(currentA,currentB),listOf(edit),emptyList()))
        val recovered=checkNotNull(NexusComicHistoricalCorrespondence.bind(listOf(currentA,currentB),
            listOf(edit),listOf(31L to listOf(oldB,oldA))))
        assertEquals(mapOf(currentA.key to "Snow"),recovered.wording)
        assertEquals(listOf(currentB.dialogue,currentA.dialogue),recovered.order!!.keys)
        // If both old regions fit both new regions, the alternating cycle
        // demonstrates actual ambiguity; do not select by order or distance.
        assertNull(NexusComicHistoricalCorrespondence.bind(listOf(currentA,currentB),listOf(edit),
            listOf(31L to listOf(oldB.copy(bounds=oldA.bounds),oldA))))
    }

    @Test fun sameWordsReflowAndRepeatedIdenticalCorrectionsRemainReusableButConflictsStayHeld(){
        val first=region(1,"눈이\n온다",10,20,110,60);val second=region(2,"눈이 온다",11,21,111,61)
        val current=region(3,"눈이 온다",12,19,109,61)
        val one=NexusComicHistoricalCorrespondence.Edit(first,"Snow falls")
        val two=NexusComicHistoricalCorrespondence.Edit(second,"Snow falls")
        val result=checkNotNull(NexusComicHistoricalCorrespondence.bind(listOf(current),listOf(one,two),emptyList()))
        assertEquals(2,result.historicalWordings)
        assertEquals(mapOf(current.key to "Snow falls"),result.wording)
        assertNull(NexusComicHistoricalCorrespondence.bind(listOf(current),listOf(one,two.copy(english="It is raining")),emptyList()))
        assertNull(NexusComicHistoricalCorrespondence.bind(listOf(current.copy(source="눈이온다")),listOf(one),emptyList()))
    }
    @Test fun orderCannotDropNewBubbleOrChooseBetweenConflictingOldOrders(){
        val a=region(1,"雪",0,0,50,50);val b=region(2,"雨",60,60,110,110);val c=region(3,"風",200,200,220,220)
        assertNull(NexusComicHistoricalCorrespondence.bind(listOf(a,b,c),emptyList(),listOf(31L to listOf(a,b))))
        assertNull(NexusComicHistoricalCorrespondence.bind(listOf(a,b),emptyList(),listOf(31L to listOf(a,b),32L to listOf(b,a))))
    }
    @Test fun receiptCorrespondenceUsesSourceInkNotEnglishLetteringEnvelope(){
        val source="雪が降る";val geometry=JSONArray("[[10,20,30,40],[33,20,60,40]]")
        val row=JSONObject().put("key",NexusComicReviewPolicy.regionKey(source,geometry.toString())).put("editable_wording",true)
            .put("source",source).put("geometry",geometry).put("rect",JSONArray("[1,2,100,200]"))
        val receipt=JSONObject().put("width",100).put("height",200)
            .put("replaced",JSONArray().put(row)).put("unresolved",JSONArray())
        assertEquals(NexusComicReviewPolicy.Bounds(10,20,60,40),NexusComicReviewPolicy.sourceRegions(receipt).single().bounds)
        row.put("key","forged")
        assertTrue(NexusComicReviewPolicy.sourceRegions(receipt).isEmpty())
    }
}
