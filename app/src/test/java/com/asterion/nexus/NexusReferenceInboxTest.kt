package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusReferenceInboxTest {
    private fun material():JSONObject{
        fun region(sha:String)=JSONObject().put("sha256",sha).put("region",0).put("maskDigest","c".repeat(64))
        return JSONObject().put("sourcePair",JSONObject().put("left",region("a".repeat(64)))
            .put("right",region("b".repeat(64)))).put("reviewMasks",JSONObject()).put("predictionScoresSupplied",false)
    }
    @Test fun inboxNeverShowsScoredOrSameOriginalMaterial(){
        val actual=material()
        assertTrue(NexusReferenceInbox.describe(actual).contains("aaaaaaaaaaaa"))
        assertTrue(runCatching{NexusReferenceInbox.describe(material().put("predictionScoresSupplied",true))}.isFailure)
        assertTrue(runCatching{NexusReferenceInbox.describe(material().put("score",0.9))}.isFailure)
        val duplicate=material();duplicate.getJSONObject("sourcePair").getJSONObject("right").put("sha256","a".repeat(64))
        assertTrue(runCatching{NexusReferenceInbox.describe(duplicate)}.isFailure)
    }
    @Test fun notificationIdentityIsIndependentOfScanOrderAndDuplicateCopies(){
        val a="a".repeat(64);val b="b".repeat(64)
        assertEquals(NexusReferenceInbox.notificationIdentity(listOf(a,b)),NexusReferenceInbox.notificationIdentity(listOf(b,a,b)))
        assertNotEquals(NexusReferenceInbox.notificationIdentity(listOf(a)),NexusReferenceInbox.notificationIdentity(listOf(a,b)))
    }
    @org.junit.Test fun boundedReferenceWindowsKeepExactCursor(){
        val digests=(0..60).map{it.toString()}
        val first=NexusReferenceInbox.window(digests,null)
        org.junit.Assert.assertEquals(24,first.end)
        org.junit.Assert.assertEquals("23",first.next)
        val second=NexusReferenceInbox.window(digests,first.next)
        org.junit.Assert.assertEquals(24,second.start)
        org.junit.Assert.assertEquals(48,second.end)
        val last=NexusReferenceInbox.window(digests,second.next)
        org.junit.Assert.assertEquals(61,last.end)
        org.junit.Assert.assertNull(last.next)
        org.junit.Assert.assertTrue(runCatching{NexusReferenceInbox.window(digests,"missing")}.isFailure)
    }

}
