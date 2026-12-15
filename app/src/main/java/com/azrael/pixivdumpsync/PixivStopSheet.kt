package com.azrael.pixivdumpsync

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.widget.Toast

/** A service-level Stop has a broader effect than pausing the displayed
 * artwork. Make the scope explicit, and never target a replacement run. */
internal object PixivStopSheet{
    fun show(activity:Activity,address:String,upload:Boolean){
        if(activity.isFinishing||activity.isDestroyed)return
        fun stillVisible():Boolean{
            val (shown,current)=SyncControl.noticeFor(SessionStore.verifiedAccount(activity),includeCloud=upload)
            return current==address&&(shown.mode==SyncMode.CLOUD)==upload
        }
        fun changed(){Toast.makeText(activity,"The run changed. Check the current sync.",Toast.LENGTH_LONG).show()}
        if(!stillVisible()){changed();return}
        AlertDialog.Builder(activity)
            .setTitle(if(upload)"Stop this upload pass?" else "Stop this Pixiv sync?")
            .setMessage(if(upload)"Stop the active TeraBox upload pass. Saved files and waiting requests are kept. No Pixiv history requests will be cancelled."
                else "Stop this run and cancel queued Pixiv backfills for this account. Artwork already saved is kept.")
            .setNegativeButton("Keep running",null)
            .setPositiveButton("Stop"){_,_->
                if(!stillVisible())changed()
                else runCatching{activity.startService(Intent(activity,SyncForegroundService::class.java)
                    .setAction(SyncForegroundService.ACTION_STOP).setData(Uri.parse(address)))}
                    .onFailure{Toast.makeText(activity,"Could not reach this sync. Try again.",Toast.LENGTH_LONG).show()}
            }.show()
    }
}
