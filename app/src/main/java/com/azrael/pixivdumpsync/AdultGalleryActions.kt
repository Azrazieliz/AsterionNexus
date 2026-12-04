package com.azrael.pixivdumpsync

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.azrael.galleryflow.AdapterRegistry
import com.azrael.galleryflow.GalleryDb
import com.azrael.galleryflow.GalleryRequestLedger
import com.azrael.galleryflow.SourceEntity
import com.azrael.galleryflow.SyncForegroundService
import com.azrael.galleryflow.SyncMode

/**
 * Adult photographic publishers belong to the existing GalleryFlow original-file
 * engine, NOT VideoFlow. Keep one durable site entity and separate selected albums.
 */
internal object AdultGalleryActions {
    const val INDEX_ADAPTER = "adult_gallery"
    private val hosts = setOf("pornpics.com", "girlstop.info", "erosberry.com")
    fun owns(url: String): Boolean = SiteControls.key(url) in hosts
    // Nexus #12 retains publisher browsing and exact album selection.
    // GirlsTop has not authorized automated monitoring or backfill.
    fun automaticCatalogAllowed(url: String): Boolean = SiteControls.key(url) != "girlstop.info"
    const val AUTOMATION_RESTRICTED = "GirlsTop requires publisher permission for automated catalog checks and backfill."

    fun isAlbum(source: String, target: String): Boolean =
        owns(source) && SiteBackfillProfiles.recognizesGalleryPage(source, target)

    private fun site(address: String): AlohaSite =
        AlohaSources.by(AlohaArea.ADULT).firstOrNull {
            owns(it.url) && SiteControls.key(it.url) == SiteControls.key(address)
        } ?: error("Unknown approved adult photo gallery provider")

    fun ensureIndex(context: Context, address: String) {
        val approved = site(address)
        SourceIndexDb(context).use { db ->
            db.add(approved.url, approved.name, "ADULT", INDEX_ADAPTER)
            db.sources().filter { SiteControls.key(it.url) == SiteControls.key(approved.url) }.forEach {
                if (it.area != "ADULT") db.migrateArea(it.url, "ADULT")
                if (it.adapter != INDEX_ADAPTER) db.setAdapter(it.url, INDEX_ADAPTER)
            }
        }
    }

    private fun root(context: Context, address: String): SourceEntity {
        val approved = site(address)
        val adapter = AdapterRegistry.forUrl(approved.url, context)
        val host = SiteControls.key(approved.url)
        return GalleryDb(context).use { db ->
            val saved = db.listEntities().firstOrNull {
                it.kind == "site" && it.source == adapter.source &&
                    SiteControls.key(it.canonicalUrl) == host
            }
            val entity = saved?.let {
                SourceEntity(it.source, it.entityId, it.displayName,
                    it.canonicalUrl, "site")
            } ?: SourceEntity(adapter.source, "site:" + host,
                approved.name, approved.url, "site")
            if(saved == null) db.addEntity(entity)
            // Manual checks and selections are independent of automatic Live.
            db.setLiveEnabled(entity.source, entity.stableId,
                SiteControls.sync(context, approved.url, false))
            entity
        }
    }

    private fun enqueue(context: Context, address: String, mode: SyncMode,
                        album: String? = null, title: String? = null): String {
        val approved = site(address)
        if(!AppPower.enabled(context)) return "Downloads are paused"
        if (album == null && !automaticCatalogAllowed(approved.url)) return AUTOMATION_RESTRICTED
        if(album != null) require(isAlbum(approved.url, album)) {
            "Select an individual first-party photo album, not a category or model"
        }
        ensureIndex(context, approved.url)
        val entity = root(context, approved.url)
        GalleryDb(context).use { db ->
            db.setSelected(entity.source, entity.stableId, true)
            if(album != null)
                db.rearmCancelledSelectedAlbum(entity.source, album)
        }
        val host = SiteControls.key(approved.url)
        val request = GalleryRequestLedger.Request(mode, entity.stableId,
            siteHost = host, albumUrl = album,
            albumTitle = title?.take(160), siteSource = entity.source.wireName)
        GalleryRequestLedger.remember(context, request)
        context.startForegroundService(Intent(context,
            SyncForegroundService::class.java)
            .setAction(SyncForegroundService.ACTION_START)
            .putExtra(SyncForegroundService.EXTRA_MODE, mode.name)
            .putExtra(SyncForegroundService.EXTRA_SITE_ID, entity.stableId)
            .putExtra(SyncForegroundService.EXTRA_SITE_HOST, host)
            .putExtra(SyncForegroundService.EXTRA_SITE_SOURCE, entity.source.wireName)
            .apply {
                if(album != null) {
                    putExtra(SyncForegroundService.EXTRA_ALBUM_URL, album)
                    putExtra(SyncForegroundService.EXTRA_ALBUM_TITLE, title?.take(160))
                }
            })
        return if(album != null) "Selected photo album queued · " + approved.name
            else "Photo gallery " + mode.name.lowercase() + " queued · " + approved.name
    }

    fun checkNew(context: Context, address: String): String =
        enqueue(context, address, SyncMode.LIVE)

    fun backfill(context: Context, address: String): String =
        enqueue(context, address, SyncMode.BACKFILL)

    fun selectedGallery(activity: Activity, source: String,
                        album: String, title: String): String =
        enqueue(activity, source, SyncMode.BACKFILL,
            album.substringBefore('#'), title)
}
