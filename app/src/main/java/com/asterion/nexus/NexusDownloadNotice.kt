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
    fun selectedJob(intent:Intent?):String? =
        intent?.getStringExtra(JOB)?.let { value->
            runCatching { UUID.fromString(value).toString() }.getOrNull()?.takeIf{it==value}
        }

    fun open(context:Context,id:UUID?=null):PendingIntent{
        val intent=Intent(context,NexusPremiumHomeActivity::class.java).setAction(ACTION_OPEN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if(id!=null)intent.setData(Uri.parse("nexus-download:"+id)).putExtra(JOB,id.toString())
        return PendingIntent.getActivity(context,0,intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
