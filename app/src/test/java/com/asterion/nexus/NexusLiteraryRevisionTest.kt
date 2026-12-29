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
    @Test fun pendingRequeueIsNotRepeatedAndUnboundNewRequestIsNotStale(){
        val request=JSONObject().put("chapter",0).put("requestedLocation",5L).put("requestedStamp",13L)
        assertFalse(NexusLiteraryStudy.revisionChanged(request,5L,13L))
        assertTrue(NexusLiteraryStudy.revisionChanged(request,5L,14L))
        assertFalse(NexusLiteraryStudy.revisionChanged(JSONObject().put("chapter",0),5L,13L))
    }
}
