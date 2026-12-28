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
    @Test fun alternateEncodingsAreNotIndependentRequiredOriginals(){
        val url="https://publisher.example.org/album/12"
        val doc=Jsoup.parse("""<article>
            <video data-original-id="selected-one">
              <source src="/full/one-480.mp4" data-width="640" data-height="480" type="video/mp4">
              <source src="/full/one-1080.mp4" data-width="1920" data-height="1080" type="video/mp4">
              <source src="/sample.mp4" data-width="3840" data-height="2160" data-kind="preview" type="video/mp4">
            </video>
            <video data-original-id="selected-two" src="/full/two.mp4"><source src="/fallback.mp4"></video>
            </article>""",url)
        val rows=NexusDownloadV11Web.members(doc,JSONObject(),emptyList())
        assertEquals(listOf("selected-one","selected-two"),rows.map{it.key})
        assertEquals(listOf("https://publisher.example.org/full/one-1080.mp4","https://publisher.example.org/full/two.mp4"),rows.map{it.locator})
    }
    @Test fun sectionRosterPreservesExactQueriesAndRejectsOtherPublishers(){
        val source=NexusDownloadV11Contract.Source("one","https://publisher.example.org/","Publisher","Books",
            metadata=JSONObject().put("entryUrl","https://publisher.example.org/illustrated").put("entryUrls",
                org.json.JSONArray(listOf("https://publisher.example.org/written?genres=a,b","https://publisher.example.org/illustrated"))).toString())
        assertEquals(listOf("https://publisher.example.org/illustrated","https://publisher.example.org/written?genres=a,b"),NexusDownloadV11Web.sectionUrls(source))
        val bad=source.copy(metadata=JSONObject(source.metadata).put("entryUrls",org.json.JSONArray(listOf("https://foreign.example.org/written"))).toString())
        assertTrue(runCatching{NexusDownloadV11Web.sectionUrls(bad)}.isFailure)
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
