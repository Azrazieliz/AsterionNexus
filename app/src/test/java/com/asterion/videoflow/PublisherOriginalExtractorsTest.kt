package com.asterion.videoflow

import org.junit.Assert.*
import org.junit.Test

class PublisherOriginalExtractorsTest {
    private val cases=mapOf(
        "pornhub.com" to "https://pornhub.com/view_video.php?viewkey=ph123456",
        "eporner.com" to "https://www.eporner.com/video-MSADu4C0K92/",
        "hqpornerxxx.com" to "https://hqpornerxxx.com/video/example",
        "jav.guru" to "https://jav.guru/1076295/scene-663-title/",
        "javideo.net" to "https://javideo.net/en/fc2ppv-4994603",
        "roshy.tv" to "https://roshy.tv/video/example",
        "cums.net" to "https://cums.net/video/example",
        "watchporn.to" to "https://watchporn.to/video/1782/title",
        "archivebate.com" to "https://archivebate.com/watch/16458050",
        "livecamrips.to" to "https://livecamrips.to/video/11248256",
        "dsysav.com" to "https://dsysav.com/en/watch?v=MxWT7NmlUoT",
        "xxxi.porn" to "https://xxxi.porn/video/example",
        "notfans.com" to "https://notfans.com/video/example",
        "fullporner.com" to "https://fullporner.com/watch/6af6fbcd2f7835591446cb0f",

        "freepornvideos.xxx" to "https://www.freepornvideos.xxx/videos/example",
        "porneec.com" to "https://porneec.com/sexmex-andrea-castro-my-nympho-wife/",
        "pornbuz.com" to "https://pornbuz.com/video/milfty-deliah-grace-you-think-youll-be-able-to-resist-me-cute-the-hunt-is-on-91071/",
        "taiav.com" to "https://taiav.com/cn/movie/654424d67b410d2615db16e5",
        "omg.porn" to "https://omg.porn/video/example",
        "hentaibros.net" to "https://hentaibros.net/deco-x-deco-the-animation-episode-1/",
        "onlyhentaistuff.com" to "https://onlyhentaistuff.com/video/example",
        "uncensoredhentai.xxx" to "https://uncensoredhentai.xxx/watch/episode-3/",
        "3dhentaix.com" to "https://3dhentaix.com/ntr-compilation/",
        "rule34video.com" to "https://rule34video.com/video/4727221/",
        "avple.tv" to "https://avple.tv/video/sample-123",
        "pimpbunny.com" to "https://pimpbunny.com/videos/selected-scene-123",
        "xchina.co" to "https://en.xchina.co/video/6b00b2b6032b1",
        "bubblecum.lol" to "https://www.bubblecum.lol/video/selected-scene-title/",
        "cosplaytele.com" to "https://cosplaytele.com/selected-cosplay-set/"
    )

    @Test fun avpleSelectedSignedDataSrcSurvivesMediaSourceBlobPromotion(){
        val selected="https://avple.tv/video/sample-123"
        val original="https://media.example/full-movie.mp4?auth=site-signed"
        val html="""<main><div class="video-player">
            <video src="blob:https://avple.tv/123"
                data-src="$original"></video></div>
            <aside class="related"><div class="video-player">
                <video src="blob:https://avple.tv/ad"
                    data-src="https://ads.example/unrelated.mp4"></video>
            </div></aside></main>"""
        assertEquals(listOf(original),PublisherOriginalExtractors.fromHtml(
            selected,html).map{it.url})
        val unrelatedOnly="""<main><aside class="related"><div class="video-player">
            <video src="blob:https://avple.tv/ad" data-src="$original">
            </video></div></aside></main>"""
        assertTrue(PublisherOriginalExtractors.fromHtml(
            selected,unrelatedOnly).isEmpty())
        val noSigned="""<main><div class="video-player">
            <video src="blob:https://avple.tv/123"></video>
            </div></main>"""
        assertTrue(PublisherOriginalExtractors.fromHtml(
            selected,noSigned).isEmpty())
    }

    @Test fun avpleSelectedLazyPlayerDoesNotDiscardDataSrcOrAdmitRelatedClips(){
        val selected="https://avple.tv/video/sample-123"
        val original="https://media.example/full-movie.mp4"
        val html="""<main>
            <aside class="related"><div class="video-player">
                <video data-src="https://ads.example/related.mp4"></video>
            </div></aside>
            <div class="video-player"><video data-src="$original"></video></div>
        </main>"""
        assertEquals(listOf(original),PublisherOriginalExtractors.fromHtml(
            selected,html).map{it.url})
        assertTrue(PublisherOriginalExtractors.fromHtml(
            selected,"<main><aside class='related'><div class='video-player'>"+
                "<video data-src='$original'></video></div></aside></main>")
            .isEmpty())
        assertTrue(PublisherOriginalExtractors.fromHtml(
            selected,"<main><div class='video-player'>"+
                "<video data-src='https://media.example/preview.mp4'>"+
                "</video></div></main>").isEmpty())
    }
    @Test fun eachExistingVideoPublisherHasItsOwnNamedParser(){
        assertEquals(VideoSiteProfiles.coveredHosts,
            PublisherOriginalExtractors.coveredHosts)
        assertEquals(cases.keys,PublisherOriginalExtractors.coveredHosts)
        assertFalse(VideoSiteProfiles.isVideoPage("https://camstreams.tv/videos/1363858/selected-cam-recording/"))
        assertFalse(PublisherOriginalExtractors.owns("https://camstreams.tv/videos/1363858/selected-cam-recording/"))
        for((host,selected) in cases) {
            assertTrue("Route unexpectedly unrecognized: $host",
                VideoSiteProfiles.isVideoPage(selected))
            assertTrue("No native provider adapter: $host",
                PublisherOriginalExtractors.owns(selected))
        }
    }
    @Test fun directMediaIsSelectedFromSitePlayerNotRecommendationOrAdvertisement(){
        val html="""<html><main>
          <video src="https://ads.example/preview.mp4"></video>
          <div id="player"><video src="https://cdn.example/original.mp4"></video></div>
          <aside><video src="https://cdn.example/unrelated.mp4"></video></aside>
          </main></html>"""
        val result=PublisherOriginalExtractors.fromHtml(
            cases.getValue("watchporn.to"),html)
        assertEquals(listOf("https://cdn.example/original.mp4"),
            result.map{it.url})
    }
    @Test fun realSelectedPublisherMetadataMayCarryFullOriginal(){
        val html="""<script type="application/ld+json">
          {"@context":"https://schema.org","@type":"VideoObject",
           "name":"selected","contentUrl":"https://cdn.example/selected.mp4"}
        </script>"""
        assertEquals(listOf("https://cdn.example/selected.mp4"),
            PublisherOriginalExtractors.fromHtml(
                cases.getValue("rule34video.com"),html).map{it.url})
    }
    @Test fun knownPublisherEmbedHtmlCanYieldOriginalWithoutWatchPageGateway(){
        val selected=cases.getValue("eporner.com")
        val publicEmbed="""<main><section id="player"><video>
            <source src="https://cdn.example/eporner-full-scene.mp4"
                    type="video/mp4"/>
          </video></section>
          <aside class="related"><video>
            <source src="https://cdn.example/unrelated-preview.mp4"/>
          </video></aside></main>"""
        val result=PublisherOriginalExtractors.fromHtml(selected,publicEmbed)
        assertEquals(listOf("https://cdn.example/eporner-full-scene.mp4"),
            result.map{it.url})
        assertEquals("https://www.eporner.com/embed/MSADu4C0K92/",
            EpornerOriginalSource.officialEmbed(selected))
    }

    @Test fun archivebateIsExactWatchEmbedNotPreviewOrAdvert(){
        val html="""<div class="player">
          <iframe src="https://ads.example/e/ABC12345"></iframe>
          <iframe src="https://mixdrop.ag/e/ABcdEF123"></iframe>
          </div>
          <video src="https://cdn.freefile.io/other-preview.mp4"></video>"""
        assertEquals(listOf("https://mixdrop.ag/e/ABcdEF123"),
            PublisherOriginalExtractors.fromHtml(
                cases.getValue("archivebate.com"),html).map{it.url})
    }
    @Test fun liveCamRipsUsesOnlyObservedExactSelectedVidaraFrame(){
        val selected=cases.getValue("livecamrips.to")
        val html="""<main><section class="video-player">
          <iframe id="iframe-video"
            src="https://vidara.to/KJq6mx17bB2/" ></iframe>
          <iframe src="https://creative.whitetrafsa.com/widgets/v4/Universal"></iframe>
          <aside class="related"><iframe id="iframe-video"
            src="https://vidara.to/AnotherId12345"></iframe></aside>
          </section></main>"""
        val frames=PublisherOriginalExtractors.fromHtml(selected,html)
        assertEquals(listOf("https://vidara.to/KJq6mx17bB2/"),
            frames.map{it.url})
        assertTrue(SiteSpecificOriginalSources.selectedExtractorFrame(
            selected,frames.single().url))
        assertFalse(SiteSpecificOriginalSources.selectedExtractorFrame(
            selected,"https://vidara.to/watch/OtherId12345"))
        assertFalse(SiteSpecificOriginalSources.selectedExtractorFrame(
            selected,"https://vidara.to/KJq6mx17bB2/?preview=1"))
    }

    @Test fun uncensoredExactNhplayerRejectsOtherExternalIframes(){
        val html="""<iframe src="https://nhplayer.com/v/ABCDE12345/"></iframe>
          <iframe src="https://commenthub.io/v/ABCDE12345/"></iframe>"""
        assertEquals(listOf("https://nhplayer.com/v/ABCDE12345/"),
            PublisherOriginalExtractors.fromHtml(
                cases.getValue("uncensoredhentai.xxx"),html).map{it.url})
    }
    @Test fun shortOnlyHentaibrosAnd3dHentaixMediaCannotBePromoted(){
        for(host in listOf("hentaibros.net","3dhentaix.com")){
            val page=cases.getValue(host)
            val short="""<main><div class="video-player">
              <video data-duration="19" src="https://cdn.example/short.mp4"></video>
              </div></main>"""
            assertTrue(PublisherOriginalExtractors.fromHtml(page,short).isEmpty())
            val full=short.replace("data-duration=\"19\"","data-duration=\"1800\"")
                .replace("/short.mp4","/full.mp4")
            assertEquals(listOf("https://cdn.example/full.mp4"),
                PublisherOriginalExtractors.fromHtml(page,full).map{it.url})
        }
    }
    @Test fun exactSelectedPlayerHlsManifestIsDistinctFromPreview(){
        val selected=cases.getValue("watchporn.to")
        val html="""<main>
            <video src="https://cdn.example/preview.mp4"></video>
            <div id="player">
              <source src="https://cdn.example/selected/master.m3u8"
                      type="application/vnd.apple.mpegurl"/>
            </div></main>"""
        assertEquals(listOf("https://cdn.example/selected/master.m3u8"),
            PublisherOriginalExtractors.fromHtml(selected,html).map{it.url})
    }
    @Test fun cosplayTeleFallbackUsesExactArticleVideoNotImageOrRelatedVideo(){
        val selected=cases.getValue("cosplaytele.com")
        val html="""<main>
          <article><div class="entry-content">
          <img src="https://cdn.cosplaytele.com/selected.jpg"/>
          <video src="https://cdn.cosplaytele.com/selected-full.mp4"></video>
          </div></article>
          <aside class="recommended">
          <video src="https://cdn.cosplaytele.com/unrelated.mp4"></video>
          </aside></main>"""
        assertEquals(listOf("https://cdn.cosplaytele.com/selected-full.mp4"),
            PublisherOriginalExtractors.fromHtml(selected,html).map{it.url})
        assertTrue(PublisherOriginalExtractors.fromHtml(selected,
            "<main><img src='https://cdn.cosplaytele.com/photo.jpg'/></main>").isEmpty())
    }
    @Test fun xchinaSelectedHtml5PromotionKeepsExactOriginalIdentity(){
        val selected="https://en.xchina.co/video/6b0186908cd75"
        val html="<main><div id='video-player'><video "+
            "src='/hls/6b0186908cd75/master.m3u8?sign=fresh'></video></div></main>"
        assertEquals("https://en.xchina.co/hls/6b0186908cd75/master.m3u8?sign=fresh",
            PublisherOriginalExtractors.fromHtml(selected,html).single().url)
        val unrelated=html.replace("/hls/6b0186908cd75/","/hls/deadbeefdeadbeef/")
        assertTrue(PublisherOriginalExtractors.fromHtml(selected,unrelated).isEmpty())
    }

    @Test fun xchinaMissingSelectedHlsNeverPromotesAnArticlePreview(){
        val selected="https://en.xchina.co/video/6b0186908cd75"
        val unrelated="<main><article><video src='https://en.xchina.co/"+
            "preview/unrelated.mp4' data-duration='1800'></video></article></main>"
        assertTrue(PublisherOriginalExtractors.fromHtml(selected,unrelated).isEmpty())
        val valid="<main><div id='video-player' data-src='"+
            "/hls/6b0186908cd75/master.m3u8?sig=issued-token'></div></main>"
        assertEquals(
            "https://en.xchina.co/hls/6b0186908cd75/master.m3u8?sig=issued-token",
            PublisherOriginalExtractors.fromHtml(selected,valid).single().url)
    }

    @Test fun javideoSelectedStapeWwwAliasesRetainTheRecordedExactId(){
        val selected="https://www.javideo.net/en/fc2ppv-5007485"
        val frame="https://www.streamtape.com/e/abcDEF12345"
        val direct="https://www.streamtape.com/get_video?id=abcDEF12345&token=token1234"
        assertEquals("abcDEF12345",StreamtapeSelectedOriginal.selectedFrame(selected,frame))
        assertTrue(StreamtapeSelectedOriginal.isSelectedDirect(frame,direct))
        assertTrue(StreamtapeSelectedOriginal.isSelectedArticleMedia(selected,direct))
        assertFalse(StreamtapeSelectedOriginal.isSelectedDirect(frame,
            direct.replace("abcDEF12345","related12345")))
    }

    @Test fun uncensoredPluralVideoPageRetainsOnlyTheSelectedNhPlayer(){
        val selected="https://uncensoredhentai.xxx/videos/episode-123/"
        val frame="https://nhplayer.com/v/ABCDEFG123"
        assertTrue(VideoSiteProfiles.isVideoPage(selected))
        assertTrue(SiteSpecificOriginalSources.selectedExtractorFrame(selected,frame))
        assertFalse(SiteSpecificOriginalSources.selectedExtractorFrame(
            selected,"https://ads.example/v/ABCDEFG123"))
    }

    @Test fun xchinaTakesOnlyMatchingSelectedFirstPartyHls(){
        val selected="https://en.xchina.co/video/6b0186908cd75"
        val html="""<main><article><div
          id="video-player" class="h-full w-full"
          data-src="/hls/6b0186908cd75/master.m3u8"></div>
          <aside class="related"><div
            id="video-player" data-src="/hls/ffffffffffffff/master.m3u8"></div>
          </aside></article></main>"""
        assertEquals(listOf(
            "https://en.xchina.co/hls/6b0186908cd75/master.m3u8"),
            PublisherOriginalExtractors.fromHtml(selected,html).map{it.url})
        assertTrue(PublisherOriginalExtractors.fromHtml(selected,
            html.replace("/hls/6b0186908cd75/master.m3u8",
                "/hls/ffffffffffffff/master.m3u8")).isEmpty())
        assertTrue(PublisherOriginalExtractors.fromHtml(selected,
            html.replace("data-src=\"/hls/6b0186908cd75/master.m3u8\"",
                "data-src=\"https://unrelated.invalid/hls/6b0186908cd75/master.m3u8\"")).isEmpty())
    }

    @Test fun retiredPornavhdNeverAdmitsIframeOrSelectedMedia(){
        val selected="https://pornavhd.com/2026/11/14/selected_20261114/"
        val frame="https://video.playerrecord.cfd/e/tj9qby7osr0y"
        val html="<main><article><iframe src='$frame'></iframe></article></main>"
        assertFalse(VideoSiteProfiles.isVideoPage(selected))
        assertFalse(PublisherOriginalExtractors.owns(selected))
        assertTrue(PublisherOriginalExtractors.fromHtml(selected,html).isEmpty())
        assertFalse(SiteSpecificOriginalSources.selectedExtractorFrame(
            selected,frame))
    }

    @Test fun listingHomepagesAndUnknownPublishersNeverCreateOriginals(){
        val html="""<div id="player"><video src="https://cdn.example/original.mp4"></video></div>"""
        assertTrue(PublisherOriginalExtractors.fromHtml(
            "https://helloporn.com/video-12345-selected/",html).isEmpty())
        assertFalse(PublisherOriginalExtractors.owns(
            "https://helloporn.com/video-12345-selected/"))
        assertTrue(PublisherOriginalExtractors.fromHtml(
            "https://unknown.example/video/123",html).isEmpty())
    }

    @Test fun relatedLongVideoIsNeverSelectedEvenWithValidDuration(){
        val selected=cases.getValue("hentaibros.net")
        val html="""<main>
            <div class="video-player">
              <video data-duration="2100"
                src="https://cdn.example/selected-original.mp4"></video>
            </div>
            <aside class="related">
              <div class="video-player">
                <video data-duration="2100"
                  src="https://cdn.example/another-scene.mp4"></video>
              </div>
            </aside>
            <div class="recommended">
              <div class="video-player">
                <video data-duration="2250"
                  src="https://cdn.example/recommended.mp4"></video>
              </div>
            </div>
        </main>"""
        assertEquals(listOf("https://cdn.example/selected-original.mp4"),
            PublisherOriginalExtractors.fromHtml(selected,html).map{it.url})
    }

}
