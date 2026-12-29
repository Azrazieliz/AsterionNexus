package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.NexusCorpusClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID

/** Actual raw-audio Library component acquisition. It shares the maintained
 * verified inventory and work-group partition only, never E05's model.
 * The native optimizer sees real adjacent acoustic observations, not guessed
 * phonemes, lyrics, artist labels or identity. Compatible subsequent groups refine the exact previous component and its
 * optimizer history; this is not yet a unified production Voice model. */
internal object NexusVoiceCloudAcoustics {
    private val p=NexusCorpusProtocol
    private const val PREF="nexus-e06-cloud-acoustic-batch-v1"
    private fun prefs(c:Context)=c.getSharedPreferences(PREF,Context.MODE_PRIVATE)
    private fun rows(array:JSONArray)=List(array.length()){array.getJSONObject(it)}
    private fun id(binding:String):String{
        val raw=ByteArray(16){i->binding.substring(i*2,i*2+2).toInt(16).toByte()}
        raw[6]=((raw[6].toInt() and 15) or 64).toByte();raw[8]=((raw[8].toInt() and 63) or 128).toByte()
        return ByteBuffer.wrap(raw).run{UUID(long,long).toString()}
    }
    fun advance(c:Context,scope:NexusCorpusConsent.Scope,signal:CancellationSignal):NexusVoiceTraining.Status{
        val account=scope.account
        val consent=NexusArtworkTrainingSetup.voiceAcousticConsent(c,account)?:return NexusVoiceTraining.Status("Start Voice Train to authorize this Library's private acoustic learning.",review=true)
        val review=NexusNativePreparation.review(c,scope)
        val observed=review.observation?:return NexusVoiceTraining.Status("Waiting for the retained Library catalogue…",pending=true)
        val capture=NexusLibraryPreparedTraining.capture(scope,observed).capturePin
        val prior=NexusNativePreparation.records(c).firstOrNull{row->row.optBoolean("soundOriginalPreparation")&&!row.has("artworkPartitionRole")&&
            row.optString("collection")==scope.id&&row.optString("inventoryKey")==observed.key&&row.optString("state") in setOf("queued","running","prepared","paused","blocked")}
        if(prior==null){
            val started=NexusNativePreparation.startSound(c,review)
            return if(started!=null)NexusVoiceTraining.Status("Verifying existing Library audio originals…",pending=true)
                else NexusVoiceTraining.Status("No audio originals are present in this retained catalogue.",review=true)
        }
        if(prior.getString("state")!="prepared")return when(prior.getString("state")){
            "blocked"->NexusVoiceTraining.Status(prior.optString("error","Original audio preparation blocked."),review=true)
            "paused"->NexusVoiceTraining.Status("Library audio preparation is paused.",review=true)
            else->NexusVoiceTraining.Status("Verifying existing Library audio originals…",pending=true)
        }
        val full=prior.getJSONObject("frontier");val inventory=full.getJSONObject("inventory").getString("inventoryId");val snapshot=full.getString("snapshotId")
        val approval=p.digest(consent)
        val studioTemplate=NexusVoiceLibraryFoundation.template(c)
        val studioHead=NexusArtworkPartitions.latestVoiceAcousticParent(c,account,studio=true)
        val studioRoom=studioHead!=null||NexusPhoneBudget.spendable(c.noBackupFilesDir)>=NexusVoiceLibraryFoundation.minimumStorage(studioTemplate)
        // Reopen an exact old compact or new studio request before choosing
        // a different architecture for subsequent originals. A transient
        // resource change must not supersede a partially acquired batch.
        val pending=prefs(c).all.entries.asSequence().filter{it.key.startsWith("batch:")}.mapNotNull{(_,value)->
            (value as? String)?.let{runCatching{JSONObject(it).getJSONObject("identity")}.getOrNull()}
        }.filter{it.optString("account")==account&&it.optString("capture")==capture&&it.optString("approval")==approval&&
            it.optString("inventory")==inventory&&it.optString("snapshot")==snapshot}.toList()
        val retained=pending.singleOrNull()
        require(pending.size<=1){"Multiple exact acoustic batches need reconciliation before another acquisition."}
        var studio=retained?.let{it.optString("acousticTier")==NexusVoiceLibraryFoundation.STUDIO}?:studioRoom
        var shortOnly=retained?.optBoolean("studioShortFallback")?:false
        val pinned=retained?.let{row->NexusArtworkPartitions.VoiceBatch(row.getString("partition"),rows(row.getJSONArray("entries")),false,"Reopening exact acoustic acquisition")}
        // The exact batch may already have updated coverage just before an
        // interruption. Revalidate it against its construction partition.
        var batch=NexusArtworkPartitions.voiceAcousticBatch(c,prior,account,signal,studio,shortOnly,pinned)
        if(batch.plan==null)return NexusVoiceTraining.Status(batch.message,pending=true)
        if(batch.exhausted&&studio){
            // Short exact originals cannot supply two complete studio
            // windows. Continue them using the established compact graph
            // without treating them as failures or fabricating padding.
            studio=false;shortOnly=true
            batch=NexusArtworkPartitions.voiceAcousticBatch(c,prior,account,signal,studio,shortOnly)
            if(batch.plan==null)return NexusVoiceTraining.Status(batch.message,pending=true)
        }
        if(batch.exhausted){
            if(!studioRoom&&studioHead==null){
                // If compact coverage is complete, never report the larger
                // acoustic foundation as trained on its behalf.
                val outstanding=NexusArtworkPartitions.voiceAcousticBatch(c,prior,account,signal,studio=true)
                if(outstanding.plan==null||!outstanding.exhausted)
                    return NexusVoiceTraining.Status("The compact acoustic component is retained. Studio spectral acquisition is waiting for its actual recovery storage.",pending=true)
            }
            return NexusVoiceTraining.Status("All currently compatible construction audio has a retained acoustic component checkpoint. Full vocal supervision and production qualification remain separate.",review=true)
        }
        val identity=JSONObject().put("schema","nexus.e06-cloud-acoustic-batch/1").put("account",account)
            .put("capture",capture).put("approval",approval).put("inventory",inventory).put("snapshot",snapshot)
            .put("partition",batch.plan).put("entries",JSONArray(batch.entries)).apply{
                if(studio)put("acousticTier",NexusVoiceLibraryFoundation.STUDIO)
                if(shortOnly)put("studioShortFallback",true)
            }
        // A partially trained batch retains its exact enrollment. A newly
        // captured population does not retarget that signed optimizer cursor.
        val binding=p.digest(identity);val job=id(binding);val address="batch:$binding"
        val before=prefs(c).getString(address,null)?.let(::JSONObject)
        if(before!=null)require(p.same(before.getJSONObject("identity"),identity))
        val parent=NexusArtworkPartitions.latestVoiceAcousticParent(c,account,studio)?.wire()
        val inherited=NexusCreatorTraining.componentParentCapacityForJob(c,job,"E06",parent,signal)
        val maximum=before?.getLong("maximum")?:NexusCreatorSpans.successorMaximum(c.noBackupFilesDir.canonicalFile,job,
            NexusPhoneBudget.automaticStudyMaximum(c.noBackupFilesDir),inherited,signal)
        val state=JSONObject().put("identity",identity).put("job",job).put("maximum",maximum)
        if(before!=null)require(p.same(before,state))
        check(prefs(c).edit().putString(address,state.toString()).commit())
        val roots=batch.entries.map{it.getString("sha256")};require(roots.distinct().size==roots.size)
        fun current(){
            signal.throwIfCanceled()
            require(NexusVoiceTraining.current(c,account,scope.connectionEpoch.toString())){"Voice Train is no longer active."}
            require(NexusNativePreparation.review(c,scope)==review&&p.digest(checkNotNull(NexusArtworkTrainingSetup.voiceAcousticConsent(c,account)))==identity.getString("approval")){
                "The exact Library source or private Voice Train approval changed. The previous checkpoint is retained."
            }
            NexusNativePreparation.requireLiveConnection(c,prior,true)
        }
        fun enrollment(q:JSONObject){
            NexusLibraryLearningExecution.checkEnrollment(q,job,"E06",binding,maximum,roots)
            val actual=q.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
            require((actual.optString("acousticSampling")=="verified-original-observed-mono-48khz-studio-spectral-pcm/3")==studio)
        }
        return NexusIntegratedExecutables.learningLease(c,"E06"){
            NexusPhoneBudget.exclusive(c,signal){NexusCreatorDrafts(c,job).exclusive draft@{
                current()
                val stored=NexusCreatorTraining.committedLibraryComponent(c,job,signal,::enrollment)
                val finished=stored?.progress?.takeIf{it.getBoolean("complete")}
                if(finished!=null){
                    NexusArtworkPartitions.voiceAcousticComplete(c,account,batch.entries,NexusCreatorTraining.acousticTerminal(c,job,signal),studio)
                    check(prefs(c).edit().remove(address).commit())
                    return@draft NexusVoiceTraining.Status("Retained the completed native acoustic component; checking for new originals…",pending=true)
                }
                fun boundary(){
                    current()
                    NexusVisualLessonVault.enforceBoundaries(c,roots.toSet(),emptySet(),signal)
                    NexusCreatorPersonalVault.enforceBoundaries(c,roots.toSet(),emptySet(),signal)
                    NexusCorpusClient.embedded(c).use{client->
                        for(row in batch.entries){
                            signal.throwIfCanceled()
                            val actual=client.inventoryMetadata(inventory,row.getString("assetId"),row.getString("sourceRevision"),false)
                            require(actual.getString("assetId")==row.getString("assetId")&&actual.getString("sourceRevision")==row.getString("sourceRevision")&&
                                actual.getLong("originalBytes")==row.getLong("bytes"))
                        }
                    }
                    current()
                }
                val request=if(stored==null){
                    boundary();val course=NexusCreatorCurriculum(job,"E06",binding,roots.size,if(studio)studioTemplate else null,diverseAcoustic=studio)
                    val observer=NexusVoiceObservations.retained(c,signal)
                    NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use{store->
                        store.requireObservedAdmission(client,inventory,snapshot)
                        for(row in batch.entries){
                            signal.throwIfCanceled();current()
                            val asset=row.getString("assetId");val sha=row.getString("sha256");val extent=row.getLong("bytes")
                            val promoted=store.reconcileObservedOriginal(inventory,asset,snapshot)
                            require(promoted.getJSONObject("verification").getString("originalSha256")==sha&&
                                promoted.getJSONObject("observed").getString("sourceRevision")==row.getString("sourceRevision"))
                            require(extent<=NexusPhoneBudget.spendable(c.cacheDir)){"Free space to inspect this exact original."}
                            val file=File.createTempFile("e06-cloud-original-",".part",c.cacheDir)
                            try{
                                client.inventoryOriginal(inventory,asset,row.getString("sourceRevision"),signal).use{original->
                                    var received=0L;val block=ByteArray(131072)
                                    file.outputStream().use{out->while(true){signal.throwIfCanceled();val n=original.readNext(block,0,block.size)
                                        if(n<0)break;require(n>0&&n<=extent-received);out.write(block,0,n);received+=n
                                    };out.flush();out.fd.sync()}
                                    require(received==extent&&NexusOriginalStore.matches(file,extent,sha){signal.throwIfCanceled()})
                                    try{
                                        course.add(sha){count,emit->NexusVoiceAcousticInput.captureFile(c,file,sha,extent,course,count,signal,::current,emit)}
                                    }catch(short:NexusVoiceAcousticInput.ShortOriginal){
                                        require(short.frames<short.required&&short.frames<NexusVoiceLibraryFoundation.STUDIO_FRAMES)
                                        // No optimizer/request has been enrolled yet. Store only
                                        // exact measured extent; reselect compatible originals on
                                        // the next slice without repeatedly opening this short one.
                                        current();NexusArtworkPartitions.voiceAcousticShort(c,account,sha,short.frames)
                                        check(prefs(c).edit().remove(address).commit())
                                        return@draft NexusVoiceTraining.Status("Replanned acoustic acquisition around a verified short original; unchanged learning checkpoints preserved…",pending=true)
                                    }
                                    if(observer!=null)NexusVoiceObservations.observe(c,observer,file,sha,extent,
                                        promoted.getJSONObject("verifiedAsset").getString("mime"),signal,::current)
                                    current()
                                }
                            }finally{file.delete()}
                        }
                    }}
                    course.request().also{q->
                        q.getJSONObject("authority").put("maximumStorageBytes",maximum)
                        NexusCreatorTraining.acousticTopology(q)
                        // A single cumulative lineage may move between local
                        // observation extents. Native reconstructs only that
                        // exact parameter-preserving shape migration.
                        parent?.let{exactParent->
                            q.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source").put("componentAcousticParent",exactParent)
                        }
                    }
                }else null
                NexusLessonCustody.enroll(c,signal){
                    boundary();NexusNativeHost.initialize(c)
                    fun reserve()=NexusPhoneBudget.beforeSlice(c,signal,job,maximum,inherited)
                    if(stored==null)NexusCreatorTraining.advanceLibraryComponent(c,checkNotNull(request),signal,::boundary,::reserve){}
                    else NexusCreatorTraining.continueLibraryComponent(c,stored.cursor,signal,::boundary,::reserve,::enrollment){}
                    val latest=checkNotNull(NexusCreatorTraining.committedLibraryComponent(c,job,signal,::enrollment)?.progress)
                    val step=latest.getInt("step");require(step==(stored?.cursor?.step?:0)+NexusCreatorCurriculum.CHECKPOINT)
                    if(latest.getBoolean("complete")){
                        boundary();NexusArtworkPartitions.voiceAcousticComplete(c,account,batch.entries,NexusCreatorTraining.acousticTerminal(c,job,signal),studio)
                        check(prefs(c).edit().remove(address).commit())
                    }
                    NexusVoiceTraining.Status("Native ${if(latest.optBoolean("cumulative"))"cumulative " else ""}${if(studio)"studio spectral " else "compact "}acoustic learning step $step of ${latest.getInt("steps")} · ${roots.size} exact original recordings.",pending=true)
                }
            }}
        }
    }
}
