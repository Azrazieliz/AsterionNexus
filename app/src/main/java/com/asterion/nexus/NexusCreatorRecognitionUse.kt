package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONObject
import java.io.File

/** The existing owner Review already checked the immutable original and
 * actual native candidate checkpoint. Persist that exact witness and defer
 * the inexpensive independent K01 metadata readback; never reopen the
 * source image or execute recognition again. */
internal object NexusCreatorRecognitionUse {
    private val p=NexusCorpusProtocol
    private fun pending(c:Context,event:String)=AtomicFile(File(c.noBackupFilesDir.canonicalFile,"creator-recognition-use-$event.signed").also{
        require(p.uuid.matches(event)&&it.canonicalFile==it)
    })
    fun capture(c:Context,receipt:JSONObject,teaching:List<JSONObject>,row:Long,s:CancellationSignal){
        val scope=NexusCreatorRecognitionUseCore.scope(receipt);val event=receipt.getString("event")
        NexusCreatorDownstreamFeedback.markRecognitionReview(c,scope,event,row)
        val producer=NexusIntegratedExecutables.coreRecognitionPin(c)?:return
        if(producer.namespace!=receipt.getString("namespace")||producer.revision!=receipt.getString("revision"))return
        val evidence=teaching.mapNotNull{NexusCreatorRecognitionUseCore.bind(receipt,it)}.singleOrNull()?:return
        s.throwIfCanceled()
        val body=JSONObject().put("schema","nexus.creator-downstream-recognition-pending/1").put("reviewScope",scope)
            .put("event",event).put("eventRow",row).put("consumerNamespace",producer.namespace).put("consumerRevision",producer.revision)
            .put("consumerSha256",producer.sha).put("evidence",evidence)
        NexusPhoneReview.save(pending(c,event),body)
        val work=OneTimeWorkRequestBuilder<NexusCreatorRecognitionUseWorker>().setInputData(workDataOf("event" to event))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-creator-recognition-use:$event",ExistingWorkPolicy.KEEP,work)
    }
    fun verify(c:Context,event:String,s:CancellationSignal){
        val pending=pending(c,event);val value=NexusPhoneReview.load(pending)?:return
        require(value.getString("schema")=="nexus.creator-downstream-recognition-pending/1"&&value.getString("event")==event)
        val scope=value.getString("reviewScope");val row=value.getLong("eventRow")
        if(!NexusCreatorDownstreamFeedback.currentRecognitionReview(c,scope,event,row)){pending.delete();return}
        val producer=NexusIntegratedExecutables.retainedBinding(c,"E08",value.getString("consumerSha256"))
        require(producer.namespace==value.getString("consumerNamespace")&&producer.revision==value.getString("consumerRevision"))
        val evidence=value.getJSONObject("evidence");val link=evidence.getJSONObject("characterLink")
        val selected=NexusKnowledgeFiles.resolveAssociatedCharacter(c,NexusKnowledgeQuestions.CharacterLink(
            link.getString("namespace"),link.getString("revision"),link.getString("manifestChunk")),s)?:return
        val pin=NexusKnowledgeFiles.binding(selected)
        val measured=NexusPhoneBudget.exclusive(c,s){
            NexusVisualKnowledge.read(c,pin,s){reader->
                fun query(op:String)=JSONObject().put("method","nativeQuery").put("operation",op)
                    .put("namespace",pin.namespace).put("revision",pin.revision)
                val manifest=JSONObject(reader.request(query("manifestMetadata").put("manifestChunk",link.getString("manifestChunk")).toString()))
                require(manifest.getBoolean("complete")&&manifest.getString("namespace")==pin.namespace&&manifest.getString("revision")==pin.revision&&manifest.getString("profile")=="K01")
                val id=manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
                if(id!=link.getString("object"))return@read null
                fun get(pointer:String):Any?{
                    val rows=JSONObject(reader.request(query("get").put("kind","objects").put("id",id).put("pointer",pointer).put("limit",1).toString())).getJSONArray("records")
                    require(rows.length()==1&&rows.getJSONObject(0).getString("id")==id)
                    return rows.getJSONObject(0).opt("value")
                }
                val identity=get("/payload/data/character/identity") as? JSONObject?:return@read null
                val refs=get("/payload/data/referenceCustody") as? org.json.JSONArray?:return@read null
                NexusCreatorRecognitionUseCore.qualify(evidence,identity,refs)
            }
        }?:return
        measured.put("reviewScope",scope).put("event",event).put("eventRow",row)
            .put("consumerProfile","E08").put("consumerNamespace",producer.namespace).put("consumerRevision",producer.revision)
            .put("consumerSha256",producer.sha)
        NexusCreatorDownstreamFeedback.retainRecognition(c,pin,evidence.getString("originalSha256"),measured,s)
        pending.delete()
    }
}
class NexusCreatorRecognitionUseWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val event=inputData.getString("event")?:return Result.failure()
        return try{
            NexusCreatorRecognitionUse.verify(applicationContext,event,signal);Result.success()
        }catch(_:android.os.OperationCanceledException){Result.retry()}
        catch(_:Exception){if(runAttemptCount<3)Result.retry()else Result.failure()}
    }
}
