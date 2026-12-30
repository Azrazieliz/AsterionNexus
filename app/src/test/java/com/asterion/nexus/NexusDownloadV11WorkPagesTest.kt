package com.asterion.nexus

import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusDownloadV11WorkPagesTest {
    private val root="https://publisher.example/album/one"
    private val next="$root?opaque=next"
    private val authority=NexusDownloadV11WorkPages.Authority("album-1","release-3")
    private fun typed(url:String,id:String,version:String)=JSONObject().put("url",url).put("identifier",id).put("version",version)
    @Test fun revisionWitnessMustBeWholeWorkNotPageVersion(){
        val first=Jsoup.parse("<main/>",root)
        assertEquals(authority,NexusDownloadV11WorkPages.root(first,listOf(typed(root,"album-1","release-3"))))
        val doc=Jsoup.parse("<main/>",next)
        assertFalse(NexusDownloadV11WorkPages.witness(doc,root,authority,listOf(typed(next,"page-2","release-3"))))
        assertTrue(NexusDownloadV11WorkPages.witness(doc,root,authority,listOf(typed(next,"page-2","page-version")
            .put("isPartOf",typed(root,"album-1","release-3")))))
        assertFalse(NexusDownloadV11WorkPages.witness(doc,root,authority,listOf(typed(next,"page-2","page-version")
            .put("isPartOf",typed(root,"album-1","release-4")))))
    }
    @Test fun firstMemberFingerprintRetainsOrderAndExactSourceFacts(){
        val a=NexusDownloadV11Web.Candidate("$root/a.jpg","a","image/jpeg",root,100L,null,null,null,null,null)
        val b=a.copy(locator="$root/b.jpg",key="b")
        assertNotEquals(NexusDownloadV11WorkPages.firstRows(listOf(a,b)),NexusDownloadV11WorkPages.firstRows(listOf(b,a)))
        assertNotEquals(NexusDownloadV11WorkPages.firstRows(listOf(a,b)),NexusDownloadV11WorkPages.firstRows(listOf(a.copy(bytes=101L),b)))
    }
}
