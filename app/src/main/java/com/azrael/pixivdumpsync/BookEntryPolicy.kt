package com.azrael.pixivdumpsync

import java.net.URI
import java.util.Locale

/** Title-level admission only. Account state never defines edition completeness. */
internal object BookEntryPolicy {
    private val toonily = Regex("""^/series?/[^/?#]+/?$""", RegexOption.IGNORE_CASE)
    private val mangaRead = Regex("""^/manga/[^/?#]+/?$""", RegexOption.IGNORE_CASE)

    fun host(link: String): String? = runCatching {
        val uri = URI(link)
        if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port !in setOf(-1, 443)) null
        else uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.")
    }.getOrNull()

    fun series(link: String): Boolean {
        val provider = host(link) ?: return false
        if (ChapterScraper.isSingleChapter(link)) return false
        val path = URI(link).path.orEmpty()
        if (path.split('/').any { it == "." || it == ".." } || '\\' in path) return false
        return when (provider) {
            "toonily.com" -> toonily.matches(path)
            "mangaread.org" -> mangaRead.matches(path)
            "sushiscan.net" -> SushiScanChapters.isSeries(link)
            "mangadex.org" -> MangaDexChapters.isSeries(link)
            else -> false
        }
    }

    fun comicEdition(item: IndexedItem): Boolean =
        item.area == "COMICS" && item.kind == "comics" && host(item.url) != null &&
            (series(item.url) || NhentaiChapters.isGallery(item.url))

    /** Return the existing conversion input, not a new provider lookup.
     * The exact public catalogue card can be shown and tapped without
     * making its input format eligible for bulk or automatic publication. */
    fun selectedPublisherPdf(item:IndexedItem):AccessibleOriginal?{
        if(item.reviewCurrentPost||item.publisherBook!=null||host(item.url)==null||host(item.source)==null||
            !SourceIndexParser.selectablePublisherPdf(item)||SourceIndexParser.publicCard(item)==null||
            URI(item.url).rawFragment!=null)return null
        val leaf=SelectedOriginalDestination.exactFilename(item.url)?:return null
        val name=AuthorizedEndpointInspector.safeName(leaf)
        return name.takeIf{it.endsWith(".pdf",true)}?.let{AccessibleOriginal(item.url,it,"pdf",item.source)}
    }

    fun listedEdition(item: IndexedItem): Boolean =
        item.area in setOf("BOOKS", "COMICS") && host(item.url) != null &&
            (comicEdition(item)||SourceIndexParser.autoOriginal(item)||selectedPublisherPdf(item)!=null)

    // A stored WebView connection may be anonymous or expired. It does not
    // attest that the publisher accepted a login or permits a particular book.
    fun session(saved: Boolean, disconnected: Boolean): String = when {
        disconnected -> "Disconnected"
        saved -> "Browser session saved · access not verified"
        else -> "No saved session"
    }
}

internal fun bookSession(context: android.content.Context, url: String): String {
    if (BookEntryPolicy.host(url) == null) return "Session unavailable"
    return runCatching {
        BookEntryPolicy.session(
            com.azrael.galleryflow.SiteSession.bound(context, url),
            com.azrael.galleryflow.SiteSession.explicitlyDisconnected(context, url)
        )
    }.getOrDefault("Session unavailable")
}
