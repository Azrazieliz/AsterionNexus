package com.asterion.videoflow

import com.azrael.pixivdumpsync.SelectedVideoIframePolicy
import com.azrael.pixivdumpsync.SourceIndexParser
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class SelectedPublisherCatalogTest {
    private val cases=listOf(
        Triple("https://dsysav.com/en", "https://dsysav.com/en/watch?v=Another1234",
            "https://dsav.app/en/watch?v=Another1234"),
        Triple("https://xchina.co/", "https://xchina.co/video/id-6b0186908cd75.html",
            "https://en.xchina.co/video/6b0186908cd75"),
        Triple("https://jav.guru/", "https://jav.guru/123456/selected-title/",
            "https://www.jav.guru/123456/updated-title/"),
        Triple("https://javideo.net/en/", "https://javideo.net/fc2ppv-5010565",
            "https://javideo.si/en/fc2ppv-5010565")
    )

    @Test fun registeredAndManualDiscoveryAgreeAndNeverPromoteAPreview(){
        for((root,watch,alias) in cases){
            val listing=Jsoup.parse("""
                <main><article><a href="$watch">Original title</a>
                  <a href="$alias"><img src="https://images.example/real.jpg"></a></article>
                  <video src="/intro.mp4"></video><a href="/full.m3u8">Preview stream</a>
                  <a href="/watch/preview">Preview</a>
                  <aside><a href="${watch.replace("1","2")}">Related</a></aside>
                </main>
            """,root)
            val fromIndex=SourceIndexParser.entries(listing,root,"VIDEOS",1L).single()
            val manual=WebDiscovery.selectedCatalog(root,listing)!!.single()
            assertTrue(WebDiscovery.requiresSelectedPlayerForListing(root))
            assertEquals(watch,manual.url)
            assertEquals("Original title",manual.title)
            assertEquals("https://images.example/real.jpg",manual.preview)
            assertEquals(fromIndex.url,manual.url)
            assertEquals(fromIndex.preview,manual.preview)
            val opened=Jsoup.parse("<title>Selected</title><main><a href='$watch'>Related</a></main>",alias)
            assertEquals(watch,WebDiscovery.selectedCatalog(watch,opened)!!.single().url)
        }
    }

    @Test fun watchRedirectsStayOnTheSelectedItem(){
        for((root,watch,alias) in cases){
            assertTrue(watch,SelectedVideoIframePolicy.allow(watch,alias,true))
            assertFalse(SelectedVideoIframePolicy.allow(watch,root,true))
            assertFalse(SelectedVideoIframePolicy.allow(watch,watch.replace("1","2"),true))
            assertFalse(SelectedVideoIframePolicy.allow(watch,alias+"#other",true))
            assertFalse(SelectedVideoIframePolicy.allow(watch,alias.replace("https:","http:"),true))
            assertFalse(SelectedVideoIframePolicy.allow(watch,alias.replaceFirst(
                java.net.URI(alias).host,java.net.URI(alias).host+".invalid"),true))
        }
        assertNull(VideoSiteProfiles.selectedIdentity("https://dsav.app/en/watch?v=Another1234&v=Other123"))
        assertTrue(VideoHlsDispatch.needsRuntimeBeforeSource("https://dsav.app/en/watch?v=Another1234"))
    }
}
