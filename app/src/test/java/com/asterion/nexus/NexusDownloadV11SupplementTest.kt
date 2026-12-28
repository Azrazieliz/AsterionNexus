package com.asterion.nexus

import com.azrael.galleryflow.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11SupplementTest {
    @Test fun oneGenericBookmarkDoesNotHideVerifiedSectionRowsOrAdmitSidebar(){
        val root="https://publisher.example.org/catalogue"
        val a="https://publisher.example.org/work/a"
        val b="https://publisher.example.org/work/b"
        val c="https://publisher.example.org/work/c"
        val ad="https://publisher.example.org/work/ad"
        val static=Jsoup.parse("<main><article><a rel='bookmark' href='$a'>First</a></article></main>",root)
        val rendered=Jsoup.parse("""
            <main id="catalogue"><article><a rel="bookmark" href="$a">First</a></article>
            <article><a href="$b"><img alt="Second" src="/preview/b.jpg"></a></article>
            <article><a href="$c"><img alt="Third" src="/preview/c.jpg"></a></article>
            <aside><article><a href="$ad"><img alt="Recommended" src="/preview/ad.jpg"></a></article></aside>
            </main>
        """.trimIndent(),root)
        val requests=mutableListOf<String>()
        val evidence=object:AdaptiveEvidence {
            override fun page(address:String):Document{
                requests.add(address)
                if(address==root)return rendered
                require(address in setOf(a,b,c))
                return Jsoup.parse("<main><section id='original'><img data-full='/full/${address.substringAfterLast('/')}.jpg'></section></main>",address)
            }
            override fun verify(candidate:AdaptiveCandidate)=AdaptiveOriginal(candidate,"image/jpeg",1600,1000,10000)
        }
        val engine=AdaptiveProviderEngine(evidence,null){AdaptiveProviderUrl.samePublisher(root,it)}
        val recipe=AdaptiveRecipe("main#catalogue a[href]","section#original img",MediaKind.IMAGE)
        val saved=listOf(recipe)
        val unknown=AdaptiveProviderEngine.Continuation()
        assertTrue(NexusDownloadV11CatalogueCoverage.needsSupplement(setOf(a),engine.observedListing(static,saved),null,1,unknown))
        assertEquals(setOf(a,b,c),engine.observedListing(rendered,saved))
        val catalog=engine.catalog(root,saved)
        assertEquals(setOf(a,b,c),catalog.verifiedRoutes)
        assertFalse(ad in requests)
        val next=NexusDownloadV11CatalogueCoverage.reconcileCatalogue(unknown,
            AdaptiveProviderEngine.Continuation(catalog.next,catalog.continuationBlocked,catalog.explicitEnd))
        assertFalse(next.explicitEnd)
        assertFalse(NexusDownloadV11CatalogueCoverage.needsSupplement(setOf(a,b,c),setOf(a,b,c),3,3,unknown))
    }

    @Test fun ambiguousSupplementNeverCertifiesAnEnd(){
        val a=AdaptiveProviderEngine.Continuation("https://publisher.example.org/catalogue?page=2")
        val b=AdaptiveProviderEngine.Continuation("https://publisher.example.org/catalogue?page=3")
        assertTrue(NexusDownloadV11CatalogueCoverage.reconcileCatalogue(a,b).blocked)
        assertTrue(NexusDownloadV11CatalogueCoverage.reconcileCatalogue(a,AdaptiveProviderEngine.Continuation(explicitEnd=true)).blocked)
        assertTrue(NexusDownloadV11CatalogueCoverage.reconcileCatalogue(AdaptiveProviderEngine.Continuation(blocked=true),AdaptiveProviderEngine.Continuation(explicitEnd=true)).blocked)
    }
}
