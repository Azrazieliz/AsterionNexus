package com.asterion.nexus

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11RenderedWrittenProofTest{
    private val url="https://publisher.example/novel/chapter-1"
    private fun doc(body:String,metadata:String="")=Jsoup.parse("<html><head>"+metadata+"</head><body>"+body+"</body></html>",url)
    private fun typed(text:String,address:String=url):String{
        val row=org.json.JSONObject().put("@type","Chapter").put("url",address)
            .put("headline","Chapter 1").put("position",1).put("articleBody",text)
        return "<script type=\"application/ld+json\">"+row.toString()+"</script>"
    }
    private fun ready(body:String,metadata:String="")=
        NexusDownloadV11WrittenChapter.renderedReady(doc(body,metadata),stop={false})

    @Test fun stableVisibleReaderAloneIsNotACompletenessWitness(){
        assertFalse(ready("<div id='chapter-content' data-nexus-reader-visible='1'><p>Actual words.</p></div>"))
        assertTrue(ready("<div id='chapter-content' data-nexus-reader-visible='1' data-complete-chapter='true'><p>Actual words.</p></div>"))
        assertFalse(ready("<div id='chapter-content' data-complete-chapter='true'><p>Not observed as visible.</p></div>"))
        assertFalse(ready("<div id='chapter-content' data-nexus-reader-visible='1' data-complete-chapter='true' data-has-more='true'><p>First part.</p></div>"))
        assertFalse(ready("<div id='chapter-content' data-nexus-reader-visible='1' data-complete-chapter='true' data-chapter-page-count='3' data-loaded-page-count='2'><p>First part.</p></div>"))
    }

    @Test fun exactTypedChapterProseMustMatchActualOrderedReader(){
        val reader="<article id='article' data-nexus-reader-visible='1'><h1>Chapter 1</h1><p>First actual sentence.</p><p>Second actual sentence.</p></article>"
        assertTrue(ready(reader,typed("First actual sentence.\nSecond actual sentence.")))
        assertFalse(ready(reader,typed("First actual sentence.\nA different sentence.")))
        assertFalse(ready(reader,typed("First actual sentence.\nSecond actual sentence.",url.replace("chapter-1","chapter-2"))))
        assertFalse(ready(reader,typed("First actual sentence.\nSecond actual sentence.")+typed("Contradictory source.")))
        assertFalse(ready("<div id='chapter-content' data-nexus-reader-visible='1'><p>Second actual sentence.</p><p>First actual sentence.</p></div>",
            typed("First actual sentence.\nSecond actual sentence.")))
    }

    @Test fun imageRosterAndConcealedOrUnsupportedReaderContentCannotBeSilentlyDropped(){
        val image="<img src='https://publisher.example/image.png'>"
        val start="<div id='chapter-content' data-nexus-reader-visible='1' data-complete-chapter='true'"
        assertFalse(ready(start+"><p>Actual prose.</p>"+image+"</div>"))
        assertTrue(ready(start+" data-illustration-count='1'><p>Actual prose.</p>"+image+"</div>"))
        assertFalse(ready(start+" data-illustration-count='2'><p>Actual prose.</p>"+image+"</div>"))
        assertFalse(ready(start+"><p>Actual prose.</p><div data-nexus-reader-hidden='1'>Concealed prose.</div></div>"))
        assertFalse(ready(start+"><p>Actual prose.</p><iframe data-nexus-reader-unsupported='1'></iframe></div>"))
    }

    @Test fun separatePositivelyDeclaredReadersAreAmbiguousButNestedEquivalentWrappersAgree(){
        val first="<article id='article' data-nexus-reader-visible='1' data-all-pages='true'>"
        val second="<div id='chapter-content' data-nexus-reader-visible='1' data-all-pages='true'>"
        assertFalse(ready(first+"<p>Actual prose.</p></article>"+second+"<p>Actual prose.</p></div>"))
        assertTrue(ready(first+second+"<p>Actual prose.</p></div></article>"))
    }

    @Test fun completeStaticHttpReaderIsPreferredButExactPublisherContradictionRequiresRecovery(){
        val body="<div id='chapter-content'><p>Actual prose.</p></div>"
        assertFalse(NexusDownloadV11WrittenChapter.staticNeedsRendered(doc(body),stop={false}))
        assertTrue(NexusDownloadV11WrittenChapter.staticNeedsRendered(doc(body,typed("Actual prose.\nMissing continuation.")),stop={false}))
        assertFalse(NexusDownloadV11WrittenChapter.staticNeedsRendered(doc(body,typed("Actual prose.")),stop={false}))
        assertTrue(NexusDownloadV11WrittenChapter.staticNeedsRendered(doc("<div id='chapter-content' aria-busy='true'></div>"),stop={false}))
    }
}
