package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Feed actual retained production evidence to the exact Knowledge it used.
 * This is a private work queue, not another Knowledge store. A source
 * receipt never approves itself and unbound files never receive it. */
internal object NexusKnowledgeObservationQueue {
    private val p=NexusCorpusProtocol
    data class Ref(val profile:String,val namespace:String,val revision:String,val sha:String)
    internal fun references(source:JSONObject):List<Ref>{
        val refs=linkedSetOf<Ref>()
        fun walk(value:Any?,depth:Int){
            if(depth>64)return
            when(value){
                is JSONObject->{
                    val profile=value.optString("profile");val ns=value.optString("namespace")
                    val revision=value.optString("revision");val sha=value.optString("sha256",value.optString("sha"))
                    if(profile in setOf("K01","K02","K03","K04","K05","K06")&&p.uuid.matches(ns)&&p.sha.matches(revision)&&p.sha.matches(sha))
                        refs.add(Ref(profile,ns,revision,sha))
                    for(key in value.keys())walk(value.opt(key),depth+1)
                }
                is JSONArray->for(i in 0 until value.length())walk(value.opt(i),depth+1)
            }
        }
        val production=source.optJSONObject("nativeResult")?:return emptyList()
        for(key in listOf("knowledge","artworkKnowledgeEvidence","rules","knowledgeEvidence","knowledgePins","knowledgeSelections")){
            walk(production.opt(key),0)
        }
        // Some direct native products retain their actual Knowledge closure
        // within the verified studio receipt instead of the top-level record.
        for(key in listOf("geometryStudio","animationStudio","soundStudio","voiceStudio","writingStudio","signedTask")){
            val studio=production.optJSONObject(key)?:continue
            for(field in listOf("knowledge","knowledgeEvidence","knowledgePins"))walk(studio.opt(field),0)
        }
        return refs.toList()
    }
    fun enqueue(c:Context,id:String,bytes:ByteArray){
        require(p.uuid.matches(id))
        val row=JSONObject(bytes.toString(Charsets.UTF_8))
        if(references(row).none{ref->
            (row.optString("profile")=="E07"&&ref.profile=="K02")||
                (row.optString("profile")=="E04"&&ref.profile=="K06")||
                (row.optString("profile")=="E05"&&ref.profile=="K05")||
                (ref.profile=="K05"&&NexusCreatorDownstreamFeedback.hasArtistVoiceUse(row))||
                (ref.profile=="K03"&&NexusCreatorDownstreamFeedback.hasArtworkUse(row))||
                (ref.profile=="K04"&&NexusCreatorDownstreamFeedback.hasRegionalStyleUse(row))||
                NexusKnowledgeFiles.current(c,ref.namespace)?.let{NexusKnowledgeFiles.canEvolveLocally(c,it)}==true
        })return
        val digest=p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
        val work=OneTimeWorkRequestBuilder<NexusKnowledgeObservationWorker>().setInputData(workDataOf("id" to id,"sha" to digest))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-knowledge-observation:$id:$digest",ExistingWorkPolicy.KEEP,work)
    }
    internal class Ledger(c:Context):SQLiteOpenHelper(c,"nexus-knowledge-observation-ledger.db",null,1){
        override fun onCreate(db:SQLiteDatabase){db.execSQL("CREATE TABLE observed(namespace TEXT NOT NULL, law TEXT NOT NULL, evidence TEXT NOT NULL, PRIMARY KEY(namespace,law,evidence))")}
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("No Knowledge observation migration")
        fun has(ns:String,law:String,sha:String)=readableDatabase.rawQuery("SELECT 1 FROM observed WHERE namespace=? AND law=? AND evidence=?",arrayOf(ns,law,sha)).use{it.moveToFirst()}
        fun remember(ns:String,law:String,sha:String){
            writableDatabase.insertWithOnConflict("observed",null,ContentValues().apply{put("namespace",ns);put("law",law);put("evidence",sha)},SQLiteDatabase.CONFLICT_IGNORE)
        }
    }
}
class NexusKnowledgeObservationWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext
        val id=inputData.getString("id")?:return Result.failure()
        val sha=inputData.getString("sha")?:return Result.failure()
        try{
            val receipt=NexusIntegratedResults.evolutionReceipt(c,id,sha,signal)
            val producer=receipt.getString("profile")
            var retry=false
            NexusKnowledgeObservationQueue.Ledger(c).use{ledger->
                for(ref in NexusKnowledgeObservationQueue.references(receipt)){
                    signal.throwIfCanceled()
                    // Creator evidence is independent of permission to
                    // modify the Knowledge. A retained downstream use never
                    // becomes a self-accepted training example.
                    if(producer=="E07"&&ref.profile=="K02"||producer=="E04"&&ref.profile=="K06"||
                        producer=="E05"&&ref.profile=="K05"||
                        ref.profile=="K05"&&NexusCreatorDownstreamFeedback.hasArtistVoiceUse(receipt)||
                        ref.profile=="K03"&&NexusCreatorDownstreamFeedback.hasArtworkUse(receipt)||
                        ref.profile=="K04"&&NexusCreatorDownstreamFeedback.hasRegionalStyleUse(receipt)){
                        try{NexusCreatorDownstreamFeedback.collect(c,ref,receipt,sha,signal)}
                        catch(cancel:android.os.OperationCanceledException){throw cancel}
                        catch(e:Exception){retry=true}
                    }
                    try{
                        if(NexusKnowledgeFiles.current(c,ref.namespace)?.let{NexusKnowledgeFiles.canEvolveLocally(c,it)}!=true)continue
                        val used=NexusKnowledgeFiles.resolve(c,ref.namespace,ref.sha)
                        val usedPin=NexusKnowledgeFiles.binding(used)
                        require(usedPin.profile==ref.profile&&usedPin.revision==ref.revision)
                        val row=checkNotNull(NexusKnowledgeFiles.current(c,ref.namespace))
                        val descriptor=NexusKnowledgeEvolution.describe(c,row,signal)
                        val laws=descriptor.optJSONObject("evolutionOperations")?:continue
                        for(law in laws.keys().asSequence().toList()){
                            val declaration=laws.getJSONObject(law)
                            val accepted=declaration.optJSONArray("sourceProfiles")?:continue
                            if(declaration.optString("observationRole")!="retained-production-receipt"||
                                (0 until accepted.length()).none{accepted.optString(it)==producer}||ledger.has(ref.namespace,law,sha))continue
                            val current=checkNotNull(NexusKnowledgeFiles.current(c,ref.namespace))
                            val prior=current.optJSONObject("directEvolution")
                            if(prior?.optString("law")==law&&prior.optJSONArray("evidence")?.let{a->(0 until a.length()).any{a.optString(it)==sha}}==true){
                                ledger.remember(ref.namespace,law,sha);continue
                            }
                            if(current.getString("revision")!=ref.revision&&!declaration.optBoolean("acceptsHistoricalEvidence"))continue
                            val observation=JSONObject().put("schema","nexus.knowledge-production-observation/1")
                                .put("sourceProfile",producer).put("knowledgeNamespace",ref.namespace).put("knowledgeRevision",ref.revision).put("knowledgeSha256",ref.sha)
                                .put("receiptSha256",sha).put("receipt",receipt).put("qualityAccepted",false)
                            if(law=="measured-domain"){
                                val witnesses=NexusProductionKnowledgeWitness.collect(c,current,descriptor,receipt,sha,signal)
                                if(witnesses!=null){
                                    // No independently available control is
                                    // an unresolved observation, not a
                                    // completed or accepted study.
                                    if(witnesses.length()==0)continue
                                    observation.put("outputWitnesses",witnesses)
                                    // Exact historical Knowledge only. A changed current field
                                    // cannot serve as evidence for the older consumed revision.
                                    if(ref.profile=="K04"&&NexusKnowledgeFiles.binding(current)==usedPin)
                                        NexusCreatorDownstreamFeedback.retainStyle(c,usedPin,descriptor,receipt,sha,witnesses,signal)
                                }
                            }
                            NexusKnowledgeEvolution.learn(c,current,law,observation,sha,signal)
                            ledger.remember(ref.namespace,law,sha)
                        }
                    }catch(cancel:android.os.OperationCanceledException){throw cancel}
                    catch(e:Exception){retry=true}
                }
            }
            return if(retry&&runAttemptCount<3)Result.retry() else Result.success()
        }catch(e:android.os.OperationCanceledException){return Result.retry()}
        catch(e:Exception){return if(runAttemptCount<3)Result.retry() else Result.failure()}
    }
}
