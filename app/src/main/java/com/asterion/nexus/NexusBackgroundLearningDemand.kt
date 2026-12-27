package com.asterion.nexus

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.ServiceInfo
import androidx.work.ForegroundInfo
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.PowerManager
import android.os.SystemClock
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Cooperative preemption of background learning only. The existing worker
 * and native signed journal retain their exact committed boundary. No new
 * edition, learning authority, phone permission or training step is created. */
internal object NexusBackgroundLearningDemand {
    const val INTERACTIVE="Learning yielded to foreground phone use; it resumes automatically when idle."
    const val PRODUCTION="Learning yielded to your Create operation; the retained edition stays available."
    private val installed=AtomicBoolean(false)
    private val resumed=AtomicInteger(0)
    private val away=AtomicLong(0)
    private val creating=AtomicInteger(0)
    private val foregroundForms=AtomicInteger(0)
    private val foregroundLearningForms=AtomicInteger(0)
    private val waking=AtomicBoolean(false)
    private val wakePending=AtomicBoolean(false)
    private val watchers=ConcurrentHashMap.newKeySet<Watch>()
    private val timer=Executors.newSingleThreadScheduledExecutor{r->Thread(r,"nexus-learning-demand").apply{isDaemon=true}}
    fun install(app:Application){
        if(!installed.compareAndSet(false,true))return
        app.registerActivityLifecycleCallbacks(object:Application.ActivityLifecycleCallbacks{
            private fun isCreate(activity:Activity)=activity is NexusIdentificationEvidenceActivity||activity is NexusKnowledgeCreationActivity
            private fun isLearning(activity:Activity)=activity is NexusExecutableLearningActivity
            override fun onActivityResumed(activity:Activity){
                resumed.incrementAndGet()
                if(isCreate(activity)){foregroundForms.incrementAndGet();preemptAsync()}
                if(isLearning(activity)){foregroundLearningForms.incrementAndGet();nudge(app)}
            }
            override fun onActivityPaused(activity:Activity){
                if(isCreate(activity))foregroundForms.updateAndGet{(it-1).coerceAtLeast(0)}
                if(isLearning(activity)&&foregroundLearningForms.updateAndGet{(it-1).coerceAtLeast(0)}==0)away.set(SystemClock.elapsedRealtime())
                if(resumed.updateAndGet{(it-1).coerceAtLeast(0)}==0)away.set(SystemClock.elapsedRealtime())
            }
            override fun onActivityCreated(activity:Activity,state:Bundle?)=Unit
            override fun onActivityStarted(activity:Activity)=Unit
            override fun onActivityStopped(activity:Activity)=Unit
            override fun onActivitySaveInstanceState(activity:Activity,state:Bundle)=Unit
            override fun onActivityDestroyed(activity:Activity)=Unit
        })
        val receiver=object:BroadcastReceiver(){override fun onReceive(context:Context,intent:Intent){
            if(intent.action==Intent.ACTION_SCREEN_OFF)nudge(context.applicationContext)
        }}
        runCatching{
            if(Build.VERSION.SDK_INT>=33)app.registerReceiver(receiver,IntentFilter(Intent.ACTION_SCREEN_OFF),Context.RECEIVER_NOT_EXPORTED)
            else @Suppress("DEPRECATION") app.registerReceiver(receiver,IntentFilter(Intent.ACTION_SCREEN_OFF))
        }
    }
    private fun preemptAsync(){timer.execute{watchers.forEach{it.yieldFor(PRODUCTION)}}}
    private fun canResume(c:Context):Boolean{
        val interactive=c.getSystemService(PowerManager::class.java)?.isInteractive==true
        if(creating.get()>0)return false
        if(!interactive)return true
        return resumed.get()>0&&foregroundLearningForms.get()>0&&foregroundForms.get()==0
    }
    private fun nudge(c:Context){
        if(!canResume(c))return
        wakePending.set(true)
        if(!waking.compareAndSet(false,true))return
        // Coalesce a screen-off and an unwinding worker's detach into one
        // exact wake scan, without blocking the pressure monitor or reviving
        // an owner-paused operation. A new demand during the scan is retained.
        kotlin.concurrent.thread(name="nexus-learning-idle-wake",isDaemon=true){
            try{while(wakePending.getAndSet(false)&&canResume(c))runCatching{NexusNativeAcquisitionJobs.wakeYieldedLearning(c)}}
            finally{waking.set(false);if(wakePending.get()&&canResume(c))nudge(c)}
        }
    }
    fun afterDetached(c:Context,reason:String?){if(reason==INTERACTIVE||reason==PRODUCTION)nudge(c.applicationContext)}
    class Watch internal constructor(private val context:Context,private val signal:CancellationSignal):Closeable{
        private val reason=AtomicReference<String?>(null)
        private val closed=AtomicBoolean(false)
        @Volatile private var future:ScheduledFuture<*>?=null
        @Volatile private var foregroundPromotion:ScheduledFuture<*>?=null
        fun reason():String?=reason.get()
        /** Reserve foreground promotion for a genuinely long update. The
         * existing WorkManager stop signal remains the fallback if Android
         * disallows a foreground service. No OS limit is bypassed. */
        @Synchronized fun promoteIfLong(request:()->Unit){
            if(closed.get()||signal.isCanceled||foregroundPromotion!=null)return
            val delay=NexusBackgroundLearningPolicy.promotionDelayMillis(Build.VERSION.SDK_INT)
            if(delay==0L){runCatching{request()};return}
            val scheduled=timer.schedule(Runnable {
                if(!closed.get()&&!signal.isCanceled)runCatching{request()}
            },delay,TimeUnit.MILLISECONDS)
            foregroundPromotion=scheduled
            if(closed.get()||signal.isCanceled)scheduled.cancel(false)
        }
        internal fun start(){
            watchers.add(this)
            try{check();if(!closed.get()&&!signal.isCanceled)future=timer.scheduleWithFixedDelay({runCatching{check()}},2,2,TimeUnit.SECONDS)}
            catch(error:Exception){close();if(!signal.isCanceled)throw error}
        }
        internal fun check(){
            if(closed.get()||signal.isCanceled)return
            val power=context.getSystemService(PowerManager::class.java)
            if(installed.get()){
                val interactive=power?.isInteractive==true
                val visible=resumed.get()>0
                val demand=creating.get()+if(interactive&&visible)foregroundForms.get() else 0
                val deliberateLearning=visible&&foregroundLearningForms.get()>0
                when(NexusBackgroundLearningPolicy.reason(interactive,deliberateLearning,SystemClock.elapsedRealtime()-away.get(),demand)){
                    NexusBackgroundLearningPolicy.Yield.INTERACTIVE->yieldFor(INTERACTIVE)
                    NexusBackgroundLearningPolicy.Yield.PRODUCTION->yieldFor(PRODUCTION)
                    null->Unit
                }
            }else if(creating.get()>0)yieldFor(PRODUCTION)
            if(!signal.isCanceled)try{NexusPhoneBudget.ready(context,signal)}catch(e:NexusPhoneBudget.NotReady){yieldFor(e.reason.explanation)}
        }
        internal fun yieldFor(message:String){if(!closed.get()&&reason.compareAndSet(null,message))runCatching{signal.cancel()}}
        override fun close(){if(closed.compareAndSet(false,true)){watchers.remove(this);future?.cancel(false);foregroundPromotion?.cancel(false)}}
    }
    /** A single native update may outlast a normal WorkManager activation.
     * Use the existing owner-visible foreground service capability rather
     * than repeatedly cancelling the same expensive indivisible update. */
    fun foreground(c:Context,identity:String,profile:String):ForegroundInfo{
        require(profile in NexusIntegratedExecutables.profiles)
        val channel="nexus-executable-learning"
        requireNotNull(c.getSystemService(NotificationManager::class.java)).createNotificationChannel(
            NotificationChannel(channel,"Executable learning",NotificationManager.IMPORTANCE_LOW))
        val note=Notification.Builder(c,channel).setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle("Asterion Nexus · $profile learning")
            .setContentText("Learning from retained evidence · resumes after interruption")
            .setOngoing(true).setOnlyAlertOnce(true).build()
        val id=(identity.hashCode() and 0x0fffffff).coerceAtLeast(1)
        return ForegroundInfo(id,note,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
    fun observe(c:Context,signal:CancellationSignal):Watch=Watch(c.applicationContext,signal).also{it.start()}
    /** The user is actively setting up Create. A retained form on a sleeping
     * phone is not a running production task and cannot block overnight learning. */
    /** Opening Train deliberately permits background numerical work while
     * the user watches it. Merely browsing Nexus never arms that preference. */
    fun trainingPreference(c:Context):Closeable{
        foregroundLearningForms.incrementAndGet();nudge(c.applicationContext)
        val closed=AtomicBoolean(false)
        return Closeable{if(closed.compareAndSet(false,true)&&foregroundLearningForms.decrementAndGet()==0)away.set(SystemClock.elapsedRealtime())}
    }
    fun productionPreference(c:Context):Closeable{
        foregroundForms.incrementAndGet();preemptAsync()
        val released=AtomicBoolean(false)
        return Closeable{if(released.compareAndSet(false,true)&&foregroundForms.decrementAndGet()==0)nudge(c.applicationContext)}
    }
    fun production(c:Context):Closeable{
        creating.incrementAndGet();preemptAsync()
        val released=AtomicBoolean(false)
        return Closeable{if(released.compareAndSet(false,true)&&creating.decrementAndGet()==0)nudge(c.applicationContext)}
    }
}
