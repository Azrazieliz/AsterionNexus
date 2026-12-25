package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.work.*
import org.json.JSONObject
import java.io.File

/** The File Creator's future test-driven curriculum. A rated file is a
 * source of owner preference, never proof of its asserted facts. Reopen
 * its exact independent signed closure before retaining measured feedback;
 * this is an evidence bank and does not start E09 itself. */
internal object NexusCreatorLabFeedback {
    private val p=NexusCorpusProtocol
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-creator-lab-feedback").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()))
    }
    private fun record(c:Context,sha:String)=AtomicFile(File(root(c),"$sha.signed").also{require(p.sha.matches(sha)&&it.canonicalFile==it)})
    fun enqueue(c:Context,pin:NexusPrivateReviewSource.Binding){
        if(pin.kind!="knowledge"||pin.profile=="K07")return
        val work=OneTimeWorkRequestBuilder<NexusCreatorLabFeedbackWorker>().setInputData(workDataOf("namespace" to pin.namespace,"sha" to pin.sha))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-creator-lab-feedback:"+pin.sha,ExistingWorkPolicy.KEEP,work)
    }
    fun verify(c:Context,pin:NexusPrivateReviewSource.Binding,s:CancellationSignal):JSONObject{
        val row=NexusKnowledgeFiles.metadata(c,pin)
        val existing=NexusPhoneReview.load(record(c,pin.sha))
        if(existing!=null){
            require(existing.getString("revision")==pin.revision&&existing.getString("namespace")==pin.namespace)
            return existing
        }
        val measured=NexusVisualKnowledge.read(c,pin,s){native->
            val closure=JSONObject(native.request("{\"method\":\"verifyClosure\",\"semanticTables\":true}"))
            require(closure.getBoolean("complete")&&closure.getJSONObject("report").getString("signedManifestChunk")==row.getString("manifestChunk"))
            val cap=JSONObject(native.request("{\"method\":\"capabilities\"}"))
            require(cap.getString("namespace")==pin.namespace&&cap.getString("revision")==pin.revision&&
                cap.getString("profile")==pin.profile&&cap.getString("authority")=="Authorized"&&!cap.getBoolean("edit"))
            val query=JSONObject().put("method","nativeQuery").put("operation","manifestMetadata")
                .put("namespace",pin.namespace).put("revision",pin.revision).put("manifestChunk",row.getString("manifestChunk"))
            val manifest=JSONObject(native.request(query.toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("revision")==pin.revision&&manifest.getString("namespace")==pin.namespace)
            val root=manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            query.remove("manifestChunk")
            val objects=JSONObject(native.request(query.put("operation","get").put("kind","objects").put("id",root).toString()))
            require(objects.getJSONArray("records").length()==1&&objects.getJSONArray("records").getJSONObject(0).getString("id")==root)
            JSONObject().put("schema","nexus.creator-laboratory-observation/1").put("namespace",pin.namespace).put("revision",pin.revision)
                .put("sha256",pin.sha).put("profile",pin.profile).put("manifestChunk",row.getString("manifestChunk"))
                .put("nativeClosureVerified",true).put("profileObject",root).put("manifestDigest",p.digest(manifest))
                .put("semanticAssertionTruthVerified",false).put("productionQualityAccepted",false)
        }
        row.optString("producerSha256").takeIf(p.sha::matches)?.let{sha->
            val producer=runCatching{NexusIntegratedExecutables.retainedBinding(c,"E09",sha)}.getOrNull()
            if(producer!=null&&producer.namespace==row.optString("producer")&&producer.revision==row.optString("producerRevision"))
                measured.put("creatorSha256",sha).put("creatorRevision",producer.revision).put("creatorNamespace",producer.namespace)
        }
        s.throwIfCanceled();NexusPhoneReview.save(record(c,pin.sha),measured);return measured
    }
    fun ranked(c:Context,s:CancellationSignal):List<JSONObject>{
        // Scores are read from the same authoritative rating store each time;
        // clearing or revising one does not duplicate its training weight.
        return NexusKnowledgeRatings.rated(c,s).filter{it.pin.profile!="K07"}.mapNotNull{rated->
            s.throwIfCanceled()
            val test=NexusPhoneReview.load(record(c,rated.pin.sha))?:return@mapNotNull null
            require(test.getString("namespace")==rated.pin.namespace&&test.getString("revision")==rated.pin.revision)
            p.copy(test).put("ownerRating",rated.score)
        }
    }
}
class NexusCreatorLabFeedbackWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val namespace=inputData.getString("namespace")?:return Result.failure()
        val sha=inputData.getString("sha")?:return Result.failure()
        return try{
            val row=NexusKnowledgeFiles.resolve(applicationContext,namespace,sha)
            val pin=NexusKnowledgeFiles.binding(row)
            if(NexusKnowledgeRatings.get(applicationContext,pin)<0)return Result.success()
            NexusCreatorLabFeedback.verify(applicationContext,pin,signal)
            Result.success()
        }catch(_:android.os.OperationCanceledException){Result.retry()}
        catch(_:Exception){if(runAttemptCount<3)Result.retry()else Result.failure()}
    }
}
