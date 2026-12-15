package com.asterion.nexus

import com.azrael.galleryflow.SelectedPageTransfer
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class NexusSelectedLinkTest{
    private val item="https://catalog.example.org/item?id=7&sig=opaque#panel"
    @Test fun signedPageIsOneItemNeverAWebsiteOrAStrippedRequest(){
        assertNull(NexusWebsiteOpen.website(item))
        assertEquals(NexusSelectedLink.Route.ONE_OFF,NexusSelectedLink.plan(item).route)
        val scope=UUID.randomUUID().toString()
        val request=SelectedPageTransfer.Request(item,"ARTWORK",scope)
        val reopened=checkNotNull(SelectedPageTransfer.parse(request.encoded()))
        assertEquals(item,reopened.address)
        assertEquals(scope,reopened.account)
        assertFalse(reopened.label().contains("opaque"))
        assertFalse(reopened.label().contains("panel"))
        assertEquals(NexusSelectedLink.Route.ONE_OFF,
            NexusSelectedLink.plan("https://catalog.example.org/item?id=7").route)
    }
    @Test fun fragmentSelectsExactlyOneTargetOrNone(){
        val input=Jsoup.parse("<article id='panel'><img data-original='a.jpg'></article>"+
            "<article id='other'><img data-original='b.jpg'></article>",item.substringBefore('#'))
        val isolated=SelectedPageTransfer.isolate(input,"panel")
        assertEquals("a.jpg",isolated.select("img").single().attr("data-original"))
        assertEquals(input.location(),isolated.location())
        assertThrows(SelectedPageTransfer.FragmentUnavailable::class.java){SelectedPageTransfer.isolate(input,"missing")}
        input.body().appendElement("section").attr("id","panel")
        assertThrows(SelectedPageTransfer.FragmentUnavailable::class.java){SelectedPageTransfer.isolate(input,"panel")}
    }
    @Test fun equalSizedOriginalsCannotShareALiveRateWindow(){
        fun original(position:Int,received:Long)=NexusDownloadMeter.Bytes("job",received,3000,
            listOf(SelectedPageTransfer.unit(position,2,false)))
        val baseline=NexusDownloadMeter.observe(emptyMap(),listOf(original(1,100)),0)
        val same=NexusDownloadMeter.observe(baseline,listOf(original(1,250)),1000)
        assertTrue(same.getValue("job").moving(1000))
        val next=NexusDownloadMeter.observe(same,listOf(original(2,450)),2000)
        assertFalse(next.getValue("job").moving(2000))
        assertNull(next.getValue("job").speed)
        assertEquals("Page 2 of 3",SelectedPageTransfer.unit(2,3,true))
        assertEquals("Assembling 3 pages",SelectedPageTransfer.unit(0,3,true))
        assertNull(SelectedPageTransfer.unit(1,1,false))
    }

    @Test fun exactFormatsAndSelectionRestrictionsSurviveRouting(){
        val book="https://catalog.example.org/edition.epub"
        assertEquals("BOOKS",NexusSelectedLink.nativeEntry(book,"BOOKS").area)
        assertThrows(IllegalArgumentException::class.java){NexusSelectedLink.nativeEntry(book,"VIDEOS")}
        assertEquals(NexusSelectedLink.Route.ONE_OFF,NexusSelectedLink.plan(book+"?sig=private").route)
        assertEquals(NexusSelectedLink.Route.DIRECT_VIDEO,NexusSelectedLink.plan(book+".mp4?sig=private").route)
        for(bad in listOf(book+".mp4#t=70","http://catalog.example.org/a.jpg",
            "https://user:pass@catalog.example.org/a","https://127.0.0.1/item","magnet:?xt=urn:btih:bad")){
            assertEquals(NexusSelectedLink.Route.UNSUPPORTED,NexusSelectedLink.plan(bad).route)
        }
    }
}
