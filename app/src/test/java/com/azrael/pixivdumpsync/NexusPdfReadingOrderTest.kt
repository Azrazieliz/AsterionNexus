package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class NexusPdfReadingOrderTest{
    private fun block(t:String,l:Double,top:Double,r:Double,b:Double)=NexusPdfReadingOrder.Block(t,listOf(NexusPdfReadingOrder.Rect(l,top,r,b)))
    @Test fun singleColumnPreservesTopToBottom(){
        val result=NexusPdfReadingOrder.order(listOf(block("second",50.0,70.0,500.0,110.0),
            block("first",50.0,10.0,500.0,50.0)),600.0)
        assertTrue(result.reflow);assertEquals(listOf("first","second"),result.text)
    }
    @Test fun columnsAndSpanningHeading(){
        val result=NexusPdfReadingOrder.order(listOf(block("heading",20.0,10.0,580.0,30.0),
            block("left1",20.0,50.0,270.0,85.0),block("right1",330.0,50.0,580.0,85.0),
            block("left2",20.0,100.0,270.0,150.0),block("right2",330.0,100.0,580.0,150.0)),600.0)
        assertTrue(result.reflow)
        assertEquals("geometry-two-columns",result.method)
        assertEquals(listOf("heading","left1","left2","right1","right2"),result.text)
    }
    @Test fun complexAndUnboundedRemainVisuallyPrimary(){
        val result=NexusPdfReadingOrder.order(listOf(block("a",20.0,20.0,400.0,80.0),
            block("b",250.0,30.0,580.0,90.0)),600.0)
        assertFalse(result.reflow)
        assertFalse(NexusPdfReadingOrder.order(listOf(NexusPdfReadingOrder.Block("unbounded",emptyList())),600.0).reflow)
        assertFalse(NexusPdfReadingOrder.order(listOf(block("שלום",20.0,20.0,400.0,80.0)),600.0).reflow)
    }
}
