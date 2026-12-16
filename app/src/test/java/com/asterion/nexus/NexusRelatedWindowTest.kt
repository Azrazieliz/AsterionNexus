package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusRelatedWindowTest{
    private fun row(id:Long)=NexusRegistry.Item(id,id.toString(16).padStart(64,'0'),"Leaf.txt",
        "text/plain","document","device",1200L)
    private val entries=(100L downTo 1L).map(::row)
    private fun read(window:NexusRelatedWindow):NexusRelatedWindow.Page{
        val order=if(window.previous)entries.reversed() else entries
        return window.page(order.filter{item->
            when{
                window.anchor==0L->true
                window.previous->item.locationId>window.anchor
                else->item.locationId<window.anchor
            }
        }.take(NexusRelatedWindow.LIMIT+1))
    }
    @Test fun sameNamesPastOldLimitRemainDistinctInBothDirections(){
        var current=read(NexusRelatedWindow())
        val all=mutableListOf<Long>()
        val pages=mutableListOf<List<Long>>()
        assertNull(current.before)
        repeat(8){
            val ids=current.rows.map{it.locationId}
            pages.add(ids);all.addAll(ids)
            val next=current.after
            if(next==null){
                assertEquals(entries.map{it.locationId},all)
                for(page in pages.dropLast(1).reversed()){
                    current=read(checkNotNull(current.before))
                    assertEquals(page,current.rows.map{it.locationId})
                    assertNotNull(current.after)
                }
                assertNull(current.before)
                return
            }
            current=read(next)
        }
        fail("No final page")
    }
    @Test fun anExpiredAnchorIsNotAnEmptyLibrary(){
        val empty=NexusRelatedWindow().page(emptyList())
        assertNull(empty.before);assertNull(empty.after)
        assertTrue(runCatching{NexusRelatedWindow(3).page(emptyList())}.isFailure)
        assertTrue(runCatching{NexusRelatedWindow(3).page(listOf(row(3)))}.isFailure)
        assertTrue(runCatching{NexusRelatedWindow(3,true).page(listOf(row(4),row(4)))}.isFailure)
        assertTrue(runCatching{NexusRelatedWindow(3,true).page(listOf(row(5),row(4)))}.isFailure)
    }
}
