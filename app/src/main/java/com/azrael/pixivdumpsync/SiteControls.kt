package com.azrael.pixivdumpsync

import android.content.Context
import java.net.URI
import java.util.Locale

/**
 * One logical provider, one independently controlled Sync / Backfill pair.
 * All existing native watchers and archived entries retain their own metadata.
 * Changing these switches NEVER deletes source records or historical cursors.
 */
object SiteControls {
    private const val PREFS="asterion_site_controls_v1"

    /** Canonicalize site aliases, not albums, pages, models or categories. */
    fun key(url:String):String {
        val host=runCatching { URI(url).host.orEmpty().lowercase(Locale.ROOT) }
            .getOrDefault("").removePrefix("www.").removePrefix("m.")
            .removePrefix("fr.").removePrefix("en.")
        // Both BuonDua domains refer to the same native provider. Keep
        // historical subscriptions but never show independent site switches.
        return when(host){
            "buondua.com"->"buondua.net"
            "omg.xxx"->"omg.porn"
            // JAVIDEO publishes javideo.si as its own regional backup.
            "javideo.si"->"javideo.net"
            "dsav.app"->"dsysav.com"
            "novelbuddy.com"->"novelbuddy.me"
            else->host
        }
    }
    /** PimpBunny is an approved video-only provider, not a Cosplay/gallery
     * photo source. Keep its prior saved preferences and records on disk,
     * but never create a synthetic second :photos site control from /models/.
     */
    internal fun controlKey(url:String):String = key(url)
    fun sync(context:Context,url:String,default:Boolean=false):Boolean {
        val host=controlKey(url)
        if(host.isBlank() || ProviderRetirement.isRetired(url) ||
            !AdultGalleryActions.automaticCatalogAllowed(url))return false
        return context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
            .getBoolean("sync:$host",default)
    }
    fun backfill(context:Context,url:String,default:Boolean=false):Boolean {
        val host=controlKey(url)
        if(host.isBlank() || ProviderRetirement.isRetired(url) ||
            !AdultGalleryActions.automaticCatalogAllowed(url))return false
        return context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
            .getBoolean("backfill:$host",default)
    }

    /** Auto-discovery is not permission to download the site's contents. */
    fun explicitlyEnabled(context:Context,url:String):Boolean {
        val host=controlKey(url)
        if(host.isBlank() || ProviderRetirement.isRetired(url) ||
            !AdultGalleryActions.automaticCatalogAllowed(url))return false
        val p=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        return p.contains("sync:$host") && p.getBoolean("sync:$host",false)
    }
    fun setSync(context:Context,url:String,enabled:Boolean){
        val host=controlKey(url)
        require(host.isNotBlank())
        require(!enabled || !ProviderRetirement.isRetired(url)){
            "This provider was removed from Asterion"
        }
        context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
            .edit().putBoolean("sync:$host",enabled).apply()
    }
    fun setBackfill(context:Context,url:String,enabled:Boolean){
        val host=controlKey(url)
        require(host.isNotBlank())
        require(!enabled || !ProviderRetirement.isRetired(url)){
            "This provider was removed from Asterion"
        }
        context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
            .edit().putBoolean("backfill:$host",enabled).apply()
    }
    // One per-site Sync switch controls automatic work. Manual Backfill is
    // a command, not an unrelated always-on toggle.
    fun any(context:Context,url:String)=sync(context,url)

    /** Reflect the single provider setting in each existing engine's saved
     * source-level switches. Run off the UI thread; creator-specific follows,
     * original files, and historical cursors are never deleted or reset.
     */
    fun applyToEngines(context:Context,url:String){
        val app=context.applicationContext
        val host=controlKey(url)
        if(host.isBlank())return
        val live=sync(app,url)
        val historical=live
        val active=live
        val adaptiveUrls=SourceIndexDb(app).use{db->
            db.sources().filter{controlKey(it.url)==host&&it.adapter==AdaptiveProviderActions.ADAPTER}
                .map{it.url}.toSet()
        }
        runCatching {
            SourceIndexDb(app).use{db->
                db.sources().filter{controlKey(it.url)==host}.forEach{
                    db.enable(it.url,it.adapter!=AdaptiveProviderActions.PENDING&&active&&(adaptiveUrls.isEmpty()||it.url in adaptiveUrls))
                }
            }
        }
        runCatching{
            com.azrael.galleryflow.GalleryDb(app).use{db->
                db.listEntities().filter{
                    it.kind=="site" && controlKey(it.canonicalUrl)==host
                }.forEach{entity->
                    val current=adaptiveUrls.isEmpty()||
                        entity.source==com.azrael.galleryflow.SourceId.ADAPTIVE&&entity.canonicalUrl in adaptiveUrls
                    db.setSelected(entity.source,entity.entityId,active&&current)
                    db.setLiveEnabled(entity.source,entity.entityId,live&&current)
                }
            }
        }
        runCatching{
            com.asterion.videoflow.VideoDb(app).use{db->
                db.listWatches().filter{watch->
                    if(controlKey(watch.address)!=host)return@filter false
                    val path=runCatching{
                        URI(watch.address).path.orEmpty().trim('/')
                    }.getOrDefault("")
                    // Do not overwrite user-disabled actor/model watches.
                    path.isBlank()
                }.forEach{db.enableWatch(it.id,active&&adaptiveUrls.isEmpty())}
            }
        }
    }
}

/** Search scope is independent of whether automatic synchronization is on.
 * All registered module hosts, including disabled ones, belong to their
 * modules. Search may still discover other sites through public indexes. */
internal object NexusSourceScope {
    fun registeredHosts(context:Context):Set<String> =
        (AlohaSources.all.map{it.url}+
            SourceIndexDb(context).use{db->db.sources().map{it.url}})
            .map(SiteControls::key).filter{it.isNotBlank()}.toSet()
    fun covered(hosts:Set<String>,vararg addresses:String?):Boolean =
        addresses.any{address->
            val host=address?.let(SiteControls::key).orEmpty()
            host.isNotBlank()&&hosts.any{host==it||host.endsWith("."+it)}
        }
}
