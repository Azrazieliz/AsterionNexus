package com.azrael.galleryflow

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.Assert.*
import org.junit.Test

class GalleryListingTest {
    private val root="https://catalog.example.org/album?tag=red"
    private val entity=SourceEntity(SourceId.GENERIC,"one","Red",root,"site")
    private fun html(url:String,body:String)=Jsoup.parse(body,url)
    private val rows=listOf(GalleryRef(entity.source,"a",entity.stableId,"https://catalog.example.org/album/a","A"))
    private fun page(links:String,url:String=root)=GalleryListing.page(html(url,links),url,rows)

    @Test fun explicitContinuationMustKeepTheSelectedFeed(){
        assertEquals(root+"&after=water",page("<a rel=next href='?tag=red&amp;after=water'>Next</a>").next)
        assertTrue(page("<a rel=next href='?tag=blue&amp;after=water'>Next</a>").blocked)
        assertTrue(page("<a rel=next href='https://other.example.org/album?tag=red&amp;page=2'>Next</a>").blocked)
        assertTrue(page("<a rel=next href='?tag=red&amp;unknown=2'>Next</a>").blocked)
        assertTrue(page("<a rel=next href='?tag=red&amp;page=3'>Next</a>").blocked)
        assertTrue(page("<a rel=next href='?tag=red&amp;after=water'>Next</a>",root+"&after=water").blocked)
        assertFalse(page("<a class=disabled rel=next>Next</a>").blocked)
        assertNull(page("<a class=disabled rel=next>Next</a>").next)
        assertFalse(GalleryListing.retainable(root+"&signature=temporary"))
        assertTrue(GalleryListing.retainable(root+"&after=opaque%3D"))
    }

    @Test fun exactWordPressPageAdvancesInsteadOfReturningToPageOne(){
        val pages="<a href='?tag=red&amp;query-42-page=1'>1</a>"+
            "<a href='?tag=red&amp;query-42-page=3'>3</a>"
        assertEquals(root+"&query-42-page=3",page(pages,root+"&query-42-page=2").next)
        assertTrue(page(pages).blocked)
    }

    @Test fun fourKhdUsesTwoIndependentListingsAndStableAlbumIdentity(){
        val requests=mutableListOf<String>()
        val origin="https://www.4khd.com"
        val cosplay=origin+"/pages/cosplay"
        val album=origin+"/pages/album"
        val fake=object:HttpClient(){
            override fun document(url:String,referer:String?):Document{
                requests+=url
                val card="<a href='/content/34/100.html'>One</a>"
                return html(url,when(url){
                    cosplay->card+"<a href='?query-7-page=2'>2</a>"
                    cosplay+"?query-7-page=2"->"<a href='/content/34/101.html'>Two</a>"
                    album->card+"<a href='/content/34/102.html'>Three</a>"
                    else->error("Unrequested listing")
                })
            }
        }
        val source=FourKhdAdapter(fake)
        val result=source.enumerateGalleries(source.defaultEntities().single()).toList()
        assertEquals(listOf("34/100","34/101","34/102"),result.map{it.stableId})
        assertEquals(listOf(cosplay,cosplay+"?query-7-page=2",album),requests)
    }

    @Test fun failedContinuationPreservesOriginalRowsButIsNotAnEnd(){
        val blocked=page("<button data-next-page=2>More</button>")
        assertTrue(blocked.blocked)
        assertEquals(rows,blocked.rows)
        assertThrows(AdapterException::class.java){
            GalleryListing.verify(html(root,"<article>wrong page</article>"),root+"&page=2")
        }
        assertEquals(GalleryListing.pageIdentity(root+"&page=2"),
            GalleryListing.pageIdentity("https://www.catalog.example.org/album/?page=2&tag=red"))
    }
}
