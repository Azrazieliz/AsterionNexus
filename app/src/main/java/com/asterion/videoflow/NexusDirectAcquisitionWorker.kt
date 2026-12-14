package com.asterion.videoflow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.asterion.nexus.NexusCloudPublication
import com.asterion.nexus.NexusLibraryProvider
import com.asterion.nexus.NexusRegistry
import com.azrael.pixivdumpsync.DownloadStateSignals
import com.azrael.pixivdumpsync.DirectRetryVault
import com.azrael.galleryflow.SelectedPageTransfer
import java.net.URI
import java.util.UUID
import java.util.concurrent.TimeUnit

/** An accepted direct request is an Android-persisted job, not an Activity executor task. */
class NexusDirectAcquisitionWorker(context:Context, params:WorkerParameters):Worker(context,params) {
    internal class Unconfirmed(val job:UUID):IllegalStateException("Download admission could not be confirmed.")

    override fun doWork():Result {
        val app=applicationContext
        val sealed=inputData.getString("sealedAddress") ?: return Result.failure(workDataOf("problem" to "Direct request is missing."))
        val root=try{inputData.getString("originalJob")?.let(UUID::fromString)?:id}
        catch(e:IllegalArgumentException){return Result.failure(workDataOf("problem" to "Direct request identity is invalid."))}
        val submitted=try{DirectSubmission.decode(root,DirectRetryVault.reveal(sealed))}catch(e:Exception){
            return Result.failure(workDataOf("problem" to "Direct request credentials are unavailable. Submit the selected original again."))
        }
        val address=submitted.address
        val selected=try{SelectedPageTransfer.parse(address)}catch(_:Exception){
            return Result.failure(workDataOf("problem" to "Selected item is no longer supported. Check its provider."))
        }
        if(selected==null)NexusDirectAcquisition.admissionProblem(address)?.let{
            return Result.failure(workDataOf("problem" to it))
        }
        if(!com.azrael.pixivdumpsync.AppPower.enabled(app))return Result.retry()
        return try{
            val manager=app.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL,"Direct downloads",NotificationManager.IMPORTANCE_LOW))
            val notification=Notification.Builder(app,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(if(selected==null)"Nexus · Direct download" else "Nexus · Selected item").setContentText(title(address))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(com.asterion.nexus.NexusDownloadNotice.open(app,id))
                .setOngoing(true).build()
            setForegroundAsync(ForegroundInfo(0x40000000 or (id.hashCode() and 0x3fffffff),
                notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)).get(15,TimeUnit.SECONDS)
            if(selected!=null){
                var last=0L
                var previous=-1L
                val saved=SelectedPageTransfer.acquire(app,selected,root,{isStopped}){received,expected->
                    val now=android.os.SystemClock.elapsedRealtime()
                    if(received<0L||previous<0L||received<previous||received==expected||now-last>=1000L){
                        setProgressAsync(transferProgress(received,expected,received>0))
                        last=now;previous=received
                        DownloadStateSignals.changed(app)
                    }
                }
                return Result.success(workDataOf("uri" to saved.first.contentUri,"mime" to saved.first.mimeType,
                    "bytes" to saved.bytes,"publication" to
                        "${saved.count} verified · check TeraBox publication separately"))
            }
            val registry=NexusRegistry(app)
            val origin=origin(root,address)
            var lastAt=0L
            var previous=-1L
            var total:Long?=null
            val existing=if(submitted.destination!=null)
                registry.findSourceIdentity("downloader-direct",submitted.destination,origin)
            else registry.findSourceIdentity("device-direct","device",origin)
                ?:registry.findSourceIdentity("downloader-direct","owner",origin)
            val item=if(existing!=null){
                // A restart after the registry commit must not fetch changed bytes for this ID.
                check(registry.verifyOriginal(existing)) { "Retained original no longer verifies" }
                NexusDirectAcquisition.releaseVerified(app,origin,address,existing)
                registry.job(origin,"INDEXED",existing.length,null)
                existing
            } else {
                val route=try{NetworkRoute.bindAcquisition(app,address)}
                catch(e:Exception){
                    return Result.failure(workDataOf("routeBlocked" to true,
                        "problem" to "Download needs an active authorized VPN or valid configured proxy. Open Network route, then retry.",
                        "retrySealedAddress" to sealed))
                }
                NexusDirectAcquisition.acquireRegistered(app,address,null,origin,{isStopped},{},false,route,
                    onBytesComplete={
                        setProgressAsync(transferProgress(previous,total,false))
                        DownloadStateSignals.changed(app)
                    },measured={received,expected->
                        val now=android.os.SystemClock.elapsedRealtime()
                        // Refresh also for unknown-length bodies, retries that
                        // restart from zero, and exact final receipt readback.
                        if(previous<0 || received<previous || expected!=total ||
                            (expected==received && received!=previous) || now-lastAt>=1000L){
                            lastAt=now
                            previous=received
                            total=expected
                            setProgressAsync(transferProgress(received,expected,true))
                            DownloadStateSignals.changed(app)
                        }
                    },destination=submitted.destination)
            }
            // Publication is separate from durable verified acquisition. A failure there
            // must not lose the saved original or force the source to be downloaded again.
            val location=NexusLibraryProvider.uriForItem(app,item).toString()
            val publication=runCatching {
                if(submitted.destination!=null)NexusCloudPublication.enqueueIfConnected(app,item)
                NexusCloudPublication.status(app,item)
            }.getOrDefault("Original verified; storage publication status unavailable.")
            Result.success(workDataOf("uri" to location,"mime" to item.mime,"bytes" to item.length,"publication" to publication.take(200)))
        }catch(e:java.util.concurrent.CancellationException){
            // WorkManager owns the cancelled state. Do not misreport a
            // stopped request as a provider or integrity failure.
            if(isStopped)Result.retry()
            else Result.failure(workDataOf("problem" to "Transfer interrupted; retry the selected original.","retrySealedAddress" to sealed))
        }catch(e:InterruptedException){
            Thread.currentThread().interrupt()
            Result.retry()
        }catch(e:Exception){
            // Reuse the app's keystore-sealed locator for explicit retry only.
            // Exceptions/provider URLs are not echoed into UI or logs.
            val routeBlocked=selected!=null&&e.message.orEmpty().contains("VPN",true)
            Result.failure(workDataOf("problem" to safeFailure(e),"routeBlocked" to routeBlocked,
                "retrySealedAddress" to sealed))
        }finally{
            DownloadStateSignals.changed(app)
        }
    }

    companion object {
        internal const val TAG="nexus-direct-original"
        private const val CHANNEL="nexus-direct-original-progress"
        private const val NAME="nexus-direct-name:"
        private const val TIME="nexus-direct-at:"
        private const val ROOT="nexus-direct-root:"
        internal fun transferProgress(received:Long,expected:Long?,receiving:Boolean):Data =
            Data.Builder().putBoolean("receiving",receiving).apply {
                if(received>=0L)putLong("receivedBytes",received)
                if(expected!=null && expected>0L && received in 0L..expected){
                    putLong("expectedBytes",expected)
                    // Exact byte counters may be complete before intake verifies.
                    putInt("percent",(100.0*received/expected).toInt().coerceIn(0,99))
                }
            }.build()
        internal fun safeFailure(e:Exception):String {
            // Fixed messages only; never interpolate publisher URLs or response text.
            val message=e.message.orEmpty()
            return when {
                e is SelectedPageTransfer.FragmentUnavailable->"This page didn’t identify the selected fragment. Choose an exact item link."
                e is SelectedPageTransfer.SelectionChanged->"The provider changed the selected page. Check its exact address."
                e is com.asterion.nexus.GalleryDestinationDeferred->"Check TeraBox access and the saved destination, then retry."
                e is com.azrael.galleryflow.HttpStatusException&&e.code in setOf(401,403)->
                    "Check this provider’s authorized account access, then retry."
                e is com.azrael.galleryflow.HttpStatusException&&e.code==429->"The provider is rate limiting downloads. Retry later."
                message.contains("VPN",true)->"Choose an authorized Android VPN for this item, then retry."
                message.contains("No verified originals",true)->"No complete original verified. Check the selected item and module."
                message.contains("verification in its own browser",true)->"Verify your account in this provider’s own module."
                message.startsWith("Native media HTTP 401") || message.startsWith("Native media HTTP 403")->
                    "The provider requires access. Check authorization before retrying."
                message.startsWith("Native media HTTP 429")->"The provider is rate limiting downloads. Retry later."
                message.startsWith("Native media HTTP 404") || message.startsWith("Native media HTTP 410")->
                    "The selected original is unavailable. Check its URL."
                message.startsWith("No verified playable") || message.startsWith("Media URL returned")->
                    "The source did not return a verifiable video. Check the original link."
                message.contains("range",true) || message.contains("revision",true)->
                    "The provider changed the file or returned an incompatible range. Retry this download."
                e is java.io.IOException->"Transfer or storage interrupted. Retry to recheck the saved bytes."
                else->"The original could not be verified and saved."
            }
        }
        internal fun logicalId(info:WorkInfo):UUID =
            info.tags.singleOrNull{it.startsWith(ROOT)}?.removePrefix(ROOT)?.let{
                runCatching{UUID.fromString(it)}.getOrNull()
            }?:info.id
        private fun uniqueName(root:UUID)="nexus-direct-original:"+root
        internal fun retryable(state:WorkInfo.State,recorded:String?,expected:String)=
            state==WorkInfo.State.FAILED&&!recorded.isNullOrEmpty()&&recorded==expected
        internal fun origin(id:UUID,address:String)="nexus-direct-job:"+id+"\n"+address
        internal fun title(address:String):String=SelectedPageTransfer.parse(address)?.label()?:URI(address).path.substringAfterLast('/')
            .filterNot { it.isISOControl() }.trim().take(100).ifBlank{"Direct original"}
        internal fun title(info:WorkInfo):String=info.tags.singleOrNull{it.startsWith(NAME)}
            ?.removePrefix(NAME)?.ifBlank{"Direct original"} ?: "Direct original"
        internal fun order(info:WorkInfo):Long=info.tags.singleOrNull{it.startsWith(TIME)}
            ?.removePrefix(TIME)?.toLongOrNull() ?: 0L
        internal fun state(state:WorkInfo.State,routeBlocked:Boolean=false)=when(state){
            WorkInfo.State.SUCCEEDED->"DONE"
            WorkInfo.State.FAILED->if(routeBlocked)"HELD" else "FAILED"
            WorkInfo.State.CANCELLED->"HELD"
            WorkInfo.State.RUNNING->"ACTIVE"
            else->"QUEUED"
        }
        /** Invoke off the main thread; report the ID only once WorkManager confirms insertion. */
        internal fun submit(context:Context,address:String,job:UUID=UUID.randomUUID()):UUID{
            NexusDirectAcquisition.admissionProblem(address)?.let{throw IllegalArgumentException(it)}
            val sealed=DirectRetryVault.protect(DirectSubmission(job,address,
                NexusCloudPublication.directDestination(context)).encode())
            return enqueue(context,address,sealed,job,job)
        }
        internal fun submitSelected(context:Context,address:String,area:String,job:UUID):UUID{
            val value=SelectedPageTransfer.request(context,address,area).encoded()
            return enqueue(context,value,DirectRetryVault.protect(DirectSubmission(job,value,null).encode()),job,job)
        }
        /** Retry the exact failed logical request, not a new original. Keep
         * every attempt's WorkManager receipt, but reuse the registry origin.
         * Revalidate the failure and its sealed locator before admission. */
        @Synchronized internal fun retry(context:Context,previous:UUID,sealed:String):UUID{
            val work=WorkManager.getInstance(context)
            val prior=work.getWorkInfoById(previous).get(5,TimeUnit.SECONDS)
                ?:throw IllegalStateException("Selected failed request no longer exists")
            check(retryable(prior.state,prior.outputData.getString("retrySealedAddress"),sealed)){
                "The selected failed request changed"
            }
            val root=logicalId(prior)
            val newer=history(context).firstOrNull{logicalId(it)==root&&it.id!=previous&&order(it)>=order(prior)}
            if(newer!=null){
                check(!newer.state.isFinished||newer.state==WorkInfo.State.SUCCEEDED){
                    "Select the latest failed attempt"
                }
                return newer.id
            }
            val address=DirectSubmission.decode(root,DirectRetryVault.reveal(sealed)).address
            if(SelectedPageTransfer.parse(address)==null)
                NexusDirectAcquisition.admissionProblem(address)?.let{throw IllegalArgumentException(it)}
            return enqueue(context,address,sealed,UUID.randomUUID(),root)
        }
        internal fun cancel(context:Context,job:UUID){
            val work=WorkManager.getInstance(context)
            val info=work.getWorkInfoById(job).get(5,TimeUnit.SECONDS)
                ?:throw IllegalStateException("Selected request no longer exists")
            check(TAG in info.tags&&!info.state.isFinished){"Selected request is no longer active"}
            try{work.cancelWorkById(job).result.get(8,TimeUnit.SECONDS)}
            finally{DownloadStateSignals.changed(context)}
        }
        private fun enqueue(context:Context,address:String,sealed:String,job:UUID,root:UUID):UUID{
            val request=OneTimeWorkRequestBuilder<NexusDirectAcquisitionWorker>().setId(job)
                .setInputData(workDataOf("sealedAddress" to sealed,"originalJob" to root.toString()))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .addTag(TAG).addTag(NAME+title(address)).addTag(TIME+System.currentTimeMillis())
                .addTag(ROOT+root)
                .keepResultsForAtLeast(30,TimeUnit.DAYS).build()
            val work=WorkManager.getInstance(context)
            try{
                work.enqueueUniqueWork(uniqueName(root),ExistingWorkPolicy.KEEP,request).result.get(8,TimeUnit.SECONDS)
                // KEEP may have retained an existing active attempt. Never
                // report the proposed UUID unless WorkManager actually owns it.
                if(work.getWorkInfoById(request.id).get(5,TimeUnit.SECONDS)==null){
                    val retained=work.getWorkInfosForUniqueWork(uniqueName(root)).get(5,TimeUnit.SECONDS)
                        .firstOrNull{logicalId(it)==root&&!it.state.isFinished}
                    return retained?.id?:throw Unconfirmed(request.id)
                }
            }catch(e:Exception){
                if(e is InterruptedException)Thread.currentThread().interrupt()
                // Insertion may finish after a timeout; never silently enqueue a duplicate.
                throw Unconfirmed(request.id)
            }finally{
                DownloadStateSignals.changed(context)
            }
            return request.id
        }
        internal fun history(context:Context):List<WorkInfo> =
            WorkManager.getInstance(context).getWorkInfosByTag(TAG).get(5,TimeUnit.SECONDS)
                .sortedByDescending(::order)
    }
}
