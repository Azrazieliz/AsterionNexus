package com.azrael.pixivdumpsync

import android.content.Context
import android.content.Intent

/** Retain the exact selected history request before Android service admission. */
internal object PixivForegroundAdmission {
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
