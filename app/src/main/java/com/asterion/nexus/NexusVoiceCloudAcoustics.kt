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
    private fun stageImprovedSuccessor(c:Context,signal:CancellationSignal):NexusVoiceTraining.Status?{
        if(NexusIntegratedExecutables.candidates(c,"E06").isNotEmpty())return null
        val live=NexusIntegratedExecutables.operationalJournal(c,"E06")?:return null
        val found=prefs(c).all.entries.asSequence().filter{it.key.startsWith("comparison:")}.mapNotNull{(name,raw)->
            val row=(raw as? String)?.let{runCatching{JSONObject(it)}.getOrNull()}?:return@mapNotNull null
            val job=name.removePrefix("comparison:")
            if(!row.optBoolean("improved")||prefs(c).getBoolean("successor-staged:$job",false)||
                prefs(c).getLong("successor-retry:$job",0)>System.currentTimeMillis()||
                listOf("job","requestSha256","checkpointSha256").any{row.optJSONObject("incumbent")?.optString(it)!=live.optString(it)})return@mapNotNull null
            job to row
        }.firstOrNull()?:return null
        val(job,row)=found
        return try{
            val terminal=NexusCreatorDrafts(c,job).exclusive{NexusCreatorTraining.acousticTerminal(c,job,signal)}
            require(terminal.getString("checkpointSha256")==row.getString("checkpoint"))
            val pin=NexusVoiceIntake.Parent.read(terminal).wire()
            val candidate=NexusIntegratedLearning.prepareVoiceAcousticSuccessor(c,pin,row.getJSONObject("incumbent"),
                row.optString("fullComparison").takeIf(p.sha::matches),signal)?:return null
            require(candidate.candidate)
            check(prefs(c).edit().putBoolean("successor-staged:$job",true).commit())
            NexusVoiceTraining.Status("Compatible full Voice candidate retained; current Voice remains available pending independent comparison and exact continuation recovery.",pending=true)
        }catch(e:android.os.OperationCanceledException){throw e}
        catch(_:Exception){signal.throwIfCanceled();prefs(c).edit().putLong("successor-retry:$job",System.currentTimeMillis()+30L*60*1000).commit();null}
    }
    fun advance(c:Context,scope:NexusCorpusConsent.Scope,signal:CancellationSignal):NexusVoiceTraining.Status{
        val account=scope.account
        val consent=NexusArtworkTrainingSetup.voiceAcousticConsent(c,account)?:return NexusVoiceTraining.Status("Start Voice Train to authorize this Library's private acoustic learning.",review=true)
        stageImprovedSuccessor(c,signal)?.let{return it}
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
        val minimum=NexusVoiceLibraryFoundation.minimumStorage(studioTemplate)
        val spendable=NexusPhoneBudget.spendable(c.noBackupFilesDir)
        // The signed output meter is cumulative, even with an existing
        // immutable parent. Do not select a new studio study from half a
        // live checkpoint estimate or raw free space before its overhead.
        val automaticGrant=if(spendable>=NexusCreatorSpans.MIN_BYTES)NexusPhoneBudget.automaticStudyMaximumFrom(spendable)else 0L
        val studioRoom=automaticGrant>=minimum
        val currentIncumbent=if(studioHead==null&&studioRoom)
            NexusCreatorTraining.fullVoiceAcousticParent(c,studioTemplate,signal)else null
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
            if(!studioRoom){
                // If compact coverage is complete, never report the larger
                // acoustic foundation as trained on its behalf.
                val outstanding=NexusArtworkPartitions.voiceAcousticBatch(c,prior,account,signal,studio=true)
                if(outstanding.plan==null||!outstanding.exhausted)
                    return NexusVoiceTraining.Status("The compact acoustic component is retained. Studio spectral acquisition is waiting for its actual recovery storage.",pending=true)
            }
            return NexusVoiceTraining.Status("All currently compatible construction audio has a retained acoustic component checkpoint. Full vocal supervision and production qualification remain separate.",review=true)
        }
        val incumbent=if(retained!=null)retained.optJSONObject("voiceIncumbentAcoustic")
            else if(studio&&studioHead==null)currentIncumbent else null
        val identity=JSONObject().put("schema","nexus.e06-cloud-acoustic-batch/1").put("account",account)
            .put("capture",capture).put("approval",approval).put("inventory",inventory).put("snapshot",snapshot)
            .put("partition",batch.plan).put("entries",JSONArray(batch.entries)).apply{
                if(studio)put("acousticTier",NexusVoiceLibraryFoundation.STUDIO)
                if(shortOnly)put("studioShortFallback",true)
                incumbent?.let{
                    put("voiceIncumbentAcoustic",it)
                    val exact=if(retained!=null)retained.optString("fullComparison") else
                        NexusIntegratedExecutables.probeReview(c,"E06")?.takeIf{suite->suite.optBoolean("automatic")&&
                            suite.optString("baseline")==NexusIntegratedExecutables.architectureOrigin(c,"E06")?.baselineSha256}?.let(p::digest).orEmpty()
                    if(p.sha.matches(exact))put("fullComparison",exact)
                }
            }
        // A partially trained batch retains its exact enrollment. A newly
        // captured population does not retarget that signed optimizer cursor.
        val binding=p.digest(identity);val job=id(binding);val address="batch:$binding"
        val before=prefs(c).getString(address,null)?.let(::JSONObject)
        if(before!=null)require(p.same(before.getJSONObject("identity"),identity))
        val parent=incumbent?:NexusArtworkPartitions.latestVoiceAcousticParent(c,account,studio)?.wire()
        val inherited=NexusCreatorTraining.componentParentCapacityForJob(c,job,"E06",parent,signal)
        val maximum=before?.getLong("maximum")?:NexusCreatorSpans.successorMaximum(c.noBackupFilesDir.canonicalFile,job,
            NexusPhoneBudget.automaticStudyMaximum(c.noBackupFilesDir),inherited,signal)
        if(before==null&&studio&&maximum<minimum)return NexusVoiceTraining.Status(
            "Studio spectral acquisition is waiting for its actual per-slice output and recovery allowance.",pending=true)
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
            if(incumbent!=null)require(p.same(actual.getJSONObject("voiceIncumbentAcoustic"),incumbent))
            else require(!actual.has("voiceIncumbentAcoustic"))
        }
        // A single previously reserved ordinary work provides an independent
        // comparison of the exact full incumbent's acoustic subgraph and
        // its private successor. No phonetic/artist annotation is requested.
        fun compareIncumbent(terminal:JSONObject):JSONObject?{
            if(incumbent==null)return null
            val key="comparison:$job"
            prefs(c).getString(key,null)?.let{raw->
                return JSONObject(raw).also{
                    require(it.getString("checkpoint")==terminal.getString("checkpointSha256")&&p.same(it.getJSONObject("incumbent"),incumbent))
                }
            }
            try{
                current()
                val held=NexusArtworkPartitions.voiceAcousticBatch(c,prior,account,signal,studio=true,sealed=true)
                if(held.plan!=batch.plan||held.exhausted)return null
                val row=held.entries.single()
                val asset=row.getString("assetId");val sha=row.getString("sha256");val extent=row.getLong("bytes")
                require(sha !in roots&&extent<=NexusPhoneBudget.spendable(c.cacheDir))
                val file=File.createTempFile("e06-sealed-acoustic-",".part",c.cacheDir)
                val heldRequest=try{
                    NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use{store->
                        store.requireObservedAdmission(client,inventory,snapshot)
                        val promoted=store.reconcileObservedOriginal(inventory,asset,snapshot)
                        require(promoted.getJSONObject("verification").getString("originalSha256")==sha&&
                            promoted.getJSONObject("observed").getString("sourceRevision")==row.getString("sourceRevision"))
                        client.inventoryOriginal(inventory,asset,row.getString("sourceRevision"),signal).use{original->
                            var received=0L;val block=ByteArray(131072)
                            file.outputStream().use{out->while(true){signal.throwIfCanceled();val n=original.readNext(block,0,block.size)
                                if(n<0)break;require(n>0&&n<=extent-received);out.write(block,0,n);received+=n
                            };out.flush();out.fd.sync()}
                            require(received==extent&&NexusOriginalStore.matches(file,extent,sha){signal.throwIfCanceled()})
                        }
                    }}
                    val course=NexusCreatorCurriculum(UUID.nameUUIDFromBytes(p.utf8("$job/held-acoustic")).toString(),"E06",binding,1,studioTemplate,diverseAcoustic=true)
                    course.add(sha){count,emit->NexusVoiceAcousticInput.captureFile(c,file,sha,extent,course,count,signal,::current,emit,observeIdentity=false)}
                    course.request()
                }finally{file.delete()}
                // Exact ordinary held-out window selection is independent of
                // the optimizer. Compare two diverse windows once, rather
                // than repeatedly calculating sixteen near-identical tests.
                val authority=heldRequest.getJSONObject("authority").put("partition","sealed").put("learningAllowed",false).put("sealedTruth",true)
                val all=heldRequest.getJSONArray("samples")
                val samples=JSONArray(listOf(all.getJSONObject(0),all.getJSONObject(all.length()-1)))
                heldRequest.remove("samples")
                val holdout=JSONObject().put("schema","asterion.local-laboratory-holdout/1").put("profile","E06")
                    .put("comparisonMode","retained-model-only/1").put("authority",p.copy(authority))
                    .put("samples",samples).put("sourceRequest",heldRequest)
                NexusLessonCustody.enroll(c,signal){
                    NexusVisualLessonVault.enforceBoundaries(c,roots.toSet(),setOf(sha),signal)
                    NexusCreatorPersonalVault.enforceBoundaries(c,roots.toSet(),setOf(sha),signal)
                }
                val before=NexusCreatorTraining.evaluateFullVoiceAcoustic(c,incumbent,holdout,signal)
                val after=NexusCreatorTraining.evaluateLaboratory(c,job,holdout,signal)
                require(before.getString("holdoutSha256")==after.getString("holdoutSha256")&&after.getJSONArray("before").length()==0)
                val old=before.getJSONObject("objectiveReadback").getJSONObject("after")
                val next=after.getJSONObject("objectiveReadback").getJSONObject("after")
                val names=old.keys().asSequence().sorted().toList()
                require(names.size==13&&names.toSet()==next.keys().asSequence().toSet())
                fun totals(value:JSONObject)=JSONArray(names.map{name->
                    val values=value.getJSONArray(name);require(values.length()==samples.length())
                    (0 until values.length()).map(values::getDouble).also{require(it.all{v->v.isFinite()&&v>=0.0})}.sum()
                })
                val improved=NexusSelfTraining.beneficial(before.getJSONArray("after"),after.getJSONArray("after"))&&
                    NexusSelfTraining.beneficial(totals(old),totals(next))
                val result=JSONObject().put("checkpoint",terminal.getString("checkpointSha256")).put("incumbent",incumbent)
                    .put("heldOriginal",sha).put("before",before).put("after",after).put("improved",improved)
                identity.optString("fullComparison").takeIf(p.sha::matches)?.let{result.put("fullComparison",it)}
                current();check(prefs(c).edit().putString(key,result.toString()).commit())
                return result
            }catch(short:NexusVoiceAcousticInput.ShortOriginal){
                // The exact measured extent belongs to the held file, not
                // the construction population. Retain the component anyway.
                signal.throwIfCanceled();return null
            }catch(e:android.os.OperationCanceledException){throw e}
            catch(_:Exception){signal.throwIfCanceled();return null}
        }
        fun completeBatch():String{
            val terminal=NexusCreatorTraining.acousticTerminal(c,job,signal)
            val comparison=compareIncumbent(terminal)
            current()
            if(comparison?.optBoolean("improved")==false){
                NexusArtworkPartitions.voiceAcousticRejected(c,account,batch.entries,terminal,comparison)
            }else NexusArtworkPartitions.voiceAcousticComplete(c,account,batch.entries,terminal,studio)
            check(prefs(c).edit().remove(address).commit())
            return when{
                comparison?.optBoolean("improved")==true->"Ordinary acoustic candidate improved across the independent measured work; the complete Voice remains unchanged."
                comparison!=null->"Acoustic candidate did not improve the incumbent on the independent work; retained the complete incumbent."
                incumbent!=null->"Retained an unqualified compatible acoustic component; the full Voice remains unchanged."
                else->"Retained the completed native acoustic component; checking for new originals…"
            }
        }
        return NexusIntegratedExecutables.learningLease(c,"E06"){
            NexusPhoneBudget.exclusive(c,signal){NexusCreatorDrafts(c,job).exclusive draft@{
                current()
                val stored=NexusCreatorTraining.committedLibraryComponent(c,job,signal,::enrollment)
                val finished=stored?.progress?.takeIf{it.getBoolean("complete")}
                if(finished!=null){
                    return@draft NexusVoiceTraining.Status(completeBatch(),pending=true)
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
                            val source=q.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
                            source.put("componentAcousticParent",exactParent)
                            incumbent?.let{source.put("voiceIncumbentAcoustic",it)}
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
                        boundary()
                        // This slice is committed. Independent observation
                        // resumes from that terminal on the next worker
                        // without holding the global lesson admission lease.
                        return@enroll NexusVoiceTraining.Status("Acoustic updates committed; retaining and checking the candidate next…",pending=true)
                    }
                    NexusVoiceTraining.Status("Native ${if(latest.optBoolean("cumulative"))"cumulative " else ""}${if(studio)"studio spectral " else "compact "}acoustic learning step $step of ${latest.getInt("steps")} · ${roots.size} exact original recordings.",pending=true)
                }
            }}
        }
    }
}
