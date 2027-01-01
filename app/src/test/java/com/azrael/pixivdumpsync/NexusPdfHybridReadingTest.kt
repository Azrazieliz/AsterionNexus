package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class NexusPdfHybridReadingTest {
    private fun block(text:String,top:Double)=NexusPdfReadingOrder.Block(text,listOf(NexusPdfReadingOrder.Rect(12.0,top,160.0,top+12)))
    @Test fun hybridPageRetainsScannedTextAndRepeatedNativeWordingExactlyOnceInSourceOrder(){
        val native=listOf(block("Same wording",10.0),block("Same wording",90.0))
        val observed=listOf(block("Same wording",10.0),block("Image-borne caption",50.0),block("Same wording",90.0))
        val result=checkNotNull(NexusPdfHybridReading.reconcile(native,observed,200.0,150.0){false})
        assertEquals("hybrid-native-and-ocr-independent-readback",result.authority)
        assertEquals(listOf("Same wording","Image-borne caption","Same wording"),result.parts.map{it.text})
        assertEquals(listOf(listOf(0),emptyList(),listOf(1)),result.parts.map{it.nativeIndices})
        assertEquals(listOf(0,1,2),result.parts.flatMap{it.observedIndices})
    }
    @Test fun fallbackCannotPublishNativeOnlyOrUnconfirmedScannedPortions(){
        val native=listOf(block("Selectable header",10.0))
        val observed=native+block("Scanned body",50.0)
        var reopened=0
        val actual=checkNotNull(NexusPdfHybridReading.confirmed(native,observed,200.0,150.0,{false}){
            reopened++;observed
        })
        assertEquals(1,reopened)
        assertEquals(listOf("Selectable header","Scanned body"),actual.parts.map{it.text})
        assertNull(NexusPdfHybridReading.confirmed(native,observed,200.0,150.0,{false}){native})
        assertNull(NexusPdfHybridReading.confirmed(native,emptyList(),200.0,150.0,{false}){emptyList()})
        assertNull(NexusPdfHybridReading.confirmed(emptyList(),emptyList(),200.0,150.0,{false}){observed})
    }
    @Test fun unmatchedSelectableTextAndCompetingObservedWordingHoldInsteadOfPublishing(){
        val native=listOf(block("Native wording",10.0))
        assertNull(NexusPdfHybridReading.reconcile(native,listOf(block("Different wording",10.0)),200.0,150.0){false})
        assertNull(NexusPdfHybridReading.reconcile(native,listOf(block("Native wording",50.0)),200.0,150.0){false})
    }
    @Test fun scannerReopenMustRecoverRegionNotOnlyRepeatedText(){
        val first=listOf(block("Again",10.0),block("Again",90.0))
        assertTrue(NexusPdfHybridReading.sameObservation(first,first.reversed()){false})
        assertFalse(NexusPdfHybridReading.sameObservation(first,listOf(block("Again",10.0),block("Again",50.0))){false})
    }
}
