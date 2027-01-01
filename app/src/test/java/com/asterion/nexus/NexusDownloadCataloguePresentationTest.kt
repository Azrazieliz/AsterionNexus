package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadCataloguePresentationTest {
    private fun work(module:String="Hentai",source:String="a",title:String="Example",meta:JSONObject=JSONObject())=
        NexusDownloadV11Contract.Work(id="id",sourceId=source,module=module,title=title,identity="identity",edition="edition",
            members=emptyList(),completeInventory=true,metadata=meta.toString())
    private fun card(state:String,verified:Int,total:Int=2,work:NexusDownloadV11Contract.Work=work(),error:String?=null)=
        DownloadWorkCard(work,state,total,verified,error,0)

    @Test fun exactEpisodesShareOnlyKnownPublisherSeries(){
        val first=work(title="Example Episode 1",meta=JSONObject().put("series","Example").put("episode",1))
        val second=work(title="Example Episode 2",meta=JSONObject().put("series","Example").put("episode",2))
        val independent=second.copy(sourceId="b")
        val a=NexusDownloadCataloguePresentation.series(first)!!
        val b=NexusDownloadCataloguePresentation.series(second)!!
        assertEquals(1L,a.episode)
        assertEquals(2L,b.episode)
        assertEquals(a.key,b.key)
        assertNotEquals(a.key,NexusDownloadCataloguePresentation.seriesKey(independent))
        assertNull(NexusDownloadCataloguePresentation.series(first.copy(module="Books")))
        assertNull(NexusDownloadCataloguePresentation.series(work(title="Other 2")))
        assertNull(NexusDownloadCataloguePresentation.series(work(title="Other Episode 2",meta=JSONObject().put("series","Example").put("episode",2))))
    }

    @Test fun statusUsesVerifiedProgressAndNeverClaimsUnknownOwnership(){
        val p=NexusDownloadCataloguePresentation
        assertFalse(p.status(card("complete",0)).owned)
        assertTrue(p.status(card("complete",2)).owned)
        assertFalse(p.status(card("removed",2)).owned)
        assertEquals(.5f,p.status(card("retrieving",1)).fraction!!,0f)
        assertNull(p.status(card("retrieving",0,0)).fraction)
        assertEquals("Waiting to recover",p.status(card("retry",0,error="source")).message)
    }

    @Test fun verticalRowsAndEpisodeKeysFollowStableWorkAndSeriesIdentity(){
        val first=work(title="Example Episode 2",meta=JSONObject().put("series","Example").put("episode",2)).copy(id="episode2")
        val second=work(title="Example Episode 1",meta=JSONObject().put("series","Example").put("episode",1)).copy(id="episode1")
        val standalone=work(title="Standalone").copy(id="standalone")
        val rows=listOf(card("missing",0,work=first),card("missing",0,work=second),card("missing",0,work=standalone))
        val series=checkNotNull(NexusDownloadCataloguePresentation.seriesKey(first))
        val keys=NexusDownloadCataloguePresentation.verticalKeys(rows,"Hentai","scope",null,false,false)
        assertEquals(listOf("catalogue-row:series:$series"),keys)
        val episodes=NexusDownloadCataloguePresentation.verticalKeys(rows,"Hentai","scope",series,false,false)
        assertEquals(listOf("series-heading:$series","work:episode1","work:episode2"),episodes)
        assertEquals(listOf("book-shelf:written"),NexusDownloadCataloguePresentation.verticalKeys(rows,"Books","written",null,true,false))
    }

    @Test fun landscapeSpanAndTorrentTypeUseActualRetainedMetadata(){
        val portrait=work(module="Artworks",meta=JSONObject().put("previewWidth",700).put("previewHeight",1000)).copy(id="portrait")
        val landscape=work(module="Artworks",meta=JSONObject().put("previewWidth",1600).put("previewHeight",900)).copy(id="landscape")
        val other=portrait.copy(id="other")
        val rows=listOf(portrait,landscape,other).map{card("missing",0,work=it)}
        val p=NexusDownloadCataloguePresentation
        assertFalse(p.wide(portrait))
        assertTrue(p.wide(landscape))
        assertEquals(listOf("catalogue-row:work:portrait","catalogue-row:work:landscape","catalogue-row:work:other"),
            p.verticalKeys(rows,"Artworks","scope",null,false,false))
        val mixed=work(module="Torrents",meta=JSONObject().put("receiverModules",org.json.JSONArray(listOf("Games","Books","Audio"))))
        assertTrue(p.wide(mixed))
        assertEquals("Games · Books · Audio",p.subtitle(mixed))
        assertFalse(p.wide(work(module="Torrents")))
        assertEquals("Destination not yet established",p.subtitle(work(module="Torrents")))
    }

    @Test fun durationAndCreditsComeFromActualFacts(){
        val media=work(module="Audio",meta=JSONObject().put("durationSeconds",3671).put("artist","Example artist"))
        val p=NexusDownloadCataloguePresentation
        assertEquals("1:01:11",p.duration(media))
        assertEquals("Example artist · 1:01:11",p.subtitle(media))
        assertNull(p.duration(work()))
    }
}
