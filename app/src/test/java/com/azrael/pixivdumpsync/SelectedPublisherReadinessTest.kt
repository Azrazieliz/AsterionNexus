package com.azrael.pixivdumpsync

import com.asterion.videoflow.PublisherOriginalExtractors
import com.asterion.videoflow.SiteSpecificOriginalSources
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class SelectedPublisherReadinessTest {
    @Test fun previewDoesNotEndTheWaitForAnExactActiveMaster(){
        val selected="https://en.xchina.co/video/6b0186908cd75"
        val current="https://en.xchina.co/hls/6b0186908cd75/master.m3u8?revision=current"
        val html="""
          <meta name="asterion-selected-xchina-hls" content="true"><main>
          <video id="video-player" data-src="/hls/6b0186908cd75/master.m3u8?revision=old">
            <source src="/previews/short.mp4">
            <source src="/hls/badbadbadbad/master.m3u8">
            <source src="$current">
          </video></main>
        """
        assertTrue(SelectedPlayerWaitPolicy.selectedXChinaReady(selected,html))
        assertEquals(current,PublisherOriginalExtractors.fromHtml(selected,html).single().url)
        assertFalse(SelectedPlayerWaitPolicy.selectedXChinaReady(selected,
            html.replace("6b0186908cd75","badbadbadbad")))
        assertFalse(SelectedPlayerWaitPolicy.selectedXChinaReady(selected,
            "<video src='https://en.xchina.co/sample.mp4'></video>"))
        assertFalse(SelectedPlayerWaitPolicy.selectedXChinaReady(selected,
            html.replace("main>", "main hidden>")))
    }

    @Test fun aDifferentArticleCannotCompleteDelayedPostInspection(){
        val selected="https://jav.guru/123456/selected-video/"
        val page="""<article id="post-123456"><a class="wp-btn-iframe__shortcode" data-localize="example">
            Play</a></article><script>var config={iframe_url:''};</script>"""
        assertTrue(SelectedPlayerWaitPolicy.selectedPostReady(selected,page))
        assertFalse(SelectedPlayerWaitPolicy.selectedPostReady(selected,page.replace("123456","654321")))
        assertFalse(SelectedPlayerWaitPolicy.selectedPostReady(selected,page.substringBefore("<script>")))
    }

    @Test fun activeLazyFrameDoesNotCompeteWithAHiddenPreviousPlayer(){
        val selected="https://javideo.si/en/fc2ppv-5010565"
        val frame="https://streamtape.com/e/OriginalSelected123"
        val page="""<main><div class="video-player">
            <div class="d-none"><iframe src="https://streamtape.com/e/OtherPlayer123"></iframe></div>
            <div hidden><iframe src="https://streamtape.com/e/NotSelected123"></iframe></div>
            <iframe src="about:blank" data-src="$frame"></iframe>
            </div></main>"""
        assertEquals(frame,SiteSpecificOriginalSources.javideoSelected(
            Jsoup.parse(page,selected),selected).single().url)
        assertFalse(SelectedPlayerWaitPolicy.selectedJavideoStapeReady(selected,page.replace("d-none","")))
        assertFalse(SelectedPlayerWaitPolicy.selectedJavideoStapeReady(selected,page.replace(
            "about:blank","https://unrelated.example/other")))
    }
}
