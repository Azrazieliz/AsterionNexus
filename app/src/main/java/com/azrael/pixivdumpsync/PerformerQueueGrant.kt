package com.azrael.pixivdumpsync

import android.content.Context
import com.asterion.videoflow.VideoDb

/**
 * The discovery lane that admitted a transfer is part of its authorization.
 * A watch id is AUTOINCREMENT and a verified source can never be rebound to
 * a different profile. Do not key by spelling, hostname, or a hash prefix.
 * Explicitly requesting the video separately goes through VideoDb's existing
 * user takeover; the user can always rescue a legacy, unbound row that way.
 */
internal object PerformerQueueGrant {
    enum class Lane(val code:Char){ CHECK('c'),LIVE('l'),HISTORY('h') }
    data class Owner(val watch:Long,val lane:Lane)
    private const val PREFIX="performer:"
    internal const val HELD="Creator check paused; resume this source or request the video separately."
    fun origin(id:Long,lane:Lane):String {
        require(id>0)
        return (PREFIX+lane.code+id.toString(36)).also{check(it.length<=24)}
    }
    fun bound(value:String)=value=="performer" || value.startsWith(PREFIX)
    fun owner(value:String):Owner?{
        if(!value.startsWith(PREFIX)||value.length !in (PREFIX.length+2)..24)return null
        val mode=Lane.values().firstOrNull{it.code==value[PREFIX.length]}?:return null
        val id=value.substring(PREFIX.length+1).toLongOrNull(36)?:return null
        return if(id>0&&value==origin(id,mode))Owner(id,mode) else null
    }

    fun allows(watch:NameWatch,owner:Owner):Boolean =
        watch.id==owner.watch && watch.enabled &&
            PerformerIdentity.isProfileUrl(watch.name,watch.source) &&
            !ProviderRetirement.isRetired(watch.source) &&
            when(owner.lane){
                Lane.CHECK->true
                Lane.LIVE->watch.live
                Lane.HISTORY->watch.history
            }

    fun permitted(app:Context,db:NameWatchDb,origin:String):Boolean {
        val owner=owner(origin)?:return false
        val watch=db.row(owner.watch)?:return false
        if(!allows(watch,owner))return false
        return when(owner.lane){
            Lane.HISTORY->SiteControls.backfill(app,watch.source,default=true)
            Lane.LIVE,Lane.CHECK->SiteControls.sync(app,watch.source,default=true)
        }
    }

    /** Run after the owner transaction, never while holding it. Readers
     * also check the actual grant at claim and at progress/publication, so
     * losing this notification cannot silently grant access after a crash. */
    fun reconcile(app:Context,id:Long) {
        VideoDb(app).use{videos->for(mode in Lane.values())videos.reconcilePerformer(origin(id,mode))}
    }
}
