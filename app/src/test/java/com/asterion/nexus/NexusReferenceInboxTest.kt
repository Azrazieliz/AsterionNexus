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
    @Test fun planAndEachOriginalMustStillBeCurrentAtUse(){
        fun window()=JSONObject().put("notBefore",10).put("expires",30L)
        val left=window().put("expires",25)
        val right=window().put("notBefore",12)
        val plan=window().put("originals",JSONObject().put("left",left).put("right",right))
        fun live(time:Long)=runCatching{NexusNativeReference.requireCurrent(plan,time)}.isSuccess
        assertFalse(live(11))
        assertTrue(live(12))
        assertTrue(live(24))
        assertFalse(live(25))
        plan.put("expires",22)
        assertFalse(live(22))
        right.put("expires","21")
        assertFalse(live(17))
        right.put("expires",20.5)
        assertFalse(live(17))
        right.put("expires",20L)
        assertFalse(live(20))
        assertTrue(live(19))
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
