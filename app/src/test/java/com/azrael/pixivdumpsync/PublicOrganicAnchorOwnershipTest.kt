package com.azrael.pixivdumpsync

import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class PublicOrganicAnchorOwnershipTest {
    private val base="https://www.bing.com/search?q=night+sky"
    private val selected="https://publisher.example/show/detail?p=b&p=a"
    private fun html(value:String)=value.replace("&","&amp;")
    private fun wrapped(value:String)=base.substringBefore("/search")+"/ck/a?u=a1"+
        Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun page(title:String,details:String="")="""
        <ol id="b_results"><li class="b_algo"><h2>$title</h2>$details</li></ol>"""
    private fun web(body:String)=KeywordSources.parseGeneralWeb(body,base)
    private fun videos(body:String)=KeywordSources.parseWebIndex(body,base,"Bing Web")

    @Test fun repeatedExactDestinationAcrossTheTitleAndIconKeepsOneResultInBothRoutes(){
        val content=page("""
            <a href="${html(selected)}">Night</a> <a href="${wrapped(selected)}">sky</a>
            <a href="${html(selected)}" aria-hidden="true">Open</a>
        ""","<div itemtype='https://schema.org/VideoObject'></div>")
        for(results in listOf(web(content),videos(content))){
            val hit=results.single()
            assertEquals(selected,hit.url)
            assertEquals("Night sky",hit.title)
        }
        assertTrue(videos(content).single().videoEvidence)
    }

    @Test fun similarButDifferentDestinationOrUnadmittedAnchorDoesNotSelectAResult(){
        val exact=html(selected)
        for(other in listOf("https://publisher.example/show/detail?p=a&amp;p=b",
            "https://publisher.example/show/detail/?p=b&amp;p=a",
            "https://user:pass@publisher.example/show/detail",
            wrapped("https://another.example/show"))){
            val content=page("""<a href="$exact">Night sky</a><a href="$other">Different link</a>""")
            assertEquals(emptyList<RankedHit>(),web(content))
            assertEquals(emptyList<RankedHit>(),videos(content))
        }
    }

    @Test fun sponsoredDescendantsCannotReplaceAnOwnedHeadingOrSupplyItsSnippet(){
        val content=page("""
            <span class="b_ad"><a href="https://ads.example/ad">Unrelated advert</a></span>
            <a href="${html(selected)}">Night <span class="b_sponsored">BUY THIS</span>sky</a>
        ""","""
            <div class="b_ad"><div class="compText">Unrelated sponsored description</div>
            <div itemtype="https://schema.org/VideoObject"></div></div>
            <div class="compText">Visible summary <span class="b_sponsored">BUY THIS</span></div>
        """)
        for(results in listOf(web(content),videos(content))){
            val hit=results.single()
            assertEquals(selected,hit.url)
            assertEquals("Night sky",hit.title)
            assertEquals("Visible summary",hit.description)
        }
        assertFalse(videos(content).single().videoEvidence)
    }
}
