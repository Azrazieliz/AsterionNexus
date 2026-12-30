package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NexusDownloadV11ExactRefreshTest{
    private val page="https://publisher.example/work"
    private val old="$page/old.jpg"
    private val sha="a".repeat(64)
    private fun member(digest:String?=sha,resource:String?=null,version:String?=null)=NexusDownloadV11Contract.Member(
        "member",old,"original.jpg","image/jpeg",100L,digest,metadata=JSONObject().put("memberKey","old-key")
            .put("sourcePage",page).put("resourceIdentity",resource).put("version",version).toString())
    private fun candidate(key:String="different-key",digest:String?=sha,resource:String?=null,version:String?=null,
                          bytes:Long?=100L)=NexusDownloadV11Web.Candidate("$page/new.jpg",key,"image/jpeg",page,bytes,digest,
        null,null,null,null,version=version,resourceIdentity=resource)

    @Test fun originalDigestAndExtentCanRecoverChangedLocatorAndSlot(){
        assertEquals(candidate().locator,NexusDownloadV11Web.refreshedCandidate(member(),listOf(candidate()),true)?.locator)
        assertNull(NexusDownloadV11Web.refreshedCandidate(member(),listOf(candidate(bytes=101L)),true))
        assertNull(NexusDownloadV11Web.refreshedCandidate(member(),listOf(candidate(digest="b".repeat(64))),true))
    }
    @Test fun oldSlotAloneDoesNotAuthorizeReplacingPermanentOriginal(){
        val m=member(digest=null)
        val named=candidate("old-key",digest=null)
        assertEquals(named.locator,NexusDownloadV11Web.refreshedCandidate(m,listOf(named),false)?.locator)
        assertNull(NexusDownloadV11Web.refreshedCandidate(m,listOf(named),true))
        val versioned=m.copy(metadata=JSONObject(m.metadata).put("resourceIdentity","r").put("version","v1").toString())
        assertEquals(named.locator,NexusDownloadV11Web.refreshedCandidate(versioned,listOf(named.copy(resourceIdentity="r",version="v1")),true)?.locator)
        assertNull(NexusDownloadV11Web.refreshedCandidate(versioned,listOf(named.copy(resourceIdentity="r",version="v2")),true))
    }
    @Test fun ambiguousAlternativesRemainUnresolved(){
        val a=candidate();val b=a.copy(key="other",locator="$page/another.jpg")
        assertNull(NexusDownloadV11Web.refreshedCandidate(member(),listOf(a,b),true))
    }
}
