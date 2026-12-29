package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusLiteraryRevisionTest {
    @Test fun completedHistoricalReceiptBindsBothLocationAndStamp(){
        val prior=JSONObject().put("indexStamp",12L).put("receipt",JSONObject().put("sourceLocation",4L).put("indexStamp",12L))
        assertFalse(NexusLiteraryStudy.revisionChanged(prior,4L,12L))
        assertTrue(NexusLiteraryStudy.revisionChanged(prior,5L,12L))
        assertTrue(NexusLiteraryStudy.revisionChanged(prior,4L,13L))
    }
    @Test fun formatChangeInvalidatesOldReceiptEvenWithSameSourceAndStamp(){
        val prior=JSONObject().put("indexStamp",12L).put("receipt",JSONObject().put("sourceLocation",4L).put("indexStamp",12L))
        assertTrue(NexusLiteraryStudy.revisionChanged(prior,4L,12L,NexusLiteraryIndex.TXT))
        prior.put("sourceMime",NexusLiteraryIndex.TXT)
        assertFalse(NexusLiteraryStudy.revisionChanged(prior,4L,12L,NexusLiteraryIndex.TXT))
        assertTrue(NexusLiteraryStudy.revisionChanged(prior,4L,12L,NexusLiteraryIndex.EPUB))
    }
    @Test fun documentSectionsRetainFormatWithoutInventingChapterBoundaries(){
        val prior=JSONObject().put("sourceLocation",4L).put("indexStamp",12L).put("sourceMime",NexusLiteraryIndex.PDF)
        assertFalse(NexusLiteraryStudy.revisionChanged(prior,4L,12L,NexusLiteraryIndex.PDF))
        assertTrue(NexusLiteraryStudy.revisionChanged(prior,4L,12L,NexusLiteraryIndex.DOCX))
        assertTrue(NexusLiteraryIndex.sectioned(NexusLiteraryIndex.PDF))
        assertTrue(NexusLiteraryIndex.sectioned(NexusLiteraryIndex.DOCX))
        assertFalse(NexusLiteraryIndex.sectioned(NexusLiteraryIndex.EPUB))
        assertEquals("native-text-page",NexusLiteraryIndex.coverageUnit(NexusLiteraryIndex.PDF))
        assertEquals("native-text-block-section",NexusLiteraryIndex.coverageUnit(NexusLiteraryIndex.DOCX))
    }
    @Test fun pendingRequeueIsNotRepeatedAndUnboundNewRequestIsNotStale(){
        val request=JSONObject().put("chapter",0).put("requestedLocation",5L).put("requestedStamp",13L)
        assertFalse(NexusLiteraryStudy.revisionChanged(request,5L,13L))
        assertTrue(NexusLiteraryStudy.revisionChanged(request,5L,14L))
        assertFalse(NexusLiteraryStudy.revisionChanged(JSONObject().put("chapter",0),5L,13L))
    }
}
