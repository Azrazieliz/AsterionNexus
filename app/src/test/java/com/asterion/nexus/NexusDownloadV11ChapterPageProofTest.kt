package com.asterion.nexus

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11ChapterPageProofTest{
    private val url="https://publisher.example/book/chapter-7?page=2"
    private fun doc(attrs:String,body:String="<p>Actual page prose.</p>")=Jsoup.parse(
        "<div id='chapter-content' "+attrs+">"+body+"</div>",url
    )
    private fun root(attrs:String)=doc(attrs).selectFirst("#chapter-content")!!

    @Test fun positivePageOrdinalAndTotalAreBothRequired(){
        assertNull(NexusDownloadV11WrittenChapter.pageExtent(root("data-page-count='5'")))
        assertEquals(NexusDownloadV11WrittenChapter.PageExtent(2L,5L),
            NexusDownloadV11WrittenChapter.pageExtent(root("data-chapter-page-number='2' data-chapter-page-count='5'")))
        assertThrows(IllegalArgumentException::class.java){NexusDownloadV11WrittenChapter.pageExtent(root("data-page-number='2'"))}
        assertThrows(IllegalArgumentException::class.java){NexusDownloadV11WrittenChapter.pageExtent(root("data-page-number='0' data-page-count='5'"))}
        assertThrows(IllegalArgumentException::class.java){NexusDownloadV11WrittenChapter.pageExtent(root("data-page-number='2' data-current-page='3' data-page-count='5'"))}
    }

    @Test fun staticSelectedPageNeedNotClaimWholeChapterButCannotBeLoading(){
        val attrs="data-chapter-page-number='2' data-chapter-page-count='5' data-has-more='true'"
        assertTrue(NexusDownloadV11WrittenChapter.staticPageReady(doc(attrs)){false})
        assertFalse(NexusDownloadV11WrittenChapter.staticPageReady(doc(attrs+" aria-busy='true'")){false})
        assertFalse(NexusDownloadV11WrittenChapter.staticPageReady(doc(attrs+" data-complete-page='false'")){false})
    }

    @Test fun renderedPageRequiresItsOwnPositiveCompletionAndExactImageExtent(){
        val base="data-nexus-reader-visible='1' data-chapter-page-number='2' data-chapter-page-count='5' data-has-more='true'"
        assertFalse(NexusDownloadV11WrittenChapter.renderedReady(doc(base+" data-complete-page='true'"),{false},allowPage=false))
        assertFalse(NexusDownloadV11WrittenChapter.renderedReady(doc(base),{false},allowPage=true))
        assertTrue(NexusDownloadV11WrittenChapter.renderedReady(doc(base+" data-complete-page='true'"),{false},allowPage=true))
        assertFalse(NexusDownloadV11WrittenChapter.renderedReady(doc(base+" data-complete-page='true' data-loading='true'"),{false},allowPage=true))
        val image="<p>Actual prose.</p><img src='https://publisher.example/illustration.png'>"
        assertFalse(NexusDownloadV11WrittenChapter.renderedReady(doc(base+" data-complete-page='true'",image),{false},allowPage=true))
        assertTrue(NexusDownloadV11WrittenChapter.renderedReady(doc(base+" data-complete-page='true' data-image-count='1'",image),{false},allowPage=true))
        assertFalse(NexusDownloadV11WrittenChapter.renderedReady(doc(base+" data-complete-page='true' data-image-count='2'",image),{false},allowPage=true))
    }
}
