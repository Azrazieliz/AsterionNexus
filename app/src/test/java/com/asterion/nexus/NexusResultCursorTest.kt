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
}
