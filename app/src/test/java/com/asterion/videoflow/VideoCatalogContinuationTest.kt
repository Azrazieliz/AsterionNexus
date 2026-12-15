package com.asterion.videoflow

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class VideoCatalogContinuationTest {
    private val root="https://example.org/Creator/Case?lang=en"
    private val item=VideoHit("Selected recording","https://example.org/video/123")
    private fun parse(html:String)=VideoCatalogContinuation.resolve(
        Jsoup.parse(html,root),root,root,listOf(item))

    @Test fun preserveQueryOnlyCursorAndRetainScope(){
        val page=parse("<a rel='next' href='?lang=en&amp;after=Ax%2F3'>Older</a>")
        assertEquals(root+"&after=Ax%2F3",page.next)
        assertFalse(page.continuationBlocked)
        assertEquals(listOf(item),page.hits)
        assertFalse(VideoCatalogContinuation.advances(root,page.next!!,root+"&after=Ax%2F3"))
        assertFalse(VideoCatalogContinuation.advances(root,root,root.replace("Case","Other")+"&after=B"))
        assertFalse(VideoCatalogContinuation.advances(root,root,root.replace("en","fr")+"&after=B"))
    }

    @Test fun aBlockedOrConflictingControlIsNotProofOfExhaustion(){
        for(control in listOf("<button data-next='later'>More</button>",
            "<a rel='next' href='#javascript'>Next</a>",
            "<a rel='next' href='?lang=en&amp;page=4'>Next</a>",
            "<a rel='next' href='?lang=en&amp;after=x&amp;after=y'>Next</a>",
            "<a rel='next' href='?lang=en&amp;after=x'></a><a class='next' href='?lang=en&amp;after=y'></a>")){
            val page=parse(control)
            assertNull(page.next)
            assertTrue(control,page.continuationBlocked)
            assertEquals(listOf(item),page.hits)
        }
        assertFalse(parse("<main>End of archive</main>").continuationBlocked)
    }

    @Test fun exactControlsAndUnknownInteractiveVideoPagesCannotClaimExhaustion(){
        val next=root+"&after=P%2F2"
        assertEquals(next,parse("<a href='?lang=en&amp;after=P%2F2'><span>Next</span></a>").next)
        assertEquals(next,parse("<button data-next-url='?lang=en&amp;after=P%2F2'>More</button>").next)
        assertEquals(next,parse("<span class='wp-pag__next'><a href='?lang=en&amp;after=P%2F2'>→</a></span>").next)
        for(control in listOf("<button>Load more</button>","<div data-infinite-scroll></div>",
            "<div data-next-cursor='opaque'></div>","<a class=next href='?lang=en&amp;page=2' data-next-page=3>Older</a>",
            "<a href='?lang=en&amp;after=x'>Next</a><a href='?lang=en&amp;after=y' rel=next>Older</a>")){
            val page=parse(control)
            assertTrue(control,page.continuationBlocked)
            assertNull(page.next)
            assertEquals(listOf(item),page.hits)
        }
        val end=parse("<div class=disabled><a class=next href='?lang=en&amp;page=2'>Next</a></div>"+
            "<aside><button>Load more</button></aside><div data-infinite-scroll='false'></div>")
        assertFalse(end.continuationBlocked)
        assertNull(end.next)
    }

    @Test fun changedLandingsAndReorderedRepeatedFiltersCannotMoveTheCursor(){
        val chosen=root+"&filter=A&filter=B"
        val other=root+"&filter=B&filter=A"
        assertFalse(VideoCatalogContinuation.advances(chosen,chosen,other+"&page=2"))
        assertTrue(VideoCatalogContinuation.advances(chosen,chosen,chosen+"&page=2"))
        assertFalse(VideoCatalogContinuation.advances(chosen,chosen+"&offset=20",chosen+"&offset=10"))
        assertFalse(VideoCatalogContinuation.advances(chosen,chosen,chosen+"&page=2&p=2"))
        val wrong=VideoCatalogContinuation.resolve(Jsoup.parse("<main>Wrong feed</main>",other),
            chosen,chosen,listOf(item))
        assertTrue(wrong.hits.isEmpty()&&wrong.continuationBlocked)
        assertTrue(VideoCatalogContinuation.samePage("https://dsysav.com/en","https://dsav.app/en/"))
        assertFalse(VideoCatalogContinuation.samePage("https://dsysav.com/en","https://dsav.app/en/watch?v=other"))
    }

    @Test fun officialNumberedProfilesStayOnTheRegisteredPerformer(){
        val first="https://watchporn.to/models/CaseSensitive/"
        assertTrue(VideoCatalogContinuation.advances(first,first,first+"2/"))
        val numbered=VideoCatalogContinuation.resolve(Jsoup.parse("<a href='2/'>2</a>",first),first,first,listOf(item))
        assertEquals(first+"2/",numbered.next)
        val home="https://fullporner.com/"
        assertEquals(home+"home/2",VideoCatalogContinuation.resolve(
            Jsoup.parse("<a href='/home/2'>2</a>",home),home,home,listOf(item)).next)
        assertTrue(VideoCatalogContinuation.advances(first,first+"2/",first+"3/"))
        assertFalse(VideoCatalogContinuation.advances(first,first+"2/",first+"5/"))
        assertFalse(VideoCatalogContinuation.advances(first,first,first.replace("Case","case")+"2/"))
    }

    @Test fun targetCannotExpandToSiblingSubscriptionsOrPersistTransientQueries(){
        val one=Watch(5,root,"Creator",true,0,null)
        val two=one.copy(id=6,address=root.replace("Case","Sibling"))
        assertNull(VideoCatalogScan.registration(listOf(two),root))
        assertEquals(one,VideoCatalogScan.registration(listOf(two,one),root))
        assertFalse(VideoCatalogScan.matchesTarget(one,"example.org"))
        assertFalse(VideoCatalogScan.matchesTarget(two,one.address))
        assertFalse(VideoCatalogContinuation.retainable(root+"&signature=short-lived"))
        assertFalse(VideoCatalogContinuation.retainable(root+"&%74oken=short-lived"))
        assertTrue(VideoCatalogContinuation.retainable(root+"&page_token=public-next",pagination=true))
    }
}
