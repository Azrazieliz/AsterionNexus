package com.asterion.nexus

import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusDownloadV11AdaptiveIllustratedTest {
    private val address="https://publisher.example/title/chapter-1"
    private fun reader(body:String)=Jsoup.parse("<main data-comic-reader data-chapter-number='1' data-total-pages='2' data-chapter-revision='r4'>"+body+"</main>",address)
    private fun page(n:Int,locator:String)= "<img data-page-number='$n' src='/preview.png' data-original-url='$locator'>"
    private fun proof(body:String)=NexusDownloadV11AdaptiveIllustrated.prove(reader(body),address,1.0,"r4","Chapter 1",emptyList()){false}

    @Test fun exactOriginalsInPublisherOrderEvenWithRepeatedSource(){
        val result=proof(page(2,"/page.png")+page(1,"/page.png"))
        assertEquals(listOf(1L,2L),result.pages.map{it.ordinal})
        assertEquals(listOf("https://publisher.example/page.png","https://publisher.example/page.png"),result.pages.map{it.url})
        assertEquals("r4",result.chapterRevision)
    }

    @Test fun missingPageAndUnnumberedReaderImageRemainUnresolved(){
        assertTrue(runCatching{proof(page(1,"/one.png"))}.isFailure)
        assertTrue(runCatching{proof(page(1,"/one.png")+page(2,"/two.png")+"<img src='/unknown.png'>")}.isFailure)
    }

    @Test fun previewOnlyAndConflictingOriginalsCannotBecomeEdition(){
        assertTrue(runCatching{proof(page(1,"/one.png")+"<img data-page-number='2' src='/preview.png'>")}.isFailure)
        assertTrue(runCatching{proof(page(1,"/one.png")+page(1,"/contradict.png")+page(2,"/two.png"))}.isFailure)
    }
}
