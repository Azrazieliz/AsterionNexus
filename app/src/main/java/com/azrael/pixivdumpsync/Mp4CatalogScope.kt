package com.azrael.pixivdumpsync

import com.azrael.galleryflow.GalleryListing
import org.jsoup.nodes.Document
import java.net.URI
import java.util.Locale

/** A manga index is itself delivered as a forum thread. Its attachments
 * are not evidence of any chosen work; only a matching work thread can
 * supply unlabelled originals. Role follows every page, not its URL shape. */
internal object Mp4CatalogScope {
    enum class Role { LIST, RELATED, WORK_FORUM, WORK_THREAD }
    data class Step(val address: String, val role: Role)
    const val NOVELS = "https://mp4directs.com/forums/ln.178/"
    const val MANGA = "https://mp4directs.com/threads/manga-download-links-index.2623/"
    const val COMICS = "https://mp4directs.com/forums/manga-download-list.199/"

    fun seeds(work: Mp4Follow): List<Step> = when {
        work.type == "ZIP" -> listOf(Step(MANGA, Role.LIST), Step(COMICS, Role.LIST))
        work.name == work.family -> listOf(Step(NOVELS, Role.LIST), Step(MANGA, Role.RELATED))
        else -> listOf(Step(NOVELS, Role.LIST))
    }

    private val addressPattern = Regex("^/(forums|threads)/(?:[^/]+\\.)?([0-9]+)(?:/page-([0-9]+))?/?$")
    private data class Page(val kind: String, val id: String, val number: Int?)

    fun durable(address: String): Boolean = SourceIndexParser.safe(address) && GalleryListing.retainable(address)
    private fun page(address: String): Page? {
        if (!durable(address)) return null
        val uri = URI(address)
        if (uri.host.lowercase(Locale.ROOT).removePrefix("www.") != "mp4directs.com") return null
        val parts = addressPattern.matchEntire(uri.rawPath.orEmpty()) ?: return null
        val number = parts.groupValues[3].ifEmpty { null }?.let { it.toIntOrNull() ?: return null }
        return Page(parts.groupValues[1], parts.groupValues[2], number)
    }

    fun sameListing(first: String, second: String): Boolean {
        val left = page(first) ?: return false
        val right = page(second) ?: return false
        return left.kind == right.kind && left.id == right.id
    }

    fun workStep(address: String): Step? {
        val page = page(address) ?: return null
        if (sameListing(address, MANGA) || sameListing(address, COMICS) || sameListing(address, NOVELS)) return null
        return Step(address, if (page.kind == "threads") Role.WORK_THREAD else Role.WORK_FORUM)
    }

    fun next(doc: Document, step: Step): Step? {
        val current = doc.location().ifBlank { step.address }
        check(sameListing(step.address, current))
        val jumps = doc.select("a.pageNav-jump--next[href],a.pageNavSimple-el--next[href]")
        val address = if (jumps.isEmpty()) SourceIndexParser.next(doc, current, current, strict = true) ?: return null
            else jumps.map { it.absUrl("href").substringBefore('#') }.distinct().single()
        check(sameListing(current, address) && address != step.address && address != current)
        val oldNumber = page(current)?.number ?: 1
        page(address)?.number?.let { check(it.toLong() == oldNumber.toLong() + 1L) }
        return Step(address, step.role)
    }

    /** A broad family match can suggest a spin-off, never enroll it or
     * make its originals eligible under the parent subscription. */
    private val issue = Regex("""(?i)\b(?:volumes?|vol\.?|v)\s*[-#:]*\s*\d+(?:\s*[-–,]\s*\d+)*\b""")
    private val noise = Regex("""(?i)\b(?:light novels?|novels?|epub|zip|download|all volumes|ln|manga|web novel|complete|ongoing|volumes)\b""")
    fun exact(label: String, work: Mp4Follow): Boolean {
        val aliases = Mp4SeriesRules.aliases(work.name, work.aliases)
        val direct = Mp4SeriesRules.normalize(label)
        if (direct in aliases) return true
        val title = Mp4SeriesRules.normalize(noise.replace(issue.replace(label, " "), " "))
        return title.isNotEmpty() && title in aliases
    }

    fun validThread(doc: Document, work: Mp4Follow): Boolean {
        val title = doc.selectFirst("h1.p-title-value, .thread-title, h1[itemprop=headline]")?.text()
        return title.isNullOrBlank() || exact(title, work)
    }
    fun observations(doc: Document, work: Mp4Follow, step: Step, manual: Boolean): Mp4CatalogLedger.Page {
        val current = doc.location().ifBlank { step.address }
        check(sameListing(step.address, current))
        check(doc.selectFirst("form[action*=login] input[type=password],.blockMessage--error,.errorPanel") == null)
        check(doc.selectFirst("article,.structItem,.message-body,.bbWrapper,a[href*=/threads/],a[href*=/forums/]") != null)
        val links = if (step.role != Role.RELATED)
            Mp4SeriesRules.forumLinks(doc, current, work.name, work.aliases) else emptyList()
        val matched = links.filter { exact(it.title, work) }
        val children = matched.filter { it.isThread }.mapNotNull { workStep(it.url) }
        val releases = matched.filter { !it.isThread &&
            (if (work.type == "EPUB") it.isEpub else it.isImageZip) }.toMutableList()
        if (step.role == Role.WORK_THREAD) {
            check(validThread(doc, work))
            releases += Mp4SeriesRules.threadOriginals(doc, current, work.type)
        }
        val names = if (step.role == Role.RELATED)
            Mp4SeriesRules.relatedNames(doc, work.family, work.aliases).filterNot { exact(it, work) }
        else emptyList()
        val next = if (manual || step.role == Role.WORK_THREAD) next(doc, step) else null
        return Mp4CatalogLedger.Page(step, next, children, releases, names)
    }
}
