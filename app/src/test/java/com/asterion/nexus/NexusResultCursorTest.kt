package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusResultCursorTest {
    @Test fun newerAndOlderAnchorsRoundTripWithTheirOrdinalFence() {
        val filter=NexusResultIndex.Filter(project="one",profile="E04",mediaOnly=true)
        for(newer in listOf(false,true)){
            val cursor=NexusResultIndex.Cursor(8_000_000_000L,1_904_000_000_000L,"m:receipt/a|b",newer)
            val encoded=cursor.encode(filter.scope())
            assertEquals(cursor,NexusResultIndex.Cursor.decode(filter.scope(),encoded))
            assertNull(NexusResultIndex.Cursor.decode(filter.copy(project="two").scope(),encoded))
            assertNull(NexusResultIndex.Cursor.decode(filter.copy(profile="E07").scope(),encoded))
        }
    }
    @Test fun unknownIndependentAndKnowledgeScopesStayDistinct() {
        val all=NexusResultIndex.Filter()
        val empty=all.copy(project="")
        val knowledge=all.copy(knowledgeOnly=true)
        val pins=knowledge.copy(uses="a".repeat(64))
        assertEquals(4,setOf(all,empty,knowledge,pins).map{it.scope()}.toSet().size)
        val scope=empty.scope()
        assertNull(NexusResultIndex.Cursor.decode(scope,"$scope|-2|10|0|m:item"))
        assertNull(NexusResultIndex.Cursor.decode(scope,"$scope|10|10|2|k:record"))
        assertNull(NexusResultIndex.Cursor.decode(scope,"$scope|10|10|1|untyped"))
    }
    @Test fun checkedRowsNotVisibleCountDriveOlderAndNewerLinks(){
        val newest=NexusResultIndex.Cursor(99L,90L,"m:new")
        val middle=NexusResultIndex.Cursor(99L,60L,"m:unavailable")
        val previous=NexusResultIndex.Cursor(99L,100L,"m:start")
        val (next,back)=NexusResultIndex.checkedCursors(99L,previous,newest,middle,true)
        assertEquals(middle,next)
        assertEquals(newest.copy(newer=true),back)
        val (older,newer)=NexusResultIndex.checkedCursors(99L,middle.copy(newer=true),
            middle.copy(newer=true),newest.copy(newer=true),false)
        assertEquals(middle,older)
        assertNull(newer)
    }

    @Test fun oppositeLinkRemainsWhenTheRestOfTheIndexBecameIneligible(){
        val anchor=NexusResultIndex.Cursor(1L,1L,"k:retired")
        val (older,back)=NexusResultIndex.checkedCursors(1L,anchor,null,null,false)
        assertNull(older)
        assertEquals(anchor.copy(newer=true),back)
    }
    @Test fun anObservedOriginalNeverBorrowsAnotherImagesCursor(){
        val originals=NexusResultIndex.Filter(profile="E08",mediaOnly=true,mime="application/json")
        val first=originals.copy(observedInput="a".repeat(64))
        val second=originals.copy(observedInput="b".repeat(64))
        val cursor=NexusResultIndex.Cursor(8L,6L,"m:observation")
        val key=cursor.encode(first.scope())
        assertEquals(cursor,NexusResultIndex.Cursor.decode(first.scope(),key))
        assertNull(NexusResultIndex.Cursor.decode(second.scope(),key))
        assertNull(NexusResultIndex.Cursor.decode(originals.scope(),key))
    }
}
