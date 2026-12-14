package com.azrael.pixivdumpsync

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class Mp4CatalogScopeTest {
    private val series = Mp4Follow(1L, "Tensura", "Tensura", "", "EPUB", 1, true, true, null, 0L, null)

    @Test fun indexAttachmentsAndFamilyMentionsDoNotBecomeOriginals() {
        val index = Mp4CatalogScope.seeds(series).single { it.role == Mp4CatalogScope.Role.RELATED }
        val page = Jsoup.parse("""<article>
            <a href="/threads/t.52/">Tensura: Another Tale</a>
            <a href="/threads/f.56/">An unrelated title, for fans of Tensura</a>
            <p>Volume 1 <a href="/files/other.epub">download</a></p>
            </article>""", index.address)
        val observed = Mp4CatalogScope.observations(page, series, index, false)
        assertTrue(observed.releases.isEmpty())
        assertTrue(observed.children.isEmpty())
        assertEquals(listOf("Tensura: Another Tale"), observed.related)
        assertFalse(Mp4CatalogScope.exact("Tensura: Another Tale", series))
        assertTrue(Mp4CatalogScope.exact("Tensura Volume 1 EPUB", series))
    }

    @Test fun paginationRequiresSameForumOrThreadWithNoSessionState() {
        val url = "https://mp4directs.com/threads/tensura.100/"
        val step = requireNotNull(Mp4CatalogScope.workStep(url))
        val second = url + "page-2"
        val doc = Jsoup.parse("""<a class="pageNav-jump--next" href="$second">Next</a>""", url)
        assertEquals(step.copy(address = second), Mp4CatalogScope.next(doc, step))
        assertFalse(Mp4CatalogScope.sameListing(url, url.replace("100", "200")))
        assertFalse(Mp4CatalogScope.sameListing(url, second + "?sessionid=abc"))
        assertFalse(Mp4CatalogScope.sameListing(url, second.replace("mp4directs.com", "elsewhere.org")))
        assertNull(Mp4CatalogScope.workStep(Mp4CatalogScope.MANGA))
    }

    @Test fun preserveAllSiblingLinksBeyondTheOldPerPageCuts() {
        val source = "https://mp4directs.com/threads/tensura.100/"
        val html = buildString {
            append("<article>")
            for (i in 1..207) append("""<p>Volume $i <a href="/files/q-$i.epub">Open</a></p>""")
            append("</article>")
        }
        val all = Mp4SeriesRules.threadOriginals(Jsoup.parse(html, source), source, "EPUB")
        assertEquals((1..207).toList(), all.map { it.volume })
        assertNull(Mp4SeriesRules.individualVolume("Volume 3 and Volume 4"))
        assertNull(Mp4SeriesRules.individualVolume("Volume 1–4"))
        assertNotEquals(Mp4SeriesRules.normalize("かがみ"), Mp4SeriesRules.normalize("かかみ"))
    }
}
