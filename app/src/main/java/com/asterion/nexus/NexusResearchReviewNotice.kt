package com.asterion.nexus

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONObject

/** Notify only after observing the actual signed research review frontier.
 * Historical receipts never establish current owner decisions or admission. */
internal object NexusResearchReviewNotice {
    const val ACTION_OPEN_REVIEW="com.asterion.nexus.OPEN_RESEARCH_REVIEW"
    private const val CHANNEL="nexus-native-research-review"
    private const val NOTIFICATION=23042
    internal fun ready(job:JSONObject)=job.optString("kind")=="research"&&job.optString("state")=="boundary"&&
        job.optJSONObject("receipt")?.let{it.optString("protocol")=="asterion.native-research/1"&&it.optBoolean("reviewReady")}==true
    @Synchronized fun changed(c:Context){
        val manager=c.getSystemService(NotificationManager::class.java)?:return
        if(Build.VERSION.SDK_INT>=33&&c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)return
        if(!manager.areNotificationsEnabled())return
        val rows=NexusNativeAcquisitionJobs.records(c).filter(::ready)
        if(rows.isEmpty()){manager.cancel(NOTIFICATION);return}
        val pin=NexusCorpusProtocol.digest(rows.map{it.getString("id")+":"+it.getJSONObject("receipt").getLong("sequence")}.sorted().joinToString("\n"))
        val prefs=c.getSharedPreferences("nexus-research-review-notifications",Context.MODE_PRIVATE)
        if(prefs.getString("lastNotified",null)==pin)return
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"Series and Character review",NotificationManager.IMPORTANCE_DEFAULT)
            .apply{description="Actual native research review frontiers";lockscreenVisibility=Notification.VISIBILITY_PRIVATE})
        if(manager.getNotificationChannel(CHANNEL)?.importance==NotificationManager.IMPORTANCE_NONE)return
        val intent=Intent(c,NexusPremiumHomeActivity::class.java).setAction(ACTION_OPEN_REVIEW)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pending=PendingIntent.getActivity(c,NOTIFICATION,intent,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.notify(NOTIFICATION,Notification.Builder(c,CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_info_details).setContentTitle("Series and Character research ready for review")
            .setContentText("Open Organising → Review → Series and Character review → Retained research jobs.")
            .setContentIntent(pending).setAutoCancel(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE).build())
        prefs.edit().putString("lastNotified",pin).apply()
    }
    fun dismiss(c:Context){c.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION)}
}
