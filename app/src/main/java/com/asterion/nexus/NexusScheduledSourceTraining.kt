package com.asterion.nexus

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/** E03/E06 share their actual ordinary source continuation, not a second
 * optimizer or synthetic curriculum. The periodic worker merely admits a
 * changed frozen Library capture; exact retained native work owns learning. */
internal object NexusScheduledSourceTraining{
    private fun prefs(c:Context)=c.getSharedPreferences("nexus-scheduled-source-learning",Context.MODE_PRIVATE)
    private fun key(profile:String,account:String)= "$profile:$account"
    private fun work(profile:String,account:String)="nexus-source-overnight-${key(profile,account)}"
    private fun source(c:Context,account:String)=NexusLibraryNativeTraining.exactSource(account,
        NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))
    fun enabled(c:Context,profile:String,account:String)=prefs(c).getBoolean(key(profile,account),false)
    @Synchronized fun adoptApprovedDefault(c:Context,profile:String,account:String):Boolean{
        require(profile in setOf("E03","E06"));val exact=source(c,account)?:return false
        val settings=prefs(c);val key=key(profile,account)
        if(exact.account!=account||!NexusSourceScheduleDefault.eligible(settings.contains(key)){NexusArtworkTrainingSetup.hasStandingSourceConsent(c,account,profile)})return false
        check(settings.edit().putBoolean(key,true).commit());schedule(c,profile,account);return true
    }
    @Synchronized fun set(c:Context,profile:String,account:String,on:Boolean){
        require(profile in setOf("E03","E06"))
        if(!on){
            check(prefs(c).edit().putBoolean(key(profile,account),false).commit())
            WorkManager.getInstance(c).cancelUniqueWork(work(profile,account))
            return
        }
        val exact=checkNotNull(source(c,account)){"Connect the original Library first"}
        require(exact.account==account)
        // Explicit UI enable has the same narrow authority as manual Train.
        NexusArtworkTrainingSetup.request(c,account,profile)
        check(prefs(c).edit().putBoolean(key(profile,account),true).remove("settled:${key(profile,account)}").commit())
        schedule(c,profile,account)
    }
    private fun schedule(c:Context,profile:String,account:String){
        val request=PeriodicWorkRequestBuilder<NexusScheduledSourceTrainingWorker>(15,TimeUnit.MINUTES)
            .setInputData(workDataOf("profile" to profile,"account" to account))
            .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresDeviceIdle(true)
                .setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
                .setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(c).enqueueUniquePeriodicWork(work(profile,account),ExistingPeriodicWorkPolicy.UPDATE,request)
            .result.get(30,TimeUnit.SECONDS)
    }
    @Synchronized fun recover(c:Context,profile:String,account:String){
        if(!enabled(c,profile,account)||source(c,account)==null||
            !NexusArtworkTrainingSetup.hasStandingSourceConsent(c,account,profile))return
        schedule(c,profile,account)
    }
    // A changed capture, not a timer, opens a new course. Active work is
    // owned by its unique existing WorkManager id and can resume after death.
    internal fun shouldAdmit(previous:String?,capture:String?,pending:Boolean):Boolean=
        capture!=null&&(previous!=capture||pending)
    @Synchronized fun advance(c:Context,profile:String,account:String){
        require(profile in setOf("E03","E06"))
        if(!enabled(c,profile,account))return
        val exact=source(c,account)?:return
        if(!NexusArtworkTrainingSetup.hasStandingSourceConsent(c,account,profile))return
        val observed=NexusNativePreparation.review(c,exact).observation?:return
        val capture=observed.capture?.let{NexusLibraryPreparedTraining.capture(exact,observed).capturePin}?:return
        val marker="settled:${key(profile,account)}"
        val pending=if(profile=="E03")NexusGeometryTrainingContinuation.status(c,account)?.let{it.pending&&!it.local}==true
            else NexusVoiceTraining.status(c,account)?.pending==true
        val epoch=exact.connectionEpoch.toString()
        val revision="$epoch:$capture"
        if(!shouldAdmit(prefs(c).getString(marker,null),revision,pending))return
        if(profile=="E03")NexusGeometryTrainingContinuation.begin(c,account,true,epoch,revision)
        else NexusVoiceTraining.begin(c,account,true,epoch,revision)
    }
    /** A failed or merely queued worker cannot mark a capture settled. Even
     * an accepted native course is only a handoff, not demonstrated competence. */
    @Synchronized fun finish(c:Context,profile:String,account:String,revision:String){
        if(!enabled(c,profile,account))return
        val exact=source(c,account)?:return
        val observed=NexusNativePreparation.review(c,exact).observation?:return
        if(observed.capture==null)return
        val current="${exact.connectionEpoch}:${NexusLibraryPreparedTraining.capture(exact,observed).capturePin}"
        if(current==revision)check(prefs(c).edit().putString("settled:${key(profile,account)}",revision).commit())
    }
}
class NexusScheduledSourceTrainingWorker(c:Context,p:WorkerParameters):Worker(c,p){
    override fun doWork():Result{
        val profile=inputData.getString("profile")?:return Result.failure()
        val account=inputData.getString("account")?:return Result.failure()
        if(profile !in setOf("E03","E06"))return Result.failure()
        return try{
            NexusScheduledSourceTraining.advance(applicationContext,profile,account)
            Result.success()
        }catch(e:Exception){
            android.util.Log.w("NexusSourceTraining","Exact scheduled source unavailable; will retry",e)
            Result.retry()
        }
    }
}
