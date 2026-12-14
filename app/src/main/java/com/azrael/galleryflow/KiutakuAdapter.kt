package com.azrael.galleryflow

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

class KiutakuAdapter(private val http: HttpClient) : PagedGallerySource {
    override val source = SourceId.KIUTAKU
    override val enabled = true
    override val statusLabel = "Enabled"

    override fun matches(url: String): Boolean = runCatching {
        val host = URI(normalizeInput(url)).host?.lowercase(Locale.ROOT).orEmpty()
        host == "kiutaku.com" || host.endsWith(".kiutaku.com")
    }.getOrDefault(false)

    /** Local identity and page-title refresh are deliberately separate.
     * A catalogue import must never fetch an unreviewed URL. */
    internal fun savedIdentity(inputUrl: String): SourceEntity {
        val uri = URI(normalizeInput(inputUrl))
        requireHost(uri)
        if(uri.path.trim('/').isBlank())return SourceEntity(source,
            "site:kiutaku.com","Kiutaku","https://kiutaku.com/","site")
        TAG_PATH.matchEntire(uri.path.trimEnd('/'))?.let { match ->
            val id = match.groupValues[1]
            return SourceEntity(source, "tag:" + id, "Kiutaku tag " + id, "https://kiutaku.com/tag/" + id, "tag")
        }
        GALLERY_PATH.matchEntire(uri.path.trimEnd('/'))?.let { match ->
            val id = match.groupValues[1]
            return SourceEntity(source, "gallery:" + id, "Kiutaku gallery " + id, "https://kiutaku.com/" + id, "gallery_only")
        }
        throw AdapterException("Kiutaku entity must be a /tag/<id> page or a numeric gallery URL.")
    }

    override fun resolveEntity(inputUrl: String): SourceEntity {
        val identity = savedIdentity(inputUrl)
        if (identity.kind == "site") return identity
        val doc = http.document(identity.canonicalUrl)
        val title = if (identity.kind == "tag") {
            doc.selectFirst("h1")?.text()?.replace(Regex("^Tag:\\s*", RegexOption.IGNORE_CASE), "")
                ?.trim()?.takeIf { it.isNotBlank() } ?: identity.displayName
        } else extractCosplayer(doc) ?: extractTitle(doc).ifBlank { identity.displayName }
        return identity.copy(displayName = title)
    }

    override fun readListing(entity:SourceEntity,address:String):GalleryListingPage {
        val doc=http.document(address)
        if (entity.kind == "gallery_only") {
            val id = GALLERY_PATH.matchEntire(URI(entity.canonicalUrl).path.trimEnd('/'))
                ?.groupValues?.get(1) ?: throw AdapterException("Invalid Kiutaku gallery-only entity URL")
            GalleryListing.verify(doc,address)
            return GalleryListingPage(listOf(GalleryRef(source, id, entity.stableId, entity.canonicalUrl, extractTitle(doc), extractPublishedAt(doc))))
        }
        val rows=ArrayList<GalleryRef>()
        for (anchor in doc.select("a[href]")) {
            val href = absolute(anchor, "href")
            if(!matches(href))continue
            val match = GALLERY_PATH.matchEntire(runCatching { URI(href).path.trimEnd('/') }.getOrDefault(""))
                ?: continue
            val id = match.groupValues[1]
            val title = anchor.text().trim().ifBlank { "Kiutaku " + id }
            rows.add(GalleryRef(source, id, entity.stableId, "https://kiutaku.com/" + id, title))
        }
        return GalleryListing.page(doc,address,rows)
    }

    override fun fetchGallery(gallery: GalleryRef): Pair<GalleryMeta, List<MediaRef>> {
        val docs = linkedMapOf<String, Document>()
        val first = http.document(gallery.canonicalUrl)
        docs[gallery.canonicalUrl] = first

        // Some galleries expose only adjacent page links, not every page in
        // the first document. Traverse each newly found page until exhausted.
        val pending = ArrayDeque<String>()
        val queued = hashSetOf(gallery.canonicalUrl)
        var advertisedLastPage = 1
        fun enqueue(doc: Document) {
            // Kiutaku often shows only a first/last pagination link. An
            // explicit "End" or last-page count is publisher evidence for
            // every intermediate ?page=N in this SAME gallery.
            val last = advertisedGalleryPage(doc,gallery.canonicalUrl)
            if(last > MAX_GALLERY_PAGES) throw AdapterException(
                "Kiutaku advertises $last pages; bounded album retry required.")
            if(last > advertisedLastPage){
                for(page in advertisedLastPage+1..last){
                    val link=gallery.canonicalUrl+"?page="+page
                    if(queued.add(link))pending.addLast(link)
                }
                advertisedLastPage=last
            }
            doc.select("a[href]")
                .map { absolute(it, "href") }
                .filter { isGalleryPaginationUrl(gallery.canonicalUrl, it) }
                .sortedBy { paginationNumber(gallery.canonicalUrl, it) }
                .forEach { if (queued.add(it)) pending.addLast(it) }
        }
        enqueue(first)
        while (pending.isNotEmpty()) {
            if (!SyncControl.checkpoint()) throw SyncCancelledException()
            if (docs.size >= MAX_GALLERY_PAGES) {
                throw AdapterException("Kiutaku gallery exceeds $MAX_GALLERY_PAGES pages. " +
                    "Backfill paused rather than silently missing images.")
            }
            val url = pending.removeFirst()
            val doc = http.document(url, gallery.canonicalUrl)
            docs[url] = doc
            enqueue(doc)
        }

        val meta = GalleryMeta(
            source = source,
            stableId = gallery.stableId,
            entityStableId = gallery.entityStableId,
            canonicalUrl = gallery.canonicalUrl,
            title = extractTitle(first).ifBlank { gallery.title },
            tags = first.select("a[href*=/tag/]").map { it.text().trim() }.filter { it.isNotBlank() }.distinct(),
            publishedAt = extractPublishedAt(first) ?: gallery.publishedAt,
            pageUrls = docs.keys.toList()
        )

        val media = linkedMapOf<String, MediaRef>()
        var index = 0
        for ((pageUrl, doc) in docs) {
            for (candidate in imageCandidates(doc)) {
                val normalized = normalizeMediaUrl(candidate)
                if (normalized in media) continue
                media[normalized] = MediaRef(
                    source = source,
                    stableId = sha256Text(normalized).take(24),
                    galleryStableId = gallery.stableId,
                    index = index++,
                    url = candidate,
                    normalizedUrl = normalized,
                    referer = pageUrl,
                    mimeHint = mimeFromPath(candidate)
                )
            }
        }
        if (media.isEmpty()) throw AdapterException("Kiutaku gallery " + gallery.stableId + " exposed no downloadable gallery images.")
        return meta to media.values.toList()
    }

    internal fun imageCandidates(doc: Document): List<String> {
        // On real Kiutaku articles only .article-fulltext owns the album.
        // Generic article/main images can be sponsored posts or unrelated sets.
        val published = doc.select(".article-fulltext img")
        val preferred = listOf("article img", ".entry-content img", ".post-content img", "main img")
            .flatMap { doc.select(it) }.distinct()
        val elements = (if(published.isNotEmpty())published
            else if (preferred.isNotEmpty()) preferred else doc.select("img"))
            .filter{it.closest("aside,.related,.related-posts,.recommended,"+
                ".recommendations,.you-may-like,.sidebar,nav,header,footer,"+
                ".advertisement,.ads")==null}
        return elements.mapNotNull { img ->
            // Explicit publisher full-size attributes override image previews.
            // Responsive srcset picks its largest width/density, NEVER the
            // first (normally low-resolution) listed thumbnail.
            val raw=listOf("data-original","data-full","data-full-src",
                "data-highres","data-zoom").firstNotNullOfOrNull{attribute->
                img.attr(attribute).takeIf(String::isNotBlank)
            } ?: highestSrcset(img.attr("srcset"))
                ?: listOf("data-src","data-lazy-src","src").firstNotNullOfOrNull{
                    img.attr(it).takeIf(String::isNotBlank)
                } ?: return@mapNotNull null
            val firstUrl=raw.trim().substringBefore(' ')
            val absolute = runCatching { URI(doc.baseUri()).resolve(firstUrl).toString() }.getOrDefault(firstUrl)
            if (isGalleryImage(img, absolute)) absolute else null
        }.distinct()
    }

    private fun highestSrcset(value:String):String? =
        value.split(',').mapNotNull { entry ->
            val parts=entry.trim().split(Regex("""\s+"""))
            val url=parts.firstOrNull().orEmpty().takeIf(String::isNotBlank)
                ?:return@mapNotNull null
            val descriptor=parts.getOrNull(1).orEmpty()
            val score=descriptor.removeSuffix("w").removeSuffix("x")
                .toFloatOrNull()?:0f
            score to url
        }.maxByOrNull{it.first}?.second

    private fun isGalleryImage(img: Element, url: String): Boolean {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false
        val lower = url.lowercase(Locale.ROOT)
        val path = runCatching { URI(url).path.lowercase(Locale.ROOT) }.getOrDefault(lower)
        // Never reject the substring "ads" inside the legitimate
        // /wp-content/uploads/ path. That rejected every Kiutaku full-size
        // photo hosted by Mitaku before its download could even start.
        // Reject actual ad/avatar/logo path TOKENS instead of substrings.
        val decorative=Regex(
            """(?i)(?:^|[/_.-])(?:logo|icon|avatar|emoji|ads?|advert(?:isement)?|banner|favicon|pixel)(?:$|[/_.-])""")
        if(decorative.containsMatchIn(path))return false
        val imageLike = IMAGE_EXTENSIONS.any { path.endsWith(it) } ||
            img.attr("alt").contains("photo", ignoreCase = true) ||
            img.classNames().any { it.contains("image", ignoreCase = true) }
        if (!imageLike) return false
        val width = img.attr("width").toIntOrNull()
        val height = img.attr("height").toIntOrNull()
        val publishedOriginal=listOf("data-original","data-full",
            "data-full-src","data-highres","data-zoom").any{img.hasAttr(it)}
        return publishedOriginal ||
            !(width != null && height != null && width < 200 && height < 200)
    }

    internal fun advertisedGalleryPage(doc: Document,base: String): Int {
        val end = doc.select("a[href]").mapNotNull { link ->
            if(!link.text().trim().equals("End",ignoreCase=true))return@mapNotNull null
            val url=absolute(link,"href")
            if(!isGalleryPaginationUrl(base,url))return@mapNotNull null
            paginationNumber(base,url).takeIf{it!=Int.MAX_VALUE}
        }.maxOrNull()
        val count=doc.selectFirst(".pagination-list > span:last-child")
            ?.text()?.trim()?.toIntOrNull()
        return maxOf(1,end?:1,count?:1)
    }

    private fun isGalleryPaginationUrl(base: String, candidate: String): Boolean {
        if (candidate == base || candidate.startsWith("javascript:")) return false
        val baseUri = URI(base)
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return false
        if (uri.host?.lowercase() != baseUri.host?.lowercase()) return false
        val basePath = baseUri.path.trimEnd('/')
        val path = uri.path.trimEnd('/')
        if (path.startsWith(basePath + "/")) return path.removePrefix(basePath + "/").toIntOrNull() != null
        return path == basePath && uri.query?.contains("page=") == true
    }

    private fun paginationNumber(base: String, candidate: String): Int {
        val basePath = URI(base).path.trimEnd('/')
        val uri = URI(candidate)
        val suffix = uri.path.trimEnd('/').removePrefix(basePath).trim('/')
        return suffix.toIntOrNull()
            ?: Regex("(?:^|&)page=(\\d+)").find(uri.query.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
            ?: Int.MAX_VALUE
    }

    private fun extractTitle(doc: Document): String =
        doc.selectFirst("h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")?.trim()
            ?: doc.title().substringBefore(" - Mitaku").trim()

    private fun extractCosplayer(doc: Document): String? =
        Regex("Cosplayer:\\s*([^#|]+?)(?=\\s+#|$)", RegexOption.IGNORE_CASE)
            .find(doc.body().text())?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }
            ?: doc.select("a[href*=/tag/]").firstOrNull()?.text()?.trim()?.takeIf { it.isNotBlank() }

    private fun extractPublishedAt(doc: Document): String? =
        doc.selectFirst("time[datetime]")?.attr("datetime")?.takeIf { it.isNotBlank() }
            ?: Regex("\\b\\d{2}-\\d{2}-\\d{4}\\b").find(doc.body().text())?.value

    private fun absolute(element: Element, attr: String): String =
        element.absUrl(attr).takeIf { it.isNotBlank() }
            ?: runCatching { URI(element.ownerDocument()?.baseUri().orEmpty()).resolve(element.attr(attr)).toString() }
                .getOrDefault(element.attr(attr))

    private fun normalizeMediaUrl(url: String): String = runCatching {
        val uri = URI(url)
        URI(uri.scheme?.lowercase(), uri.userInfo, uri.host?.lowercase(), uri.port, uri.path, null, null).toString()
    }.getOrDefault(url.substringBefore('?').substringBefore('#'))

    private fun mimeFromPath(url: String): String? {
        val path = runCatching { URI(url).path.lowercase() }.getOrDefault(url.lowercase())
        return when {
            path.endsWith(".jpg") || path.endsWith(".jpeg") -> "image/jpeg"
            path.endsWith(".png") -> "image/png"
            path.endsWith(".webp") -> "image/webp"
            path.endsWith(".gif") -> "image/gif"
            path.endsWith(".avif") -> "image/avif"
            else -> null
        }
    }

    private fun normalizeInput(value: String): String {
        val trimmed = value.trim()
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "https://" + trimmed
    }

    private fun requireHost(uri: URI) {
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        if (host != "kiutaku.com" && !host.endsWith(".kiutaku.com")) throw AdapterException("Not a Kiutaku URL")
    }

    private fun sha256Text(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }

    companion object {
        private const val MAX_GALLERY_PAGES = 600
        private val TAG_PATH = Regex("/tag/(\\d+)")
        private val GALLERY_PATH = Regex("/(\\d+)")
        private val IMAGE_EXTENSIONS = listOf(".jpg", ".jpeg", ".png", ".webp", ".gif", ".avif")
    }
}
