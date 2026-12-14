package com.azrael.galleryflow

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

/** Synthetic authorized-response fixtures only. No browser, file or provider access. */
class FourKhdSelectedChainTest {
    private val album="https://www.4khd.com/content/111/exact-album.html"
    private val bridge="https://m.4khd.com/link/Example123"
    private val share="https://www.terabox.com/s/ExampleShare"
    private val archive="https://files.example.org/selected.zip"
    private val hash="a".repeat(32)

    @Test fun fullArticleAndLinkPrefixSurviveButNoSignedLocationGoesInIdentity(){
        val address=bridge+"?selection=private"
        val doc=Jsoup.parse("""
            <main><article>
              <a href="https://m.4khd.com/other">Other</a>
              <a href="$address"><img alt="Full HD TeraBox"/></a>
              <aside><a href="https://m.4khd.com/related">TeraBox</a></aside>
            </article></main>""",album)
        assertEquals(listOf(address),SelectedAlbumScope.officialOriginalArchives(doc,album))
        assertNotEquals(SelectedAlbumScope.archiveIdentity(address),
            SelectedAlbumScope.archiveIdentity(bridge+"?selection=different"))
        assertFalse(SelectedAlbumScope.archiveIdentity(address).contains("private"))
        assertFalse(SelectedAlbumScope.same4khdSelection(album,album.replace("111","113")))
        assertTrue(SelectedAlbumScope.same4khdSelection(album,album.replace("www.","")+"/"))
        assertFalse(SelectedAlbumScope.same4khdSelection(address,bridge))
        assertThrows(AdapterException::class.java){
            SelectedAlbumScope.officialOriginalArchives(doc,album.replace("exact","wrong"))
        }
    }

    @Test fun delayedButtonBeatsUnrelatedShareAndPendingIsNotAResolution(){
        val client=HttpClient()
        val other="https://www.terabox.com/s/unrelated"
        assertEquals(share,client.selectedBridgeTarget("""
            <aside><a href="$other">ad</a></aside>
            <main><a href="$other">sample</a>
            <button id="custom_button" data-href="$share">Download</button></main>
        """,bridge))
        assertNull(client.selectedBridgeTarget("""
            <a id="custom_button" href="#">Download</a>
            <script>const other="$other";</script>
        """,bridge))
        assertThrows(AdapterException::class.java){
            client.selectedBridgeTarget("""<a id="custom_button" href="$share" data-url="$other"></a>""",bridge)
        }
        assertTrue(GalleryAccessGate.isMaskedForbidden(bridge,200,
            "<html><head><title>403 Forbidden</title></head><body>Denied</body></html>"))
    }

    private fun row(link:String,size:Long=4096L)=JSONObject()
        .put("fs_id","123").put("server_filename","gallery.zip").put("path","/gallery.zip")
        .put("md5",hash).put("size",size).put("download_url",link)
    private fun fake(items:JSONArray,requests:MutableList<String>)=object:HttpClient(){
        override fun textResponse(url:String,referer:String?,accept:String,timeoutMs:Int):TextResponse{
            requests+=url
            if(url==bridge)return TextResponse(
                """<script>window.jsToken="fixture-token";</script>
                <aside>{"downloadUrl":"https://files.example.org/unrelated.zip"}</aside>""",
                share,"text/html")
            check(url.startsWith("https://www.terabox.com/share/list?"))
            assertEquals(share,referer)
            return TextResponse(JSONObject().put("errno",0).put("list",items).toString(),url,"application/json")
        }
    }
    @Test fun redirectedLandingIsConsumedOnceAndLaterFileLinkMustMatch(){
        val requests=mutableListOf<String>()
        val target=fake(JSONArray().put(row("")).put(row(archive)),requests)
            .resolveOriginalTarget(bridge,album,"4KHD")
        assertEquals(2,requests.size)
        assertEquals(archive,target.url)
        assertEquals(share,target.publisherReferer)
        assertEquals(4096L,target.expectedBytes)
        assertEquals(hash,target.expectedMd5)
        assertThrows(AdapterException::class.java){
            fake(JSONArray().put(row("")).put(row(archive,4097L)),mutableListOf())
                .resolveOriginalTarget(bridge,album,"4KHD")
        }
    }
    @Test fun unknownCountNeverConvertsAnEmptyMemberReceiptIntoSuccess(){
        val media=MediaRef(SourceId.FOUR_K_HD,"selected","album",0,bridge,bridge,album,
            kind=MediaKind.ARCHIVE,provider="4KHD")
        assertFalse(GalleryOriginalSetPolicy.archiveReceiptComplete(media,emptyMap(),emptyList(),emptySet()))
    }
}
