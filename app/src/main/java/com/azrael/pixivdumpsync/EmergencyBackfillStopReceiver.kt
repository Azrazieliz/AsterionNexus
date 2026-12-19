package com.azrael.pixivdumpsync

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlin.concurrent.thread

/**
 * Emergency acquisition STOP, isolated from the main UI process. A notification
 * action must remain functional when a large backfill stalls the app screen.
 * Persists OFF before requesting cancellation in the main process. Does not delete
 * downloads, databases, historical cursors, subscriptions, or other apps.
 */
class EmergencyBackfillStopReceiver:BroadcastReceiver(){
    companion object {
        const val ACTION_STOP_ALL="com.azrael.pixivdumpsync.STOP_ALL_BACKFILL"
        fun action(context:Context):PendingIntent =
            PendingIntent.getBroadcast(context,47191,
                Intent(context,EmergencyBackfillStopReceiver::class.java)
                    .setAction(ACTION_STOP_ALL),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    override fun onReceive(context:Context,intent:Intent?){
        if(intent?.action!=ACTION_STOP_ALL)return
        val result=goAsync()
        val app=context.applicationContext
        thread(name="asterion-emergency-notification-stop"){
            try {
                // The receiver runs in :emergency, so it remains responsive
                // even if the main renderer or download engine is blocked.
                val stopped=AppPower.emergencyOff(app)
                AppPower.stillEmergencyOff(app,stopped){
                    runCatching{BackfillStatusNotification.hide(app)}
                    runCatching{AcquisitionSchedules.cancel(app)}
                    for(service in listOf(
                        com.azrael.galleryflow.SyncForegroundService::class.java,
                        com.asterion.videoflow.TransferService::class.java,
                        com.asterion.videoflow.TransferAgentTwoService::class.java,
                        ChapterArchiveService::class.java,
                        NduUploadService::class.java
                    ))runCatching{app.stopService(Intent(app,service))}
                    // WorkManager and native analysis share the main process.
                    // Wake only the acquisition controls, even during a UI stall.
                    runCatching{app.contentResolver.notifyChange(AcquisitionSchedules.stopUri(app),null,0)}
                }
            }catch(_:Exception){
                android.util.Log.w("AsterionEmergencyStop","Acquisition pause could not be confirmed")
            }finally{result.finish()}
        }
    }
}
