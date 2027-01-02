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
    private fun identity(saved:NexusIntegratedResults.Saved,format:NexusArtworkPlan.Format)="artwork/1/"+saved.locator+"/"+saved.sha+
        if(format==NexusArtworkPlan.Format.PNG)"" else "/"+format.wire
    private fun format(native:JSONObject)=NexusArtworkPlan.Format.fromWire(native.optJSONObject("artworkPlan")?.optString("outputFormat","png")?:"png")
    fun publishedItem(c:Context,saved:NexusIntegratedResults.Saved):NexusRegistry.Item?{
        val selected=format(receipt(c,saved).second)
        return NexusRegistry(c).findSourceIdentity(KIND,"device",identity(saved,selected))?.takeIf{it.mime==selected.mime}
    }
    fun ratingIdentity(c:Context,saved:NexusIntegratedResults.Saved,native:JSONObject?=null):String{
        val selected=format(native?:runCatching{receipt(c,saved).second}.getOrElse{comparisonSource(c,saved,CancellationSignal()).native})
        return NexusRegistry(c).findSourceIdentity(KIND,"device",identity(saved,selected))?.sha256?:saved.sha
    }
    private data class Encoded(val file:File,val sha:String,val bytes:Long)
    /** Convert the already verified full-resolution native master to the
     * explicitly chosen format. No thumbnail/downscale/fake extension and no
     * duplicate PNG Library item. JPEG's white matte is shown in the selector. */
    private fun encode(c:Context,file:File,saved:NexusIntegratedResults.Saved,native:JSONObject,format:NexusArtworkPlan.Format,signal:CancellationSignal):Encoded{
        if(format==NexusArtworkPlan.Format.PNG)return Encoded(file,saved.sha,saved.bytes)
        NexusPhoneBudget.ready(c,signal)
        val w=native.getInt("width");val h=native.getInt("height")
        val bytes=Math.multiplyExact(NexusCanvasCapacity.pixels(w,h),4L)
        val memory=android.app.ActivityManager.MemoryInfo()
        requireNotNull(c.getSystemService(android.app.ActivityManager::class.java)).getMemoryInfo(memory)
        val remaining=(memory.availMem-memory.threshold).coerceAtLeast(0L)
        val required=Math.multiplyExact(bytes,if(format==NexusArtworkPlan.Format.JPEG)2L else 1L)
        require(required<remaining){"Not enough current image memory for the selected export format; the full-resolution PNG master is retained."}
        var decoded:android.graphics.Bitmap?=null;var matte:android.graphics.Bitmap?=null
        val output=File.createTempFile("artwork-export-", "."+format.extension,file.parentFile)
        try{
            signal.throwIfCanceled()
            val source=checkNotNull(android.graphics.BitmapFactory.decodeFile(file.path,android.graphics.BitmapFactory.Options().apply{
                inScaled=false;inPreferredConfig=android.graphics.Bitmap.Config.ARGB_8888
            }));decoded=source
            require(source.width==w&&source.height==h)
            val image=if(format==NexusArtworkPlan.Format.JPEG){
                android.graphics.Bitmap.createBitmap(w,h,android.graphics.Bitmap.Config.ARGB_8888).also{bitmap->
                    matte=bitmap;val canvas=android.graphics.Canvas(bitmap);canvas.drawColor(android.graphics.Color.WHITE)
                    canvas.drawBitmap(source,0f,0f,null);bitmap.setHasAlpha(false)
                }
            }else source
            val codec=if(format==NexusArtworkPlan.Format.WEBP)android.graphics.Bitmap.CompressFormat.WEBP_LOSSLESS else android.graphics.Bitmap.CompressFormat.JPEG
            output.outputStream().use{stream->require(image.compress(codec,if(format==NexusArtworkPlan.Format.JPEG)98 else 100,stream));stream.fd.sync()}
            signal.throwIfCanceled()
            val bounds=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
            android.graphics.BitmapFactory.decodeFile(output.path,bounds)
            require(bounds.outWidth==w&&bounds.outHeight==h&&bounds.outMimeType==format.mime){"Full-resolution export could not be verified"}
            val digest=java.security.MessageDigest.getInstance("SHA-256")
            output.inputStream().use{input->val buffer=ByteArray(65536);while(true){signal.throwIfCanceled();val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n)}}
            return Encoded(output,NexusCorpusProtocol.hex(digest.digest()),output.length()).also{require(it.bytes>0)}
        }catch(e:OutOfMemoryError){output.delete();throw java.io.IOException("Image export needs more available memory; the PNG master is retained.",e)}catch(e:Throwable){output.delete();throw e}finally{matte?.recycle();decoded?.recycle()}
    }
    private fun receipt(c:Context,saved:NexusIntegratedResults.Saved):Pair<File,JSONObject>{
        require(saved.profile in setOf("E01","E02")&&saved.mime=="image/png")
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
        val (file,native)=try{receipt(c,saved)}catch(e:Exception){
            // A real selective transformation has a different quality
            // receipt. Do not treat it as a new five-phase generation.
            val observed=comparisonSource(c,saved,signal);val record=observed.native
            if(!record.optBoolean("artworkCorrection")||record.has("artworkPlan"))throw e
            val regime=record.getJSONObject("review").getJSONObject("regime")
            require(regime.getBoolean("referenceFidelityUsed")&&regime.getString("coverage")=="complete-original-pixels"&&
                regime.getLong("coveredPixels")==NexusCanvasCapacity.pixels(observed.width,observed.height)&&regime.getLong("changedProtectedPixels")==0L)
            observed.file to record
        }
        signal.throwIfCanceled()
        if(native.has("artworkPlan"))require(NexusArtworkPlan().defects(native.getJSONObject("review")).isEmpty())
        val registry=NexusRegistry(c)
        val selected=format(native);val key=identity(saved,selected)
        val existing=registry.findSourceIdentity(KIND,"device",key)
        val item=if(existing!=null){
            check(existing.mime==selected.mime&&registry.retainedOutput(existing))
            if(selected==NexusArtworkPlan.Format.PNG)check(existing.sha256==saved.sha&&existing.length==saved.bytes)
            existing
        }else{
            NexusIntegratedResults.verify(file,saved,signal)
            signal.throwIfCanceled()
            val encoded=encode(c,file,saved,native,selected,signal)
            try{encoded.file.inputStream().use{stream->registry.ingest(stream,
                "Artwork-${saved.sha.take(12)}.${selected.extension}",selected.mime,KIND,"device",key,encoded.bytes,encoded.sha)}}
            finally{if(encoded.file!=file)encoded.file.delete()}
        }
        check(item.mime==selected.mime&&registry.retainedOutput(item))
        if(selected==NexusArtworkPlan.Format.PNG)check(item.sha256==saved.sha&&item.length==saved.bytes)
        signal.throwIfCanceled()
        // This consumes only the normal existing automatic upload scope.
        // Unpublished bytes remain temporary until verified cloud delivery.
        return Delivered(item,NexusCloudPublication.enqueueIfConnected(c,item))
    }
    fun enqueue(c:Context,saved:NexusIntegratedResults.Saved){
        // Original jobs themselves verify recovery/correction before their
        // ordinary Library publication. Do not race autonomous selection.
        if(runCatching{receipt(c,saved).second.has("originalInitiative")}.getOrDefault(false))return
        val job=OneTimeWorkRequestBuilder<NexusArtworkPublicationWorker>()
            .setInputData(workDataOf("id" to saved.id,"file" to saved.file,"sha" to saved.sha,"profile" to saved.profile))
            .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).setRequiresBatteryNotLow(true).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("artwork-library-${saved.id}",ExistingWorkPolicy.KEEP,job)
    }
    /** Independently reopen actual E01 originals, including selective edits
     * and earlier valid PNGs. Missing native observation is unknown, never a
     * fabricated five-pass certificate. Ordinary new publication is still
     * checked by the strict production receipt above. */
    data class ComparisonSource(val file:File,val native:JSONObject,val width:Int,val height:Int)
    fun comparisonSource(c:Context,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):ComparisonSource{
        require(saved.profile in setOf("E01","E02")&&saved.mime=="image/png")
        val (exact,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,saved))
        require(exact==saved);NexusIntegratedResults.verify(file,saved,signal)
        val bounds=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
        android.graphics.BitmapFactory.decodeFile(file.path,bounds)
        require(bounds.outWidth>0&&bounds.outHeight>0&&bounds.outMimeType=="image/png")
        val companion=File(file.parentFile,"receipt.json")
        val native=if(companion.isFile&&companion.canonicalFile==companion.absoluteFile&&companion.length() in 1..8L*1024*1024){
            val observed=JSONObject(companion.readText()).optJSONObject("nativeResult")
            observed?.takeIf{it.optString("encodedSha256")==saved.sha}?:JSONObject()
        }else JSONObject()
        if(native.has("width")||native.has("height"))require(native.getInt("width")==bounds.outWidth&&native.getInt("height")==bounds.outHeight)
        return ComparisonSource(file,native,bounds.outWidth,bounds.outHeight)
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
                .appendPath(inputData.getString("profile")?.also{require(it in setOf("E01","E02"))}?:"E01").appendPath(id).appendPath(file).build()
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
    private fun key(profile:String):String{require(profile in setOf("E01","E02"));return profile.lowercase(java.util.Locale.ROOT)+"-library-learning"}
    private fun prefs(c:Context,profile:String)=c.getSharedPreferences(key(profile),Context.MODE_PRIVATE)
    /** First-use autonomy may enroll already authorized Library learning.
     * Never create a new consent or replace an explicit schedule choice. */
    @Synchronized fun adoptApprovedDefault(c:Context,account:String,profile:String):Boolean{
        val settings=prefs(c,profile)
        if(!NexusSourceScheduleDefault.eligible(settings.contains("enabled")){NexusArtworkTrainingSetup.hasStandingSourceConsent(c,account,profile)})return false
        check(settings.edit().putBoolean("enabled",true).commit());recover(c,profile);return true
    }
    fun automaticEnabled(c:Context,profile:String="E01")=prefs(c,profile).getBoolean("enabled",false)
    fun enabled(c:Context,profile:String="E01")=automaticEnabled(c,profile)||prefs(c,profile).getBoolean("manualRun",false)
    fun allowed(c:Context,profile:String)=enabled(c,profile)||explicitTrain(c,profile)
    fun anyEnabled(c:Context)=allowed(c,"E01")||allowed(c,"E02")
    fun status(c:Context,profile:String="E01")=prefs(c,profile).getString("status","Ready when a training source is approved").orEmpty()
    fun populationSummary(c:Context,profile:String="E01"):String?{
        val account=com.openlocal.office.core.FgTeraboxClient.accounts(c).map{it.scope}.distinct().singleOrNull()?:return null
        val chosen=NexusArtworkTrainingFolder.selection(c,profile,account)
        val retained=NexusNativePreparation.records(c).filter{it.has("artworkPartitionRole")&&it.optString("state")=="prepared"&&it.getJSONObject("frontier").getJSONObject("admission").getJSONObject("artworkPartition").optJSONObject("sourceSelection")?.let{folder->NexusCorpusProtocol.same(folder,chosen)}==true}
            .groupBy{it.getJSONObject("frontier").getJSONObject("admission").getJSONObject("artworkPartition").getString("plan")}
            .values.firstOrNull{rows->rows.size==3&&rows.map{it.getString("artworkPartitionRole")}.toSet()==setOf("construction","development","sealed")}?:return null
        val counts=retained.associate{it.getString("artworkPartitionRole") to it.getJSONObject("frontier").getJSONObject("admission").getLong("count")}
        val witness=retained.first().getJSONObject("frontier").getJSONObject("admission").getJSONObject("artworkPartition")
        val deferred=witness.optLong("deferredCount");val outside=witness.optLong("excludedCount")
        return "Last prepared: ${counts.getValue("construction")} training · ${counts.getValue("development")} development · ${counts.getValue("sealed")} independent review"+
            (if(deferred>0)" · $deferred awaiting source grouping" else "")+(if(outside>0)" · $outside outside selected folder" else "")
    }
    data class PendingCandidate(val job:String,val namespace:String,val revision:String,val sha:String,val bytes:Long)
    fun pendingCandidate(c:Context,profile:String="E01"):PendingCandidate?{
        val accepted=runCatching{NexusIntegratedExecutables.acceptedCorpusHead(c,profile)?.sha}.getOrNull()
        return NexusNativeAcquisitionJobs.records(c).asSequence()
        .filter{it.optString("targetDerivative")==profile&&it.optString("state")=="boundary"&&it.has("materialization")&&!it.has("localLab")}
        .sortedByDescending{it.optLong("updated")}.mapNotNull{row->
            val receipt=row.optJSONObject("receipt")?.optJSONObject("privateCandidate")?:return@mapNotNull null
            if(receipt.optString("protocol")!="nexus-private-acquired-candidate/1"||receipt.opt("signedCandidateReopened")!=true||
                receipt.opt("accepted")!=false||receipt.opt("published")!=false)return@mapNotNull null
            PendingCandidate(row.getString("id"),receipt.getString("namespace"),receipt.getString("revision"),receipt.getString("sha256"),receipt.getLong("bytes"))
        }.firstOrNull()?.takeUnless{it.sha==accepted}
    }
    fun reviewCandidate(c:Context,shown:PendingCandidate,signal:CancellationSignal,profile:String="E01"):Pair<JSONObject,NexusPrivateAcquiredCandidate.Grant>{
        require(pendingCandidate(c,profile)==shown){"Artwork training result changed; refresh its review"}
        val row=checkNotNull(NexusNativeAcquisitionJobs.read(c,shown.job))
        val g=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,row,signal)
        val target=NexusLibraryPreparedTraining.Materialization.read(row.getJSONObject("materialization")).publicGrant(c,g,signal)
        val receipt=row.getJSONObject("receipt").getJSONObject("privateCandidate")
        require(receipt.getString("sha256")==shown.sha&&receipt.getString("revision")==shown.revision&&receipt.getLong("bytes")==shown.bytes)
        signal.throwIfCanceled()
        return receipt to target
    }
    fun update(c:Context,message:String,profile:String="E01"){prefs(c,profile).edit().putString("status",message).apply()}
    internal fun explicitTrain(c:Context,profile:String="E01")=prefs(c,profile).getBoolean("explicitTrain",false)
    internal fun consumeTrain(c:Context,profile:String="E01"){prefs(c,profile).edit().putBoolean("explicitTrain",false).commit()}

    @Synchronized fun trackDispatched(c:Context,id:String,profile:String="E01"){
        val row=NexusNativeAcquisitionJobs.read(c,id)?:return
        require(row.optString("targetDerivative")==profile)
        prefs(c,profile).edit().putString("automaticJob",id).putLong("automaticGeneration",row.getLong("generation")).putBoolean("automaticPaused",false).commit()
        if(!allowed(c,profile))pauseDispatched(c,profile)
    }
    @Synchronized private fun pauseDispatched(c:Context,profile:String){
        val state=prefs(c,profile);val id=state.getString("automaticJob",null)?:return
        val row=NexusNativeAcquisitionJobs.read(c,id)?:return
        if(row.optString("targetDerivative")!=profile||row.optLong("generation")!=state.getLong("automaticGeneration",-1)||row.optString("state") !in setOf("queued","running","waiting"))return
        NexusNativeAcquisitionJobs.pause(c,id)
        val paused=NexusNativeAcquisitionJobs.read(c,id)?:return
        if(paused.optString("state")=="paused")state.edit().putLong("automaticGeneration",paused.getLong("generation")).putBoolean("automaticPaused",true).commit()
    }
    /** Only resume a job paused by this switch, never a manually paused or
     * changed run. The ordinary exact Library review still owns resumption. */
    @Synchronized fun resumeDispatched(c:Context,choices:List<NexusLibraryNativeTraining.Review>,signal:CancellationSignal,profile:String="E01"):Boolean{
        val state=prefs(c,profile);if(!allowed(c,profile)||!state.getBoolean("automaticPaused",false))return false
        val id=state.getString("automaticJob",null)?:return false;val generation=state.getLong("automaticGeneration",-1)
        val choice=choices.singleOrNull{it.job.id==id&&it.job.generation==generation&&it.job.derivative==profile}?:return false
        signal.throwIfCanceled();NexusNativeAcquisitionJobs.resumeFromCloudLibrary(c,choice,signal);trackDispatched(c,id,profile);return true
    }
    @Synchronized fun set(c:Context,on:Boolean,account:String?=null,profile:String="E01"){
        if(on){NexusArtworkTrainingSetup.request(c,account,profile);update(c,"Preparing Library training",profile)}
        prefs(c,profile).edit().putBoolean("enabled",on).putBoolean("explicitTrain",on).putBoolean("manualRun",false).commit()
        if(on){
            recover(c,profile)
            kick(c,profile)
        }else{
            WorkManager.getInstance(c).cancelUniqueWork(key(profile))
            WorkManager.getInstance(c).cancelUniqueWork("${key(profile)}-first")
            NexusArtworkPartitions.stop(c,profile)
            NexusArtworkLocalizerJobs.stop(c,profile)
            if(!anyEnabled(c))NexusNativePreparation.stopArtwork(c)
            pauseDispatched(c,profile)
        }
    }
    /** Source/schedule controls never manufacture a manual start. */
    @Synchronized fun automaticOnly(c:Context,on:Boolean,account:String?,profile:String){
        if(on)NexusArtworkTrainingSetup.request(c,account,profile)
        prefs(c,profile).edit().putBoolean("enabled",on).commit()
        if(on)recover(c,profile) else WorkManager.getInstance(c).cancelUniqueWork(key(profile))
    }
    @Synchronized fun startNow(c:Context,account:String?,profile:String){
        NexusArtworkTrainingSetup.request(c,account,profile)
        prefs(c,profile).edit().putBoolean("manualRun",true).putBoolean("explicitTrain",true).putString("status","Preparing Library training").commit()
        kick(c,profile)
    }
    fun kick(c:Context,profile:String="E01"){
        if(!allowed(c,profile))return
        WorkManager.getInstance(c).enqueueUniqueWork("${key(profile)}-first",ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<NexusArtworkLearningWorker>().setInputData(workDataOf("profile" to profile)).setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true)
                .setRequiresStorageNotLow(true).setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build()).build())
    }
    private fun constraints()=Constraints.Builder().setRequiresCharging(true).setRequiresDeviceIdle(true).setRequiresBatteryNotLow(true)
        .setRequiresStorageNotLow(true).setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build()
    internal fun finishManualIfIdle(c:Context,profile:String):Boolean{
        if(automaticEnabled(c,profile)||explicitTrain(c,profile))return false
        if(prefs(c,profile).getBoolean("manualRun",false)){prefs(c,profile).edit().putBoolean("manualRun",false).commit();return true}
        return false
    }
    fun recover(c:Context,profile:String="E01"){
        if(!automaticEnabled(c,profile)){if(allowed(c,profile))kick(c,profile);return}
        val work=PeriodicWorkRequestBuilder<NexusArtworkLearningWorker>(15,TimeUnit.MINUTES)
            .setInputData(workDataOf("profile" to profile)).setConstraints(constraints()).build()
        WorkManager.getInstance(c).enqueueUniquePeriodicWork(key(profile),ExistingPeriodicWorkPolicy.UPDATE,work)
    }
}
class NexusArtworkLearningWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext
        val profile=inputData.getString("profile")?:"E01"
        require(profile in setOf("E01","E02"))
        fun update(message:String)=NexusArtworkLearning.update(c,message,profile)
        if(!NexusArtworkLearning.allowed(c,profile))return Result.success()
        val learning=NexusBackgroundLearningDemand.observe(c,signal)
        return try{
            signal.throwIfCanceled()
            learning.promoteIfLong{setForegroundAsync(NexusBackgroundLearningDemand.foreground(c,"artwork-$profile",profile))}
            // Preference is a separate optional learned decision, with its
            // own held-out evidence; its absence never blocks full training.
            if(profile=="E01")runCatching{NexusArtworkPreference.refresh(c,signal)}
            signal.throwIfCanceled()
            val source=com.openlocal.office.core.FgTeraboxClient.accounts(c).map{it.scope}.distinct().singleOrNull()
            if(source==null){update("Waiting for the Library connection");return Result.success()}
            // Never undo a manual stop or start a competing optimizer. Active
            // full native jobs already continue through their own journal.
            val active=NexusNativeAcquisitionJobs.records(c).firstOrNull{it.optString("targetDerivative")==profile&&
                it.optString("state") in setOf("queued","running","waiting")}
            if(active!=null&&active.has("localLab")&&NexusArtworkTrainingSetup.hasStandingSourceConsent(c,source,profile)){
                // A source-approved owner course takes precedence over the
                // neutral public cold-start experiment; retain its journal.
                NexusNativeAcquisitionJobs.pause(c,active.getString("id"))
            }else if(active!=null){NexusArtworkLearning.consumeTrain(c,profile);update(
                NexusNativeAdvancePolicy.initializationText(active.optJSONObject("receipt"))?:"Training from Library");return Result.success()}
            if(NexusArtworkLearning.finishManualIfIdle(c,profile))return Result.success()
            // Only the exact owner-accepted Artwork edition can qualify its
            // optional independent learned localization specialist.
            try{NexusArtworkLocalizerJobs.schedule(c,profile,signal)}catch(error:Exception){signal.throwIfCanceled()}
            if(!NexusArtworkLearning.explicitTrain(c,profile)&&NexusArtworkLearning.pendingCandidate(c,profile)!=null){
                update("A learned Artwork candidate is ready for review; the accepted edition remains available")
                return Result.success()
            }
            val available=NexusLibraryNativeTraining.available(c,source,signal,profile)
            val matchingChoices=available.choices.filter{choice->
                val row=NexusNativeAcquisitionJobs.read(c,choice.job.id)?:return@filter false
                val grant=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,row,signal)
                NexusArtworkTrainingSetup.matchesSelection(c,grant,profile,source)
            }
            if(NexusArtworkLearning.resumeDispatched(c,matchingChoices,signal,profile)){
                update("Resuming exact Artwork Library training");return Result.success()
            }
            if(NexusArtworkLearning.explicitTrain(c,profile)&&matchingChoices.isNotEmpty()){
                val choice=matchingChoices.singleOrNull()
                if(choice!=null){
                    signal.throwIfCanceled();NexusNativeAcquisitionJobs.resumeFromCloudLibrary(c,choice,signal)
                    NexusArtworkLearning.trackDispatched(c,choice.job.id,profile);NexusArtworkLearning.consumeTrain(c,profile)
                    update("Resuming Artwork training from its saved checkpoint");return Result.success()
                }
                update("Several saved Artwork runs exist; choose the one to continue in Saved training and progress.")
                return Result.success()
            }
            // A Train click records the owner's teaching instruction. After
            // preparing the independently observed original populations, the
            // independent signed image source supplies the entire native setup.
            // Legacy explicitly imported approvals are still reusable.
            val exactScope=NexusLibraryNativeTraining.exactSource(source,NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))
            val exactCatalogue=exactScope?.let{NexusLibraryInventory.preparedObservation(c,it.id)}?.takeIf{it.capture!=null}
            val previous=if(exactScope!=null&&exactCatalogue!=null)NexusArtworkTrainingSetup.artworkCourseParent(c,exactScope.account,
                NexusLibraryPreparedTraining.capture(exactScope,exactCatalogue).capturePin,signal,profile)else null
            var prepared=available.prepared.filter{choice->
                // A legacy saved new-initialization draft must never replace
                // a genuinely completed cumulative Artwork history.
                val row=NexusLibraryPreparedTraining.read(c,choice.id)?:return@filter false
                val grant=NexusNativeAcquisition.parse(NexusNativeMigration.readText(c,android.net.Uri.parse(row.getString("grantUri")),signal))
                NexusArtworkTrainingSetup.matchesSelection(c,grant,profile,source)&&
                    (previous==null||grant.request.optJSONObject("incrementalParent")?.let{NexusCorpusProtocol.same(it,previous.request())}==true)
            }
            if(prepared.isEmpty()&&exactScope!=null&&exactCatalogue!=null){
                // A manual stop is not a request for another competing run.
                val paused=NexusNativeAcquisitionJobs.records(c).any{it.optString("targetDerivative")==profile&&it.optString("state")=="paused"&&!it.has("localLab")}
                if(!paused||NexusArtworkLearning.explicitTrain(c,profile)){
                    when(NexusArtworkTrainingSetup.advance(c,exactScope,exactCatalogue,signal,profile)){
                        NexusArtworkTrainingSetup.State.PREPARED->{
                            prepared=NexusLibraryPreparedTraining.choices(c,exactScope,exactCatalogue,signal,profile).ready
                        }
                        NexusArtworkTrainingSetup.State.ALREADY_STARTED->{update(if(NexusArtworkLearning.pendingCandidate(c,profile)!=null)"A learned Artwork candidate is ready for visual review" else "This Library revision already has a retained Artwork training run");return Result.success()}
                        NexusArtworkTrainingSetup.State.NO_NEW_ORIGINALS->{update("Artwork is current · no new or changed learning originals");return Result.success()}
                        NexusArtworkTrainingSetup.State.NO_CONSENT,NexusArtworkTrainingSetup.State.WAITING_POPULATION->Unit
                    }
                }
            }
            if(prepared.isNotEmpty()){
                signal.throwIfCanceled()
                if(!NexusArtworkLearning.allowed(c,profile))return Result.success()
                val next=prepared.first()
                require(next.derivative==profile)
                NexusPhoneBudget.ready(c,signal)
                val dispatched=NexusLibraryPreparedTraining.dispatch(c,next,signal)
                NexusArtworkLearning.trackDispatched(c,dispatched,profile)
                NexusArtworkLearning.consumeTrain(c,profile)
                update("Full Artwork training queued · ${next.originals} originals")
            }else if(available.preparation!=null){
                // Only metadata preparation; it does not manufacture a
                // teaching authorization or change the prior training census.
                NexusLibraryNativeTraining.prepare(c,available.preparation)
                update("Updating Library training catalogue")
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
                val existing=catalogue?.let{observation->NexusNativePreparation.records(c).firstOrNull{it.optString("inventoryKey")==observation.key&&!it.has("artworkPartitionRole")&&it.optInt("artworkRecipeRevision")==NexusNativePreparation.ARTWORK_RECIPE_REVISION}}
                if(reviewed==null||catalogue==null)update("Waiting for the Library catalogue")
                else if(existing!=null){
                    val state=existing.optString("state")
                    val counts=existing.optJSONObject("frontier")?.optJSONObject("inventory")?.optJSONObject("counts")
                    val verified=counts?.optLong("verified")?:0L
                    update(when(state){
                        "queued","running"->"Preparing original images · $verified verified"
                        "prepared"->{
                            NexusArtworkPartitions.schedule(c,existing,profile)
                            NexusArtworkLearning.status(c,profile).takeIf{it.contains("Artwork")&&it.contains("population")}?:"Preparing independent Artwork populations"
                        }
                        "paused"->if(NexusNativePreparation.resumeArtworkStopped(c,existing.getString("id")))"Resuming verified Library original preparation" else "Library preparation paused"
                        "blocked"->"Library preparation waiting: ${existing.optString("error")}"
                        else->"Waiting for Artwork source preparation"
                    })
                }else if(NexusArtworkLearning.allowed(c,profile)){
                    signal.throwIfCanceled()
                    val id=NexusNativePreparation.startArtwork(c,reviewed)
                    update(if(id!=null)"Preparing verified Library originals" else "Waiting for an image population")
                }
            }
            // The complete native optimizer remains first priority. Use a
            // quiet charging activation to learn the owner's actual rated
            // construction originals when no full job is competing.
            if(profile=="E01"&&!NexusNativeAcquisitionJobs.records(c).any{it.optString("targetDerivative")==profile&&it.optString("state") in setOf("queued","running","waiting")}){
                runCatching{NexusArtworkLibraryPreferenceCollector.advance(c,source,signal)}.onFailure{error->
                    signal.throwIfCanceled()
                    NexusArtworkPreference.collectionStatus(c,"Rated Library study waiting: "+(error.message?:"native observation unavailable"))
                }
                signal.throwIfCanceled()
            }
            Result.success()
        }catch(e:Exception){
            if(isStopped||!NexusArtworkLearning.allowed(c,profile))Result.success()else{
                update("Training waiting: ${e.message?:"native acquisition unavailable"}")
                Result.retry()
            }
        }catch(failure:LinkageError){update("Native training unavailable");Result.failure()}
        finally{learning.close()}
    }
}
