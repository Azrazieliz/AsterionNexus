package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class AuthorizedOriginalResolverTest {
    private class PublisherProbe(address:String,private val getStatus:Int,
                                 private val methods:MutableList<String>):
        java.net.HttpURLConnection(java.net.URI(address).toURL()){
        override fun connect()=Unit
        override fun disconnect()=Unit
        override fun usingProxy()=false
        override fun getResponseCode():Int{
            methods.add(requestMethod)
            assertEquals("selected-session",getRequestProperty("Cookie"))
            if(requestMethod=="GET")assertEquals("bytes=0-4095",getRequestProperty("Range"))
            return if(requestMethod=="HEAD")403 else getStatus
        }
        override fun getContentType()="application/epub+zip"
        override fun getHeaderField(name:String?)=if(name.equals("Content-Disposition",true))
            "attachment; filename=Original.epub" else null
    }

    @Test fun selectedSignedGetMethodResolvesOriginalWithoutChangingAuthority(){
        val url="https://publisher.example.org/download?id=9"
        val methods=mutableListOf<String>()
        val original=AuthorizedEndpointInspector.probe(url,"BOOKS",{assertEquals(url,it)},
            {"selected-session"}){PublisherProbe(it,206,methods)}
        assertEquals(AccessibleOriginal(url,"Original.epub","epub",url),original)
        assertEquals(listOf("HEAD","GET"),methods)
    }

    @Test fun refusalOfSelectedGetDoesNotTryOtherAccountsOrDestinations(){
        val url="https://publisher.example.org/download?id=9"
        val methods=mutableListOf<String>()
        try{
            AuthorizedEndpointInspector.probe(url,"BOOKS",{assertEquals(url,it)},
                {"selected-session"}){PublisherProbe(it,403,methods)}
            fail("A denial of GET must not be treated as an original")
        }catch(denied:OriginalAccessException){
            assertEquals(OriginalAccessCause.ACCESS_RESTRICTED,denied.reason)
        }
        assertEquals(listOf("HEAD","GET"),methods)
    }
    @Test fun signedOriginalHeadersRestoreOriginalFilename(){
        val url="https://files.example.net/api/download?token=hidden"
        val name=AuthorizedEndpointInspector.filename(
            "attachment; filename*=UTF-8''My%20Book.epub",url)
        assertEquals("My_Book.epub",name)
        assertEquals("epub",AuthorizedEndpointInspector.mediaType(
            "application/epub+zip",name))
        assertEquals("model",AuthorizedEndpointInspector.mediaType(
            "model/gltf-binary","file"))
        assertEquals("video",AuthorizedEndpointInspector.mediaType(
            "video/mp4","file"))
    }

    @Test fun opaqueEndpointsPreserveSpecificMimeAndRejectAccessPages(){
        assertEquals("original.jpg",AuthorizedEndpointInspector.resolvedFilename("image/jpeg","original"))
        assertEquals("original.flac",AuthorizedEndpointInspector.resolvedFilename("audio/flac","original"))
        assertEquals("original.gltf",AuthorizedEndpointInspector.resolvedFilename("model/gltf+json","original"))
        assertEquals("original.7z",AuthorizedEndpointInspector.resolvedFilename("application/x-7z-compressed","original"))
        assertNull(AuthorizedEndpointInspector.resolvedFilename("text/html","selected.epub"))
        assertNull(AuthorizedEndpointInspector.resolvedFilename("application/octet-stream","original"))
        assertNull(AuthorizedEndpointInspector.resolvedFilename("image/jpeg","selected.glb"))
    }
    @Test fun authenticatedAdultGalleryImageIsSelectable(){
        val page="<main><a download href='/file/full.jpg'>Photo original</a></main>"
        val result=AuthorizedOriginalResolver.parse(page,
            "https://creator.example.net/profile/test","ADULT")
        assertEquals("image",result?.kind)
        assertTrue(result?.url?.endsWith("/file/full.jpg")==true)
    }
    @Test fun resolvesOnlyActuallyLinkedOriginals(){
        val html="""<main>
          <a href="/creator/posts/21">Post</a>
          <a download href="https://example.com/files/full-original.zip">Full archive</a>
          <a href="/files/preview.mp4">Preview</a>
        </main>"""
        val result=AuthorizedOriginalResolver.parse(html,"https://example.com/creator/posts/21","ASSETS")
        assertEquals("https://example.com/files/full-original.zip",result?.url)
        assertEquals("archive",result?.kind)
    }
    @Test fun epubDoesNotAcceptPdfOrZip(){
        val html="""<main>
          <a download href="/work.pdf">PDF</a>
          <a download href="/work.zip">ZIP</a>
          <a download href="/book.epub">EPUB</a>
        </main>"""
        val original=AuthorizedOriginalResolver.parse(html,"https://example.org/books","BOOKS")
        assertTrue(original?.url?.endsWith("book.epub")==true)
    }
    @Test fun signedDownloadUrlsCanUseExposedFilename(){
        val html="""<article>
          <a download="FullNovel.epub" href="https://example.org/download?id=246&token=abcd">Download original</a>
        </article>"""
        val original=AuthorizedOriginalResolver.parse(html,
            "https://example.org/post/246","BOOKS")
        assertEquals("FullNovel.epub",original?.filename)
        assertEquals("https://example.org/download?id=246&token=abcd",original?.url)
    }
    @Test fun queryOnlyNamedOriginalAndProbeKeepExactEscapedPublisherPath(){
        val page="https://publisher.example.org/creator/post%2F017?view=1"
        val query="?download=1&part=b&part=a&revision=n%2B01"
        val expected="https://publisher.example.org/creator/post%2F017"+query
        val offered="""<a download="Original.avif" href="${query.replace("&","&amp;")}">Original</a>"""
        val original=AuthorizedOriginalResolver.parse(offered,page,"ARTWORK")
        assertEquals(AccessibleOriginal(expected,"Original.avif","image",page),original)
        assertEquals(expected,AuthorizedOriginalResolver.resolveReference(page,query))
        assertEquals("https://publisher.example.org/media/original.avif",
            AuthorizedOriginalResolver.resolveReference(page,"/media/original.avif"))
        assertNull(AuthorizedOriginalResolver.resolveReference(page,"?revision=%"))
    }

    @Test fun inaccessibleContentIsNotInvented(){
        val html="<main><p>Subscribe to view originals</p></main>"
        assertNull(AuthorizedOriginalResolver.parse(html,"https://example.org/locked","VIDEOS"))
    }
}
