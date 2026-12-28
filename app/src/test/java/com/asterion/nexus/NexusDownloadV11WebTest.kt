package com.asterion.nexus

import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11WebTest {
    @Test fun selectedMixedRosterRetainsOriginalsAndNeverRecommendations(){
        val url="https://publisher.example.org/album/12"
        val doc=Jsoup.parse("""<article>
            <script type="application/ld+json">
            {"@type":"ImageGallery","url":"$url","hasPart":[
                {"@type":"ImageObject","contentUrl":"https://publisher.example.org/full/one.jpg"},
                {"@type":"VideoObject","contentUrl":"https://publisher.example.org/full/two.mp4"}]}
            </script>
            <img src="/thumb/one.jpg">
            <a download href="/full/one.jpg">Duplicate original link</a>
            <video src="/full/two.mp4"></video>
            <aside class="related"><a download href="/other/three.jpg">Other album</a></aside>
            </article>""",url)
        val members=NexusDownloadV11Web.members(doc,JSONObject(),NexusDownloadV11Web.subjects(doc))
        assertEquals(listOf("image/jpeg","video/mp4"),members.map{it.mime})
        assertEquals(listOf("https://publisher.example.org/full/one.jpg","https://publisher.example.org/full/two.mp4"),members.map{it.locator})
    }
    @Test fun finiteStreamNeedsActualEndAndDoesNotInterpretEncryptedOrLiveSources(){
        val url="https://publisher.example.org/video/playlist.m3u8"
        val raw="#EXTM3U\n#EXTINF:3.0,\npart1.ts\n#EXTINF:1.0,\npart2.ts\n#EXT-X-ENDLIST"
        val rows=NexusDownloadV11Web.finiteSegments(raw,url)
        assertEquals(4.0,rows.sumOf{it.seconds},0.0)
        assertTrue(runCatching{NexusDownloadV11Web.finiteSegments(raw.removeSuffix("#EXT-X-ENDLIST"),url)}.isFailure)
        assertTrue(runCatching{NexusDownloadV11Web.finiteSegments(raw.replace("#EXTINF:3.0,","#EXT-X-KEY:METHOD=AES-128\n#EXTINF:3.0,"),url)}.isFailure)
    }
}
