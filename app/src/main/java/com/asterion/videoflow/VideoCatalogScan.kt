package com.asterion.videoflow

import android.content.Context
import com.azrael.pixivdumpsync.*

/**
 * One owner of history: SourceIndex's catalogue, visited-page record and
 * cursor commit in one transaction. VideoDb is a revision-checked projection,
 * never authority to skip a page. Older projections may have advanced before
 * saving anything; restarting without canonical evidence re-indexes only
 * metadata, not downloads.
 */
internal object VideoCatalogScan {
    private val areas=setOf("ADULT","HENTAI","VIDEOS","CREATORS")
    private const val UNSUPPORTED="Unsupported or conflicting next page. The current page and earlier history were retained."
    private const val CHANGED="The monitored registration changed. Reopen its controls."
    private val builtin by lazy {
        AlohaSources.all.filter{it.videoDefault}.associateBy{SiteControls.registrationKey(it.url)}
    }

    internal fun registration(watches:List<Watch>,address:String):Watch? =
        watches.singleOrNull{it.address==address}
            ?:watches.singleOrNull{SiteControls.sameRegistration(it.address,address)}

    /** A legacy bare host can refer to a known bundled landing only. Custom
     * registrations require their exact address or its scoped preference ID. */
    internal fun matchesTarget(watch:Watch,target:String):Boolean {
        val key=SiteControls.registrationKey(watch.address)
        if(key.isBlank())return false
        return target==key || SiteControls.sameRegistration(watch.address,target) ||
            builtin[key]?.let{target==SiteControls.key(it.url)}==true
    }

    fun eligible(context:Context,watch:Watch,target:String?):Boolean{
        if(!watch.enabled||!RegistrationMedia.videoWatchAddress(watch.address)||
            (target!=null&&!matchesTarget(watch,target)))return false
        return SiteControls.sync(context,watch.address) ||
            (!watch.backfillComplete&&SiteControls.backfill(context,watch.address))
    }

    /** Bounded keyset rotation. Reaching a page of disabled watches must
     * not hide the next enabled watch, or load the whole table on every scan. */
    fun batch(context:Context,db:VideoDb,target:String?):List<Watch>{
        val prefs=context.getSharedPreferences("asterion_video_scan_rotation",0)
        val start=if(target==null)prefs.getLong("after_id",0L).coerceAtLeast(0L) else 0L
        val chosen=ArrayList<Watch>(6)
        fun pass(from:Long,through:Long){
            var after=from
            while(!Thread.currentThread().isInterrupted && AppPower.enabled(context)){
                val page=db.watchPage(after,64)
                for(watch in page){
                    if(watch.id>through)return
                    after=watch.id
                    if(eligible(context,watch,target))chosen.add(watch)
                    if(chosen.size>=6 || target!=null&&chosen.isNotEmpty())return
                }
                if(page.size<64)return
            }
        }
        pass(start,Long.MAX_VALUE)
        if(start>0L&&chosen.size<6)pass(0L,start)
        if(target==null)prefs.edit().putLong("after_id",chosen.lastOrNull()?.id?:0L).apply()
        return chosen
    }

    fun manual(context:Context,address:String,area:String,stop:()->Boolean){
        require(area in areas && VideoCatalogContinuation.retainable(address) &&
            RegistrationMedia.videoWatchAddress(address)&&!ProviderRetirement.isRetired(address)){
            "Choose the exact registered video page. Private links belong in Add a link."
        }
        val selected=SourceIndexDb(context).use{VideoWatchCommands.registered(it,address)}
        check(selected==null||RegistrationMedia.videoRecipe(selected)&&selected.area==area){CHANGED}
        VideoDb(context).use{db->
            var watch=registration(db.listWatches(),address)
            if(watch==null){
                if(stop()||!AppPower.enabled(context))throw InterruptedException()
                val active=SiteControls.sync(context,address)||SiteControls.backfill(context,address)
                db.addWatch(address,SiteControls.key(address),enabled=active)
                watch=db.watchAt(address)?:error(CHANGED)
            }
            scan(context,db,watch,address,area,manual=true,stop=stop)
        }
    }

    fun scheduled(context:Context,watch:Watch,target:String?){
        if(!eligible(context,watch,target))return
        val defaults=builtin[SiteControls.registrationKey(watch.address)]
        val registered=SourceIndexDb(context).use{db->
            db.exactSource(watch.address)?:defaults?.let{db.exactSource(it.url)}
        }
        if(registered!=null&&!RegistrationMedia.videoRecipe(registered))return
        VideoDb(context).use{db->
            scan(context,db,watch,registered?.url?:watch.address,
                registered?.area?:defaults?.area?.name?:"VIDEOS",manual=false,stop={false})
        }
    }

    private fun scan(context:Context,db:VideoDb,initial:Watch,address:String,area:String,
                     manual:Boolean,stop:()->Boolean)=VideoScanStatus.during(context){
        scanActive(context,db,initial,address,area,manual,stop)
    }

    private fun scanActive(context:Context,db:VideoDb,initial:Watch,address:String,area:String,
                           manual:Boolean,stop:()->Boolean){
        var watch=initial
        var history=false
        fun active():Boolean {
            if(stop()||Thread.currentThread().isInterrupted||!AppPower.enabled(context)||
                ProviderRetirement.isRetired(address)||!RegistrationMedia.videoWatchAddress(address))return false
            return manual || watch.enabled && if(history)SiteControls.backfill(context,address)
                else SiteControls.sync(context,address)
        }
        fun checkpoint(){
            if(!active()||!db.watchCurrent(watch))throw InterruptedException(CHANGED)
        }
        val display=watch.label.takeUnless{it.contains("://")||it.isBlank()}?:SiteControls.key(address)
        SourceIndexDb(context).use{index->
            if(!db.watchCurrent(watch)||stop()||!AppPower.enabled(context))throw InterruptedException(CHANGED)
            check(SiteControls.sameRegistration(address,watch.address)) { CHANGED }
            var registration:IndexedSource?=null
            try{
                require(VideoCatalogContinuation.retainable(address)){
                    "A monitored listing needs a stable public HTTPS address. Use Add a link for a private item."
                }
                val source=index.exactSource(address)?:index.retainVideoWatch(address,display,area,
                    SiteControls.sync(context,address)||SiteControls.backfill(context,address))
                check(source.area==area&&RegistrationMedia.videoRecipe(source)&&
                    (source.enabled||manual)){CHANGED}
                registration=source
                // The generic source scanner has its own native API cursor
                // grammar. Never substitute VideoFlow HTML for such a page.
                val plan=CatalogPass.plan(manual,false,SiteControls.sync(context,address),
                    source.adapter=="native" && SiteControls.backfill(context,address),
                    source.historyComplete,source.cursor)
                check(!manual||source.adapter=="native"){CHANGED}
                fun mirror(state:IndexedSource){
                    watch=db.projectWatch(watch,state.cursor,state.historyComplete,null)
                        ?:throw InterruptedException(CHANGED)
                }
                val artist=address.startsWith("https://watchporn.to/models/")
                fun page(current:String):String?{
                    checkpoint()
                    require(current==address || VideoCatalogContinuation.belongs(address,current)){
                        "A saved video cursor needs review."
                    }
                    val response=if(artist)WebDiscovery.watchPornArtistPage(address,current,context)
                        else WebDiscovery.page(current,address,context)
                    checkpoint()
                    val clock=System.currentTimeMillis()
                    val records=response.hits.mapNotNull{hit->
                        if(RegistrationMedia.pictureResult(hit.url)||!VideoCatalogContinuation.retainable(hit.url) ||
                            FullLengthVideoPolicy.isExplicitPreview(hit.title,hit.url))return@mapNotNull null
                        val preview=hit.preview?.takeIf{VideoCatalogContinuation.retainable(it)}
                        if(!IndexedMediaQuality.isMedia(hit.url,hit.title,preview,source.area) &&
                            (!WebDiscovery.isVideoPage(hit.url) ||
                                IndexedMediaQuality.navigationTitle(hit.title)))return@mapNotNull null
                        IndexedItem(hit.url,hit.title,preview,address,source.area,"video",clock,false)
                    }
                    check(records.isNotEmpty()){
                        "No eligible videos on this page. Check provider access or select a supported listing."
                    }
                    // The older search projection is idempotent. Commit it
                    // before the authoritative cursor, not the other way round.
                    SearchResultsDb(context).use{results->
                        results.save("WATCH:"+display,records.map{
                            RankedHit(it.title,it.url,display,thumbnail=it.preview)
                        })
                    }
                    checkpoint()
                    val repeated=response.next?.let{index.visitedListing(address,it)}==true
                    val blocked=response.continuationBlocked||repeated
                    val step=if(history)
                        SourceIndexDb.AdaptiveHistoryStep(source.historyEpoch,current,response.next.takeUnless{blocked},
                            explicitEnd=response.explicitEnd&&!blocked)
                        else null
                    if(!index.commitListingPage(source,records,step,manual,blocked=history&&blocked){
                        active()&&db.watchCurrent(watch)
                    })throw InterruptedException(CHANGED)
                    if(history&&blocked)error(UNSUPPORTED)
                    val committed=index.exactSource(address)?:throw InterruptedException(CHANGED)
                    if(committed.historyEpoch!=source.historyEpoch||committed.adapter!=source.adapter)
                        throw InterruptedException(CHANGED)
                    registration=committed
                    mirror(committed)
                    return response.next
                }
                if(plan.head)page(address)
                if(plan.history){
                    history=true
                    var cursor=source.cursor?:address
                    repeat(if(manual)8 else 5){
                        cursor=page(cursor)?:return
                    }
                }else if(!plan.head)mirror(source)
            }catch(failure:Exception){
                if(VideoErrorDetail.workerInterrupted(failure)||Thread.currentThread().isInterrupted||
                    stop()||!AppPower.enabled(context)||!db.watchCurrent(watch))throw failure
                val message=VideoErrorDetail.summary(failure)
                val state=registration
                if(state!=null && state.adapter=="native")index.videoPageFailure(state,message)
                db.projectWatch(watch,if(state==null)watch.cursor else state.cursor,
                    state?.historyComplete?:watch.backfillComplete,message)
                if(manual)throw IllegalStateException(message)
            }
        }
    }
}
