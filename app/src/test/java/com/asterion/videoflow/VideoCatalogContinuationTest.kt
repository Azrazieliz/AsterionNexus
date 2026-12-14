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

    @Test fun officialNumberedProfilesStayOnTheRegisteredPerformer(){
        val first="https://watchporn.to/models/CaseSensitive/"
        assertTrue(VideoCatalogContinuation.advances(first,first,first+"2/"))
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
