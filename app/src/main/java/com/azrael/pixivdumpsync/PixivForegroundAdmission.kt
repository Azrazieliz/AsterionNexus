package com.azrael.pixivdumpsync

import android.content.Context
import android.content.Intent

/** Retain the exact selected history request before Android service admission. */
internal object PixivForegroundAdmission {
    /** Resume only the displayed account's saved requests. First retain the
     * decision so that a busy worker or Android start denial cannot lose it. */
    fun resumeRetained(context:Context,owner:String){
        check(AppPower.enabled(context)){"Resume downloads first"}
        check(SessionStore.verifiedAccount(context)==owner){"Reconnect the original Pixiv account first"}
        check(PixivBackfillRequests.recover(context,owner)>0){"No retained Pixiv backfills are waiting"}
        check(SessionStore.verifiedAccount(context)==owner){"Pixiv backfills retained for the original account"}
        val wake=Intent(context,SyncForegroundService::class.java)
            .setAction(SyncForegroundService.ACTION_RECOVER_BACKFILLS)
            .putExtra(SyncForegroundService.EXTRA_PIXIV_ACCOUNT,owner)
        try{
            checkNotNull(context.startForegroundService(wake)){"Pixiv service unavailable"}
        }catch(failure:RuntimeException){
            if(!Scheduler.requestManual(context,force=true,expectedOwner=owner))
                throw IllegalStateException("Pixiv backfills retained; resume to retry",failure)
        }
    }

    fun launch(context:Context,intent:Intent,owner:String?){
        val mode=SyncMode.valueOf(requireNotNull(intent.getStringExtra(SyncForegroundService.EXTRA_MODE)))
        if(mode!=SyncMode.CLOUD){
            check(owner!=null&&SessionStore.verifiedAccount(context)==owner){"Pixiv account changed; refresh the account panel"}
            intent.putExtra(SyncForegroundService.EXTRA_PIXIV_ACCOUNT,owner)
        }
        val retained=if(mode==SyncMode.BACKFILL){
            PixivBackfillRequests.enqueue(context,requireNotNull(owner),
                intent.getStringExtra(SyncForegroundService.EXTRA_TARGET_ARTIST_ID),
                intent.getBooleanExtra(SyncForegroundService.EXTRA_SELECTED_ONLY,false),retry=true)
                .also{intent.putExtra(SyncForegroundService.EXTRA_BACKFILL_REQUEST,it.id)}
        }else null
        try{
            checkNotNull(context.startForegroundService(intent)){"Pixiv service unavailable"}
        }catch(failure:RuntimeException){
            if(retained==null)throw failure
            if(!Scheduler.requestManual(context))throw IllegalStateException("Pixiv request retained; resume to retry",failure)
        }
    }
}
