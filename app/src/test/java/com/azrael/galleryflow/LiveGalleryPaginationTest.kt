package com.azrael.galleryflow

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.Assert.*
import org.junit.Test

class LiveGalleryPaginationTest {
    private val feed = "https://buondua.net/albums"
    private val second = "$feed?page=2"
    private val third = "$feed?page=3"
    private val fourth = "$feed?page=4"
    private val album = "$feed/neutral-c"
    private val original = "https://cdn.buondua.net/photos/neutral-c/01.png"

    private class PublishedFeed(private val pages:Map<String,String>):HttpClient(){
        val observed=mutableListOf<String>()
        override fun document(url:String,referer:String?):Document{
            observed+=url
            return Jsoup.parse(checkNotNull(pages[url]){"Unexpected fixture request: $url"},url)
        }
    }

    private fun cards(vararg ids:String)=ids.joinToString(""){id->"<a href='/albums/$id'>$id</a>"}
    private fun next(url:String)="<a rel='next' href='$url'>Next</a>"

    @Test fun anOverlappingListingStillReachesTheNextExactImageAlbum(){
        val source=PublishedFeed(mapOf(
            feed to (cards("neutral-a","neutral-b")+next(second)),
            second to (cards("neutral-b")+next(third)),
            third to (cards("neutral-c")+next(fourth)),
            fourth to cards("neutral-boundary"),
            album to "<main><h1>Selected</h1><img src='$original'></main>"
        ))
        val adapter=BuonDuaAdapter(source)
        val entity=adapter.defaultEntities().single()
        val rows=GalleryRequestScope.checkedHead(GalleryListing.stream(adapter,entity,feed),"neutral-boundary"){
            fail("The exact previously saved album is at the fourth page")
        }
        assertEquals(listOf("neutral-a","neutral-b","neutral-c"),rows.map{it.stableId})
        assertEquals(listOf(feed,second,third,fourth),source.observed)
        val media=adapter.fetchGallery(rows.last()).second.single()
        assertEquals(MediaKind.IMAGE,media.kind)
        assertEquals(original,media.url)
        assertEquals(album,media.referer)
        assertEquals(listOf(feed,second,third,fourth,album),source.observed)
    }

    @Test fun reorderingAnEntireEarlierPageDoesNotPermitAThirdRequest(){
        val source=PublishedFeed(mapOf(
            feed to (cards("neutral-a","neutral-b")+next(second)),
            second to (cards("neutral-b","neutral-a")+next(third))
        ))
        val adapter=BuonDuaAdapter(source)
        val observed=mutableListOf<String>()
        assertThrows(AdapterException::class.java){
            adapter.enumerateGalleries(adapter.defaultEntities().single()).forEach{observed+=it.stableId}
        }
        assertEquals(listOf("neutral-a","neutral-b"),observed)
        assertEquals(listOf(feed,second),source.observed)
    }

    @Test fun overlapCannotChooseAnotherFeed(){
        val source=PublishedFeed(mapOf(
            feed to (cards("neutral-a","neutral-b")+next(second)),
            second to (cards("neutral-b")+next("$third&amp;tag=other"))
        ))
        val adapter=BuonDuaAdapter(source)
        val observed=mutableListOf<String>()
        assertThrows(AdapterException::class.java){
            adapter.enumerateGalleries(adapter.defaultEntities().single()).forEach{observed+=it.stableId}
        }
        assertEquals(listOf("neutral-a","neutral-b"),observed)
        assertEquals(listOf(feed,second),source.observed)
    }

    @Test fun changedIdentityCannotLeakNewRowsFromTheSameListing(){
        val entity=SourceEntity(SourceId.GENERIC,"verified-feed","Gallery",feed,"site")
        val adapter=object:PagedGallerySource{
            override val source=entity.source
            override val enabled=true
            override val statusLabel="Gallery"
            override fun matches(url:String)=url==feed
            override fun resolveEntity(inputUrl:String)=entity
            override fun fetchGallery(gallery:GalleryRef):Pair<GalleryMeta,List<MediaRef>> = error("No transfer")
            override fun readListing(entity:SourceEntity,address:String):GalleryListingPage{
                fun row(id:String,url:String)=GalleryRef(source,id,entity.stableId,url,id)
                return when(address){
                    feed->GalleryListingPage(listOf(row("a","$feed/a")),second)
                    second->GalleryListingPage(listOf(row("b","$feed/b"),row("a","$feed/replacement")),third)
                    else->error("Unexpected listing request")
                }
            }
        }
        val observed=mutableListOf<String>()
        assertThrows(AdapterException::class.java){
            adapter.enumerateGalleries(entity).forEach{observed+=it.stableId}
        }
        assertEquals(listOf("a"),observed)
    }
}
