package com.asterion.nexus

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.util.UUID

/** This route only opens the existing private board. It never creates or retries a job. */
internal object NexusDownloadNotice {
    const val ACTION_OPEN="com.asterion.nexus.OPEN_DOWNLOADS"
    private const val JOB="directDownload"
    // Intent extras do not distinguish PendingIntents. Keep aggregate records,
    // the receiving board and per-job taps distinct without any provider data.
    private const val HISTORY="nexus-download:history"
    fun opensHistory(intent:Intent?):Boolean =
        intent?.action==ACTION_OPEN && intent.dataString==HISTORY
    fun selectedJob(intent:Intent?):String?{
        if(intent?.action!=ACTION_OPEN)return null
        val value=intent.getStringExtra(JOB)?:return null
        return runCatching { UUID.fromString(value).toString() }.getOrNull()?.takeIf{
            it==value && intent.dataString=="nexus-download:"+it
        }
    }
    fun selectedSource(intent:Intent?):NexusNoticeSource? =
        if(intent?.action==ACTION_OPEN)NexusNoticeSource.forAddress(intent.dataString)else null

    private fun board(context:Context)=Intent(context,NexusPremiumHomeActivity::class.java).setAction(ACTION_OPEN)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    private fun pending(context:Context,intent:Intent)=PendingIntent.getActivity(context,0,intent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun sourceIntent(context:Context,group:NexusNoticeSource)=
        board(context).setData(Uri.parse(group.address))

    fun source(context:Context,group:NexusNoticeSource):PendingIntent =
        pending(context,sourceIntent(context,group))

    /** Explicit in-app navigation, not a notification trampolining a second Activity. */
    fun show(context:Context,group:NexusNoticeSource){
        context.startActivity(sourceIntent(context,group))
    }

    fun open(context:Context,id:UUID?=null,history:Boolean=false):PendingIntent{
        val intent=board(context)
        if(id!=null)intent.setData(Uri.parse("nexus-download:"+id)).putExtra(JOB,id.toString())
        else if(history)intent.setData(Uri.parse(HISTORY))
        return pending(context,intent)
    }
}
