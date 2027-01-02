package com.asterion.nexus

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
        // Accounting/evidence and explicit intents can proceed without
        // charging. Only actual autonomous construction, discovery and
        // numerical improvement are intensive. Gallery assessment already
        // yields to foreground use; deletion receipt reconciliation does not.
        val intensive=lane in setOf("knowledge","creative","improvement")
        val autonomous=intensive&&NexusInitiativePower.intensiveReady(c)
        val quiet=lane=="gallery-assessment"
        val heavy=autonomous||quiet
        val slot=inputData.getInt("continuation_slot",-1)
        val powerTicket=AppPower.ticket(c)
        fun stop()=isStopped||signal.isCanceled
        if(stop()||!AppPower.current(c,powerTicket))return Result.success()
        val power=c.getSystemService(PowerManager::class.java)
        if(quiet&&power?.isInteractive!=false)return Result.success()
        // Observe the durable generation at a modest rate, so even a
        // long native improvement slice receives cancellation on OFF/ON.
        // Tight producer loops need not reopen the power marker per item.
        val powerWatch=Thread({
            try{while(!stop()&&!Thread.currentThread().isInterrupted){
                if(!AppPower.current(c,powerTicket)||autonomous&&!NexusInitiativePower.intensiveReady(c)){signal.cancel();break}
                Thread.sleep(250L)
            }}catch(_:InterruptedException){ }
            catch(_:Exception){signal.cancel()}
        },"nexus-initiative-power-$lane").apply{isDaemon=true;start()}
        var watch:NexusBackgroundLearningDemand.Watch?=null
        try{
            watch=if(heavy)NexusBackgroundLearningDemand.observe(c,signal)else null
            // For a genuinely long indivisible native slice on the target
            // Android version, use the already-declared WorkManager dataSync
            // foreground path. The OS is still authoritative; a denied
            // promotion leaves the existing durable producer and stop signal.
            if(heavy&&Build.VERSION.SDK_INT>=35)watch?.promoteIfLong{
                if(!stop()&&AppPower.current(c,powerTicket))setForegroundAsync(foreground(c,lane))
            }
            if(lane=="knowledge")independent(signal){
                NexusMethodologyCharacterReplay.recover(c,signal)
                NexusMethodologyCharacterRetention.recover(c,signal)
                false
            }
            val journal=journal(c)
            val started=SystemClock.elapsedRealtime()
            if(lane=="improvement"&&autonomous){
                // Re-arm the independently scoped E08 curricula once per
                // idle activation. They preserve their durable frontiers.
                independent(signal){NexusInitialEditionPreparation.advance(c,signal)}
                independent(signal){NexusE08VisualTraining.automatic(c,signal);false}
                independent(signal){NexusE08LibraryTraining.automatic(c,signal);false}
            }
            // End an activation between producer-owned durable boundaries. A
            // system stop is passed into the current slice; time slicing does
            // not intentionally cancel an indivisible operation before commit.
            do{
                if(stop()||!AppPower.current(c,powerTicket))return Result.success()
                if(heavy)NexusPhoneBudget.ready(c,signal)
                val changed=journal.run(lane,::stop){when(lane){
                    "evidence"->{
                        // Recover the local semantic search accelerator even
                        // when Control or the external Internet is unavailable.
                        // A bounded SQLite page is independent of every
                        // Download network claim and the owner's ratings.
                        val indexed=independent(signal){NexusDownloadV11Store(c).use{it.repairMediaAliasIndex()}}
                        NexusPreferenceEvidence.runSlice(c,::stop)||indexed
                    }
                    "gallery-assessment"->NexusUniversalGalleryAssessment.advance(c,signal,::stop)
                    "rating-removal"->NexusAutomaticRatingDeletion.advance(c,signal,::stop)
                    "knowledge"->{val intent=independent(signal){NexusPersistentIntent.advanceKnowledge(c,signal)}
                        (autonomous&&independent(signal){NexusKnowledgeAutonomy.runSlice(c,::stop)})||intent}
                    "creative"->{val intent=independent(signal){NexusPersistentIntent.advanceCreative(c,signal,allowInferred=autonomous)}
                        // The producer itself continues explicit owner work
                        // and gates autonomous construction independently.
                        independent(signal){NexusOriginalInitiative.advance(c,::stop)}||intent}
                    "improvement"->{val objective=independent(signal){NexusPersistentIntent.advanceAuxiliary(c,signal)}
                        val observed=independent(signal){NexusSpecialistImprovement.advance(c,signal,allowIntervention=autonomous)}
                        (autonomous&&independent(signal){NexusCreatorAutoStudy.advance(c,signal)})||observed||objective}
                    else->false
                }}
                if(!changed)return Result.success()
            }while(SystemClock.elapsedRealtime()-started<350_000L)
            // A producer that was still making actual committed progress
            // does not wait for the platform's next fifteen-minute periodic
            // wake merely because the current safe operating window ended.
            // Two alternating unique slots avoid an unbounded WorkManager
            // successor chain and never replace/cancel the active operation.
            if(!stop()&&AppPower.current(c,powerTicket)&&(!heavy||power?.isInteractive==false)){
                enqueue(c,lane,nextSlot(slot)).result.get(30,TimeUnit.SECONDS)
            }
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
        private inline fun independent(signal:CancellationSignal,action:()->Boolean):Boolean=try{action()}
            catch(e:android.os.OperationCanceledException){throw e}
            catch(e:Exception){signal.throwIfCanceled();false}
            catch(e:LinkageError){signal.throwIfCanceled();false}
        private fun journal(c:Context)=NexusInitiativeContinuation(File(c.noBackupFilesDir.canonicalFile,"nexus-initiative-continuation"))
        fun inspect(c:Context,lane:String)=journal(c).inspect(lane)
        private fun conditions(lane:String)=Constraints.Builder().setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true).apply{if(lane=="rating-removal"||lane=="gallery-assessment")setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)}.build()
        fun ensure(c:Context){
            val manager=WorkManager.getInstance(c.applicationContext)
            val failures=mutableListOf<String>()
            for(lane in NexusInitiativeContinuation.lanes){
                try{
                    val work=PeriodicWorkRequestBuilder<NexusInitiativeWorker>(15L,TimeUnit.MINUTES)
                        .setInputData(workDataOf("lane" to lane)).setConstraints(conditions(lane)).build()
                    manager.enqueueUniquePeriodicWork("nexus-initiative-periodic-$lane",ExistingPeriodicWorkPolicy.KEEP,work)
                        .result.get(30,TimeUnit.SECONDS)
                }catch(_:Exception){failures+=lane}
            }
            check(failures.isEmpty()){ "Initiative scheduling deferred for "+failures.joinToString(",") }
        }
        fun wakeAll(c:Context){for(lane in NexusInitiativeContinuation.lanes)runCatching{nudge(c,lane)}}
        internal fun nextSlot(current:Int)=if(current==1)0 else 1
        private fun enqueue(c:Context,lane:String,slot:Int):androidx.work.Operation{
            require(slot in 0..1&&lane in NexusInitiativeContinuation.lanes)
            val work=OneTimeWorkRequestBuilder<NexusInitiativeWorker>()
                .setInputData(workDataOf("lane" to lane,"continuation_slot" to slot))
                .setConstraints(conditions(lane)).build()
            val name=if(slot==0)"nexus-initiative-wake-$lane"else "nexus-initiative-continuation-$lane"
            return WorkManager.getInstance(c.applicationContext).enqueueUniqueWork(name,ExistingWorkPolicy.KEEP,work)
        }
        fun nudge(c:Context,lane:String){
            require(lane in NexusInitiativeContinuation.lanes)
            if(!AppPower.enabled(c))return
            enqueue(c,lane,0)
        }
        private fun foreground(c:Context,lane:String):ForegroundInfo{
            val channel="nexus-autonomous-operation"
            requireNotNull(c.getSystemService(NotificationManager::class.java)).createNotificationChannel(
                NotificationChannel(channel,"Autonomous Nexus operation",NotificationManager.IMPORTANCE_LOW))
            val name=when(lane){"knowledge"->"Knowledge";"creative"->"Creative projects";"improvement"->"Learning and improvement";"rating-removal"->"Low-rating automation";"gallery-assessment"->"Gallery assessment";else->"Evidence"}
            val notification=Notification.Builder(c,channel).setSmallIcon(android.R.drawable.ic_menu_manage)
                .setContentTitle("Asterion Nexus · $name")
                .setContentText("Continuing verified work; yields to phone use")
                .setOngoing(true).setOnlyAlertOnce(true).build()
            return ForegroundInfo(if(lane=="gallery-assessment")907516 else 907510+NexusInitiativeContinuation.lanes.filterNot{it=="gallery-assessment"}.sorted().indexOf(lane),notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        }
        fun install(app:Application){
            if(!installed.compareAndSet(false,true))return
            val wake=object:BroadcastReceiver(){override fun onReceive(c:Context,intent:Intent){
                if(intent.action==Intent.ACTION_SCREEN_OFF||intent.action==Intent.ACTION_POWER_CONNECTED)wakeAll(c)
            }}
            val filter=IntentFilter(Intent.ACTION_SCREEN_OFF).apply{addAction(Intent.ACTION_POWER_CONNECTED)}
            runCatching{if(Build.VERSION.SDK_INT>=33)app.registerReceiver(wake,filter,Context.RECEIVER_NOT_EXPORTED)
                else @Suppress("DEPRECATION") app.registerReceiver(wake,filter)}
            // WorkManager enrollment may wait for its own database. Do not
            // hold the application's existing native recovery or UI launch.
            kotlin.concurrent.thread(name="nexus-initiative-enrollment",isDaemon=true){
                runCatching{NexusObjectiveControlWorker.wake(app)}
                runCatching{ensure(app)}.onFailure{android.util.Log.w("NexusInitiative","Autonomous continuation scheduling deferred")}
            }
        }
    }
}
