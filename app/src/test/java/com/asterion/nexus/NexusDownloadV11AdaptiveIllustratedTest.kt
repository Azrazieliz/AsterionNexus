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
    @Test fun positivelyDeclaredContiguousWindowsBindActualOriginalPageOrigins(){
        val secondUrl=address+"?page=2"
        fun windowDoc(url:String,root:String,start:Int,end:Int,body:String,extra:String="")=Jsoup.parse(
            "<main data-comic-reader data-total-pages='4' data-chapter-number='1' data-chapter-id='id-1' "+
                "data-chapter-url='$root' data-chapter-revision='r4' data-page-window-start='$start' "+
                "data-page-window-end='$end' data-page-count='${end-start+1}' data-page-window-complete='true' $extra>"+body+"</main>",url)
        val first=windowDoc(address,address,1,2,page(1,"/one.png")+page(2,"/two.png"),
            "data-next-window-url='$secondUrl' data-has-more='true'")
        val a=NexusDownloadV11AdaptiveIllustrated.window(first,address,address,1.0,"r4","Chapter 1",emptyList(),true,null){false}
        assertEquals(1L,a.start);assertEquals(2L,a.end);assertEquals(secondUrl,a.declaredNext)
        val second=windowDoc(secondUrl,address,3,4,page(3,"/three.png")+page(4,"/four.png"))
        val b=NexusDownloadV11AdaptiveIllustrated.window(second,address,secondUrl,1.0,"r4","Chapter 1",emptyList(),false,a.chapterId){false}
        assertEquals(listOf(3L,4L),b.pages.map{it.ordinal});assertTrue(b.pages.all{it.sourcePage==secondUrl})
        assertTrue(runCatching{NexusDownloadV11AdaptiveIllustrated.window(second,address,secondUrl,1.0,"r4","Chapter 1",
            emptyList(),true,null){false}}.isFailure)
        val missing=windowDoc(secondUrl,address,3,4,page(4,"/four.png"))
        assertTrue(runCatching{NexusDownloadV11AdaptiveIllustrated.window(missing,address,secondUrl,1.0,"r4","Chapter 1",
            emptyList(),false,a.chapterId){false}}.isFailure)
    }

}
