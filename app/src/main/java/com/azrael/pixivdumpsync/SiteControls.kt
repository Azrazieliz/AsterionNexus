package com.azrael.pixivdumpsync

import android.content.Context
import java.net.URI

/**
 * One exact registration, one independently controlled Sync / Backfill pair.
 * key() is still for grouping and native catalog aliases, not permissions.
 * All existing native watchers and archived entries retain their own metadata.
 * Changing these switches NEVER deletes source records or historical cursors.
 */
object SiteControls {
    private const val PREFS="asterion_site_controls_v1"

    fun key(url:String):String = RegistrationMedia.key(url)
    /** PimpBunny is an approved video-only provider, not a Cosplay/gallery
     * photo source. Keep its prior saved preferences and records on disk,
     * but never create a synthetic second :photos site control from /models/.
     */
    internal fun controlKey(url:String):String = key(url)
    /** Digests keep private profile names/query text out of preference keys.
     * Do not fold case-sensitive paths or conflate www/locale subdomains of
     * independent publishers. Only documented native aliases share a route. */
    internal fun registrationKey(address:String):String{
        val uri=runCatching{URI(address)}.getOrNull()?:return ""
        if(uri.scheme?.lowercase() !in setOf("https","http")||uri.host==null||uri.rawUserInfo!=null)return ""
        val host=key(address)
        val path=uri.rawPath.orEmpty().ifEmpty{"/"}
        val native=if(uri.scheme.equals("https",true)&&uri.port in setOf(-1,443)&&
            uri.rawQuery==null&&uri.rawFragment==null)nativeLanding(host,path) else null
        val id=native?:(uri.scheme.lowercase()+"://"+uri.host.lowercase()+
            (if(uri.port==-1||uri.scheme.equals("https",true)&&uri.port==443||
                uri.scheme.equals("http",true)&&uri.port==80)"" else ":"+uri.port)+
            path+(uri.rawQuery?.let{"?"+it}?:"")+(uri.rawFragment?.let{"#"+it}?:""))
        return java.security.MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
            .joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
    }
    private val nativePaths by lazy{
        AlohaSources.all.associate{key(it.url) to URI(it.url).rawPath.orEmpty().trimEnd('/')}+RegistrationMedia.legacyGalleryPaths
    }
    private fun nativeLanding(host:String,path:String):String?{
        val selected=path.trimEnd('/')
        if(host=="buondua.net"&&selected=="/albums")return "native:$host"
        return if(nativePaths[host]==selected)"native:$host" else null
    }
    internal fun sameRegistration(first:String,second:String):Boolean{
        val id=registrationKey(first)
        return id.isNotEmpty()&&id==registrationKey(second)
    }
    private fun prefs(context:Context)=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
    private fun eligible(url:String)=controlKey(url).isNotBlank()&&!ProviderRetirement.isRetired(url)&&
        AdultGalleryActions.automaticCatalogAllowed(url)
    private fun setting(context:Context,url:String,kind:String,default:Boolean):Boolean{
        if(!eligible(url))return false
        val id=registrationKey(url).ifEmpty{return false}
        val settings=prefs(context)
        val scoped="v2:$kind:$id"
        if(settings.contains(scoped))return settings.getBoolean(scoped,false)
        // The pre-split choice remains readable for a bundled provider's
        // known native landing only. It never grants a new path or creator.
        val uri=URI(url)
        val host=controlKey(url)
        if(uri.scheme.equals("https",true)&&uri.port in setOf(-1,443)&&
            uri.rawQuery==null&&uri.rawFragment==null&&nativeLanding(host,uri.rawPath.orEmpty())!=null)
            return settings.getBoolean("$kind:$host",default)
        return default
    }
    fun sync(context:Context,url:String,default:Boolean=false)=setting(context,url,"sync",default)
    fun backfill(context:Context,url:String,default:Boolean=false)=setting(context,url,"backfill",default)
    fun explicitlyEnabled(context:Context,url:String)=sync(context,url,false)

    /** Snapshot old host choices only for registrations that actually existed
     * and were active at upgrade, never for a future sibling. No switch write
     * can resurrect a disabled or pending registration through a legacy value. */
    @Synchronized internal fun migrateExisting(context:Context,db:android.database.sqlite.SQLiteDatabase){
        val settings=prefs(context)
        val edit=settings.edit()
        val seen=hashSetOf<String>()
        db.rawQuery("SELECT url,enabled,adapter FROM sources ORDER BY enabled DESC,url",null).use{rows->
            while(rows.moveToNext()){
                val url=rows.getString(0)
                val id=registrationKey(url)
                if(id.isBlank()||!seen.add(id))continue
                val wasActive=rows.getInt(1)==1&&rows.getString(2)!=AdaptiveProviderActions.PENDING
                for(kind in listOf("sync","backfill")){
                    val prior="$kind:"+controlKey(url)
                    val exact="v2:$kind:$id"
                    if(settings.contains(prior)&&!settings.contains(exact))
                        edit.putBoolean(exact,wasActive&&settings.getBoolean(prior,false))
                }
            }
        }
        check(edit.commit()){"Could not preserve registration choices"}
    }
    @Synchronized internal fun startDisabled(context:Context,url:String){
        val id=registrationKey(url)
        require(id.isNotBlank())
        check(prefs(context).edit().putBoolean("v2:sync:$id",false)
            .putBoolean("v2:backfill:$id",false).commit()){"Could not retain registration defaults"}
    }

    @Synchronized private fun change(context:Context,url:String,kind:String,enabled:Boolean){
        val id=registrationKey(url)
        require(id.isNotBlank())
        require(!enabled||eligible(url)){"Automatic access is unavailable for this source"}
        val editor=prefs(context).edit().putBoolean("v2:$kind:$id",enabled)
        // Legacy switches are Android callbacks; avoid synchronous disk I/O
        // there. Background registration commands require durable retention.
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper())editor.apply()
        else check(editor.commit()){"Could not retain registration choice"}
    }
    /** One owner operation, one preference edit. Null keeps the other
     * independently selected capability unchanged. */
    @Synchronized internal fun recurring(context:Context,url:String,live:Boolean?,history:Boolean?):Boolean{
        val id=registrationKey(url)
        require(id.isNotBlank()&&(live!=null||history!=null))
        require((live!=true&&history!=true)||eligible(url)){"Automatic access is unavailable for this source"}
        val edit=prefs(context).edit()
        if(live!=null)edit.putBoolean("v2:sync:$id",live)
        if(history!=null)edit.putBoolean("v2:backfill:$id",history)
        check(edit.commit()){"Could not retain this source choice"}
        return sync(context,url)||backfill(context,url)
    }
    fun setSync(context:Context,url:String,enabled:Boolean)=change(context,url,"sync",enabled)
    fun setBackfill(context:Context,url:String,enabled:Boolean)=change(context,url,"backfill",enabled)
    // Manual Backfill is a separate command, not implicit Sync permission.
    fun any(context:Context,url:String)=sync(context,url)

    /** Reconcile only the actual selected source in each donor engine. A
     * promoted adaptive route suppresses its exact predecessor, not all other
     * feeds of the same publisher. Background only, serialized across toggles. */
    private val applying=Any()
    fun applyToEngines(context:Context,url:String):Boolean=try{
        reconcile(context,url)
        true
    }catch(error:Exception){
        // Keep the new scoped preference authoritative; a failed donor DB
        // update is retryable, not an uncaught thread/process failure.
        if(error is InterruptedException)Thread.currentThread().interrupt()
        android.util.Log.w("NexusSync","Registration reconciliation interrupted: "+error.javaClass.simpleName)
        false
    }
    private fun reconcile(context:Context,url:String)=synchronized(applying){
        val app=context.applicationContext
        val id=registrationKey(url)
        require(id.isNotBlank())
        fun matches(other:String)=registrationKey(other)==id
        val live=sync(app,url)
        val active=live||backfill(app,url)
        val adaptive=SourceIndexDb(app).use{db->
            val registrations=db.sources().filter{matches(it.url)}
            val hasRoute=registrations.any{it.adapter==AdaptiveProviderActions.ADAPTER}
            for(site in registrations){
                val current=!hasRoute||site.adapter==AdaptiveProviderActions.ADAPTER
                db.enable(site.url,site.adapter!=AdaptiveProviderActions.PENDING&&current&&active)
            }
            hasRoute
        }
        com.azrael.galleryflow.GalleryDb(app).use{db->
            db.listEntities().filter{it.kind=="site"&&matches(it.canonicalUrl)}.forEach{entity->
                val current=!adaptive||entity.source==com.azrael.galleryflow.SourceId.ADAPTIVE
                db.setSelected(entity.source,entity.entityId,active&&current)
                db.setLiveEnabled(entity.source,entity.entityId,live&&current)
            }
        }
        com.asterion.videoflow.VideoDb(app).use{db->
            db.listWatches().filter{matches(it.address)}.forEach{
                db.enableWatch(it.id,active&&!adaptive&&!RegistrationMedia.pictureOnlyPublisher(it.address))
            }
        }
        CreatorArchiveScheduler.reconcile(app,url)
        DownloadStateSignals.catalogChanged(app)
        Unit
    }
}

/** Search scope is independent of whether automatic synchronization is on.
 * All registered module hosts, including disabled ones, belong to their
 * modules. Search may still discover other sites through public indexes. */
internal object NexusSourceScope {
    fun registeredHosts(context:Context):Set<String> = SourceIndexDb(context).use{db->registeredHosts(db)}
    fun registeredHosts(db:SourceIndexDb):Set<String> =
        (AlohaSources.all.map{it.url}+db.sources().map{it.url})
            .map(SiteControls::key).filter{it.isNotBlank()}.toSet()
    fun covered(hosts:Set<String>,vararg addresses:String?):Boolean =
        addresses.any{address->
            val host=address?.let(SiteControls::key).orEmpty()
            host.isNotBlank()&&hosts.any{host==it||host.endsWith("."+it)}
        }
}
