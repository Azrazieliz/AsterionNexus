package com.azrael.pixivdumpsync

import com.asterion.nexus.NexusBookOcr
import org.junit.Assert.*
import org.junit.Test

class NexusPdfTextEvidenceTest {
    @Test fun ocrPreservesActualTextWithoutClaimingLogicalReflow(){
        val result=NexusBookOcr.Result("line one\nline two","verified-engine","1",2,2,
            listOf(NexusBookOcr.Region("line one",.1,.1,.7,.1,.93)),1200,1600)
        val layer=NexusPdfTextEvidence.recognized(result)
        assertEquals(listOf("line one\nline two"),layer.text)
        assertFalse(layer.reflow)
        assertEquals("offline-ocr",layer.evidence.getString("kind"))
        assertEquals("verified-engine",layer.evidence.getString("modelId"))
        assertFalse(layer.evidence.getBoolean("logicalOrderVerified"))
        assertFalse(layer.evidence.getBoolean("regionReceiptComplete"))
        assertEquals(1,layer.evidence.getJSONArray("regions").length())
    }
    @Test fun emptyOrUnavailableRecognitionNeverBecomesVerifiedText(){
        val blank=NexusPdfTextEvidence.recognized(NexusBookOcr.Result("","engine","1",3,0,emptyList(),1200,1600))
        assertTrue(blank.text.isEmpty())
        assertEquals("no-recognized-text",blank.evidence.getString("ocrOutcome"))
        val unavailable=NexusPdfTextEvidence.unavailable("compatible-offline-engine-unavailable")
        assertTrue(unavailable.text.isEmpty());assertFalse(unavailable.reflow)
        assertEquals("raster-only",unavailable.evidence.getString("kind"))
    }
    @Test fun nativeTextRetainsExistingGeometricReadingPolicy(){
        val native=NexusPdfTextEvidence.native(NexusPdfReadingOrder.Result(listOf("source"),"geometry-single-column",true))
        assertTrue(native.reflow)
        assertFalse(native.evidence.getBoolean("ocrAttempted"))
        assertEquals("native-pdf-text",native.evidence.getString("kind"))
    }
}
