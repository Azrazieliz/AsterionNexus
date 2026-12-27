package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONObject
import java.io.File

/**
 * Normal Train leaves its construction-only fitted localizer alongside the
 * signed acquired checkpoint. Only a subsequently accepted exact serving
 * edition can open the separately authorized evaluation populations.
 */
internal object NexusArtworkLocalizerJobs {
    private val p=NexusCorpusProtocol
    private fun file(c:Context,sha:String,fit:String):AtomicFile{
        require(p.sha.matches(sha)&&p.sha.matches(fit))
        val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-artwork-localizer-evaluation")
        require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdirs()||dir.isDirectory))
        return AtomicFile(File(dir,"$sha-$fit.signed"))
    }
    private fun tag(profile:String)="nexus-artwork-localizer-profile:$profile"
    fun stop(c:Context,profile:String){
        require(profile in setOf("E01","E02"))
        WorkManager.getInstance(c).cancelAllWorkByTag(tag(profile))
    }
    private fun candidate(row:JSONObject)=row.optJSONObject("receipt")?.optJSONObject("privateCandidate")
    private fun requestPin(g:NexusNativeAcquisition.Grant)=p.digest(JSONObject().put("request",g.request)
        .put("bindings",g.bindings).put("evaluationBindings",g.evaluationBindings))
    private fun frozen(c:Context,g:NexusNativeAcquisition.Grant):JSONObject?{
        val row=NexusArtworkLocalizerConstruction.frozen(c,g.job)?:return null
        require(row.getString("job")==g.job&&row.getString("profile")==g.sourceProfile&&
            row.getString("requestPin")==requestPin(g))
        val actual=JSONObject(row.getString("frozenReceipt"))
        require(actual.getString("schema")=="asterion.artwork-identity-localizer-construction-fit/1"&&
            actual.getString("job")==g.job&&actual.getString("derivative")==g.sourceProfile&&
            actual.getBoolean("evaluationAccessed")==false&&!actual.getBoolean("accepted"))
        val fit=actual.getJSONObject("frozen")
        require(fit.getString("schema")=="asterion.artwork-identity-localizer-frozen-fit/1"&&
            !fit.getBoolean("evaluationAccessed")&&p.sha.matches(fit.getString("digest")))
        val partitions=fit.getJSONArray("sourcePartitions");require(partitions.length()==2)
        val roots=row.getJSONObject("sourceRoots")
        fun exactRoots(a:org.json.JSONArray)= (0 until a.length()).map{a.getString(it)}.toSet()
            .also{require(it.size==a.length()&&it.isNotEmpty()&&it.all(p.sha::matches))}
        for((index,role) in listOf("reference","fit").withIndex()){
            val selected=partitions.getJSONObject(index)
            require(selected.getString("partition")=="construction"&&
                exactRoots(selected.getJSONArray("originals"))==exactRoots(roots.getJSONArray(role)))
        }
        return row
    }
    fun schedule(c:Context,profile:String,s:CancellationSignal){
        if(!NexusArtworkLearning.enabled(c,profile))return
        val pin=NexusIntegratedExecutables.acceptedCorpusHead(c,profile)?:return
        val row=NexusNativeAcquisitionJobs.records(c).firstOrNull{
            it.optString("targetDerivative")==profile&&candidate(it)?.optString("sha256")==pin.sha
        }?:return
        val g=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,row,s)
        val frozen=frozen(c,g)?:run{
            if(!NexusArtworkLocalizerConstruction.unavailable(c,g.job))
                NexusArtworkLocalizerConstruction.enqueue(c,row.getString("id"))
            return
        }
        val fit=p.digest(frozen.getString("frozenReceipt"))
        for(transfer in listOf(false,true)){
            val outcomeKey=if(transfer)p.digest("$fit/whole-held-identity/1") else fit
            if(NexusPhoneReview.load(file(c,pin.sha,outcomeKey))!=null)continue
            val work=OneTimeWorkRequestBuilder<NexusArtworkLocalizerWorker>().setInputData(workDataOf(
                "profile" to profile,"producer" to pin.sha,"row" to row.getString("id"),"fit" to fit,"transfer" to transfer))
                .addTag(tag(profile))
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
                    .setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            WorkManager.getInstance(c).enqueueUniqueWork("nexus-artwork-localizer:"+pin.sha+":"+outcomeKey,ExistingWorkPolicy.KEEP,work)
        }
    }
    fun run(c:Context,profile:String,sha:String,rowId:String,fit:String,s:CancellationSignal,transfer:Boolean=false){
        if(!NexusArtworkLearning.enabled(c,profile))return
        val pin=NexusIntegratedExecutables.acceptedCorpusHead(c,profile)?:return
        if(pin.sha!=sha)return
        val outcome=file(c,sha,if(transfer)p.digest("$fit/whole-held-identity/1")else fit)
        if(NexusPhoneReview.load(outcome)!=null)return
        val row=NexusNativeAcquisitionJobs.read(c,rowId)?:return
        require(row.getString("targetDerivative")==profile&&candidate(row)?.getString("sha256")==sha)
        val g=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,row,s)
        val frozen=frozen(c,g)?:return
        val source=frozen.getString("frozenReceipt")
        require(p.digest(source)==fit)
        s.throwIfCanceled()
        val artifact=NexusArtworkLocalizerEvaluation.evaluate(c,pin,g,source,s,transfer)
        s.throwIfCanceled()
        if(!NexusArtworkLearning.enabled(c,profile)||NexusIntegratedExecutables.acceptedCorpusHead(c,profile)!=pin)return
        val admitted=artifact?.let{NexusArtworkSubjectLocalization.retain(c,pin,it,s)}
        NexusPhoneReview.save(outcome,JSONObject().put("schema","nexus.artwork-localizer-evaluation-outcome/1")
            .put("producer",sha).put("fit",fit).put("nativeJob",g.job).put("wholeIdentityTransfer",transfer).put("tentativeArtifact",admitted?:JSONObject.NULL)
            .put("productionQualityAccepted",false).put("state",if(admitted==null)"not-qualified" else "tentative-guidance"))
    }
}

class NexusArtworkLocalizerWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val profile=inputData.getString("profile")?:return Result.failure()
        val producer=inputData.getString("producer")?:return Result.failure()
        val row=inputData.getString("row")?:return Result.failure()
        val fit=inputData.getString("fit")?:return Result.failure()
        val c=applicationContext
        val demand=NexusBackgroundLearningDemand.observe(c,signal)
        return try{
            demand.promoteIfLong{setForegroundAsync(NexusBackgroundLearningDemand.foreground(c,producer,profile))}
            NexusIntegratedExecutables.learningLease(c,profile){
                NexusArtworkLocalizerJobs.run(c,profile,producer,row,fit,signal,inputData.getBoolean("transfer",false))
            }
            Result.success()
        }catch(error:Exception){
            if(signal.isCanceled||isStopped||NexusResidentBudget.retryablePressure(error))Result.retry()
            else Result.failure()
        }finally{demand.close()}
    }
}
