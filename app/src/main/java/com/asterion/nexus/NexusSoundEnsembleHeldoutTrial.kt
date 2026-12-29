package com.asterion.nexus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.work.*
import org.asterion.runtime.NativePackage
import org.asterion.runtime.NexusCorpusClient
import org.json.JSONObject
import java.io.File

/**
 * Independent matched read-only likelihood on owner-authorized reserved originals.
 * Each case's actual target is observed independently and kept out of the
 * encoder; compare the exact same target under complete role context, own
 * role only, and the same original direction without role context. This is
 * an acoustic goal diagnostic, not listening quality or model acceptance.
 * The active production edition is never replaced by this trial.
 */
internal object NexusSoundEnsembleHeldoutTrial {
    private val p=NexusCorpusProtocol
    private fun root(c:Context,id:String):File{
        require(p.sha.matches(id))
        return File(c.noBackupFilesDir.canonicalFile,"nexus-sound-ensemble-heldout/$id").also{check(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()))}
    }
    private fun file(c:Context,id:String,name:String)=AtomicFile(File(root(c,id),name))
    fun status(c:Context,id:String)=NexusPhoneReview.load(file(c,id,"status.signed"))
    fun enqueue(c:Context,id:String){
        val row=NexusNativeAcquisitionJobs.read(c,id)?:return
        if(row.optString("targetDerivative")!="E05"||row.optString("state")!="boundary"||
            row.optJSONObject("receipt")?.optJSONObject("privateCandidate")?.optBoolean("signedCandidateReopened")!=true||
            !NexusCorpusEvidence.hasSoundEnsembleEvidence(c)||status(c,id)?.optString("state")=="complete")return
        val work=OneTimeWorkRequestBuilder<NexusSoundEnsembleHeldoutTrialWorker>()
            .setInputData(workDataOf("job" to id))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
                .setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-e05-role-heldout-$id",ExistingWorkPolicy.KEEP,work)
    }
    private fun measure(native:NativePackage,rev:String,lesson:JSONObject,section:JSONObject):JSONObject{
        val inspect=JSONObject(native.request(JSONObject().put("method","nativeSoundSequence").put("mode","inspect").put("expected",rev).toString()))
        require(inspect.getString("revision")==rev)
        val context=p.copy(section.getJSONObject("context"))
        val sourceRate=context.getInt("sampleRate");val rate=inspect.getInt("sampleRate")
        for(key in listOf("sectionStart","sectionEnd","totalFrames"))
            context.put(key,NexusOriginalSongClock.project(context.getLong(key),sourceRate,rate))
        context.put("sampleRate",rate)
        require(context.getLong("sectionStart")<context.getLong("sectionEnd"))
        val target=section.getJSONObject("target").getString("goal")
        val response=JSONObject(native.request(JSONObject().put("method","nativeSoundSequence").put("mode","evaluate-original-role")
            .put("expected",rev).put("instruction",lesson.getString("brief")).put("originalRoleContext",context)
            .put("wholeForm",JSONObject().put("policy","asterion.sound-whole-form-clock/1").put("position",context.getLong("sectionStart"))
                .put("totalFrames",context.getLong("totalFrames"))).put("observedGoal",target).toString()))
        require(response.getString("revision")==rev&&response.getString("policy")=="asterion.original-aligned-role-likelihood/1"&&
            !response.getBoolean("trainingPerformed")&&!response.getBoolean("productionPerformed")&&!response.getBoolean("targetUsedInEncoder")&&
            !response.getBoolean("independentMusicalQualityAccepted"))
        val applied=response.getJSONObject("originalRoleContext")
        require(applied.getBoolean("actualContextApplied")&&p.same(applied.getJSONObject("source"),context))
        for(key in listOf("conditionalNll","ownRoleOnlyNll","unconditionedNll"))require(response.getDouble(key).let{it.isFinite()&&it>=0.0})
        return response.put("sampleRate",rate).put("observedGoal",target)
    }
    /** Page sealed inventory, not the live Library. Persist each case and
     * source read before moving the cursor; the same completed case survives
     * interruption without another remote decode or model request. */
    fun step(c:Context,id:String,signal:CancellationSignal):Boolean{
        val row=checkNotNull(NexusNativeAcquisitionJobs.read(c,id))
        require(row.optString("targetDerivative")=="E05"&&row.optString("state")=="boundary")
        val grant=NexusNativeAcquisitionJobs.retainedAcquisitionGrant(c,row,signal);require(grant.sourceProfile=="E05")
        val binding=grant.evaluationBindings.getJSONObject("sealed").getJSONObject("sound")
        val inventory=binding.getString("inventoryId");val snapshot=binding.getString("snapshotId");val count=binding.getLong("selectionCount")
        val candidate=NexusArtworkPrivateReview.open(c,id,signal)
        val stored=status(c,id)
        val state=stored?:JSONObject().put("schema","nexus.sound-ensemble-heldout/1").put("candidate",candidate.pin.sha)
            .put("grant",NexusNativeAcquisitionJobs.grantPin(grant)).put("binding",binding).put("ordinal",0L).put("section",0)
            .put("cases",0L).put("state","working").put("independentMusicalQualityAccepted",false)
        require(state.getString("candidate")==candidate.pin.sha&&state.getString("grant")==NexusNativeAcquisitionJobs.grantPin(grant)&&p.same(state.getJSONObject("binding"),binding))
        if(state.getString("state")=="complete")return true
        fun save(){NexusPhoneReview.save(file(c,id,"status.signed"),state)}
        if(stored==null){
            // Pin the incumbent once. No substitute edition on resumption.
            val incumbent=try{NexusControlAssetWork.general(c,"E05")}catch(e:IllegalStateException){null}catch(e:IllegalArgumentException){null}
            incumbent?.let{state.put("incumbentSha",it.sha).put("incumbentRevision",it.revision)}
            save()
        }
        val preparation=checkNotNull(NexusNativePreparation.read(c,binding.getString("jobId")))
        NexusNativePreparation.requireLiveConnection(c,preparation,true);NexusNativeHost.initialize(c)
        val first=state.getLong("ordinal");var asset:JSONObject?=null
        if(first<count)NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use{store->
            val actual=store.requireObservedAdmission(client,inventory,snapshot)
            require(actual.getString("digest")==binding.getString("selectionDigest")&&actual.getString("revision")==binding.getString("snapshotRevision")&&
                actual.getLong("count")==count&&actual.getJSONObject("artworkPartition").getString("role")=="sealed")
            val page=store.selectedAssets(inventory,snapshot,first,minOf(64L,count-first).toInt())
            require(page.length()>0)
            for(i in 0 until page.length()){
                signal.throwIfCanceled();val exact=page.getJSONObject(i)
                if(exact.optJSONObject("provenance")?.has(NexusSoundEnsembleEvidence.OBSERVATION)==true){
                    asset=exact;break
                }
                state.put("ordinal",Math.addExact(first,i.toLong()+1)).put("section",0)
            }
        }}
        val selected=asset
        if(selected==null){
            if(state.getLong("ordinal")==count)state.put("state","complete")
            save();return state.getString("state")=="complete"
        }
        val ordinal=state.getLong("ordinal");NexusCorpusEvidence.checkPinned(c,selected)
        val lesson=selected.getJSONObject("provenance").getJSONObject(NexusSoundEnsembleEvidence.OBSERVATION)
        val pin=NexusSoundEnsembleEvidence.pin(selected)
        require(lesson.getString("policy")==NexusSoundEnsembleEvidence.POLICY&&NexusSoundEnsembleEvidence.pin(lesson.getJSONObject("target"))==pin)
        val sections=lesson.getJSONArray("sections");require(sections.length()>0)
        val refFile=file(c,id,"$ordinal-reference.signed")
        val retained=NexusPhoneReview.load(refFile)
        if(retained==null){
            val rate=sections.getJSONObject(0).getJSONObject("context").getInt("sampleRate")
            val ends=LongArray(sections.length()){sections.getJSONObject(it).getJSONObject("context").getLong("sectionEnd")}
            val actual=NexusSoundEnsembleEvidence.observe(c,pin,rate,ends){signal.isCanceled}
            for(i in 0 until sections.length())require(p.same(actual.getJSONObject(i),sections.getJSONObject(i).getJSONObject("target")))
            NexusPhoneReview.save(refFile,JSONObject().put("asset",pin.wire()).put("lessonDigest",p.digest(lesson))
                .put("targetReadback",actual).put("sealedSnapshot",snapshot))
        }else require(retained.getString("lessonDigest")==p.digest(lesson)&&p.same(retained.getJSONObject("asset"),pin.wire())&&retained.getString("sealedSnapshot")==snapshot)
        val at=state.getInt("section");require(at in 0 until sections.length())
        val caseFile=file(c,id,"$ordinal-$at-case.signed")
        val prior=NexusPhoneReview.load(caseFile)
        if(prior==null){
            val s=sections.getJSONObject(at)
            val actual=NexusArtworkPrivateReview.read(c,candidate,signal){native->measure(native,candidate.pin.revision,lesson,s)}
            val receipt=JSONObject().put("lessonDigest",p.digest(lesson)).put("candidate",candidate.pin.sha).put("section",at)
                .put("candidateObservation",actual).put("independentMusicalQualityAccepted",false)
            state.optString("incumbentSha").takeIf{it.isNotBlank()}?.let{sha->
                try{
                    val incumbent=NexusIntegratedExecutables.retainedBinding(c,"E05",sha)
                    require(incumbent.revision==state.getString("incumbentRevision"))
                    val compare=NexusVisualKnowledge.read(c,incumbent,signal){native->measure(native,incumbent.revision,lesson,s)}
                    receipt.put("incumbent",sha).put("incumbentObservation",compare).put("sameRateAndTargetCount",
                        compare.getInt("sampleRate")==actual.getInt("sampleRate")&&compare.getInt("observedTokens")==actual.getInt("observedTokens"))
                }catch(e:android.os.OperationCanceledException){throw e}
                catch(e:Exception){receipt.put("incumbentUnavailable",e.message.orEmpty().take(500))}
            }
            signal.throwIfCanceled();NexusCorpusEvidence.checkPinned(c,selected);NexusPhoneReview.save(caseFile,receipt)
        }else require(prior.getString("lessonDigest")==p.digest(lesson)&&prior.getString("candidate")==candidate.pin.sha&&prior.getInt("section")==at)
        state.put("cases",Math.addExact(state.getLong("cases"),1L))
        if(at+1==sections.length())state.put("ordinal",Math.addExact(ordinal,1L)).put("section",0)else state.put("section",at+1)
        if(state.getLong("ordinal")==count)state.put("state","complete")
        save();return state.getString("state")=="complete"
    }
}

class NexusSoundEnsembleHeldoutTrialWorker(c:Context,parameters:WorkerParameters):Worker(c,parameters){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val c=applicationContext;val id=inputData.getString("job")?:return Result.failure()
        return try{
            val channel="nexus-sound-role-qualification"
            val manager=c.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(channel,"Sound role review",NotificationManager.IMPORTANCE_LOW))
            val note=Notification.Builder(c,channel).setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("Asterion Sound")
                .setContentText("Reviewing reserved original stem observations").setOngoing(true).build()
            setForegroundAsync(ForegroundInfo(maxOf(1,id.take(7).toInt(16)),note,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)).get()
            val until=android.os.SystemClock.elapsedRealtime()+120_000L
            do{signal.throwIfCanceled();if(NexusSoundEnsembleHeldoutTrial.step(c,id,signal))return Result.success()}
            while(android.os.SystemClock.elapsedRealtime()<until)
            Result.retry()
        }catch(e:android.os.OperationCanceledException){Result.retry()}
        catch(e:Exception){if(NexusGeometryHeldoutTrial.retryable(e)||e is java.io.IOException)Result.retry()else Result.failure()}
    }
}
