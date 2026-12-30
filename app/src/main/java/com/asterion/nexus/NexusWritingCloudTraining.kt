package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.NexusCorpusClient
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/** Same original catalogue and work-group separation as the other Executables.
 * All actual sequential target windows are learned cumulatively; resuming an
 * existing work never substitutes another book or resets the optimizer. */
internal object NexusWritingCloudTraining {
    private val p=NexusCorpusProtocol
    fun advance(c:Context,scope:NexusCorpusConsent.Scope,signal:CancellationSignal,active:()->Unit):NexusWritingTraining.Status{
        require(NexusWritingLibrarySamples.STEPS==NexusCreatorCurriculum.STEPS&&NexusWritingLibrarySamples.CHECKPOINT==NexusCreatorCurriculum.CHECKPOINT)
        active();val account=scope.account
        val consent=NexusArtworkTrainingSetup.writingConsent(c,account)?:return NexusWritingTraining.Status("Start Train to authorize private Writing learning.")
        // Do not postpone every higher-order Writer competency until the
        // last byte of a potentially enormous catalogue. A bounded full-role
        // course can start with ordinary acquired windows now; when a
        // candidate awaits independent review, continue useful language
        // acquisition without replacing the current best Writer.
        if(NexusWritingLibraryTeacher.ready(c,account)){
            val lesson=NexusWritingLibraryTeacher.advance(c,account,signal,active)
            if(lesson.pending||lesson.review||lesson.progressed)
                return if(!lesson.pending&&lesson.review)lesson.copy(pending=true,progressed=true)else lesson
            // A currently inadmissible complete role page must not block
            // ordinary exact language acquisition on the same account.
        }
        val review=NexusNativePreparation.review(c,scope)
        val observed=review.observation?:return NexusWritingTraining.Status("Waiting for the retained Library catalogue…",true)
        val prior=NexusNativePreparation.records(c).firstOrNull{row->row.optBoolean("writingOriginalPreparation")&&!row.has("artworkPartitionRole")&&
            row.optString("collection")==scope.id&&row.optString("inventoryKey")==observed.key&&row.optString("state") in setOf("queued","running","prepared","paused","blocked")}
        if(prior==null){val id=NexusNativePreparation.startWriting(c,review);return NexusWritingTraining.Status(if(id==null)"No written originals in the retained catalogue." else "Verifying Library books and text originals…",id!=null)}
        if(prior.getString("state")!="prepared")return when(prior.getString("state")){
            "blocked"->NexusWritingTraining.Status(prior.optString("error","Written original preparation blocked."))
            "paused"->NexusWritingTraining.Status("Library preparation paused. Resume Train.")
            else->NexusWritingTraining.Status("Verifying Library books and text originals…",true)
        }
        val batch=NexusArtworkPartitions.writingBatch(c,prior,account,signal)
        if(batch.plan==null)return NexusWritingTraining.Status(batch.message,true,progressed=true)
        if(batch.exhausted)return NexusWritingLibraryTeacher.advance(c,account,signal,active)
        val row=batch.entries.single();val asset=row.getString("assetId");val sha=row.getString("sha256");val extent=row.getLong("bytes");val mime=row.getString("mime")
        val full=prior.getJSONObject("frontier");val inventory=full.getJSONObject("inventory").getString("inventoryId");val snapshot=full.getString("snapshotId")
        fun live(){signal.throwIfCanceled();active();require(NexusNativePreparation.review(c,scope)==review&&p.same(checkNotNull(NexusArtworkTrainingSetup.writingConsent(c,account)),consent)){"The approved Writing Library changed."};NexusNativePreparation.requireLiveConnection(c,prior,true)}
        fun boundary(){
            live();NexusVisualLessonVault.enforceBoundaries(c,setOf(sha),emptySet(),signal);NexusCreatorPersonalVault.enforceBoundaries(c,setOf(sha),emptySet(),signal)
            NexusCorpusClient.embedded(c).use{client->val actual=client.inventoryMetadata(inventory,asset,row.getString("sourceRevision"),false)
                require(actual.getString("assetId")==asset&&actual.getString("sourceRevision")==row.getString("sourceRevision")&&actual.getLong("originalBytes")==extent)}
            live()
        }
        return NexusIntegratedExecutables.learningLease(c,"E07"){
            NexusPhoneBudget.exclusive(c,signal){
                boundary()
                val projection=NexusWritingOriginal.prepare(c,sha,extent,mime,signal){file->
                    NexusCorpusClient.embedded(c).use{client->NexusCorpusStorage.open(c).use{store->
                        store.requireObservedAdmission(client,inventory,snapshot)
                        val verified=store.reconcileObservedOriginal(inventory,asset,snapshot)
                        require(verified.getJSONObject("verification").getString("originalSha256")==sha&&verified.getJSONObject("observed").getString("sourceRevision")==row.getString("sourceRevision"))
                        client.inventoryOriginal(inventory,asset,row.getString("sourceRevision"),signal).use{original->
                            var received=0L;val block=ByteArray(131072)
                            file.outputStream().use{out->while(true){signal.throwIfCanceled();if(received%(8L shl 20)==0L)live();val n=original.readNext(block,0,block.size)
                                if(n<0)break;require(n>0&&n<=extent-received);out.write(block,0,n);received+=n};out.flush();out.fd.sync()}
                            require(received==extent)
                        }
                    }}
                }
                // Reuse the complete authorized original projection that
                // already exists for this Train, not a new Library transfer
                // or an inferred preference. Failed language qualification
                // never blocks the independent native E07 component.
                try{NexusLatinLanguageLearning.admit(c,account,scope.connectionEpoch,consent,sha,projection.sha,
                    projection.languageReceipt,signal,::live)}
                catch(e:android.os.OperationCanceledException){throw e}
                catch(e:InterruptedException){throw e}
                catch(_:Exception){live()}
                val cursor=NexusArtworkPartitions.writingCursor(c,account,sha)
                require(cursor==null||cursor.projection==projection.sha&&!cursor.complete)
                val from=cursor?.offset?:0L
                val prefs=c.getSharedPreferences("nexus-writing-exact-batches",Context.MODE_PRIVATE)
                fun identity(windows:List<NexusWritingLibrarySamples.Window>)=
                    JSONObject().put("schema","nexus.e07-library-batch/1").put("account",account).put("approval",p.digest(consent))
                        .put("inventory",inventory).put("snapshot",snapshot).put("partition",batch.plan).put("original",row)
                        .put("projection",projection.sha).put("from",from).put("next",windows.last().next)
                        .apply{if(windows.first().offset==0L)put("completeOpening",true)}
                val windows=RandomAccessFile(projection.file,"r").use{file->
                    // Old signed first batches deliberately used their first
                    // scalar only as context. Rejoin that exact enrolled
                    // request, never reinterpret its offsets or optimizer.
                    if(from==0L){
                        val legacy=NexusWritingLibrarySamples.windows(file,from,includeOpening=false,check=signal::throwIfCanceled)
                        val retained=legacy.isNotEmpty()&&prefs.getLong(NexusWritingLibrarySamples.job(p.digest(identity(legacy))),0)>0
                        if(retained)legacy else NexusWritingLibrarySamples.windows(file,from,check=signal::throwIfCanceled)
                    }else NexusWritingLibrarySamples.windows(file,from,check=signal::throwIfCanceled)
                }
                require(windows.isNotEmpty()){"The written source has no complete text window."}
                val next=windows.last().next;val complete=windows.last().end
                val binding=p.digest(identity(windows));val id=NexusWritingLibrarySamples.job(binding)
                val existingMaximum=prefs.getLong(id,0).takeIf{it>0}
                val parent=NexusArtworkPartitions.writingHead(c,account)
                val inherited=NexusCreatorTraining.componentParentCapacityForJob(c,id,"E07",parent,signal)
                val maximum=existingMaximum?:NexusCreatorSpans.successorMaximum(c.noBackupFilesDir.canonicalFile,id,
                    NexusPhoneBudget.automaticStudyMaximum(c.noBackupFilesDir),inherited,signal)
                val graph=prefs.getString(id+"-graph",null)?.let(NexusWritingGraphProfiles::profile)
                    ?:if(existingMaximum!=null)NexusWritingGraphProfiles.LEGACY
                    else parent?.let{NexusWritingGraphRouting.libraryParent(c,it,signal)}?:NexusWritingGraphRouting.full(c,maximum,signal)
                if(existingMaximum==null)check(prefs.edit().putLong(id,maximum).putString(id+"-graph",graph.id).commit())
                fun enrollment(q:JSONObject){NexusLibraryLearningExecution.checkEnrollment(q,id,"E07",binding,maximum,listOf(sha));NexusCreatorTraining.writingTopology(q)}
                NexusCreatorDrafts(c,id).exclusive draft@{
                    val stored=NexusCreatorTraining.committedLibraryComponent(c,id,signal,::enrollment)
                    fun retain(){boundary();NexusWritingLibraryTeacher.record(c,account,sha,projection.sha,windows);NexusArtworkPartitions.writingComplete(c,account,sha,projection.sha,from,next,complete,NexusCreatorTraining.writingTerminal(c,id,signal));if(complete)NexusWritingOriginal.release(c,sha);prefs.edit().remove(id).remove(id+"-graph").commit()}
                    if(stored?.progress?.getBoolean("complete")==true){retain();return@draft NexusWritingTraining.Status("Recovered exact native Writing checkpoint; continuing…",true,progressed=true)}
                    NexusLessonCustody.enroll(c,signal){
                        boundary();NexusNativeHost.initialize(c)
                        fun reserve()=NexusPhoneBudget.beforeSlice(c,signal,id,maximum,inherited)
                        if(stored==null){
                            val asset=NexusWritingGraphRouting.libraryAsset(c,graph)
                            val request=NexusWritingLibrarySamples.request(asset,id,binding,sha,projection.sha,windows,maximum,parent,graph)
                            NexusCreatorTraining.advanceLibraryComponent(c,request,signal,::boundary,::reserve){}
                        }else NexusCreatorTraining.continueLibraryComponent(c,stored.cursor,signal,::boundary,::reserve,::enrollment){}
                        val after=checkNotNull(NexusCreatorTraining.committedLibraryComponent(c,id,signal,::enrollment)?.progress)
                        require(after.getInt("step")== (stored?.cursor?.step?:0)+NexusCreatorCurriculum.CHECKPOINT)
                        if(after.getBoolean("complete"))retain()
                        NexusWritingTraining.Status("Native ${if(after.optBoolean("cumulative"))"cumulative " else ""}Writing language learning · ${after.getInt("step")}/${after.getInt("steps")} · ${if(after.getBoolean("complete"))next else from}/${projection.bytes} source text bytes.",true,progressed=true)
                    }
                }
            }
        }
    }
}
