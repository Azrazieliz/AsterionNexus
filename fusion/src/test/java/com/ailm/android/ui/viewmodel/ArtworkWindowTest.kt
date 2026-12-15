package com.ailm.android.ui.viewmodel

import org.junit.Assert.*
import org.junit.Test

class ArtworkWindowTest {
    private fun page(number:Int,total:Int=817,stamp:String="catalogue-A"):Map<String,Any>{
        val start=(number-1)*200+1
        return mapOf("items" to (start..minOf(total,start+199)).map{mapOf("image_id" to it)},
            "count" to total,"view_stamp" to stamp)
    }

    @Test fun forwardAndReverseKeepContiguousNeighbourPagesIncludingPartialTail(){
        var slice=ArtworkWindow.read(1,200,page(1))
        for(number in listOf(2,3,4,5,2,1)){
            slice=ArtworkWindow.read(number,200,page(number),slice.bounds,slice.rows)
            assertTrue(slice.rows.size<=600)
            assertEquals((slice.bounds.offset+1..slice.bounds.extent).toList(),
                slice.rows.map{(it.getValue("image_id") as Int).toLong()})
            if(number==5){
                assertEquals(401,slice.rows.first()["image_id"])
                assertEquals(817,slice.rows.last()["image_id"])
                assertEquals(2,slice.bounds.edge(0,14))
                assertNull(slice.bounds.edge(410,416))
                assertNull(slice.bounds.edge(410,599))
            }
        }
        assertFalse(slice.bounds.hasEarlier)
        assertEquals(4,slice.bounds.edge(588,599))
        assertNull(slice.bounds.edge(0,13))
        assertEquals(1,slice.rows.first()["image_id"])
    }

    @Test fun noSkippedOrMixedRowsAfterAccessOrOrderChange(){
        val first=ArtworkWindow.read(1,200,page(1))
        for(changed in listOf(page(2,stamp="catalogue-B"),page(2,total=816),page(1),
            page(2)+("items" to listOf(mapOf("image_id" to 201))))){
            assertTrue(runCatching{ArtworkWindow.read(2,200,changed,first.bounds,first.rows)}.isFailure)
        }
        assertTrue(runCatching{ArtworkWindow.read(3,200,page(3),first.bounds,first.rows)}.isFailure)
        assertTrue(runCatching{ArtworkWindow.read(2,200,page(2),first.bounds,first.rows.drop(1))}.isFailure)
    }

    @Test fun emptyAndExactMultipleDoNotDemandAnotherPage(){
        for(total in listOf(0,200)){
            val first=ArtworkWindow.read(1,200,page(1,total))
            assertFalse(first.bounds.hasEarlier)
            assertFalse(first.bounds.hasLater)
            assertNull(first.bounds.edge(0,total-1))
        }
    }
}
