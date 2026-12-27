package com.azrael.galleryflow

import android.content.Context
import android.content.Intent
import android.util.Log
import com.azrael.pixivdumpsync.AppPower
import org.json.JSONArray
import org.json.JSONObject

/**
 * Durable owner-selected GalleryFlow requests. A process kill cannot erase
 * albums that the user already tapped while a prior album was transferring.
 * Scheduled untargeted Live scans remain owned by the existing scheduler.
 */
internal object GalleryRequestLedger {
    private const val PREF="asterion_gallery_targeted_jobs_v1"
    private const val KEY="pending"
    private const val MAX_REQUESTS=256
    private val lock=Any()

    /** Legacy jobs predate provider-source identity. Their saved site host
     * still identifies Kyora's original native adapter unambiguously.
     * Keep user-selected requests and downloaded files; never create a
     * duplicate generic replay after migration.
     */
    private fun legacySource(host:String?):String?=when(host){
        "4khd.com"->"4khd"
        "buondua.com","buondua.net"->"buondua"
        "cosplaytele.com"->"cosplaytele"
        "kiutaku.com"->"kiutaku"
        "pornpics.com","celeb.st"->"generic"
        else->null
    }

    data class Request(val mode:SyncMode,val entityId:String?=null,
                       val siteHost:String?=null,
                       val albumUrl:String?=null,
                       val albumTitle:String?=null,
                       val siteSource:String?=null,
                       val destination:AdaptiveSelectedDestination?=null,
                       val boundSelection:Boolean=destination!=null,
                       val accountHoldAt:Long=0L,val accountHoldId:String?=null) {
        val targeted get()=entityId!=null || siteHost!=null || albumUrl!=null
        val retired get()=siteSource=="4kgirl" ||
            siteHost?.let{com.azrael.pixivdumpsync.ProviderRetirement.isRetired("https://"+it+"/")}==true ||
            albumUrl?.let{com.azrael.pixivdumpsync.ProviderRetirement.isRetired(it)}==true
        // Whole-site jobs stay in the ledger but never replay for removed
        // registrations. A previously selected exact album is not a listing.
        val suppressedListing get()=albumUrl==null&&siteHost?.let{
            com.azrael.pixivdumpsync.RegistrationMedia.removedGallerySource("https://"+it+"/")
        }==true
        fun signature():String=listOf(mode.name,entityId,siteHost,albumUrl,siteSource)
            .joinToString(""){value->value?.let{it.length.toString()+":"+it}?:"-:"}
        fun boundPermit()=destination?.let{com.asterion.nexus.NexusOriginalStore.sourceKey(signature()+"\n"+it.identity())}
    }

    private fun read(context:Context,strict:Boolean=false):MutableList<Request>{
        val raw=context.getSharedPreferences(PREF,Context.MODE_PRIVATE)
            .getString(KEY,null)?:return mutableListOf()
        return runCatching{
            val list=JSONArray(raw)
            buildList<Request>{
                for(i in 0 until list.length()){
                    val value=list.optJSONObject(i)?:continue
                    val mode=runCatching{SyncMode.valueOf(value.optString("mode"))}
                        .getOrNull()?:continue
                    val entity=value.optString("entity").takeIf{it.isNotBlank()}
                    val host=value.optString("host").takeIf{it.isNotBlank()}
                    val album=value.optString("album").takeIf{it.isNotBlank()}
                    val title=value.optString("title").takeIf{it.isNotBlank()}
                    val source=value.optString("source").takeIf{it.isNotBlank()}
                        ?:legacySource(host)
                    val bound=value.has("bound_destination")
                    val destination=if(bound)runCatching{
                        AdaptiveSelectedDestination.decode(value.getJSONObject("bound_destination"))
                    }.getOrNull() else null
                    val req=Request(mode,entity,host,album,title,source,destination,bound,
                        if(bound)value.optLong("account_hold",0L).coerceAtLeast(0L) else 0L,
                        if(bound)value.optString("account_hold_id").takeIf{it.length==36} else null)
                    if(req.targeted && !req.retired && none{it.signature()==req.signature()})
                        add(req)
                }
            }.toMutableList()
        }.getOrElse{if(strict)throw IllegalStateException("Retained Gallery selections cannot be read",it) else mutableListOf()}
    }

    private fun write(context:Context,requests:List<Request>){
        val array=JSONArray()
        requests.forEach{r->
            array.put(JSONObject().put("mode",r.mode.name)
                .put("entity",r.entityId.orEmpty())
                .put("host",r.siteHost.orEmpty())
                .put("album",r.albumUrl.orEmpty())
                .put("title",r.albumTitle.orEmpty())
                .put("source",r.siteSource.orEmpty()).apply{
                    if(r.boundSelection)put("bound_destination",r.destination?.encode()?:JSONObject.NULL)
                    if(r.accountHoldAt>0L)put("account_hold",r.accountHoldAt).put("account_hold_id",r.accountHoldId)
                })
        }
        check(context.getSharedPreferences(PREF,Context.MODE_PRIVATE)
            .edit().putString(KEY,array.toString()).commit()){
            "Failed to persist user-selected gallery requests"
        }
    }

    fun pending(context:Context):List<Request> = synchronized(lock){
        read(context).filterNot{it.suppressedListing}
    }

    fun ready(context:Context)=pending(context).filter{it.accountHoldAt==0L}

    /** The hold is issued for the exact existing request after a typed
     * account failure. It does not replace the plan, bytes or retry state. */
    fun holdAccount(context:Context,shown:Request)=synchronized(lock){
        if(shown.destination==null||shown.accountHoldAt!=0L)return@synchronized
        val all=read(context,strict=true)
        val index=all.indexOf(shown)
        if(index<0)return@synchronized
        all[index]=shown.copy(accountHoldAt=System.currentTimeMillis().coerceAtLeast(1L),
            accountHoldId=java.util.UUID.randomUUID().toString())
        write(context,all)
    }

    fun accountHoldCurrent(context:Context,shown:Request):Boolean=
        shown.destination!=null&&shown.accountHoldAt>0L&&shown.accountHoldId!=null&&selected(context,shown)==shown

    internal fun restoreStorage(context:Context,lease:com.azrael.pixivdumpsync.NduSettings.UploadAccount){
        for(row in pending(context)){
            val pin=row.destination?:continue
            if(!row.retired&&row.accountHoldAt>0L&&pin.browser==lease.browserScope&&pin.upload==lease.scope&&
                row.boundPermit()!=null&&accountHoldCurrent(context,row)&&
                com.azrael.pixivdumpsync.NduSettings.stillAuthorized(context,lease))retryAccountHold(context,row)
        }
    }

    fun retryAccountHold(context:Context,shown:Request){
        val power=AppPower.ticket(context)
        check(AppPower.current(context,power)&&accountHoldCurrent(context,shown))
        val pin=checkNotNull(shown.destination)
        pin.account(context)
        val permit=checkNotNull(shown.boundPermit())
        synchronized(lock){
            check(AppPower.current(context,power))
            val all=read(context,strict=true)
            val index=all.indexOf(shown)
            check(index>=0)
            all[index]=shown.copy(accountHoldAt=0L,accountHoldId=null)
            write(context,all)
        }
        // If Android cannot start it now, the durable ready row survives.
        checkNotNull(context.startForegroundService(Intent(context,SyncForegroundService::class.java).apply{
            action=SyncForegroundService.ACTION_START
            putExtra(SyncForegroundService.EXTRA_MODE,shown.mode.name)
            putExtra(SyncForegroundService.EXTRA_SITE_ID,shown.entityId)
            putExtra(SyncForegroundService.EXTRA_SITE_HOST,shown.siteHost)
            putExtra(SyncForegroundService.EXTRA_SITE_SOURCE,shown.siteSource)
            putExtra(SyncForegroundService.EXTRA_ALBUM_URL,shown.albumUrl)
            putExtra(SyncForegroundService.EXTRA_ALBUM_TITLE,shown.albumTitle)
            putExtra(SyncForegroundService.EXTRA_BOUND_SELECTION,permit)
        })){"Android did not confirm the retained Gallery request"}
        com.azrael.pixivdumpsync.DownloadStateSignals.changed(context)
    }

    fun remember(context:Context,request:Request)=synchronized(lock){
        if(!request.targeted || request.retired || request.suppressedListing)return@synchronized
        val all=read(context)
        if(all.none{it.signature()==request.signature()}){
            check(all.size<MAX_REQUESTS){
                "Too many selected albums pending; complete or stop existing jobs first"
            }
            all+=request
            write(context,all)
        }
    }

    /** The same durable ledger owns the selection and its destination. An
     * Android intent never supplies or replaces a publication reservation. */
    fun selected(context:Context,request:Request):Request?=synchronized(lock){
        read(context).singleOrNull{it.signature()==request.signature()}
    }

    fun rememberBound(context:Context,request:Request):Request=synchronized(lock){
        require(request.boundSelection&&request.destination!=null&&request.albumUrl!=null&&
            request.siteSource==SourceId.ADAPTIVE.wireName&&request.targeted&&!request.retired&&!request.suppressedListing)
        val all=read(context,strict=true)
        val old=all.singleOrNull{it.signature()==request.signature()}
        if(old!=null)return@synchronized old
        check(all.size<MAX_REQUESTS){"Too many selected albums pending; complete or stop existing jobs first"}
        all+=request
        write(context,all)
        request
    }

    /** Preserve the exact source as well as the local ID (many providers
     * legitimately use the identical entity ID "site:all"). */
    fun launch(context:Context,mode:SyncMode,entity:SourceEntity?=null){
        val request=entity?.let{Request(mode,it.stableId,
            com.azrael.pixivdumpsync.SiteControls.key(it.canonicalUrl),siteSource=it.source.wireName)}
        if(request!=null)remember(context,request)
        checkNotNull(context.startForegroundService(Intent(context,SyncForegroundService::class.java).apply{
            action=SyncForegroundService.ACTION_START
            putExtra(SyncForegroundService.EXTRA_MODE,mode.name)
            if(request!=null){
                putExtra(SyncForegroundService.EXTRA_SITE_ID,request.entityId)
                putExtra(SyncForegroundService.EXTRA_SITE_HOST,request.siteHost)
                putExtra(SyncForegroundService.EXTRA_SITE_SOURCE,request.siteSource)
            }
        })){"The gallery service could not be started. Retry from Downloads."}
    }

    fun completed(context:Context,request:Request)=synchronized(lock){
        if(!request.targeted)return@synchronized
        val all=read(context)
        if(all.removeAll{it.signature()==request.signature()&&it.boundSelection==request.boundSelection&&
            it.destination==request.destination})
            write(context,all)
    }

    fun clear(context:Context)=synchronized(lock){write(context,emptyList())}

    /** Restore only explicit unfinished selected albums when the app reopens.
     * A denied foreground-service launch leaves its records intact for retry.
     */
    fun recoverOnAppOpen(context:Context)=recoverPending(context){AppPower.enabled(context)}

    /** An owner power transition resumes the exact existing ledger only.
     * The receiving service also checks the durable generation at delivery. */
    fun recoverAfterExplicitResume(context:Context,permit:AppPower.Ticket){
        val generation=permit.stamp?.generation?.toString()?:return
        recoverPending(context,generation){AppPower.current(context,permit)}
    }

    private fun recoverPending(context:Context,generation:String?=null,allowed:()->Boolean){
        if(!allowed()||ready(context).isEmpty()||!allowed())return
        runCatching{
            context.startForegroundService(
                Intent(context,SyncForegroundService::class.java)
                    .setAction(SyncForegroundService.ACTION_RECOVER).apply{
                        if(generation!=null)putExtra(SyncForegroundService.EXTRA_RESUME_GENERATION,generation)
                    })
        }.onFailure{
            Log.w("GalleryRequestLedger","Selected albums kept for later resume",it)
        }
    }
}
