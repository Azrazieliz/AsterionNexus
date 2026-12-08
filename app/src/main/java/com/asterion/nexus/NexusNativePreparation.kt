package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.asterion.runtime.NexusAcquisition
import org.asterion.runtime.NexusCorpusClient
import org.asterion.runtime.NexusCorpusStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Nexus schedules the genuine upstream acquisition preparation, not a
 * parallel classifier or corpus index. Ordinary inherited Library read has
 * no dependency on this owner-initiated evidence preparation. The native
 * store owns discovery/verification/admission frontiers; preferences retain
 * only the immutable request keys and latest visible receipt. */
internal object NexusNativePreparation {
    private const val PREF="nexus_native_preparation_v1"
    private const val KEY="job:"
    private const val MAX_METADATA_BYTES=2L*1024*1024*1024
    private val storeLock=Any()
    private fun prefs(c:Context)=c.getSharedPreferences(PREF,Context.MODE_PRIVATE)
    private fun name(id:String)="nexus-native-preparation:"+id
    private fun write(c:Context,j:JSONObject){
        check(prefs(c).edit().putString(KEY+j.getString("id"),j.toString()).commit()){
            "Native preparation request could not be retained"
        }
    }
    @Synchronized fun records(c:Context):List<JSONObject> =
        prefs(c).all.entries.filter{it.key.startsWith(KEY)}.mapNotNull{(_,value)->
            (value as? String)?.let{runCatching{JSONObject(it)}.getOrNull()}
        }.sortedByDescending{it.optLong("updated")}
    @Synchronized fun read(c:Context,id:String):JSONObject?=
        prefs(c).getString(KEY+id,null)?.let{JSONObject(it)}
    private fun schedule(c:Context,id:String){
        val request=OneTimeWorkRequestBuilder<NexusNativePreparationWorker>()
            .setInputData(workDataOf("id" to id))
            .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR,10,TimeUnit.SECONDS).build()
        WorkManager.getInstance(c).enqueueUniqueWork(name(id),ExistingWorkPolicy.KEEP,request)
    }
    @Synchronized fun start(c:Context,collection:String,mimes:List<String>):String{
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val scope=NexusCorpusConsent.requireScope(c,owner,collection)
        require(scope.kind in setOf("terabox","device-tree")){"Native observed selection requires an actual provider source"}
        val policy=mimes.distinct().sorted()
        require(policy.size in 1..64&&policy.all{it.matches(Regex("[a-zA-Z0-9.+-]+/([a-zA-Z0-9.+-]+|[*])"))})
        val encoded=JSONArray(policy).toString()
        records(c).firstOrNull{it.getString("collection")==collection&&it.getJSONArray("mimes").toString()==encoded&&
            it.getString("state") in setOf("queued","running","paused")}?.let{
            val id=it.getString("id");resume(c,id);return id
        }
        val id=UUID.randomUUID().toString()
        write(c,JSONObject().put("id",id).put("collection",collection).put("mimes",JSONArray(policy))
            .put("inventoryKey",UUID.randomUUID().toString()).put("snapshotRequestId",UUID.randomUUID().toString())
            .put("state","queued").put("updated",System.currentTimeMillis()))
        schedule(c,id)
        return id
    }
    @Synchronized fun resume(c:Context,id:String){
        val job=read(c,id)?:throw IOException("Preparation request unavailable")
        require(job.getString("state") in setOf("queued","running","paused","blocked"))
        NexusCorpusConsent.requireScope(c,NexusPartnerBridge.embeddedOwner(c),job.getString("collection"))
        if(job.getString("state")!="running"){
            job.put("state","queued").put("error","").put("updated",System.currentTimeMillis())
            write(c,job)
        }
        schedule(c,id)
    }
    @Synchronized fun pause(c:Context,id:String){
        val job=read(c,id)?:return
        if(job.getString("state") !in setOf("queued","running"))return
        job.put("state","paused").put("updated",System.currentTimeMillis())
            .put("error","Native preparation paused; already scheduled provider verification may finish.")
        write(c,job)
        WorkManager.getInstance(c).cancelUniqueWork(name(id))
    }
    @Synchronized fun update(c:Context,id:String,state:String,frontier:JSONObject?=null,error:String=""):Boolean{
        val job=read(c,id)?:return false
        if(job.getString("state") !in setOf("queued","running"))return false
        if(frontier!=null)job.put("frontier",frontier)
        job.put("state",state).put("updated",System.currentTimeMillis()).put("error",error)
        write(c,job)
        return true
    }
    fun advance(c:Context,job:JSONObject,signal:CancellationSignal):JSONObject=synchronized(storeLock){
        signal.throwIfCanceled()
        NexusNativeHost.initialize(c)
        // The metadata-only native journal is bounded and does not contain
        // original media. Reopen its actual persisted state each activation.
        NexusCorpusClient.embedded(c).use{client->
            NexusCorpusStore(c,File(c.filesDir,"asterion-native-acquisition.sqlite"),MAX_METADATA_BYTES).use{store->
                NexusAcquisition.prepareEmbeddedSelection(client,store,job.getString("collection"),
                    job.getString("inventoryKey"),job.getJSONArray("mimes"),job.getString("snapshotRequestId"),
                    64,32,64,signal)
            }
        }
    }
}

/** Future authorized on-device job. No intelligence execution occurs here.
 * Each native activation is bounded; WorkManager continues the same exact
 * request after interruption, and never starts a replacement population. */
class NexusNativePreparationWorker(context:Context,parameters:WorkerParameters):Worker(context,parameters){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext
        val id=inputData.getString("id")?:return Result.failure()
        val job=NexusNativePreparation.read(c,id)?:return Result.failure()
        if(!NexusNativePreparation.update(c,id,"running"))return Result.success()
        val deadline=SystemClock.elapsedRealtime()+7*60*1000L
        try{
            while(!isStopped&&SystemClock.elapsedRealtime()<deadline){
                signal.throwIfCanceled()
                val receipt=NexusNativePreparation.advance(c,job,signal)
                val stage=receipt.getString("stage")
                when{
                    receipt.getBoolean("complete")->{
                        NexusNativePreparation.update(c,id,"prepared",receipt);return Result.success()
                    }
                    stage in setOf("inventory-blocked","inventory-discovery-blocked")->{
                        NexusNativePreparation.update(c,id,"blocked",receipt,
                            "The native source frontier is incomplete. Inspect the retained failure before resuming.")
                        return Result.success()
                    }
                    !NexusNativePreparation.update(c,id,"running",receipt)->return Result.success()
                }
                Thread.sleep(1500)
            }
            return if(isStopped)Result.success() else Result.retry()
        }catch(e:Exception){
            if(isStopped||signal.isCanceled)return Result.success()
            val message=e.message?:"Native preparation interrupted"
            if(message.startsWith("E_PARTNER_PENDING:")||message.startsWith("E_CONFLICT: metadata store is already owned")){
                NexusNativePreparation.update(c,id,"queued",error=message)
                return Result.retry()
            }
            NexusNativePreparation.update(c,id,"blocked",error=message)
            return Result.success()
        }
    }
}
