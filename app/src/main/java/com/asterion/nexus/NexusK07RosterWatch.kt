package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** An owner-selected recurring series investigation. The native E09
 * researcher performs discovery and owns evidence, proposal and admission.
 * This merely revisits a live roster using the exact retained source grant.
 * It does not manufacture new IDs, replace existing K01s, or bypass review. */
internal object NexusK07RosterWatch {
    private val p=NexusCorpusProtocol
    private fun prefs(c:Context)=c.getSharedPreferences("nexus-k07-roster-watches-v1",Context.MODE_PRIVATE)
    private fun name(id:String)="nexus-k07-roster-watch:$id"
    @Synchronized fun rows(c:Context):List<JSONObject> = prefs(c).all.values.mapNotNull{raw->
        runCatching{JSONObject(raw as String)}.getOrNull()
    }.sortedBy{it.optString("series")}
    @Synchronized fun read(c:Context,id:String):JSONObject?=prefs(c).getString(id,null)?.let(::JSONObject)
    @Synchronized private fun save(c:Context,row:JSONObject){
        check(prefs(c).edit().putString(row.getString("id"),row.toString()).commit())
    }
    fun start(c:Context,setupId:String,series:String,locale:String,hours:Long):String{
        require(hours>=1&&p.sha.matches(setupId))
        val objective=NexusNativeResearchContinuation.Objective("update-characters",series,locale)
        require(series.matches(Regex("SE[0-9]{4,}(?:-[0-9]+)?")))
        val setup=checkNotNull(NexusNativeResearchSetups.read(c,setupId))
        val opening=NexusNativeAcquisitionJobs.researchSetupOpening(c,setup,CancellationSignal())
        require((opening.grant.research.optJSONObject("webOriginalCapture")?.optJSONArray("providers")?.length() ?: 0) > 0){"Select a research setup with approved online roster sources"}
        val id=p.digest("k07-watch:$setupId:${objective.reference}:${objective.locale}")
        synchronized(this){save(c,JSONObject().put("id",id).put("setup",setupId).put("series",series).put("locale",locale)
            .put("hours",hours).put("enabled",true).put("state","scheduled").put("updated",System.currentTimeMillis()))}
        val request=PeriodicWorkRequestBuilder<NexusK07RosterWatchWorker>(hours,TimeUnit.HOURS)
            .setInputData(workDataOf("watch" to id))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresStorageNotLow(true).setRequiresBatteryNotLow(true).build()).build()
        WorkManager.getInstance(c).enqueueUniquePeriodicWork(name(id),ExistingPeriodicWorkPolicy.UPDATE,request).result.get(30,TimeUnit.SECONDS)
        return id
    }
    fun stop(c:Context,id:String){
        synchronized(this){read(c,id)?.let{save(c,it.put("enabled",false).put("state","paused"))}}
        WorkManager.getInstance(c).cancelUniqueWork(name(id))
    }
    @Synchronized fun state(c:Context,id:String,status:String,job:String?=null){
        val row=read(c,id)?:return
        if(!row.optBoolean("enabled"))return
        row.put("state",status).put("updated",System.currentTimeMillis())
        if(job!=null)row.put("lastJob",job)
        save(c,row)
    }
}

class NexusK07RosterWatchWorker(context: Context, parameters: WorkerParameters) : Worker(context, parameters) {
    private val signal = CancellationSignal()
    override fun onStopped() {
        signal.cancel()
        super.onStopped()
    }
    override fun doWork(): Result {
        val c = applicationContext
        val id = inputData.getString("watch") ?: return Result.failure()
        val watch = NexusK07RosterWatch.read(c, id) ?: return Result.success()
        if (!watch.optBoolean("enabled")) return Result.success()
        try {
            val setup = checkNotNull(NexusNativeResearchSetups.read(c, watch.getString("setup")))
            val opening = NexusNativeAcquisitionJobs.researchSetupOpening(c, setup, signal)
            NexusResearchWebAuthority.requireLive(c, opening.grant)
            signal.throwIfCanceled()
            val objective = NexusNativeResearchContinuation.Objective("update-characters", watch.getString("series"), watch.getString("locale"))
            // Exactly one ongoing investigation per approved native opening.
            // Finished reviews remain durable, even while later rosters arrive.
            val active = NexusNativeAcquisitionJobs.records(c).any { job ->
                job.optString("grantPin") == opening.grant.identity && job.optString("state") in setOf("queued", "running", "waiting")
            }
            if (active) {
                NexusK07RosterWatch.state(c, id, "Waiting for active native research")
                return Result.retry()
            }
            if (isStopped || NexusK07RosterWatch.read(c, id)?.optBoolean("enabled") != true) return Result.success()
            val job = NexusNativeAcquisitionJobs.enqueueResearch(c, opening.file, opening.grant, opening.grantUri, opening.packageKey, opening.hostKey,
                opening.dependencies, opening.calibrationUri, opening.calibration, objective, rosterWatch = id)
            NexusK07RosterWatch.state(c, id, "Investigation queued", job)
            return Result.success()
        } catch (e: android.os.OperationCanceledException) {
            return Result.retry()
        } catch (e: Exception) {
            NexusK07RosterWatch.state(c, id, e.message ?: "Research opening unavailable")
            return Result.retry()
        }
    }
}
