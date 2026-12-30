package com.asterion.nexus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.SystemClock
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/** Prefer exact-packet assembly; use the existing verified export engine
 * for proven input-format incompatibility, without dropping source content. */
internal class NexusEpisodeAssemblyWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app=applicationContext
        val pin=inputData.getString("order")
        var ids=emptyList<String>()
        var locations=emptyList<Long>()
        var title=""
        var encodedJournal:String?=null
        var retirementAdmitted=false
        suspend fun interruptedSource(episode:Int,total:Int):Result{
            if(runAttemptCount < 3){
                setProgress(workDataOf("stage" to "source_retry","episode" to episode,"total" to total))
                return Result.retry()
            }
            return Result.failure(workDataOf("problem" to
                "TeraBox could not send episode ${episode}. Check the destination and retry this selection.",
                "order" to pin))
        }
        try {
            // Do not start a long assembly if Android denies foreground execution.
            setForeground(foreground())
            val selection=runInterruptible(Dispatchers.IO){
                if(pin!=null){
                    check(requestPin(tags)==pin){"Worker and ordered episode receipt differ"}
                    NexusAssemblyRequests.read(app,pin)
                }else{
                    // Keep work queued before the ordered receipt was introduced.
                    check(requestPin(tags)==null)
                    NexusAssemblyRequest(inputData.getString("title").orEmpty(),
                        inputData.getStringArray("episodes")?.toList().orEmpty())
                }
            }
            title=selection.title
            NexusAssemblyAdmission.requireSourceSelection(selection)
            val result = runInterruptible(Dispatchers.IO) {
                // Hold staged sources across the exact-to-transcode decision.
                NexusVideoInputs.begin(app)
                try {
                    var previousStage = ""
                    var previousEpisode = -1
                    var lastUpdate = 0L
                    fun progress(stage:String,episode:Int,total:Int,time:Long){
                        val now=SystemClock.elapsedRealtime()
                        if(stage!=previousStage||episode!=previousEpisode||now-lastUpdate>=750L){
                            previousStage=stage;previousEpisode=episode;lastUpdate=now
                            setProgressAsync(workDataOf("stage" to stage,"episode" to episode,"total" to total,"time_us" to time))
                        }
                    }
                    // Acquire the exact selected originals under the same
                    // lease as the assembly. Activity destruction cannot end it.
                    val sources=if(selection.cloud.isEmpty())selection.ids.mapIndexed{index,sha->
                        val registry=NexusRegistry(app)
                        val location=selection.locations[index]
                        val item=registry.findLocation(location,sha)
                        checkNotNull(item){"Restore the selected episode location before continuing."}
                    } else selection.cloud.mapIndexed{index,clip->
                        val uri=android.net.Uri.parse(clip.uri)
                        val file=com.openlocal.office.core.FgTeraboxDocumentsProvider.scopedFile(uri)
                        val version=com.openlocal.office.core.FgTeraboxDocumentsProvider.revisionForUri(uri)
                        if(version!=null){
                            NexusPlaybackHistory.selectedCloud(file.scope,file.path,file.size,version,
                                clip.uri,clip.identity,null)
                        }else{
                            // A legacy path may still carry an independent selected revision.
                            // prepareCloud binds that revision live before and after intake.
                            require(clip.identity!=clip.uri){"Reopen the folder and choose revision-bound originals for background assembly"}
                        }
                        progress("staging_bytes",index+1,selection.count,0L)
                        try{
                            NexusVideoInputs.prepareCloud(app,uri,clip.name,clip.mime,clip.identity,
                                {isStopped||Thread.currentThread().isInterrupted}){received,_->
                                progress("staging_bytes",index+1,selection.count,received)
                            }
                        }catch(error:Exception){
                            // Only retry a proven transport interruption while
                            // opening the exact pinned original, before any join,
                            // render, publication or manual review is attempted.
                            if(error is CancellationException || isStopped || Thread.currentThread().isInterrupted ||
                                !com.openlocal.office.core.FgCloudTransportFault.interrupted(error))throw error
                            throw EpisodeTransportInterrupted(index+1,selection.count,error)
                        }
                    }
                    ids=sources.map{it.sha256}
                    locations=sources.map{it.locationId}
                    require(ids.distinct().size==ids.size){"Two selected episodes resolve to the same original"}
                    // Even jobs queued by pre-fix Library builds must honor
                    // both automatic scene review and manual trim decisions.
                    if(NexusTimelineDrafts.saved(app,ids).isNotEmpty())
                        throw NexusEpisodeFallback.ProfileReviewRequired("Review the saved timeline before exporting.")
                    val output=NexusEpisodeFallback.assemble(app,title,ids,ids.zip(locations).toMap(),::progress,{encodedJournal=it}){percent->
                        val now=SystemClock.elapsedRealtime()
                        if(percent==0||percent==100||now-lastUpdate>=750L){
                            lastUpdate=now
                            setProgressAsync(workDataOf("stage" to "transcoding","percent" to percent.coerceIn(0,100)))
                        }
                    }
                    val subtitleClock=NexusEpisodeOutput.journal(NexusRegistry(app),output,encodedJournal)
                    NexusEpisodeSubtitleAssembly.prepare(app,output,ids,ids.zip(locations).toMap(),subtitleClock,encodedJournal!=null){isStopped||Thread.currentThread().isInterrupted}
                    val ranges=if(encodedJournal==null)runCatching{
                        val journal=NexusEpisodeOutput.journal(NexusRegistry(app),output,null)
                        val proof=org.json.JSONObject(File(app.filesDir,"nexus-assemblies/"+journal+".json").readText())
                        check(proof.getString("state")=="INDEXED"&&proof.getString("output_sha256")==output.sha256)
                        val rows=proof.getJSONArray("sources")
                        (0 until rows.length()).associate{i->
                            val row=rows.getJSONObject(i)
                            row.getString("sha256") to listOf(row.getLong("start_us") to row.getLong("end_us"))
                        }
                    }.getOrDefault(emptyMap())else emptyMap()
                    NexusEpisodeMembership.record(app,output,title,sources,ranges)
                    // Capture exact source identities and retained track/
                    // interval proof while the original processing lease is
                    // still live. The independent finalizer waits for cloud
                    // certification, not just this successful renderer.
                    runCatching{
                        val certificate=NexusEpisodeOutput.journal(NexusRegistry(app),output,encodedJournal)
                        retirementAdmitted=NexusEpisodeRetirement.admit(app,output,ids,locations,certificate,encodedJournal!=null)
                        if(retirementAdmitted)NexusEpisodeRetirementScheduler.schedule(app,output)
                    }.onFailure{android.util.Log.w("NexusEpisode","Source retirement not admitted: "+it.javaClass.simpleName)}
                    output
                } finally {
                    NexusVideoInputs.end(app)
                }
            }
            val journal=runInterruptible(Dispatchers.IO){
                NexusEpisodeOutput.journal(NexusRegistry(app),result,encodedJournal)
            }
            val publication = runInterruptible(Dispatchers.IO) {
                runCatching {
                    // For a cloud assembly the selected originals already establish
                    // the owning folder. Use the same exact edition upload path as
                    // the reviewed picker instead of the generic video category.
                    val registry=NexusRegistry(app)
                    val originals=ids.zip(locations).map{(sha,location)->registry.findLocation(location,sha)}
                    val cloud=originals.mapNotNull{it?.let(registry::exactVerifiedCloudLocation)}
                    val parent=cloud.map{it.account to it.path.substringBeforeLast('/',"").ifEmpty{"/"}}.distinct().singleOrNull()
                    if(cloud.size==ids.size&&parent!=null&&parent.second.isNotBlank()){
                        NexusEpisodePublication.retain(app,result,parent.first,parent.second)
                        NexusEpisodeReplacement.bind(app,pin,result)
                        NexusEpisodePublication.prepare(app,result,false){isStopped}
                        NexusEpisodePublication.status(app,result)
                    }else{
                        NexusCloudPublication.enqueueIfConnected(app, result)
                        NexusCloudPublication.status(app, result)
                    }
                }.getOrElse{"Output saved. Upload to TeraBox still pending: "+(it.message?:"destination unavailable")}
            }
            val binding=pin?.let{NexusAssemblyAdmission.joinBinding(it,ids,locations,result.sha256,journal,encodedJournal!=null)}
            val issued=NexusEpisodeOutput.binding(id,pin,binding,result.sha256,result.locationId,journal,encodedJournal!=null)
            return Result.success(workDataOf("original" to result.sha256,"order" to pin,
                "output_location" to result.locationId,"output_binding" to issued,
                // The exact ordered source pins are already retained in
                // the verified renderer journal and join binding. Do not
                // put an unbounded LongArray into WorkManager Data.
                "join_binding" to binding,
                "assembly_journal" to journal,"transcoded" to (encodedJournal!=null),
                "retirement_requested" to true,"retirement_admitted" to retirementAdmitted,
                "publication" to publication.take(500)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: com.openlocal.office.core.FgProviderRateGate.RateLimitedException) {
            // The provider did not reject any episode or return source bytes.
            // Keep the original order; the durable TeraBox gate still blocks
            // all repeated requests before its absolute Retry-After deadline.
            if(!isStopped&&pin!=null&&requestPin(tags)==pin&&e.retryAtMs>0L){
                setProgress(workDataOf("stage" to "source_cooldown","retry_at" to e.retryAtMs))
                return Result.retry()
            }
            return Result.failure(workDataOf("problem" to
                "TeraBox asked us to wait. Reopen this selection after the provider cooldown.","order" to pin))
        } catch (e: EpisodeTransportInterrupted) {
            return interruptedSource(e.episode,e.total)
        } catch (e: NexusVideoInputs.CloudReadInterrupted) {
            val index=ids.indexOf(e.sha)
            if(!isStopped&&pin!=null&&index>=0&&locations.getOrNull(index)==e.location)
                return interruptedSource(index+1,ids.size)
            return Result.failure(workDataOf("problem" to
                "TeraBox interrupted an episode read. Reopen the original selection.","order" to pin))
        } catch (e: NexusEpisodeFallback.ProfileReviewRequired) {
            // A hundred SHA strings plus boxed Long locations and an error
            // may exceed WorkManager Data; keep them as one ordered manifest.
            val resolvedPin=try {
                runInterruptible(Dispatchers.IO){
                    val resolved=NexusAssemblyRequest(title,ids,locations=locations)
                    if(pin!=null)NexusAssemblyAdmission.requireReview(NexusAssemblyRequests.read(app,pin),resolved)
                    NexusAssemblyRequests.save(app,resolved)
                }
            } catch(c:CancellationException){throw c}
            catch(_:Exception){
                return Result.failure(workDataOf("problem" to "Could not retain this review. Reopen the episode selection."))
            }
            return Result.failure(workDataOf("problem" to e.message.orEmpty().take(500),
                "order" to pin,"review_order" to resolvedPin))
        } catch (e: Exception) {
            return Result.failure(workDataOf("problem" to
                (e.message ?: "Assembly could not be completed").take(500)))
        }
    }

    private class EpisodeTransportInterrupted(val episode:Int,val total:Int,cause:Exception):Exception(cause)

    private fun foreground(): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Episode assembly", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Assembling episodes").setOngoing(true)
        val pin = inputData.getString("order")
        if (pin != null && requestPin(tags) == pin) {
            val target = NexusVideoEditActivity.observeAssembly(applicationContext, id, pin)
            val open = android.app.PendingIntent.getActivity(applicationContext, 0, target,
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            notification.setContentText("See clip order, progress and stop controls").setContentIntent(open)
        }
        return ForegroundInfo(4405, notification.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        const val WORK = "nexus_episode_assembly"
        private const val SUBMITTED = "nexus_episode_assembly_at:"
        private const val CHANNEL = "nexus_episode_assembly_progress"

        fun submissionTime(tags: Set<String>): Long = tags.firstNotNullOfOrNull { tag ->
            tag.takeIf { it.startsWith(SUBMITTED) }?.removePrefix(SUBMITTED)?.toLongOrNull()
        } ?: 0L

        private const val ORDER="nexus_episode_order:"
        fun requestPin(tags:Set<String>):String?=tags.singleOrNull{it.startsWith(ORDER)}
            ?.removePrefix(ORDER)?.takeIf{NexusAssemblyRequest.HEX.matches(it)}
        private fun observed(job:WorkInfo)=NexusAssemblyAdmission.Seen(job.id,requestPin(job.tags),job.state.isFinished)

        /** Worker-thread admission. A retained launch can reattach, but never
         * silently creates a second job after cancellation or retirement. */
        fun submit(context:Context,selection:NexusAssemblyRequest,proposed:UUID,
                   allowEnqueue:Boolean):UUID {
            NexusAssemblyAdmission.requireSourceSelection(selection)
            val manager=WorkManager.getInstance(context)
            val pin=selection.pin()
            val existing=manager.getWorkInfoById(proposed).get(10,TimeUnit.SECONDS)
            if(existing!=null)return NexusAssemblyAdmission.accepted(proposed,pin,listOf(observed(existing)))
            if(allowEnqueue){
                check(NexusAssemblyRequests.save(context,selection)==pin)
                val needsNetwork=selection.cloud.isNotEmpty()||NexusRegistry(context).let{registry->
                    selection.ids.indices.any{index->
                        registry.findLocation(selection.locations[index],selection.ids[index])?.let{original->
                            original.sourceKind=="cloud-verified"||
                                (!registry.localPresent(original)&&registry.corpusEvictedLocation(original)!=null)
                        }==true
                    }
                }
                val request=OneTimeWorkRequestBuilder<NexusEpisodeAssemblyWorker>()
                    .setId(proposed).setInputData(workDataOf("order" to pin))
                    .apply{
                        if(needsNetwork){
                            setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                            setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30L,TimeUnit.SECONDS)
                        }
                    }
                    .addTag(ORDER+pin).addTag(SUBMITTED+System.currentTimeMillis()).build()
                manager.enqueueUniqueWork(WORK,ExistingWorkPolicy.KEEP,request).result.get(10,TimeUnit.SECONDS)
            }
            val jobs=manager.getWorkInfosForUniqueWork(WORK).get(10,TimeUnit.SECONDS)
            return NexusAssemblyAdmission.accepted(proposed,pin,jobs.map(::observed))
        }
    }
}
