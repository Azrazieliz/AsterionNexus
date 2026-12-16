package com.asterion.videoflow

import android.content.Context
import com.azrael.pixivdumpsync.*

/** Keep the existing donor watch and the exact site grant in agreement.
 * All operations run off the UI thread. Monitoring indexes video cards;
 * downloading an original still requires its distinct selection. */
internal object VideoWatchCommands {
    private val defaults by lazy{AlohaSources.all.filter{it.videoDefault}.associateBy{SiteControls.registrationKey(it.url)}}

    internal fun listing(address:String):Boolean=
        VideoCatalogContinuation.retainable(address)&&!ProviderRetirement.isRetired(address)&&
            RegistrationMedia.videoWatchAddress(address)&&AdultGalleryActions.automaticCatalogAllowed(address)&&
            !WebDiscovery.isVideoPage(address)&&
            !address.substringBefore('?').lowercase().matches(Regex(""".*\.(?:mp4|webm|mov|m4v|mkv|m3u8|mpd)$"""))

    internal fun registered(db:SourceIndexDb,url:String):IndexedSource? =
        db.exactSource(url)?:defaults[SiteControls.registrationKey(url)]?.let{db.exactSource(it.url)}

    private fun retain(app:Context,url:String,label:String):IndexedSource {
        require(listing(url)){"Choose a stable HTTPS listing. Use Add a link for a single video."}
        val builtin=defaults[SiteControls.registrationKey(url)]
        return SourceIndexDb(app).use{db->
            val matches=db.matchingRegistrations(url)
            check(matches.size<=1){AdaptiveProviderActions.AMBIGUOUS_REGISTRATION}
            val source=matches.singleOrNull()?:registered(db,url)
                ?:db.retainVideoWatch(url,label,builtin?.area?.name?:"VIDEOS",false)
            check(RegistrationMedia.videoRecipe(source)){
                "Use the existing source's module controls"
            }
            source
        }
    }

    /** Ordinary Save never enables an existing, paused watch. Only the
     * explicit Monitor/Follow command grants live checks. */
    @Synchronized fun save(context:Context,db:VideoDb,address:String,label:String,monitor:Boolean):Watch {
        val app=context.applicationContext
        val source=retain(app,address,label)
        val watch=db.watchAt(source.url)?:db.watchAt(address)?:run{
            db.addWatch(source.url,label,enabled=false)
            checkNotNull(db.watchAt(source.url)){"The selected page could not be saved"}
        }
        if(!monitor)return watch
        check(update(app,db,watch,live=true)){"The selected source changed. Reopen it and retry."}
        return checkNotNull(db.watchAt(watch.address))
    }

    @Synchronized fun update(context:Context,db:VideoDb,expected:Watch,live:Boolean?=null,
                             history:Boolean?=null,remove:Boolean=false):Boolean{
        val app=context.applicationContext
        val address=expected.address
        if(!db.watchCurrent(expected))return false
        if(!remove&&(live==true||history==true))retain(app,address,expected.label)
        val exact=SiteControls.registrationKey(address).isNotBlank()
        if(!db.changeWatch(expected){id->
            if(remove){
                if(exact)SiteControls.recurring(app,address,false,false)
                removeWatch(id)
            }else{
                val enabled=SiteControls.recurring(app,address,live,history)
                reviseGrant(id,enabled)
            }
        })return false
        if(remove)SiteRunControl.stop(app,address)
        if(exact)check(SiteControls.applyToEngines(app,address)){
            "Source setting retained. Reopen the source to reconcile its status."
        }
        DownloadStateSignals.catalogChanged(app)
        return true
    }

    /** No reset and no blanket scan. A separate persisted manual command
     * works even while automatic live/history checks are paused. */
    @Synchronized fun backfill(context:Context,db:VideoDb,expected:Watch):Boolean{
        val app=context.applicationContext
        if(!db.watchCurrent(expected)||!AppPower.enabled(app))return false
        val source=retain(app,expected.address,expected.label)
        if(!db.watchCurrent(expected))return false
        return SiteRunControl.start(app,source.url,source.area)
    }

    fun active(context:Context,watch:Watch)=watch.enabled&&
        (SiteControls.sync(context,watch.address)||SiteControls.backfill(context,watch.address))
}
