package com.azrael.pixivdumpsync

import android.content.Context
import android.content.Intent
import com.azrael.galleryflow.AdaptiveGalleryAdapter
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.GalleryDb
import com.azrael.galleryflow.GalleryRequestLedger
import com.azrael.galleryflow.MediaKind
import com.azrael.galleryflow.SourceId
import com.azrael.galleryflow.SyncForegroundService
import com.azrael.galleryflow.SyncMode

/** Route only verified media kinds, not provider names or URL guesses. */
internal object AdaptiveProviderRouting {
    fun area(kind:MediaKind):String=when(kind){
        MediaKind.VIDEO -> "VIDEOS"
        MediaKind.IMAGE -> "ARTWORK"
        else -> "CREATORS"
    }
    fun publicationCategory(kind:MediaKind):String=when(kind){
        MediaKind.VIDEO -> "videos"
        MediaKind.IMAGE -> "images"
        else -> "originals"
    }
}

internal object AdaptiveProviderActions {
    const val ADAPTER = "adaptive"
    private const val ALBUM = "provider_album"
    private const val VIDEO = "provider_video"

    data class Enrollment(
        val entries: List<IndexedItem>,
        val revision: Long,
        val verifiedSelections: Int,
        val next: String?
    )

    fun supports(address: String): Boolean {
        val url = AdaptiveProviderUrl.parse(address) ?: return false
        val site = SiteControls.key(address)
        return !ProviderRetirement.isRetired(address) &&
            AlohaSources.all.none { SiteControls.key(it.url) == site } &&
            !com.asterion.videoflow.VideoSiteProfiles.isVideoPage(address) &&
            (!DIRECT_FILE.containsMatchIn(url.encodedPath) || isMediaDescription(address))
    }

    /** A file-namespaced document can describe an original while being HTML itself. */
    fun isMediaDescription(address: String): Boolean {
        val name = AdaptiveProviderUrl.parse(address)?.pathSegments?.lastOrNull() ?: return false
        return name.startsWith("File:", true) || name.startsWith("Image:", true)
    }

    fun isItem(kind: String): Boolean = kind == ALBUM || kind == VIDEO

    fun enroll(context: Context, address: String, progress: (String) -> Unit = {}): Enrollment {
        check(AppPower.enabled(context)) { "Resume downloads first" }
        require(supports(address)) { "Use this website's existing Nexus module" }
        val catalog = AdaptiveGalleryAdapter(context.applicationContext).catalog(address, progress = progress)
        val entity = catalog.entity
        val area = AdaptiveProviderRouting.area(catalog.kind)
        GalleryDb(context).use { it.addEntity(entity, liveByDefault = false) }
        val entries = index(context, catalog, area)
        return Enrollment(entries, catalog.version, catalog.samples, catalog.next)
    }

    fun next(context: Context, source: String, address: String): Enrollment {
        val site = SourceIndexDb(context).use { db ->
            db.sources().firstOrNull { it.url == source && it.adapter == ADAPTER }
        } ?: error("The provider is no longer registered")
        val page = AdaptiveGalleryAdapter(context.applicationContext).catalog(site.url, address)
        return Enrollment(index(context, page, AdaptiveProviderRouting.area(page.kind)), page.version, page.samples, page.next)
    }

    fun scan(context: Context, source: IndexedSource, stop: () -> Boolean,
             manual: Boolean, previewOnly: Boolean) {
        val adapter = AdaptiveGalleryAdapter(context.applicationContext)
        val visited = linkedSetOf<String>()
        // A live refresh must not overwrite an unfinished history scan. An
        // actual history slice starts at its durable cursor, even when limited to one page.
        val history = !previewOnly && !source.historyComplete
        var address: String? = if (history) source.cursor ?: source.url else source.url
        val scope = if (!history) 1 else if (manual) 8 else 1
        repeat(scope) {
            val current = address ?: return
            if (stop() || Thread.currentThread().isInterrupted || !AppPower.enabled(context)) return
            check(visited.add(current)) { "Provider catalog repeated its pagination cursor" }
            val page = adapter.catalog(source.url, current)
            if (stop() || Thread.currentThread().isInterrupted) return
            index(context, page, AdaptiveProviderRouting.area(page.kind))
            val next = page.next
            if (next != null) {
                check(next !in visited && next != current) { "Provider catalog repeated its pagination cursor" }
                check(AdaptiveProviderUrl.sameProvider(source.url,next)) { "Provider pagination left its registered origin" }
            }
            if (history) SourceIndexDb(context).use { db ->
                val latest = db.sources().firstOrNull { it.url == source.url } ?: return
                // Do not advance over a newer scan or a user reset.
                if (latest.historyComplete || (latest.cursor ?: latest.url) != current) return
                db.update(source.url, next, null, latest.discovered, next == null)
            }
            if (next == null || !history) return
            address = next
        }
    }

    private fun index(context: Context, page: AdaptiveGalleryAdapter.IndexedCatalog,
                      area: String): List<IndexedItem> {
        val provider = page.entity.canonicalUrl
        val stamp = System.currentTimeMillis()
        val items = page.entries.map { item ->
            IndexedItem(item.url, item.title, null, provider, area,
                if (page.kind == MediaKind.VIDEO) VIDEO else ALBUM, stamp, false)
        }
        SourceIndexDb(context).use { db ->
            db.add(provider, page.entity.displayName, area, ADAPTER)
            val registered = db.sources().firstOrNull { it.url == provider }
            check(registered?.adapter in setOf(ADAPTER, "generic")) { "A native source already owns this provider" }
            db.classifyAdaptiveProvider(provider,area)
            val fresh = items.count { db.upsert(it) }
            db.recordPreview(provider, fresh)
        }
        return items
    }

    fun acquire(context: Context, source: String, target: String, title: String): String =
        request(context, source, target.substringBefore('#'), title)

    fun backfill(context: Context, source: String): String = request(context, source, null, null)

    private fun request(context: Context, source: String, target: String?, title: String?): String {
        check(AppPower.enabled(context)) { "Resume downloads first" }
        val seed = AdaptiveProviderUrl.parse(source)?.toString() ?: error("Invalid provider URL")
        require(target == null || AdaptiveProviderUrl.sameProvider(seed, target)) {
            "The item belongs to a different provider"
        }
        val id = AdaptiveGalleryAdapter.entityId(seed)
        GalleryDb(context).use { db ->
            check(db.listEntities().any { it.source == SourceId.ADAPTIVE && it.entityId == id }) {
                "The provider is no longer registered"
            }
            db.setSelected(SourceId.ADAPTIVE, id, true)
        }
        val mode = SyncMode.BACKFILL
        val work = GalleryRequestLedger.Request(mode, id,
            albumUrl = target, albumTitle = title?.take(160), siteSource = SourceId.ADAPTIVE.wireName)
        GalleryRequestLedger.remember(context, work)
        context.startForegroundService(Intent(context, SyncForegroundService::class.java).apply {
            action = SyncForegroundService.ACTION_START
            putExtra(SyncForegroundService.EXTRA_MODE, mode.name)
            putExtra(SyncForegroundService.EXTRA_SITE_ID, id)
            putExtra(SyncForegroundService.EXTRA_SITE_SOURCE, SourceId.ADAPTIVE.wireName)
            putExtra(SyncForegroundService.EXTRA_ALBUM_URL, target)
            putExtra(SyncForegroundService.EXTRA_ALBUM_TITLE, title?.take(160))
        })
        return if (target == null) "Provider backfill queued" else "Selected original queued"
    }

    private val DIRECT_FILE = Regex("""(?i)\.(?:mp4|webm|mov|m3u8|mpd|mkv|zip|rar|7z|epub|torrent|png|jpe?g|webp|avif|apk)$""")
}
