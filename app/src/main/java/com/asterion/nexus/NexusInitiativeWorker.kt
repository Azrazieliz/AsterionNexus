package com.asterion.nexus

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.CancellationSignal
import android.os.PowerManager
import android.os.SystemClock
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.azrael.pixivdumpsync.AppPower
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Each independently durable stream gets its own unique periodic WorkManager
 * activation and its own claim; no central loop dispatches Download agents.
 * Existing owner-paused or canceled objectives remain owned by their producers.
 * Foreground work gets precedence over heavier background autonomous work. */
internal class NexusInitiativeWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext
        val lane=inputData.getString("lane")?:return Result.failure()
        if(lane !in NexusInitiativeContinuation.lanes)return Result.failure()
        val heavy=lane!="evidence"
        val powerTicket=AppPower.ticket(c)
        fun stop()=isStopped||signal.isCanceled
        if(stop()||!AppPower.current(c,powerTicket))return Result.success()
        val power=c.getSystemService(PowerManager::class.java)
        if(heavy&&power?.isInteractive!=false)return Result.success()
        // Observe the durable generation at a modest rate, so even a
        // long native improvement slice receives cancellation on OFF/ON.
        // Tight producer loops need not reopen the power marker per item.
        val powerWatch=Thread({
            try{while(!stop()&&!Thread.currentThread().isInterrupted){
                if(!AppPower.current(c,powerTicket)){signal.cancel();break}
                Thread.sleep(250L)
            }}catch(_:InterruptedException){ }
            catch(_:Exception){signal.cancel()}
        },"nexus-initiative-power-$lane").apply{isDaemon=true;start()}
        var watch:NexusBackgroundLearningDemand.Watch?=null
        try{
            watch=if(heavy)NexusBackgroundLearningDemand.observe(c,signal)else null
            val journal=journal(c)
            val started=SystemClock.elapsedRealtime()
            // End an activation between producer-owned durable boundaries. A
            // system stop is passed into the current slice; time slicing does
            // not intentionally cancel an indivisible operation before commit.
            do{
                if(stop()||!AppPower.current(c,powerTicket))return Result.success()
                if(heavy)NexusPhoneBudget.ready(c,signal)
                val changed=journal.run(lane,::stop){when(lane){
                    "evidence"->NexusPreferenceEvidence.runSlice(c,::stop)
                    "knowledge"->{val intent=runCatching{NexusPersistentIntent.advanceKnowledge(c,signal)}.getOrDefault(false)
                        NexusKnowledgeAutonomy.runSlice(c,::stop)||intent}
                    "creative"->{val intent=runCatching{NexusPersistentIntent.advanceCreative(c,signal)}.getOrDefault(false)
                        NexusOriginalInitiative.advance(c,::stop)||intent}
                    "improvement"->{val observed=runCatching{NexusSpecialistImprovement.advance(c,signal)}.getOrDefault(false)
                        NexusCreatorAutoStudy.advance(c,signal)||observed}
                    else->false
                }}
                if(!changed)return Result.success()
            }while(SystemClock.elapsedRealtime()-started<350_000L)
            return Result.success()
        }catch(e:Exception){
            // Periodic recovery and the next idle event resume after a
            // transient failure; unrelated lane schedules are untouched.
            return if(stop()||e is NexusPhoneBudget.NotReady)Result.success()else Result.retry()
        }catch(_:LinkageError){
            // A missing native specialist must not take down unrelated
            // continuations. Revisit after runtime availability changes.
            return Result.success()
        }finally{powerWatch.interrupt();watch?.close()}
    }
    companion object{
        private val installed=AtomicBoolean(false)
        private fun journal(c:Context)=NexusInitiativeContinuation(File(c.noBackupFilesDir.canonicalFile,"nexus-initiative-continuation"))
        fun inspect(c:Context,lane:String)=journal(c).inspect(lane)
        private fun conditions()=Constraints.Builder().setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true).build()
        fun ensure(c:Context){
            val manager=WorkManager.getInstance(c.applicationContext)
            val failures=mutableListOf<String>()
            for(lane in NexusInitiativeContinuation.lanes){
                try{
                    val work=PeriodicWorkRequestBuilder<NexusInitiativeWorker>(15L,TimeUnit.MINUTES)
                        .setInputData(workDataOf("lane" to lane)).setConstraints(conditions()).build()
                    manager.enqueueUniquePeriodicWork("nexus-initiative-periodic-$lane",ExistingPeriodicWorkPolicy.KEEP,work)
                        .result.get(30,TimeUnit.SECONDS)
                }catch(_:Exception){failures+=lane}
            }
            check(failures.isEmpty()){ "Initiative scheduling deferred for "+failures.joinToString(",") }
        }
        fun wakeAll(c:Context){for(lane in NexusInitiativeContinuation.lanes)runCatching{nudge(c,lane)}}
        fun nudge(c:Context,lane:String){
            require(lane in NexusInitiativeContinuation.lanes)
            if(!AppPower.enabled(c))return
            val work=OneTimeWorkRequestBuilder<NexusInitiativeWorker>().setInputData(workDataOf("lane" to lane))
                .setConstraints(conditions()).build()
            WorkManager.getInstance(c.applicationContext).enqueueUniqueWork("nexus-initiative-wake-$lane",ExistingWorkPolicy.KEEP,work)
        }
        fun install(app:Application){
            if(!installed.compareAndSet(false,true))return
            val wake=object:BroadcastReceiver(){override fun onReceive(c:Context,intent:Intent){
                if(intent.action==Intent.ACTION_SCREEN_OFF)wakeAll(c)
            }}
            runCatching{if(Build.VERSION.SDK_INT>=33)app.registerReceiver(wake,IntentFilter(Intent.ACTION_SCREEN_OFF),Context.RECEIVER_NOT_EXPORTED)
                else @Suppress("DEPRECATION") app.registerReceiver(wake,IntentFilter(Intent.ACTION_SCREEN_OFF))}
            // WorkManager enrollment may wait for its own database. Do not
            // hold the application's existing native recovery or UI launch.
            kotlin.concurrent.thread(name="nexus-initiative-enrollment",isDaemon=true){
                runCatching{NexusObjectiveControlWorker.wake(app)}
                runCatching{ensure(app)}.onFailure{android.util.Log.w("NexusInitiative","Autonomous continuation scheduling deferred")}
            }
        }
    }
}
