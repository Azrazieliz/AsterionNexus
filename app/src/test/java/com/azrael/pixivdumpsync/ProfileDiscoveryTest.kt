package com.azrael.pixivdumpsync

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import com.azrael.pixivdumpsync.PerformerQueueGrant.Lane

class ProfileDiscoveryTest {
    private val root="https://www.pornhub.com/model/jane-example"
    private val watch=NameWatch(3L,"Jane Example",root,true,0L,null)
    private val media="https://www.pornhub.com/view_video.php?viewkey=ph345678"
    private fun listing(address:String,controls:String="",name:String=watch.name,canonical:String=root)=
        Jsoup.parse("""<link rel="canonical" href="$canonical"><h1>$name</h1>
            <main><div class="video-grid"><a href="$media">Original recording</a>
            <section hidden><a href="${media}x">Hidden recording</a></section></div></main>
            $controls""",address)

    @Test fun exactContinuationMustRetainTheSameLivePersonPageAndGrid(){
        val next=root+"?after=abc"
        val first=ProfileDiscovery.inspect(watch,root,listing(root,"<a rel=next href='?after=abc'>More</a>"))
        assertEquals(next,first.next)
        assertEquals(media,first.hits.single().url)
        assertEquals("Verified profile: "+root,first.hits.single().source)
        val later=ProfileDiscovery.inspect(watch,next,listing(next))
        assertEquals(first.payload,later.payload)
        assertNull(later.problem)
        val other=root.replace("jane-example","different-profile")
        for(doc in listOf(listing(root),listing(other),listing(next,name="Another name"),
            listing(next,canonical=other),listing(root+"?after=xyz"))){
            val blocked=ProfileDiscovery.inspect(watch,next,doc)
            assertNotNull(blocked.problem)
            assertTrue(blocked.hits.isEmpty())
        }
    }

    @Test fun unresolvedNextControlIsNotAnEndMarker(){
        val blocked=ProfileDiscovery.inspect(watch,root,listing(root,"<button data-load-more>More</button>"))
        assertNotNull(blocked.problem)
        assertNull(blocked.next)
        assertNotNull(blocked.payload)
        assertFalse(blocked.hits.isEmpty())
        assertNotNull(ProfileDiscovery.inspect(watch,root,Jsoup.parse("<h1>Jane Example</h1>",root)).problem)
    }

    @Test fun periodicHeadChecksAndHistoryAreIndependentlyGranted(){
        val now=86_400_000L
        assertNull(ProfileDiscovery.dueLane(watch,now))
        assertNull(ProfileDiscovery.dueLane(watch.copy(enabled=false,history=true),now))
        assertEquals(Lane.HISTORY,ProfileDiscovery.dueLane(watch.copy(history=true,live=true,lastCheck=now),now))
        assertEquals(Lane.LIVE,ProfileDiscovery.dueLane(watch.copy(history=true,live=true,due=now),now))
        assertNull(ProfileDiscovery.dueLane(watch.copy(history=true,exhausted=true),now))
        assertEquals(Lane.LIVE,ProfileDiscovery.dueLane(watch.copy(history=true,live=true,exhausted=true),now))
    }
}
