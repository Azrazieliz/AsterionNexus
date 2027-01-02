package com.asterion.nexus

import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11WebTest {
    @Test fun previewRequiresAnExplicitSelectedPublisherSample(){
        val url="https://publisher.example.org/recording"
        val doc=Jsoup.parse("<main></main>",url)
        val original=JSONObject("""{"@type":"MusicRecording","url":"$url","associatedMedia":
            {"@type":"AudioObject","contentUrl":"$url/full.flac"}}""")
        assertFalse(NexusDownloadV11Web.info(doc,listOf(original)).has("downloadPreview"))
        original.put("sample",JSONObject().put("contentUrl","$url/sample.ogg").put("encodingFormat","audio/ogg"))
        val preview=NexusDownloadV11Web.info(doc,listOf(original)).getJSONObject("downloadPreview")
        assertEquals("$url/sample.ogg",preview.getString("url"))
        assertEquals("selected-publisher-preview",preview.getString("evidence"))
        // Competing samples are not silently attributed to the selected recording.
        original.put("previewUrl","$url/another.mp3")
        assertFalse(NexusDownloadV11Web.info(doc,listOf(original)).has("downloadPreview"))
    }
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
    @Test fun selectedPublisherSearchHitSurvivesRelatedCatalogueCards(){
        val url="https://publisher.example.org/work/selected"
        val source=NexusDownloadV11Contract.Source("search",url,"Selected work","Artworks")
        val doc=Jsoup.parse("""<main><article>
            <script type="application/ld+json">{"@graph":[
                {"@type":"ImageGallery","url":"$url","name":"Selected art","hasPart":[
                    {"@type":"ImageObject","contentUrl":"https://publisher.example.org/full/selected.png"}]},
                {"@type":"ItemList","url":"https://publisher.example.org/catalogue","itemListElement":[
                    {"url":"https://publisher.example.org/work/related"}]}]}</script>
            <a data-work-url="/work/related" href="/work/related">More art</a>
            <img src="/thumb/preview.png">
            </article></main>""",url)
        assertTrue(NexusDownloadV11Web.selectedSearchPublication(doc,source,JSONObject()))
        val actual=NexusDownloadV11Web.members(doc,JSONObject(),NexusDownloadV11Web.subjects(doc))
        assertEquals(listOf("https://publisher.example.org/full/selected.png"),actual.map{it.locator})
        val index=Jsoup.parse("""<main><script type="application/ld+json">
            {"@type":"CollectionPage","url":"$url","mainEntity":{"@type":"ItemList",
            "itemListElement":[{"url":"https://publisher.example.org/work/related"}]}}
            </script><img src="/thumb/preview.png"></main>""",url)
        assertFalse(NexusDownloadV11Web.selectedSearchPublication(index,source,JSONObject()))
    }
    @Test fun actualTypedProfileHandleCanQualifyCreatorWhenDisplayNameIsAbsent(){
        val url="https://publisher.example.org/work/selected"
        val doc=Jsoup.parse("""<main><article><script type="application/ld+json">
            {"@type":"ImageGallery","url":"$url","name":"Artwork",
             "author":{"@type":"Person","url":"https://publisher.example.org/creator/example-handle"},
             "associatedMedia":{"@type":"ImageObject","contentUrl":"https://publisher.example.org/full/a.png"}}
            </script></article><aside class="related"><a rel="author" href="/creator/unrelated">Other author</a></aside></main>""",url)
        val facts=NexusDownloadV11Web.info(doc,NexusDownloadV11Web.subjects(doc))
        assertTrue(NexusDownloadSearchRelevance.qualifiedWork("examplehandle","Artwork",facts,emptyList()))
        assertFalse(NexusDownloadSearchRelevance.qualifiedWork("unrelated","Artwork",facts,emptyList()))
        val other=Jsoup.parse("""<main><script type="application/ld+json">
            {"@type":"ImageGallery","url":"$url","name":"Artwork","author":{"@type":"Person","name":"作家"},
             "associatedMedia":{"@type":"ImageObject","contentUrl":"https://publisher.example.org/full/a.png"}}
            </script><aside class="related"><a rel="author" href="/creator/unrelated">Other author</a></aside></main>""",url)
        val otherFacts=NexusDownloadV11Web.info(other,NexusDownloadV11Web.subjects(other))
        assertFalse(NexusDownloadSearchRelevance.qualifiedWork("unrelated","Artwork",otherFacts,emptyList()))
    }

    @Test fun explicitReadingAndTransliterationBelongToSelectedPublisherPerson(){
        val url="https://publisher.example.org/work/readings"
        val doc=Jsoup.parse("""<article><script type="application/ld+json">{"@graph":[
            {"@type":"ImageGallery","url":"$url","name":"Garden","author":
                {"@type":"Person","name":"星野","nameKana":"ほしの","romanizedName":"Hoshino"},
                "associatedMedia":{"@type":"ImageObject","contentUrl":"$url/full.png"}},
            {"@type":"Person","url":"https://publisher.example.org/other","name":"別人","romanizedName":"WrongPerson"}
            ]}</script></article>""",url)
        val facts=NexusDownloadV11Web.info(doc,NexusDownloadV11Web.subjects(doc))
        assertTrue(NexusDownloadSearchRelevance.qualifiedWork("ホシノ","Garden",facts,emptyList()))
        assertTrue(NexusDownloadSearchRelevance.qualifiedWork("Hoshino","Garden",facts,emptyList()))
        assertFalse(NexusDownloadSearchRelevance.qualifiedWork("WrongPerson","Garden",facts,emptyList()))
    }

    @Test fun explicitAudioCreditScopeIsNotInferredFromNamesOrAlbum(){
        val recording=JSONObject("""{"@type":"MusicRecording","recordingId":"r-1",
            "byArtist":{"name":"Neutral ensemble","@id":"ensemble-id"},
            "credits":[{"artistId":"voice-id","name":"Neutral vocalist","role":"vocals"},
                        {"artistId":"unknown-id","name":"Neutral other"}]}""")
        val facts=NexusDownloadV11Web.audioCreditFacts(recording)
        assertEquals("r-1",facts.getString("recordingId"))
        assertEquals("publisher-declared",facts.getString("recordingIdentityEvidence"))
        assertEquals(1,facts.getJSONArray("credits").length())
        assertEquals("voice-id",facts.getJSONArray("credits").getJSONObject(0).getString("artistId"))
        assertEquals("vocals",facts.getJSONArray("credits").getJSONObject(0).getString("role"))
        val album=NexusDownloadV11Web.audioCreditFacts(JSONObject(recording.toString()).put("@type","MusicAlbum"))
        assertFalse(album.has("credits"))
        assertFalse(album.has("recordingId"))
        assertEquals(1,album.getJSONArray("releaseCredits").length())
        val unnamed=NexusDownloadV11Web.audioCreditFacts(JSONObject("""{"@type":"MusicRecording","byArtist":{"name":"Artist","@id":"id"}}"""))
        assertFalse(unnamed.has("credits"))
        assertFalse(unnamed.has("recordingId"))
    }
    @Test fun explicitRecordingEvidenceFollowsOnlyItsSelectedAudioMember(){
        val url="https://publisher.example.org/album"
        val album=JSONObject("""{"@type":"MusicAlbum","url":"$url","identifier":"release-1",
            "credits":[{"artistId":"album-artist","name":"Album performer","role":"vocals"}],
            "hasPart":[{"@type":"MusicRecording","recordingId":"recording-a",
                "credits":[{"artistId":"actual-voice","name":"Actual performer","role":"vocals"}],
                "associatedMedia":{"@type":"AudioObject","contentUrl":"$url/a.flac","encodingFormat":"audio/flac"}},
                {"@type":"AudioObject","contentUrl":"$url/b.flac","encodingFormat":"audio/flac"}]}""")
        val doc=Jsoup.parse("<main></main>",url)
        val rows=NexusDownloadV11Web.members(doc,JSONObject(),listOf(album))
        assertEquals(2,rows.size)
        val exact=JSONObject(checkNotNull(rows.first{it.locator.endsWith("/a.flac")}.audioFacts))
        assertEquals("recording",exact.getString("audioCreditScope"))
        assertEquals("recording-a",exact.getString("recordingId"))
        assertEquals("publisher-declared",exact.getString("recordingIdentityEvidence"))
        assertEquals("actual-voice",exact.getJSONArray("credits").getJSONObject(0).getString("artistId"))
        assertNull(rows.first{it.locator.endsWith("/b.flac")}.audioFacts)
        val conflict=JSONObject("""{"@type":"MusicRecording","recordingId":"different",
            "associatedMedia":{"@type":"AudioObject","contentUrl":"$url/a.flac","encodingFormat":"audio/flac"}}""")
        val conflicting=NexusDownloadV11Web.members(doc,JSONObject(),listOf(album,conflict))
        assertNull(conflicting.first{it.locator.endsWith("/a.flac")}.audioFacts)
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
    @Test fun structuredNextPageMustBeExactPublisherSiblingAndAgreeWithDom(){
        val url="https://publisher.example.org/catalogue?tag=landscape&page=1"
        val next="https://publisher.example.org/catalogue?tag=landscape&page=2"
        fun fixture(nextPage:String,control:String="")=Jsoup.parse("""<html><body>
            <script type="application/ld+json">{"@type":"ItemList","url":"$url","nextPage":"$nextPage"}</script>
            $control</body></html>""",url)
        assertEquals(next,NexusDownloadV11Web.structuredNext(fixture(next),url)?.address)
        assertTrue(NexusDownloadV11Web.structuredNext(fixture(next,"<a rel='next' href='/catalogue?tag=landscape&page=3'>Next</a>"),url)?.blocked==true)
        assertTrue(NexusDownloadV11Web.structuredNext(fixture("https://other.example.org/catalogue?page=2"),url)?.blocked==true)
        assertTrue(NexusDownloadV11Web.structuredNext(fixture("https://publisher.example.org/catalogue?tag=portrait&page=2"),url)?.blocked==true)
    }
    @Test fun renderedReadinessRequiresObservedCatalogueEvidenceNotNavigationShell(){
        val url="https://publisher.example.org/catalogue"
        assertFalse(NexusDownloadV11Rendered.positiveEvidence(Jsoup.parse("<header><a href='/login'>Sign in</a></header><main>Loading</main>",url)))
        assertFalse(NexusDownloadV11Rendered.positiveEvidence(Jsoup.parse("<aside><article><a href='/ad'>Advertisement</a></article></aside>",url)))
        assertTrue(NexusDownloadV11Rendered.positiveEvidence(Jsoup.parse("<main><article><a href='/work/1'>Original listing</a></article></main>",url)))
        assertTrue(NexusDownloadV11Rendered.positiveEvidence(Jsoup.parse("""<script type="application/ld+json">{"@type":"ItemList","numberOfItems":0}</script>""",url)))
        val script=NexusDownloadV11Rendered.projection()
        assertFalse(script.contains(".click("))
        assertFalse(script.contains(".submit("))
        assertTrue(script.contains("data-next-url"))
        assertTrue(script.contains("data-original-id"))
    }
    @Test fun finiteStreamNeedsActualEndAndDoesNotInterpretEncryptedOrLiveSources(){
        val url="https://publisher.example.org/video/playlist.m3u8"
        val raw="#EXTM3U\n#EXTINF:3.0,\npart1.ts\n#EXTINF:1.0,\npart2.ts\n#EXT-X-ENDLIST"
        val rows=NexusDownloadV11Web.finiteSegments(raw,url)
        assertEquals(4.0,rows.sumOf{it.seconds},0.0)
        assertTrue(runCatching{NexusDownloadV11Web.finiteSegments(raw.removeSuffix("#EXT-X-ENDLIST"),url)}.isFailure)
        assertTrue(runCatching{NexusDownloadV11Web.finiteSegments(raw.replace("#EXTINF:3.0,","#EXT-X-KEY:METHOD=AES-128\n#EXTINF:3.0,"),url)}.isFailure)
    }
    @Test fun unfamiliarObservedCursorRemainsBoundToRegisteredFeedAcrossResumption(){
        val root="https://publisher.example.org/catalogue?tag=one&tag=two"
        val source=NexusDownloadV11Contract.Source("one",root,"Publisher","Artworks")
        val first="$root&resumeMark=A%2Fb%3D"
        val second="$root&resumeMark=next"
        val initial=NexusDownloadV11CataloguePagination(root,null)
        fun observe(body:String,address:String,scope:NexusDownloadV11CataloguePagination)=
            NexusDownloadV11Web.publisherCatalogueContinuation(Jsoup.parse(body,address),source,scope)
        assertEquals(first,observe("<a rel='next' href='$first'>Next</a>",root,initial).address)
        assertEquals("resumeMark",initial.observedKey(root,first))
        val resumed=NexusDownloadV11CataloguePagination(root,"resumeMark")
        assertTrue(resumed.admitsCurrent(first))
        assertEquals(second,observe("<button data-next-cursor='present' data-next-url='$second'>More</button>",first,resumed).address)
        assertEquals("resumeMark",resumed.observedKey(first,second))
        for(target in listOf("https://publisher.example.org/catalogue?tag=two&tag=one&resumeMark=next",
            "$root&otherMark=next","$root&resumeMark=next&extra=1","$root&resumeMark=",
            "https://different.example.org/catalogue?tag=one&tag=two&resumeMark=next")){
            assertTrue(target,observe("<a rel='next' href='$target'>Next</a>",first,resumed).blocked)
            assertNull(resumed.observedKey(first,target))
        }
        assertTrue(observe("<a href='$first'>Next</a>",root,initial).blocked)
        assertTrue(observe("<button data-next-cursor='unbound'>More</button>",root,initial).blocked)
        assertTrue(observe("<a rel='next' href='$first'>Next</a><button data-next-url='$second'>More</button>",root,initial).blocked)
        assertTrue(observe("<a rel='next' href='$root&token=secret'>Next</a>",root,initial).blocked)
        assertEquals(first,observe("""<script type='application/ld+json'>{"@type":"CollectionPage","url":"$root","nextPage":"$first"}</script>""",root,initial).address)
        assertTrue(initial.knownSuccessor(root,"$root&page=2"))
    }

    @Test fun selectedListPointerKeepsActualRosterAndIgnoresUnrelatedCounts(){
        val root="https://publisher.example.org/catalogue"
        val doc=Jsoup.parse("""<script type="application/ld+json">{"@graph":[
            {"@type":"CollectionPage","url":"$root","@id":"#page","mainEntity":{"@id":"#selected"}},
            {"@type":"ItemList","@id":"#selected","numberOfItems":7,"itemListElement":[{"@type":"ListItem","item":{"@id":"#one"}}]},
            {"@type":"CreativeWork","@id":"#one","url":"https://publisher.example.org/work/one","name":"Selected"},
            {"@type":"ItemList","url":"https://publisher.example.org/recommended","numberOfItems":0,
                "itemListElement":[{"url":"https://publisher.example.org/work/other"}]}]}</script>
            <aside><script type="application/ld+json">{"@type":"ItemList","numberOfItems":0}</script></aside>""",root)
        val actual=NexusDownloadV11CatalogueEvidence.observe(doc)
        assertTrue(actual.scoped)
        assertEquals(setOf(7L),actual.counts)
        assertEquals(listOf("https://publisher.example.org/work/one"),actual.rows.map{it.getString("url")})
        assertFalse(actual.exactEmpty)
        val unbound=NexusDownloadV11CatalogueEvidence.observe(Jsoup.parse("""<script type="application/ld+json">{"@type":"ItemList","numberOfItems":1,
            "itemListElement":["https://publisher.example.org/work/one"]}</script>""",root))
        assertEquals(1,unbound.rows.size);assertFalse(unbound.scoped);assertTrue(unbound.counts.isEmpty());assertFalse(unbound.exactEmpty)
        val foreign=NexusDownloadV11CatalogueEvidence.observe(Jsoup.parse("""<script type="application/ld+json">{"@type":"ItemList",
            "url":"https://publisher.example.org/recommended","numberOfItems":0}</script>""",root))
        assertTrue(foreign.counts.isEmpty());assertFalse(foreign.exactEmpty);assertTrue(foreign.rows.isEmpty())
    }

    @Test fun standaloneProseRequiresActualWrittenAttachmentNotAnOrdinaryHtmlPage(){
        val doc=Jsoup.parse("""<main><a href='/chapter.html'>Chapter</a>
            <a download='book.docx' href='/file'>Complete document</a>
            <a download='book.xhtml' href='/reading.xhtml' type='application/xhtml+xml'>Complete reading document</a></main>""","https://publisher.example.org/book")
        assertTrue(NexusDownloadV11Web.members(doc,JSONObject(),emptyList()).isEmpty())
        val selected=NexusDownloadV11Web.members(doc,JSONObject(),emptyList(),standaloneBooks=true)
        assertEquals(setOf(NexusDownloadV11WrittenProse.DOCX,"application/xhtml+xml"),selected.map{it.mime}.toSet())
        assertTrue(selected.none{it.locator.endsWith("chapter.html")})
    }

    @Test fun infiniteScrollNeedsActualSelectedEndNotAQuietOrUnrelatedMarker(){
        val url="https://publisher.example.org/catalogue"
        fun doc(body:String)=Jsoup.parse(body,url)
        assertTrue(NexusDownloadV11Rendered.scrollRequested(doc("<main data-infinite-scroll='true' data-has-more='true'><article>Item</article></main>")))
        assertFalse(NexusDownloadV11Rendered.scrollEnd(doc("<main data-infinite-scroll='true'><article>Item</article></main>")))
        val end=doc("<main data-infinite-scroll='true' data-has-more='false'><article>Item</article></main>")
        assertFalse(NexusDownloadV11Rendered.scrollRequested(end));assertTrue(NexusDownloadV11Rendered.scrollEnd(end))
        assertFalse(NexusDownloadV11Rendered.scrollEnd(doc("<main><article>Item</article><aside data-has-more='false'>Other list</aside></main>")))
        assertFalse(NexusDownloadV11Rendered.scrollEnd(doc("<main data-has-more='false'><div data-next-cursor='present'></div></main>")))
    }

}
