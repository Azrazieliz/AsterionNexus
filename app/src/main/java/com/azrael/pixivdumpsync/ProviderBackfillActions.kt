package com.azrael.pixivdumpsync

import android.app.Activity
import android.content.Intent
import com.azrael.galleryflow.GalleryDb
import com.azrael.galleryflow.SyncForegroundService as GallerySync
import com.azrael.galleryflow.SyncMode as GalleryMode
import com.asterion.videoflow.VideoEngine
import com.asterion.videoflow.VideoDb
import java.net.URI

/** Retains native provider ownership and existing user include/live switches.
 * Individual generic sites get their own saved pagination cursor; specialist
 * engines continue to own their respective account and transfer databases.
 */
object ProviderBackfillActions {
    fun request(a:Activity,site:IndexedSource):String{
        if(!AppPower.enabled(a))return "App is paused in Settings"
        if (site.adapter == AdaptiveProviderActions.ADAPTER)
            return AdaptiveProviderActions.backfill(a, site.url)
        val host=SiteControls.key(site.url)
        if(site.area=="ADULT" && AdultGalleryActions.owns(site.url))
            return AdultGalleryActions.backfill(a,site.url)
        // Every approved Cosplay entry point (including Manage Websites)
        // must use the SAME actual Kyora original-file backfill. Old
        // generic SourceIndex/SiteRunControl calls only populated previews.
        if(site.area=="COSPLAY" &&
            AlohaSources.by(AlohaArea.COSPLAY).any{
                SiteControls.key(it.url)==host
            })return ApprovedCosplayActions.backfill(a,site.url)
        if(host in setOf("onejav.com","sukebei.nyaa.si","xxxclub.to")){
            // scanAsync runs only feeds with automatic Sync enabled. A manual
            // BACKFILL must check the requested feed even when Sync is off.
            val feed=when(host) {
                "onejav.com"->"ONEJAV"
                "xxxclub.to"->"XXXCLUB"
                else->"SUKEBEI"
            }
            val started=TorrentSourceBackfill.startSite(a.applicationContext,feed)
            return if(started)"Torrent history check started · "+feed
                else "Torrent history already scanning or app paused · "+feed
        }
        if(host=="mp4directs.com"){
            Mp4SeriesSync.ensure(a)
            Mp4SeriesSync.scanNow(a)
            return "Subscribed MP4Directs series scan requested"
        }
        if(site.adapter=="generic"){
            val queued=SiteRunControl.start(a.applicationContext,site.url,site.area)
            return if(queued)"Historical originals queued for "+site.name
                else "Site is already scanning, paused or unavailable"
        }
        if(site.area in setOf("ADULT","VIDEOS","HENTAI")){
            // Manual Backfill must NOT share the transfer loop: VideoEngine
            // first drains up to six downloads before it starts discovery.
            // SiteRunControl has an independent, durable per-provider worker
            // and preserves existing saved cursors and download state.
            val started=SiteRunControl.start(a.applicationContext,site.url,site.area)
            val state=SiteRunControl.status(a,site.url).state
            return when {
                started -> "Historical backfill started for "+host
                state=="RUNNING" -> "Historical backfill already running for "+host
                state=="QUEUED" -> "Historical backfill queued for "+host
                else -> "Unable to start historical check for "+host+" ("+state+")"
            }
        }
        if(site.area=="COSPLAY"){
            // A site homepage is not a Kiutaku /tag/<id> entity. The public
            // source-owned archive scanner accepts root-site gallery posts,
            // preserving native tag subscriptions without fabricating one.
            if(host=="kiutaku.com" &&
                runCatching{URI(site.url).path.orEmpty().trim('/')}.getOrDefault("").isBlank()){
                SourceIndex.scanSourceNow(a.applicationContext,site.url,manual=true)
                return "Kiutaku public gallery history scan requested"
            }
            // Approved native sites may be registered in SourceIndex before
            // GalleryFlow has ever saved a native entity. Explicit BACKFILL
            // must enroll the actual site profile, not silently do nothing.
            val exists=GalleryDb(a).use{db->db.listEntities().any{
                SiteControls.key(it.canonicalUrl)==host
            }}
            if(!exists){
                val enrolled=runCatching{
                    val adapter=com.azrael.galleryflow.AdapterRegistry.forUrl(site.url,a.applicationContext)
                    val entity=adapter.resolveEntity(site.url)
                    GalleryDb(a).use{it.addEntity(entity)}
                }
                if(enrolled.isFailure)
                    return "Provider profile unavailable · "+
                        (enrolled.exceptionOrNull()?.message?:"adapter needs repair")
            }
            val selected=GalleryDb(a).use{db->
                val matched=db.listEntities().filter{entity->
                    SiteControls.key(entity.canonicalUrl)==host
                }
                // An explicit BACKFILL is allowed even when automatic Sync
                // is off. Do not switch automatic Live back on.
                for(entity in matched){
                    db.setSelected(entity.source,entity.entityId,true)
                    db.setLiveEnabled(entity.source,entity.entityId,
                        SiteControls.explicitlyEnabled(a,site.url))
                }
                matched.size
            }
            if(selected==0)return "Site has no native gallery profile; use its dedicated adapter or connect account"
            // Manual history acquisition is independent of live Sync, never
            // downgraded to a new-items check due to the Sync switch.
            val mode=GalleryMode.BACKFILL
            a.startForegroundService(Intent(a,GallerySync::class.java)
                .setAction(GallerySync.ACTION_START)
                .putExtra(GallerySync.EXTRA_MODE,mode.name)
                .putExtra(GallerySync.EXTRA_SITE_HOST,host))
            // The count is the native root-site record (normally one
            // 'site:all'), NOT the number of albums or performer profiles.
            // Original Kyora will enumerate every selected source album.
            return "Site-wide "+host+" backfill requested · "+
                "original Kyora gallery scanner · "+
                "check Downloads for verified files or specific errors"
        }
        if(site.area=="BOOKS" && NovelEpubParser.supportedSeries(site.url)){
            NovelEpubService.enqueue(a,site.url,site.name)
            return "EPUB series historical extraction requested"
        }
        if(site.area=="CREATORS"){
            CreatorArchiveScheduler.scanNow(a)
            return "Creator archive check requested"
        }
        if(site.area=="ASSETS"){
            KoikatsuFollowing.ensure(a)
            return "Asset source scheduler checked"
        }
        SourceIndex.scanSourceNow(a.applicationContext,site.url)
        return "Source check requested"
    }
}
