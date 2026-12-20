package com.azrael.pixivdumpsync

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import com.azrael.galleryflow.GenericSiteAdapter
import com.azrael.galleryflow.HttpClient

/** Keep exact historical album recognition separate from new source enrollment.
 * No media is transferred by these parser fixtures. */
class AdultGalleryProviderIntegrationTest {
    @Test fun historicalAlbumsRemainExactWithoutReenrollingTheirProviders() {
        val valid=listOf(
            "https://www.pornpics.com/" to "https://www.pornpics.com/galleries/sample-album-123/",
            "https://en.girlstop.info/" to "https://en.girlstop.info/psto.php?id=258008",
            "https://erosberry.com/" to "https://www.erosberry.com/irina-paisley-scarf-yellow-wall")
        for((site,album) in valid){
            assertTrue(site,AdultGalleryActions.owns(site))
            assertTrue(album,AdultGalleryActions.isAlbum(site,album))
            assertFalse(AdultGalleryActions.isAlbum(site,site))
            assertFalse(AdultGalleryActions.isAlbum(site,"https://ads.example/galleries/other/"))
            assertFalse(AlohaSources.by(AlohaArea.ADULT).any{
                SiteControls.key(it.url)==SiteControls.key(site)
            })
        }
        assertFalse(AdultGalleryActions.isAlbum("https://javideo.net/en/",
            "https://javideo.net/en/fc2ppv-5010565"))
        assertFalse(AdultGalleryActions.isAlbum("https://erosberry.com/",
            "https://www.erosberry.com/videos/ambar-lapiedra-couple-closeup"))
        assertFalse(AdultGalleryActions.isAlbum("https://en.girlstop.info/",
            "https://en.girlstop.info/psto.php"))
        assertFalse(AdultGalleryActions.isAlbum("https://en.girlstop.info/",
            "https://en.girlstop.info/psto.php?id=258008&category=other"))
    }

    @Test fun allPhotoPublishersHaveFirstPartyCatalogCards(){
        val fixtures=listOf(
            Triple("https://www.pornpics.com/",
                "/galleries/sample-album-123/","Sample studio photos"),
            Triple("https://en.girlstop.info/",
                "/psto.php?id=258008","Selected model photos"),
            Triple("https://erosberry.com/",
                "/irina-paisley-scarf-yellow-wall","Irina studio portrait collection"))
        for((source,path,title) in fixtures){
            val html="""<main><article><h2><a href="$path">$title</a></h2></article>
              <aside class="recommended"><a href="https://ads.example/galleries/unrelated/">
              Unrelated advertisement</a></aside></main>"""
            val items=SourceIndexParser.entries(Jsoup.parse(html,source),source,"ADULT",123L)
            assertEquals(source,1,items.size)
            assertEquals(source,title,items.single().title)
            assertTrue(AdultGalleryActions.isAlbum(source,items.single().url))
            assertTrue(AsterionAdultHub.realMedia(items.single()))
        }
    }

    @Test fun noGenericFallbackOnPhotoSiteAccessGateway(){
        for(source in listOf("https://www.pornpics.com/",
            "https://en.girlstop.info/","https://erosberry.com/")){
            val doc=Jsoup.parse("""<main>
                <a href="/models/example">Model listing</a>
                <a href="/videos/example">Video listing</a>
                <a href="/contact">Contact</a>
                </main>""",source)
            assertTrue(SourceIndexParser.entries(doc,source,"ADULT",123L).isEmpty())
        }
    }

    @Test fun onlyPaginationOfTheSelectedGalleryCanAdvance() {
        val selected = "https://en.girlstop.info/psto.php?id=258008"
        val document = Jsoup.parse("""
            <a rel=next href="/psto.php?id=258009">Next album</a>
            <a rel=next href="/psto.php?page=2&id=258008">Next page of this album</a>
        """, selected)
        assertEquals("https://en.girlstop.info/psto.php?page=2&id=258008",
            GenericSiteAdapter(HttpClient()).nextListingPage(document, selected, setOf(selected)))
        assertFalse(AdultGalleryActions.automaticCatalogAllowed(selected))
        assertFalse(AdultGalleryActions.automaticCatalogAllowed("https://www.pornpics.com/popular/"))
        assertFalse(AdultGalleryActions.automaticCatalogAllowed("https://cdn.erosberry.com/source/"))
        assertTrue(AdultGalleryActions.automaticCatalogAllowed("https://everia.club/cosplay-gallery/"))
    }
}
