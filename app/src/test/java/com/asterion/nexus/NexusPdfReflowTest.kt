package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test

class NexusPdfReflowTest {
    @Test fun offsetsDescribeExtractedUtf16AndIncludeBlankLinesAndKindsOfBreak(){
        val source="🪷文\r\n\r한\u2028A\n終"
        val pieces=NexusPdfReflow.segments(source).toList()
        assertEquals(listOf("🪷文","","한","A","終"),pieces.map{it.value})
        assertEquals(3,pieces.first().end)
        assertEquals(5,pieces.first().after)
        assertEquals(source.length,pieces.last().after)
        pieces.forEach{assertEquals(it.value,source.substring(it.start,it.end))}
        pieces.zipWithNext().forEach{(before,after)->assertEquals(before.after,after.start)}
    }
    @Test fun missingOcrGeometryOrDivergentEvidenceCannotPassConfidenceGate(){
        val line=NexusBookOcr.Region("문장",0.1,0.2,0.3,0.4,0.93)
        val page=NexusBookOcr.Result("문장","local","1",1,1,listOf(line),640,480)
        assertEquals("ocr",NexusPdfReflow.scanned(page,0).method)
        for(changed in listOf(page.copy(regions=emptyList()),page.copy(boxesDetected=2),
                page.copy(text="다른"),page.copy(regions=listOf(line.copy(confidence=0.77))))){
            assertTrue(runCatching{NexusPdfReflow.scanned(changed,0)}.isFailure)
        }
    }
}
