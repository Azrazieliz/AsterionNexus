package com.asterion.nexus

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11BrowserBlobTest {
    private val at="https://publisher.example.org/work"
    private val hash="a".repeat(64)
    private fun anchor(href:String="blob:https://publisher.example.org/123",id:String="original",type:String="image/png",name:String="original.png",sha:String=hash)=
        """<a download="$name" data-original-id="$id" data-bytes="123" data-sha256="$sha" type="$type" data-revision="7" href="$href">Download</a>"""
    @Test fun onlyExactDeclaredNonPlayerSameOriginBlobSuppliesStableMember(){
        val doc=Jsoup.parse("<main data-complete-inventory=true>"+anchor()+"</main>",at)
        val one=NexusDownloadV11BrowserBlob.observe(doc).single().spec
        assertEquals(at,one.page);assertEquals(123L,one.bytes);assertEquals(hash,one.sha)
        assertFalse(one.wire().toString().contains("blob:https"))
        assertEquals(one,NexusDownloadV11BrowserBlob.from(one.wire()))
        assertTrue(NexusDownloadV11BrowserBlob.declaredComplete(doc,listOf(one)))
        assertFalse(NexusDownloadV11BrowserBlob.declaredComplete(Jsoup.parse(anchor(),at),listOf(one)))
        assertTrue(NexusDownloadV11BrowserBlob.unresolved(doc)) // static DOM alone is not live browser evidence
    }
    @Test fun rejectedUntrustedOrAmbiguousObjectsNeverBecomeCandidates(){
        for(source in listOf(anchor(href="blob:https://other.example.org/123"),anchor(type="video/mp4",name="source.mp4"),
            anchor(sha=""),anchor()+anchor(href="blob:https://publisher.example.org/different"),
            "<aside>"+anchor()+"</aside>","<video src=\"blob:https://publisher.example.org/123\"></video>"))
            assertTrue(NexusDownloadV11BrowserBlob.observe(Jsoup.parse(source,at)).isEmpty())
    }
}
