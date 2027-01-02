package com.asterion.nexus

import com.azrael.pixivdumpsync.NexusPdfHybridReading
import com.azrael.pixivdumpsync.NexusPdfReadingOrder
import org.junit.Assert.*
import org.junit.Test

class NexusPdfDocumentEvidenceTest {
    private fun block(text:String,top:Double)=NexusPdfReadingOrder.Block(text,listOf(NexusPdfReadingOrder.Rect(12.0,top,160.0,top+12)))
    @Test fun directDocumentEvidenceRetainsActualIndependentlyReopenedScannedBody(){
        val native=listOf(block("Selectable chapter header",10.0))
        val actual=native+block("Image-only caption and body",50.0)
        var reopened=0
        val result=checkNotNull(NexusPdfHybridReading.confirmed(native,actual,200.0,150.0,{false}){reopened++;actual})
        val evidence=NexusPdfDocumentEvidence.reconciled(result)
        assertEquals(1,reopened);assertEquals("Selectable chapter header\nImage-only caption and body",evidence.text)
        assertEquals("ocr_reconciled",evidence.coverage)
    }
    @Test fun nativeLayerWithoutCompleteVisualReadbackCannotClaimCompleteSource(){
        val native=listOf(block("Native wording",10.0))
        val mismatch=listOf(block("Different OCR wording",10.0),block("Image body",50.0))
        assertNull(NexusPdfHybridReading.confirmed(native,mismatch,200.0,150.0,{false}){mismatch})
        val fallback=checkNotNull(NexusPdfDocumentEvidence.fallback("Native wording","Different OCR wording\nImage body",2,2))
        assertEquals("native_text_unreconciled_visual",fallback.coverage);assertEquals("Native wording",fallback.text)
        assertNull(NexusPdfDocumentEvidence.fallback("",null,null,null))
        assertEquals("ocr_partial_regions",NexusPdfDocumentEvidence.fallback("","A detected line",3,1)?.coverage)
    }
    @Test fun matchingNativeGeometryRemainsNativeWhileOcrOnlyNeverClaimsNativeAuthority(){
        val actual=listOf(block("Native complete wording",10.0))
        val matching=checkNotNull(NexusPdfHybridReading.confirmed(actual,actual,200.0,150.0,{false}){error("No OCR-only region")})
        assertEquals("native_text",NexusPdfDocumentEvidence.reconciled(matching).coverage)
        val scanOnly=checkNotNull(NexusPdfHybridReading.confirmed(emptyList(),actual,200.0,150.0,{false}){actual})
        assertEquals("ocr_reconciled",NexusPdfDocumentEvidence.reconciled(scanOnly).coverage)
    }
}
