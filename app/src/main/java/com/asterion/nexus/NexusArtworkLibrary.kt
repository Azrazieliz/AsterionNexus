package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** Complete native Artwork is an ordinary Library original. The immutable
 * generated receipt remains intact for provenance and reopening the studio. */
internal object NexusArtworkLibrary {
    private const val KIND="nexus-artwork"
    data class Delivered(val item:NexusRegistry.Item,val cloudQueued:Boolean)
    private fun identity(saved:NexusIntegratedResults.Saved)="artwork/1/"+saved.locator+"/"+saved.sha
    private fun receipt(c:Context,saved:NexusIntegratedResults.Saved):Pair<File,JSONObject>{
        require(saved.profile=="E01"&&saved.mime=="image/png")
        val (exact,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,saved))
        require(exact==saved)
        val receipt=File(file.parentFile,"receipt.json")
        require(receipt.isFile&&receipt.canonicalFile==receipt.absoluteFile&&receipt.length() in 1..8L*1024*1024)
        val native=JSONObject(receipt.readText()).getJSONObject("nativeResult")
        require(native.getJSONObject("artworkPlan").getString("schema")=="nexus.artwork-five-phases/1"&&
            native.getJSONArray("artworkPhases").length()==5&&native.getString("encodedSha256")==saved.sha)
        return file to native
    }
    @Synchronized fun publish(c:Context,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):Delivered{
        val (file,native)=receipt(c,saved)
        signal.throwIfCanceled()
        require(NexusArtworkPlan(native.getJSONObject("artworkPlan").getInt("candidates")).defects(native.getJSONObject("review")).isEmpty())
        val registry=NexusRegistry(c)
        val key=identity(saved)
        val existing=registry.findSourceIdentity(KIND,"device",key)
        val item=if(existing!=null){
            check(existing.sha256==saved.sha&&existing.length==saved.bytes&&registry.verifyOriginal(existing))
            existing
        }else{
            NexusIntegratedResults.verify(file,saved,signal)
            signal.throwIfCanceled()
            file.inputStream().use{stream->registry.ingest(stream,
                "Artwork-${saved.sha.take(12)}.png",saved.mime,KIND,"device",key,saved.bytes,saved.sha)}
        }
        check(item.sha256==saved.sha&&item.length==saved.bytes&&registry.verifyOriginal(item))
        signal.throwIfCanceled()
        // This consumes only the normal existing automatic upload scope.
        // Local Library delivery remains valid while TeraBox is disconnected.
        return Delivered(item,NexusCloudPublication.enqueueIfConnected(c,item))
    }
    fun enqueue(c:Context,saved:NexusIntegratedResults.Saved){
        val job=OneTimeWorkRequestBuilder<NexusArtworkPublicationWorker>()
            .setInputData(workDataOf("id" to saved.id,"file" to saved.file,"sha" to saved.sha))
            .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).setRequiresBatteryNotLow(true).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("artwork-library-${saved.id}",ExistingWorkPolicy.KEEP,job)
    }
    data class Review(val native:JSONObject,val raw:File?)
    fun review(c:Context,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):Review{
        val (file,native)=receipt(c,saved)
        NexusIntegratedResults.verify(file,saved,signal)
        val raw=native.optJSONObject("artworkRawWinner")
        val work=native.getString("canvasWork")
        require(NexusCorpusProtocol.sha.matches(work))
        val rawFile=File(File(c.noBackupFilesDir.canonicalFile,"nexus-canvas/$work"),"artwork-raw-winner.png")
        val verified=if(raw!=null&&rawFile.isFile&&rawFile.canonicalFile==rawFile.absoluteFile&&rawFile.length()==raw.getLong("bytes")){
            val hash=java.security.MessageDigest.getInstance("SHA-256")
            rawFile.inputStream().use{input->val bytes=ByteArray(65536);while(true){signal.throwIfCanceled();val n=input.read(bytes);if(n<0)break;hash.update(bytes,0,n)}}
            rawFile.takeIf{NexusCorpusProtocol.hex(hash.digest())==raw.getString("sha256")}
        }else null
        return Review(native,verified)
    }

}
class NexusArtworkPublicationWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val id=inputData.getString("id")?:return Result.failure()
        val file=inputData.getString("file")?:return Result.failure()
        val sha=inputData.getString("sha")?:return Result.failure()
        return try{
            require(NexusCorpusProtocol.uuid.matches(id)||java.util.UUID.fromString(id).toString()==id)
            require(file=="output-0.png"&&NexusCorpusProtocol.sha.matches(sha))
            val uri=android.net.Uri.Builder().scheme("content").authority(applicationContext.packageName+".generated-content")
                .appendPath("E01").appendPath(id).appendPath(file).build()
            val saved=NexusIntegratedResults.resolve(applicationContext,uri).first
            require(saved.sha==sha)
            NexusArtworkLibrary.publish(applicationContext,saved,signal)
            Result.success()
        }catch(_:Exception){if(isStopped)Result.failure() else Result.retry()} catch (failure:LinkageError){Result.failure()}
    }
}

/** Opt in once to dispatch complete native E01 Library acquisition setups.
 * Prepared jobs already bind construction and independent evaluation sources.
 * The scheduler does not turn a read-only inventory into a training grant,
 * resume paused work, or run the historical eight-pixel component lesson as
 * though it were complete Artwork training. */
internal object NexusArtworkLearning {
    private const val KEY="e01-library-learning"
    private fun prefs(c:Context)=c.getSharedPreferences(KEY,Context.MODE_PRIVATE)
    fun enabled(c:Context)=prefs(c).getBoolean("enabled",false)
    fun status(c:Context)=prefs(c).getString("status","Ready when a training source is approved").orEmpty()
    fun update(c:Context,message:String){prefs(c).edit().putString("status",message).apply()}
    fun set(c:Context,on:Boolean){
        prefs(c).edit().putBoolean("enabled",on).commit()
        if(on){
            recover(c)
            WorkManager.getInstance(c).enqueueUniqueWork("$KEY-first",ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<NexusArtworkLearningWorker>().setConstraints(constraints()).build())
        }else{
            WorkManager.getInstance(c).cancelUniqueWork(KEY)
            WorkManager.getInstance(c).cancelUniqueWork("$KEY-first")
            NexusNativePreparation.stopArtwork(c)
        }
    }
    private fun constraints()=Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true)
        .setRequiresStorageNotLow(true).setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build()
    fun recover(c:Context){
        if(!enabled(c))return
        val work=PeriodicWorkRequestBuilder<NexusArtworkLearningWorker>(15,TimeUnit.MINUTES)
            .setConstraints(constraints()).build()
        WorkManager.getInstance(c).enqueueUniquePeriodicWork(KEY,ExistingPeriodicWorkPolicy.KEEP,work)
    }
}
class NexusArtworkLearningWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext
        if(!NexusArtworkLearning.enabled(c))return Result.success()
        return try{
            // Preference is a separate optional learned decision, with its
            // own held-out evidence; its absence never blocks full training.
            runCatching{NexusArtworkPreference.refresh(c,signal)}
            signal.throwIfCanceled()
            val source=com.openlocal.office.core.FgTeraboxClient.accounts(c).map{it.scope}.distinct().singleOrNull()
            if(source==null){NexusArtworkLearning.update(c,"Waiting for the Library connection");return Result.success()}
            // Never undo a manual stop or start a competing optimizer. Active
            // full native jobs already continue through their own journal.
            val active=NexusNativeAcquisitionJobs.records(c).any{it.optString("targetDerivative")=="E01"&&
                it.optString("state") in setOf("queued","running","waiting")}
            if(active){NexusArtworkLearning.update(c,"Training from Library");return Result.success()}
            val available=NexusLibraryNativeTraining.available(c,source,signal,"E01")
            if(available.prepared.isNotEmpty()){
                signal.throwIfCanceled()
                if(!NexusArtworkLearning.enabled(c))return Result.success()
                val next=available.prepared.first()
                require(next.derivative=="E01")
                NexusPhoneBudget.ready(c,signal)
                NexusLibraryPreparedTraining.dispatch(c,next,signal)
                NexusArtworkLearning.update(c,"Full Artwork training queued · ${next.originals} originals")
            }else if(available.preparation!=null){
                // Only metadata preparation; it does not manufacture a
                // teaching authorization or change the prior training census.
                NexusLibraryNativeTraining.prepare(c,available.preparation)
                NexusArtworkLearning.update(c,"Updating Library training catalogue")
            }else{
                // The user opted in to ongoing Library learning. Prepare the
                // actual image originals from the exact retained observation,
                // even before the full native E09 optimizer is selected. This
                // uses the ordinary observed admission journal and never
                // manufactures the missing independent teaching authority.
                val owner=NexusPartnerBridge.embeddedOwner(c)
                val scope=NexusLibraryNativeTraining.exactSource(source,NexusCorpusConsent.scopes(c,owner))
                val reviewed=scope?.let{NexusNativePreparation.review(c,it)}
                val catalogue=reviewed?.observation?.takeIf{it.capture!=null}
                val existing=catalogue?.let{observation->NexusNativePreparation.records(c).firstOrNull{it.optString("inventoryKey")==observation.key}}
                if(reviewed==null||catalogue==null)NexusArtworkLearning.update(c,"Waiting for the Library catalogue")
                else if(existing!=null){
                    val state=existing.optString("state")
                    val counts=existing.optJSONObject("frontier")?.optJSONObject("inventory")?.optJSONObject("counts")
                    val verified=counts?.optLong("verified")?:0L
                    NexusArtworkLearning.update(c,when(state){
                        "queued","running"->"Preparing original images · $verified verified"
                        "prepared"->"Library evidence ready · $verified verified · waiting for Artwork teaching setup"
                        "paused"->"Library preparation paused"
                        "blocked"->"Library preparation waiting: ${existing.optString("error")}"
                        else->"Waiting for Artwork source preparation"
                    })
                }else if(NexusArtworkLearning.enabled(c)){
                    signal.throwIfCanceled()
                    val id=NexusNativePreparation.startArtwork(c,reviewed)
                    NexusArtworkLearning.update(c,if(id!=null)"Preparing verified Library originals" else "Waiting for an image population")
                }
            }
            Result.success()
        }catch(e:Exception){
            if(isStopped)Result.failure()else{
                NexusArtworkLearning.update(c,"Training waiting: ${e.message?:"native acquisition unavailable"}")
                Result.retry()
            }
        }catch(failure:LinkageError){NexusArtworkLearning.update(c,"Native training unavailable");Result.failure()}
    }
}
