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
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.File

/** Navigation to actual retained native evidence. It never grants access,
 * assigns a label, evaluates a prediction or declares a reference accepted. */
internal object NexusReferenceInbox {
    const val ACTION_OPEN_REVIEW="com.asterion.nexus.OPEN_REFERENCE_INBOX"
    private const val CHANNEL="nexus-native-reference-review"
    private const val NOTIFICATION=23041
    private const val MAX=16*1024*1024
    private val P=NexusCorpusProtocol
    data class Row(val digest:String,val label:String,val modified:Long)
    private fun files(c:Context)=NexusNativeReference.retainedMaterial(c)
        .sortedByDescending{it.lastModified()}.distinctBy{it.name}
    fun count(c:Context)=files(c).size
    internal fun describe(value:JSONObject):String{
        require(value.keys().asSequence().toSet()==setOf("sourcePair","reviewMasks","predictionScoresSupplied")&&
            value.get("predictionScoresSupplied")==false)
        val pair=value.getJSONObject("sourcePair")
        fun side(name:String):String{
            val row=pair.getJSONObject(name)
            val sha=row.getString("sha256");require(P.sha.matches(sha))
            val region=row.getLong("region");require(region>=0)
            require(P.sha.matches(row.getString("maskDigest")))
            return sha.take(12)+" · region "+region
        }
        require(pair.getJSONObject("left").getString("sha256")!=pair.getJSONObject("right").getString("sha256"))
        return side("left")+" / "+side("right")
    }
    fun readFile(file:File,signal:CancellationSignal):JSONObject{
        val value=JSONObject(file.inputStream().use{input->
            val out=java.io.ByteArrayOutputStream();val block=ByteArray(8192)
            while(true){signal.throwIfCanceled();val n=input.read(block);if(n<0)break
                require(n>0&&n<=MAX-out.size());out.write(block,0,n)}
            out.toByteArray().toString(Charsets.UTF_8)
        })
        require(P.digest(value)==file.name.removeSuffix(".json")){"Retained reference identity changed"}
        describe(value);signal.throwIfCanceled()
        return value
    }
    fun read(c:Context,digest:String,signal:CancellationSignal):JSONObject{
        require(P.sha.matches(digest))
        val file=files(c).firstOrNull{it.name=="$digest.json"}?:error("Exact retained reference unavailable")
        return readFile(file,signal)
    }
    // Read one bounded record at a time; the UI retains only brief identifiers.
    fun rows(c:Context,signal:CancellationSignal):List<Row> = files(c).mapNotNull{file->
        signal.throwIfCanceled()
        try{
            val value=readFile(file,signal)
            Row(file.name.removeSuffix(".json"),describe(value),file.lastModified())
        }catch(e:android.os.OperationCanceledException){throw e}
        catch(e:Exception){signal.throwIfCanceled();null}
    }
    internal fun notificationIdentity(digests:List<String>):String=
        P.digest(digests.distinct().sorted().joinToString("\n"))
    @Synchronized fun changed(c:Context){
        val manager=c.getSystemService(NotificationManager::class.java)?:return
        if(Build.VERSION.SDK_INT>=33&&c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)return
        if(!manager.areNotificationsEnabled())return
        val ids=files(c).map{it.name.removeSuffix(".json")}
        if(ids.isEmpty()){manager.cancel(NOTIFICATION);return}
        val pin=notificationIdentity(ids)
        val prefs=c.getSharedPreferences("nexus-reference-inbox-notifications",Context.MODE_PRIVATE)
        if(prefs.getString("lastNotified",null)==pin)return
        manager.createNotificationChannel(NotificationChannel(CHANNEL,"Native reference review",NotificationManager.IMPORTANCE_DEFAULT)
            .apply{description="New retained score-free original-pair evidence";lockscreenVisibility=Notification.VISIBILITY_PRIVATE})
        if(manager.getNotificationChannel(CHANNEL)?.importance==NotificationManager.IMPORTANCE_NONE)return
        val intent=Intent(c,NexusPremiumHomeActivity::class.java).setAction(ACTION_OPEN_REVIEW)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val open=PendingIntent.getActivity(c,NOTIFICATION,intent,PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.notify(NOTIFICATION,Notification.Builder(c,CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentTitle("Native reference evidence available")
            .setContentText("Open Organising → Review to inspect retained evidence.")
            .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true).build())
        prefs.edit().putString("lastNotified",pin).apply()
    }
    fun dismissNotification(c:Context){c.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION)}
}
