package com.asterion.nexus

import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusTimelineHistoryTest {
    private fun hex(index:Int)=index.toString(16).padStart(64,'0')
    @Test fun pagingInBothDirectionsKeepsTiedDatesAndFiltersBeforeSeeking(){
        val all=mutableMapOf<String,String>()
        for(i in 1..62){
            val row=NexusTimelineHistory.Header(hex(i),UUID(12L,i.toLong()).toString(),123456L,
                if(i<=55)"Ｅｐｉｓｏｄｅ $i demo" else "Unrelated",true,2,3,0)
            all[row.key]="do not parse the full clips on list"
            all["timeline:"+row.key]=row.encode()
        }
        all[hex(100)]="older manual session"
        fun page(anchor:String="",newer:Boolean=false)=NexusTimelineHistory.page(all,"demo episode",anchor,newer)
        val first=page()
        assertTrue(first.legacy && first.older && !first.newer)
        val second=page(first.rows.last().cursor)
        assertTrue(second.older && second.newer)
        val third=page(second.rows.last().cursor)
        assertTrue(!third.older && third.newer)
        assertEquals((55 downTo 1).map(::hex),(first.rows+second.rows+third.rows).map{it.key})
        assertEquals(second,page(third.rows.first().cursor,true))
        assertEquals(first,page(second.rows.first().cursor,true))
    }
    @Test fun missingFullInputOrderNeverGetsReconstructedFromClips(){
        val one=NexusTimelineHistory.Original(hex(1),12L,hex(3),"")
        val two=NexusTimelineHistory.Original(hex(2),14L,hex(4),hex(5))
        val original=NexusTimelineHistory.Selection(false,listOf(one,two))
        val body=JSONObject().put("source_order_v1",original.encode())
        assertEquals(original,NexusTimelineHistory.Selection.read(original.key,body))
        val legacy=JSONObject().put("clips",body)
        assertNull(NexusTimelineHistory.Selection.read(original.key,legacy))
        for(wrong in listOf(original.copy(automatic=true),original.copy(originals=listOf(two,one)))){
            assertTrue(runCatching{NexusTimelineHistory.Selection.read(wrong.key,body)}.isFailure)
        }
        assertTrue(runCatching{original.copy(originals=listOf(one,two.copy(location=one.location)))}.isFailure)
    }
}
