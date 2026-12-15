package com.azrael.pixivdumpsync

import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

/** No network fixtures: the selected reader/title must account for every
 * declared entry and may not change selection while it walks the publisher. */
class ChapterInventoryTest {
    private val title="https://reader.example/serie/sky/"
    private val reader=title+"chapter-2/"

    @Test fun titleCursorPreservesQueryAndOnlyCompleteSelectionIsReturned(){
        val visited=mutableListOf<String>()
        val links=ChapterInventory.series(title,{false}){url->
            visited.add(url)
            val entries=if(url==title)
                """<a href="chapter-2/?edition=JP/">Chapter 2</a><a rel="next" href="?after=M">Next</a>"""
            else """<a href="/serie/sky/chapter-1/">Chapter 1</a>"""
            Jsoup.parse("""<main data-total-chapters="2">$entries</main>""",url)
        }
        assertEquals(listOf(title,title+"?after=M"),visited)
        assertEquals(listOf(title+"chapter-1/",reader+"?edition=JP/"),links.map{it.url})
        assertTrue(ChapterInventory.sameSelection("https://toonily.com/series/sample/","https://toonily.com/serie/sample/"))
        assertFalse(ChapterInventory.sameSelection(title,title+"?edition=JP"))
    }
    @Test fun unsupportedOrIncompleteHistoryCannotIssueACompleteArchive(){
        for(tail in listOf("""<a rel="next" href="?unrecognized=Q">More</a>""",
            """<a rel="next" href="/serie/other/?after=2">More</a>""",
            """<button class="load-more-chapters">More</button>""","")){
            val result=runCatching{ChapterInventory.series(title,{false}){url->
                Jsoup.parse("""<main data-chapter-count="2"><a href="chapter-2/">Chapter 2</a>$tail</main>""",url)
            }}
            assertTrue(result.isFailure)
        }
    }
    @Test fun duplicateContinuationStopsWithoutOpeningAnotherTitle(){
        var requests=0
        assertTrue(runCatching{ChapterInventory.series(title,{false}){url->
            ++requests
            Jsoup.parse("""<main><a href="chapter-2/">Chapter 2</a><a rel="next" href="?after=Q">More</a></main>""",url)
        }}.isFailure)
        assertEquals(2,requests)
    }
    @Test fun readerUsesOriginalSlotsAndPreservesIntentionalRepeat(){
        val result=ChapterInventory.reader(reader,{false}){url->
            Jsoup.parse("""<main><aside><img data-src="/poster.jpg"></aside>
                <div id="reader" data-total-pages="3">
                <img data-page="3" data-src="/a.jpg">
                <img data-page="1" src="/small.jpg" srcset="/a.jpg 1200w, /small.jpg 300w">
                <img data-page="2" src="/poster.jpg" data-original="/b.png">
                </div><a rel="next" href="/serie/sky/chapter-3/">Next chapter</a></main>""",url)
        }
        assertEquals(listOf("https://reader.example/a.jpg","https://reader.example/b.png",
            "https://reader.example/a.jpg"),result)
    }
    @Test fun numericGapsAndConflictingPageBindingsAreNotComplete(){
        for(other in listOf(1,3)){
            assertTrue(runCatching{ChapterInventory.reader(reader,{false}){url->
                Jsoup.parse("""<div id="reader"><img data-page="1" src="/a.jpg">
                    <img data-page="$other" src="/b.jpg"></div>""",url)
            }}.isFailure)
        }
    }

    @Test fun englishFeedRequiresMatchedOffsetsAndMembershipAcrossEveryWindow(){
        val book="aaaaaaaa-bbbb-cccc-dddd-000000000000"
        fun feed(offset:Long,number:Int)=JSONObject("""{"result":"ok","total":2,"offset":$offset,"data":[
            {"id":"aaaaaaaa-bbbb-cccc-dddd-00000000000$number","type":"chapter",
              "attributes":{"translatedLanguage":"en","externalUrl":null,"title":null,"chapter":"$number","pages":9},
              "relationships":[{"type":"manga","id":"$book"}]}]}""")
        val rows=MangaDexChapters.enumerate(book,{false}){offset,_->feed(offset,offset.toInt()+1)}
        assertEquals(listOf("Chapter 1","Chapter 2"),rows.map{it.title})
        assertEquals(listOf(9,9),rows.map{it.declaredPages})
        assertTrue(runCatching{MangaDexChapters.enumerate(book,{false}){_,_->feed(0,1)}}.isFailure)
        assertTrue(runCatching{MangaDexChapters.enumerate(book,{false}){offset,_->feed(offset,1)}}.isFailure)
    }
}
