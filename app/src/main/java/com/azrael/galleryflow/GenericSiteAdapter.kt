package com.azrael.galleryflow

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

/** Bounded, public-HTML image scraper. JavaScript or protected pages need dedicated adapters. */
class GenericSiteAdapter(private val http: HttpClient) : SourceAdapter {
    override val source = SourceId.GENERIC
    override val enabled = true
    override val statusLabel = "Public HTML • image and gallery discovery"

    override fun matches(url: String): Boolean = runCatching {
        validUri(url)
        !com.azrael.pixivdumpsync.ProviderRetirement.isRetired(url)
    }.getOrDefault(false)

    override fun resolveEntity(inputUrl: String): SourceEntity {
        require(!com.azrael.pixivdumpsync.ProviderRetirement.isRetired(inputUrl)){
            "This gallery provider was removed; historical files remain"
        }
        val uri = validUri(inputUrl)
        val url = canonical(uri)
        val doc = http.document(url)
        val title = doc.selectFirst("meta[property=og:site_name]")?.attr("content")
            ?.takeIf(String::isNotBlank)
            ?: doc.title().substringBefore("|").trim().takeIf(String::isNotBlank)
            ?: uri.host
        val galleryOnly = looksGalleryPage(uri.path) || uri.path.endsWith(".html", ignoreCase = true)
        return SourceEntity(source, "url:" + digest(url).take(32),
            title.take(90), url, if (galleryOnly) "gallery_only" else "site")
    }

    override fun enumerateGalleries(entity: SourceEntity): Sequence<GalleryRef> = sequence {
        if(com.azrael.pixivdumpsync.ProviderRetirement.isRetired(entity.canonicalUrl))
            throw AdapterException("Retired provider: saved originals preserved")
        val url = canonical(validUri(entity.canonicalUrl))
        if (entity.kind == "selected_album") {
            // A directly tapped album is the ONLY requested gallery. The
            // page's other gallery links are recommendations, not the user's
            // selected original. Leave collection-style gallery_only intact.
            yield(toGallery(entity, url, entity.displayName))
            return@sequence
        }
        if (!com.azrael.pixivdumpsync.AdultGalleryActions.automaticCatalogAllowed(url))
            throw AdapterException(com.azrael.pixivdumpsync.AdultGalleryActions.AUTOMATION_RESTRICTED)
        if (entity.kind == "gallery_only") {
            val doc = documentWithRetry(url)
            val host = URI(url).host.lowercase(Locale.ROOT)
            val nestedAlbums = discoverGalleryLinks(doc, host).filter { (link, _) ->
                link != url && !link.startsWith(url.trimEnd('/') + "/page/")
            }
            // A profile/collection may be provided as an album-like URL.
            if (nestedAlbums.size >= 2) {
                for ((link, title) in nestedAlbums)
                    yield(toGallery(entity, link, title))
            } else yield(toGallery(entity, url, entity.displayName))
            return@sequence
        }
        val visited = linkedSetOf<String>()
        val found = linkedSetOf<String>()
        val siteHost=URI(url).host.lowercase(Locale.ROOT).removePrefix("www.")
        // The PornPics homepage is a navigation shell: its actual public
        // album cards are listed at /popular/, confirmed by live HTML.
        // The previous site:all backfill inspected the homepage as one
        // invented gallery and never reached its published original sets.
        var next: String? = if(siteHost=="pornpics.com" &&
            URI(url).path.trim('/').isBlank())
                "https://www.pornpics.com/popular/" else url
        while (next != null && visited.size < MAX_LISTING_PAGES) {
            if (!SyncControl.checkpoint()) return@sequence
            val current = next
            if (!visited.add(current)) break
            val doc = documentWithRetry(current)
            val host = URI(current).host.lowercase(Locale.ROOT)
            val links = discoverGalleryLinks(doc, host)
            if (links.isEmpty() && visited.size == 1 &&
                siteHost in setOf("pornpics.com","celeb.st")) {
                // These home/feed pages are not media albums. A layout
                // change is an indexing error, not a completed download.
                throw AdapterException(
                    "No original-gallery links in "+siteHost+
                        " listing; reconnect or update its site adapter")
            } else if (links.isEmpty() && visited.size == 1) {
                yield(toGallery(entity, current, doc.title().ifBlank { entity.displayName }))
            } else for ((link, title) in links) {
                if (found.add(link)) yield(toGallery(entity, link, title))
            }
            next = nextListingPage(doc, current, visited)
        }
        if (next != null && visited.size >= MAX_LISTING_PAGES) {
            throw AdapterException("Reached $MAX_LISTING_PAGES listing pages. " +
                "Narrow this site to a category or gallery URL.")
        }
    }

    override fun fetchGallery(gallery: GalleryRef): Pair<GalleryMeta, List<MediaRef>> {
        if(com.azrael.pixivdumpsync.ProviderRetirement.isRetired(gallery.canonicalUrl))
            throw AdapterException("Retired provider: saved originals preserved")
        val url = canonical(validUri(gallery.canonicalUrl))
        val visitedAlbumPages = linkedSetOf<String>()
        val photoLinks = linkedSetOf<String>()
        val inlineImages = linkedMapOf<String, AlbumImageExtractor.Item>()
        val officialArchives=linkedSetOf<String>()
        var next: String? = url
        var title: String? = null
        var declaredAlbumPhotos: Int? = null
        var tags: List<String> = emptyList()
        var creator: String? = null
        var publishedAt: String? = gallery.publishedAt
        while (next != null && visitedAlbumPages.size < MAX_GALLERY_PAGES) {
            if (!SyncControl.checkpoint()) throw SyncCancelledException()
            val current = next
            if (!visitedAlbumPages.add(current)) break
            val doc = documentWithRetry(current)
            if (title == null) {
                title = doc.selectFirst("h1")?.text()?.takeIf(String::isNotBlank)
                    ?: doc.title().ifBlank { gallery.title }
                if(SelectedAlbumScope.owns(url) || GallerySiteOriginalExtractors.isStrictAlbum(url)){
                    // Publisher-selected OG description is article metadata,
                    // unlike related-card counts and pagination sidebars.
                    val description=doc.selectFirst(
                        "meta[property=og:description],meta[name=description]"
                    )?.attr("content").orEmpty()
                    declaredAlbumPhotos=SelectedAlbumScope.advertisedCount(
                        gallery.title,title.orEmpty(),description)
                }
                tags = extractTags(doc)
                creator=doc.selectFirst(
                    "meta[name=author],meta[property=article:author]")?.attr("content")
                    ?.takeIf(String::isNotBlank)
                    ?:doc.selectFirst(
                        "[itemprop=author],.cosplayer-name,.model-name,a[rel=author]")?.text()
                        ?.trim()?.takeIf(String::isNotBlank)
                creator=creator?.take(85)
                publishedAt=publishedAt
                    ?:doc.selectFirst(
                        "meta[property=article:published_time],"+
                        "meta[itemprop=datePublished]")?.attr("content")
                        ?.takeIf(String::isNotBlank)
                    ?:doc.selectFirst("time[datetime]")?.attr("datetime")
                        ?.takeIf(String::isNotBlank)
            }
            if(SelectedAlbumScope.is4khdAlbum(url)){
                // The actual full-resolution files are supplied through
                // 4KHD's own TeraBox download bridge, not its paginated
                // article preview images.
                officialArchives.addAll(
                    SelectedAlbumScope.officialOriginalArchives(doc,url))
                if(officialArchives.isEmpty()){
                    // A selected publisher article may inject the official
                    // m.4khd.com bridge only after JS. HTML 200 with preview
                    // JPEGs is not evidence that the archive was absent.
                    // The browser can only add first-party validated archive
                    // references from this exact selected album.
                    val rendered=runCatching {
                        http.selected4KhdArticleHtml(url)
                    }.getOrNull()
                    if(!rendered.isNullOrBlank()) {
                        officialArchives.addAll(
                            SelectedAlbumScope.officialOriginalArchives(
                                org.jsoup.Jsoup.parse(rendered,url),url))
                    }
                }
                next=null
                continue
            }
            // ErosBerry's exact selected album links to individual full-size
            // photo pages. Its #eb-gallery contains only 400px thumbnails.
            if(GallerySiteOriginalExtractors.isErosberryAlbum(url)){
                photoLinks.addAll(GallerySiteOriginalExtractors.erosberryPhotoPages(doc,url))
                if(photoLinks.isEmpty())throw AdapterException(
                    "ErosBerry selected album exposed no first-party photo pages")
                if(photoLinks.size>MAX_PHOTO_PAGES)throw AdapterException(
                    "ErosBerry album exceeds bounded photo-page capacity")
                next=nextListingPage(doc, current, visitedAlbumPages)
                continue
            }
            // Dedicated gallery publishers expose originals on the selected
            // page itself. Do not crawl unrelated recommendation/photo cards
            // when a parser reports no images on that page.
            val photos = if(GallerySiteOriginalExtractors.isStrictAlbum(url) ||
                SelectedAlbumScope.owns(url))
                emptyList() else AlbumImageExtractor.photoPages(doc,url)
            photoLinks.addAll(photos)
            if (photoLinks.size > MAX_PHOTO_PAGES)
                throw AdapterException("Album has more than $MAX_PHOTO_PAGES photo pages; " +
                    "a source-specific adapter is needed for complete backfill.")
            // Selected galleries on these approved sites use their own
            // full-image selectors, never the generic site-thumbnail list.
            val originals=when {
                SelectedAlbumScope.owns(url)->
                    SelectedAlbumScope.originals(doc,url)
                else->GallerySiteOriginalExtractors.originals(doc,url)
                    ?:AlbumImageExtractor.directImages(doc)
            }
            for (image in originals) {
                val key=if(SelectedAlbumScope.owns(url))
                    SelectedAlbumScope.originalIdentity(image.url)
                    else image.url
                inlineImages.putIfAbsent(key,image)
            }
            next = nextListingPage(doc, current, visitedAlbumPages)
        }
        if (next != null && visitedAlbumPages.size >= MAX_GALLERY_PAGES)
            throw AdapterException("Album pagination exceeds $MAX_GALLERY_PAGES pages; " +
                "images were not marked complete.")

        if(SelectedAlbumScope.is4khdAlbum(url)){
            if(officialArchives.isEmpty())throw AdapterException(
                "4KHD album has no publisher-confirmed full-HD TeraBox "+
                    "download link. Webpage previews are not originals.")
            val meta=GalleryMeta(gallery.source,gallery.stableId,
                gallery.entityStableId,url,title?:gallery.title,tags,
                publishedAt,visitedAlbumPages.toList(),creator)
            // Some valid first-party 4KHD articles omit the photo count.
            // Never block their official selected TeraBox original on absent
            // text metadata. Preserve a nullable count, and verify each
            // actual archive image independently after download. Unknown
            // completeness must not be represented as a publisher match.
            val expected=declaredAlbumPhotos ?: SelectedAlbumScope.advertisedCount(meta.title,gallery.title)
            val bridge=officialArchives.first()
            val normalized=URI(bridge).let{
                URI(it.scheme,it.authority,it.path,null,null).toString()
            }
            return meta to listOf(MediaRef(gallery.source,
                digest(url+"|original-archive|"+normalized).take(32),
                gallery.stableId,0,bridge,normalized,url,
                "application/zip",MediaKind.ARCHIVE,"4KHD","4KHD",
                expectedArchivePhotos=expected))
        }
        val images = linkedMapOf<String, AlbumImageExtractor.Item>()
        if(GallerySiteOriginalExtractors.isErosberryAlbum(url)){
            for((n,link) in photoLinks.withIndex()){
                if(!SyncControl.checkpoint())throw SyncCancelledException()
                val detail=documentWithRetry(link,url)
                val image=GallerySiteOriginalExtractors
                    .erosberryPhotoOriginal(detail,url,link)
                    ?:throw AdapterException(
                        "ErosBerry photo "+(n+1)+" lacks a verified full original")
                images.putIfAbsent(image.url,image)
            }
        }else if (GallerySiteOriginalExtractors.isStrictAlbum(url) ||
            SelectedAlbumScope.owns(url)) {
            // An empty PornPics original parse is a failure, not permission
            // to import recommendations or thumbnails from another album.
            images.putAll(inlineImages)
        } else if (GallerySiteOriginalExtractors.isSpecial(url) &&
            inlineImages.isNotEmpty()) {
            // Preserve previously supported Celeb.st direct originals.
            images.putAll(inlineImages)
        } else if (photoLinks.isNotEmpty()) {
            // Photo detail pages frequently expose the original that the album
            // listing deliberately hides behind a small preview.
            for ((n, link) in photoLinks.withIndex()) {
                if (!SyncControl.checkpoint()) throw SyncCancelledException()
                val doc = documentWithRetry(link, url)
                val original = AlbumImageExtractor.originals(doc, link)
                if (original.isEmpty()) {
                    throw AdapterException("Photo " + (n + 1) +
                        " has no downloadable original: " + link)
                }
                for (image in original) images.putIfAbsent(image.url, image)
            }
        } else {
            images.putAll(inlineImages)
        }
        if (images.isEmpty()) {
            throw AdapterException("No original image files discovered in this album; " +
                "the site may need login, JavaScript or a dedicated adapter.")
        }
        if(SelectedAlbumScope.owns(url) || GallerySiteOriginalExtractors.isStrictAlbum(url))
            SelectedAlbumScope.verifyAdvertisedCount(
                declaredAlbumPhotos ?: SelectedAlbumScope.advertisedCount(
                    gallery.title,title.orEmpty(),gallery.canonicalUrl),
                images.size)
        val meta = GalleryMeta(source, gallery.stableId, gallery.entityStableId, url,
            title ?: gallery.title, tags, publishedAt, visitedAlbumPages.toList() +
                photoLinks.toList(),creator)
        val media = images.values.mapIndexed { index, item ->
            val uri = URI(item.url)
            val normalized = URI(uri.scheme, uri.authority, uri.path, null, null).toString()
            MediaRef(source, digest(url + "|" + normalized).take(32),
                gallery.stableId, index, item.url, normalized, item.referer, mime(item.url))
        }
        return meta to media
    }

    private fun documentWithRetry(url: String, referer: String? = null): Document {
        var last: Throwable? = null
        for (attempt in 0..2) {
            if (!SyncControl.checkpoint()) throw SyncCancelledException()
            try {
                return http.document(url, referer)
            } catch (e: HttpStatusException) {
                if (e.code !in listOf(408, 429, 500, 502, 503, 504)) throw e
                last = e
            } catch (e: java.io.IOException) {
                last = e
            }
            if (attempt < 2) {
                val delay = if (last is HttpStatusException &&
                    (last as HttpStatusException).code == 429) 4000L else 1500L
                var waited = 0L
                while (waited < delay) {
                    if (!SyncControl.checkpoint()) throw SyncCancelledException()
                    Thread.sleep(250L)
                    waited += 250L
                }
            }
        }
        throw (last ?: AdapterException("Page request failed"))
    }

    internal fun extractTags(doc: Document): List<String> {
        val meta = doc.select("meta[name=keywords],meta[property=article:tag]")
            .flatMap { e -> e.attr("content").split(',') }
        val anchors = doc.select("a[rel=tag],a[href*=/tag/],a[href*=/tags/]")
            .map { it.text() }
        return (meta + anchors).map { it.trim() }.filter(String::isNotEmpty).distinct().take(100)
    }

    internal fun extractImageLinks(doc: Document): List<String> {
        val out = linkedSetOf<String>()
        val source = doc.baseUri()
        val nodes = doc.select("article img,main img,.gallery img,.entry-content img,.post-content img,figure img")
            .ifEmpty { doc.select("img") }
        for (img in nodes) {
            val raw = listOf("data-original", "data-full", "data-src", "data-lazy-src", "src")
                .firstNotNullOfOrNull { attribute -> img.attr(attribute).takeIf(String::isNotBlank) }
                ?: img.attr("srcset").substringAfterLast(',').trim().substringBefore(' ')
            if (raw.isBlank()) continue
            val url = absolute(source, raw) ?: continue
            val lower = url.lowercase(Locale.ROOT)
            if (listOf("favicon", "avatar", "logo", "emoji", "tracking", "pixel", "icon", "banner", "ads/").any { it in lower }) continue
            val w = img.attr("width").toIntOrNull()
            val h = img.attr("height").toIntOrNull()
            if ((w != null && w < 180) || (h != null && h < 180)) continue
            out.add(url)
            if (out.size >= MAX_IMAGES) break
        }
        doc.select("a[href]").forEach { a ->
            if (out.size >= MAX_IMAGES) return@forEach
            val url = absolute(source, a.attr("href")) ?: return@forEach
            if (Regex("\\.(jpe?g|png|gif|webp|avif)(?:\\?.*)?$", RegexOption.IGNORE_CASE)
                    .containsMatchIn(url)) out.add(url)
        }
        if (out.isEmpty()) {
            doc.select("meta[property=og:image]") .forEach { meta ->
                absolute(source, meta.attr("content"))?.let { out.add(it) }
            }
        }
        return out.toList()
    }

    internal fun discoverGalleryLinks(doc: Document, host: String): List<Pair<String,String>> {
        val found = linkedMapOf<String,String>()
        for (a in doc.select("a[href]")) {
            val link = absolute(doc.baseUri(), a.attr("href")) ?: continue
            val uri = runCatching { URI(link) }.getOrNull() ?: continue
            if (com.azrael.pixivdumpsync.SiteControls.key(link) !=
                com.azrael.pixivdumpsync.SiteControls.key("https://" + host + "/"))
                continue
            val photoSet = com.azrael.pixivdumpsync.SiteBackfillProfiles
                .recognizesGalleryPage("https://" + host + "/", link)
            val celebImageSet=host.removePrefix("www.")=="celeb.st" &&
                Regex("""(?i)^/creator/[^/]+/(?:images|posts)/?$""")
                    .matches(uri.path.orEmpty())
            if ((!looksGalleryPage(uri.path) && !celebImageSet && !photoSet) ||
                Regex("/(?:photo|pic|picture|image)/[^/]+$", RegexOption.IGNORE_CASE)
                    .containsMatchIn(uri.path)) continue
            found.putIfAbsent(canonical(uri), a.text().ifBlank { uri.path })
            if (found.size >= MAX_GALLERIES) break
        }
        return found.toList()
    }

    /**
     * Only advance to a paging URL for this exact listing/album, never to the
     * site's next unrelated gallery. Supports rel=next, /page/N and ?page=N.
     */
    internal fun nextListingPage(doc: Document, current: String, visited: Set<String>): String? {
        val currentUri = URI(current)
        val basePath = currentUri.path.trimEnd('/')
            .replace(Regex("/(?:page|p)/\\d+$", RegexOption.IGNORE_CASE), "")
            .let { path ->
                // 4KHD pages originals as <album>.html/2 through /N.
                // A /3 link must remain inside the same album as /2.
                if(currentUri.host.orEmpty().removePrefix("www.")=="4khd.com")
                    path.replace(Regex("""(?i)(?<=\.html)/[0-9]+$"""),"")
                else path
            }
        val currentIndex = pageNumber(currentUri)
        fun listingIdentity(uri: URI): List<String> = uri.rawQuery.orEmpty().split('&')
            .filter { it.isNotBlank() && it.substringBefore('=').lowercase(Locale.ROOT) !in PAGE_QUERY_KEYS }
            .sorted()
        val selectedIdentity = listingIdentity(currentUri)
        val links = doc.select("a[href],link[rel=next][href]").mapNotNull { anchor ->
            val href = anchor.absUrl("href").ifBlank {
                absolute(current, anchor.attr("href")).orEmpty()
            }
            val uri = runCatching { URI(href) }.getOrNull() ?: return@mapNotNull null
            if (href in visited || selectedIdentity != listingIdentity(uri) ||
                com.azrael.pixivdumpsync.SiteControls.key(href) !=
                    com.azrael.pixivdumpsync.SiteControls.key(current))
                return@mapNotNull null
            val sameListing = uri.path.trimEnd('/') == basePath ||
                uri.path.trimEnd('/').matches(Regex(Regex.escape(basePath) +
                    "/(?:page|p)/\\d+", RegexOption.IGNORE_CASE)) ||
                uri.path.trimEnd('/').matches(Regex(Regex.escape(basePath) +
                    "/\\d+", RegexOption.IGNORE_CASE))
            if (!sameListing) return@mapNotNull null
            val label = anchor.text().trim().lowercase(Locale.ROOT)
            val next = anchor.attr("rel").contains("next", true) ||
                anchor.classNames().any { it.contains("next", true) } ||
                anchor.attr("aria-label").contains("next", true) ||
                label in setOf("next", "next page", "older", "›", "»", "→")
            val number = pageNumber(uri)
            val explicitPaging = uri.query.orEmpty().contains(Regex("(?:^|&)(?:page|paged|p|offset)=\\d+", RegexOption.IGNORE_CASE)) ||
                uri.path.contains(Regex("/(?:page|p)/\\d+", RegexOption.IGNORE_CASE))
            val numericLink = label.toIntOrNull() != null ||
                anchor.classNames().any { it.contains("pagination", true) || it.contains("page-num", true) }
            if (!next && (number <= currentIndex || (!explicitPaging && !numericLink))) return@mapNotNull null
            Triple(if (next) 0 else 1, number, href)
        }
        return links.minWithOrNull(compareBy<Triple<Int,Int,String>> { it.first }
            .thenBy { it.second })?.third
    }

    private val PAGE_QUERY_KEYS = setOf("page", "paged", "p", "offset")

    private fun pageNumber(uri: URI): Int {
        val raw = uri.query.orEmpty()
        val number = Regex("(?:^|&)(?:page|paged|p|offset)=(\\d+)", RegexOption.IGNORE_CASE)
            .find(raw)?.groupValues?.get(1)?.toIntOrNull()
        return number ?: Regex("/(?:page|p)/(\\d+)/?$", RegexOption.IGNORE_CASE)
            .find(uri.path)?.groupValues?.get(1)?.toIntOrNull()
            ?: uri.path.trimEnd('/').substringAfterLast('/').toIntOrNull()
            ?: 1
    }

    private fun toGallery(entity: SourceEntity, url: String, title: String): GalleryRef =
        GalleryRef(source, digest(url).take(32), entity.stableId, url, title.take(160))

    private fun looksGalleryPage(path: String): Boolean =
        Regex("/(gallery|galleries|album|albums|post|posts|photo|photos|cosplay|sets|images|p|a)/[^/?#]+",
            RegexOption.IGNORE_CASE).containsMatchIn(path)

    private fun validUri(url: String): URI {
        val text = url.trim().let {
            if (it.startsWith("https://", true) || it.startsWith("http://", true)) it
            else "https://" + it
        }
        val uri = URI(text)
        require(uri.scheme.equals("http", true) || uri.scheme.equals("https", true))
        val host = uri.host?.lowercase(Locale.ROOT)
            ?: throw IllegalArgumentException("Invalid site hostname")
        require(host.contains('.') && host != "localhost" &&
            !host.endsWith(".local") && !host.endsWith(".internal") &&
            !host.matches(Regex("\\d+\\.\\d+\\.\\d+\\.\\d+")) &&
            !host.startsWith("127.") && !host.startsWith("10.")) {
            "Use a public image-site URL."
        }
        require(uri.userInfo == null) { "Credentials must not be placed inside site URLs." }
        return uri
    }

    private fun canonical(uri: URI) =
        URI(uri.scheme.lowercase(Locale.ROOT), uri.authority,
            uri.path.ifBlank { "/" }, uri.query, null).toString()

    private fun absolute(base: String, raw: String): String? = runCatching {
        val value = URI(base).resolve(raw.trim())
        if (!value.scheme.equals("http", true) && !value.scheme.equals("https", true))
            null else value.toString()
    }.getOrNull()

    private fun digest(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private fun mime(url: String): String? = when (
        URI(url).path.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "avif" -> "image/avif"
        else -> null
    }

    companion object {
        const val MAX_GALLERIES = 5000
        const val MAX_IMAGES = 10000
        const val MAX_LISTING_PAGES = 1500
        const val MAX_GALLERY_PAGES = 1500
        const val MAX_PHOTO_PAGES = 10000
    }
}
