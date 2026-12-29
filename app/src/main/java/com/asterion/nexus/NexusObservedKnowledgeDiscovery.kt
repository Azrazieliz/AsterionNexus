package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Promote actual repeatable production evidence to native Knowledge study.
 * A retained output is an observation, not an accepted quality judgement;
 * matching a brief only nominates a common study, never proves a style. */
internal object NexusObservedKnowledgeDiscovery {
    private val p=NexusCorpusProtocol
    internal data class Candidate(val group:String,val profile:String,val purpose:String,val distinct:String,
                                 val receiptId:String,val receiptSha:String,val originalSha:String,val priorSha:String="")
    private fun group(profile:String,producer:String,brief:String)=p.digest(JSONObject()
        .put("profile",profile).put("producer",producer).put("brief",brief))
    internal fun candidate(row:JSONObject,receiptSha:String):Candidate?{
        val profile=row.optString("profile")
        val n=row.optJSONObject("nativeResult")?:return null
        val id=row.getString("id")
        val producer=row.getString("executableSha256")
        val files=row.getJSONArray("files")
        val refs=NexusKnowledgeObservationQueue.references(row)
        if(profile=="E04"&&n.optBoolean("studioLoop")&&n.optBoolean("exactTiming")&&
            n.optInt("frames")>=4&&n.optInt("fps") in 1..240&&n.optJSONArray("shotEvidence")?.length()==1&&
            n.optLong("coverageGaps",-1)==0L&&refs.none{it.profile=="K06"}){
            val original=(0 until files.length()).map(files::getJSONObject).singleOrNull{it.optString("mime")=="image/apng"}?:return null
            return Candidate(group("K06",producer,id),"K06","Reusable movement from exact completed loop",
                original.getString("sha256"),id,receiptSha,original.getString("sha256"))
        }
        if(profile !in setOf("E01","E02")||n.optBoolean("comparison"))return null
        val brief=n.optString("brief").trim().takeIf{it.isNotBlank()}?:return null
        val original=(0 until files.length()).map(files::getJSONObject)
            .filter{it.optString("mime")=="image/png"}
            .singleOrNull{it.optString("sha256")==n.optString("encodedPngSha256")}
            ?: (0 until files.length()).map(files::getJSONObject).singleOrNull{it.optString("mime")=="image/png"}?:return null
        val sha=original.getString("sha256")
        val edit=n.optJSONObject("review")?.optJSONObject("regime")
        if(edit?.optString("kind")=="selective-transformation"&&edit.optString("coverage")=="complete-original-pixels"&&
            edit.optBoolean("referenceFidelityUsed")&&edit.optLong("protectedPixels")>0&&edit.optLong("changedProtectedPixels",-1)==0L&&
            edit.optLong("editablePixels")>0&&edit.optDouble("meanEditableChange",0.0)>0.0&&refs.none{it.profile=="K02"}){
            val base=edit.optString("sourceSha256")
            if(p.sha.matches(base)&&base!=sha)return Candidate(group("K02",producer,brief),"K02",brief,base,id,receiptSha,sha,base)
        }
        // Three genuinely different known Character identities are needed
        // before proposing a common treatment; do not treat variants of
        // one Character as evidence of transferable style.
        val subject=refs.filter{it.profile=="K01"}.singleOrNull()
        if(subject!=null&&refs.none{it.profile=="K04"}&&n.isNull("source")&&n.optJSONObject("artworkPlan")!=null)
            return Candidate(group("K04",producer,brief),"K04",brief,subject.namespace,id,receiptSha,sha)
        return null
    }
    /** New autonomy source only after the actual original initiative selected
     * and finished this exact output. A non-loop export is only a nomination;
     * its original decoded clock must establish a cycle before construction. */
    private fun finishedProjectCandidate(row:JSONObject,receiptSha:String,projectProof:JSONObject):Candidate?{
        val n=row.optJSONObject("nativeResult")?:return null
        if(row.optString("profile")!="E04"||n.optBoolean("studioLoop")||!n.optBoolean("exactTiming")||
            n.optInt("frames")<4||n.optInt("fps") !in 1..240||n.optJSONArray("shotEvidence")?.length()!=1||
            n.optLong("coverageGaps",-1)!=0L||NexusKnowledgeObservationQueue.references(row).any{it.profile=="K06"})return null
        val files=row.getJSONArray("files")
        val original=(0 until files.length()).map(files::getJSONObject).singleOrNull{it.optString("mime")=="image/apng"}?:return null
        val sha=original.getString("sha256");val id=row.getString("id")
        require(projectProof.getString("result")==id&&projectProof.getString("originalSha256")==sha&&
            projectProof.getString("project")==n.getString("project")&&projectProof.getString("nativeReceiptSha256")==receiptSha)
        return Candidate(group("K06",row.getString("executableSha256"),id),"K06","Reusable measured motion cycle from finished original project",
            sha,id,receiptSha,sha,p.digest(projectProof))
    }
    fun enrollFinishedProject(c:Context,row:JSONObject,receiptSha:String,projectProof:JSONObject){
        val value=finishedProjectCandidate(row,receiptSha,projectProof)?:return
        Store(c).use{it.offer(value)}
    }
    fun enroll(c:Context,row:JSONObject,receiptSha:String){
        val value=runCatching{candidate(row,receiptSha)}.getOrNull()?:return
        Store(c).use{it.offer(value)}
    }
    fun signerAvailable(c:Context,namespace:String)=Store(c).use{it.wake(namespace)}
    private data class Task(val key:String,val profile:String,val purpose:String,val namespace:String,val candidates:List<Candidate>)
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus-observed-knowledge-discovery.db",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE study_groups(id TEXT PRIMARY KEY,profile TEXT NOT NULL,purpose TEXT NOT NULL,
                namespace TEXT NOT NULL,not_before INTEGER NOT NULL DEFAULT 0,state TEXT NOT NULL DEFAULT 'candidate',
                detail TEXT NOT NULL DEFAULT '')""")
            db.execSQL("""CREATE TABLE observations(group_id TEXT NOT NULL,distinct_key TEXT NOT NULL,receipt_id TEXT NOT NULL,
                receipt_sha TEXT NOT NULL,original_sha TEXT NOT NULL,prior_sha TEXT NOT NULL,used INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(group_id,distinct_key,original_sha))""")
            db.execSQL("CREATE INDEX study_observations ON observations(group_id,used,distinct_key)")
            db.execSQL("CREATE INDEX study_due ON study_groups(not_before,state)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("No study discovery migration")
        fun offer(c:Candidate){
            require(p.sha.matches(c.receiptSha)&&p.sha.matches(c.originalSha))
            val db=writableDatabase;db.beginTransactionNonExclusive()
            try{
                db.execSQL("INSERT OR IGNORE INTO study_groups(id,profile,purpose,namespace) VALUES(?,?,?,?)",
                    arrayOf(c.group,c.profile,c.purpose,UUID.nameUUIDFromBytes(p.utf8("observed/"+c.group)).toString()))
                val added=db.insertWithOnConflict("observations",null,ContentValues().apply{
                    put("group_id",c.group);put("distinct_key",c.distinct);put("receipt_id",c.receiptId)
                    put("receipt_sha",c.receiptSha);put("original_sha",c.originalSha);put("prior_sha",c.priorSha)
                },SQLiteDatabase.CONFLICT_IGNORE)
                if(added>=0)db.execSQL("UPDATE study_groups SET state='candidate',not_before=0 WHERE id=?",arrayOf(c.group))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun wake(namespace:String){writableDatabase.execSQL("UPDATE study_groups SET state='candidate',not_before=0 WHERE namespace=? AND state='awaiting-signer'",arrayOf(namespace))}
        fun task():Task?{
            val db=readableDatabase
            val row=db.rawQuery("""SELECT g.id,g.profile,g.purpose,g.namespace FROM study_groups g
                WHERE g.not_before<=? AND g.state IN ('candidate','retrying') AND
                (SELECT count(DISTINCT distinct_key) FROM observations WHERE group_id=g.id AND used=0)>=
                    CASE WHEN g.profile='K06' THEN 1 ELSE 3 END
                ORDER BY g.not_before,g.id LIMIT 1""",arrayOf(System.currentTimeMillis().toString())).use{r->
                if(r.moveToFirst())List(4){r.getString(it)}else return null
            }
            val candidates=db.rawQuery("""SELECT distinct_key,receipt_id,receipt_sha,original_sha,prior_sha
                FROM observations o WHERE group_id=? AND used=0 AND o.rowid=
                    (SELECT min(n.rowid) FROM observations n WHERE n.group_id=o.group_id AND n.distinct_key=o.distinct_key AND n.used=0)
                ORDER BY o.rowid LIMIT ?""",arrayOf(row[0],if(row[1]=="K06")"1" else "3")).use{r->buildList{
                while(r.moveToNext())add(Candidate(row[0],row[1],row[2],r.getString(0),r.getString(1),r.getString(2),r.getString(3),r.getString(4)))
            }}
            return Task(row[0],row[1],row[2],row[3],candidates)
        }
        fun finish(task:Task,used:Boolean,state:String,detail:String,delay:Long){
            val db=writableDatabase;db.beginTransactionNonExclusive()
            try{
                if(used)for(c in task.candidates)db.execSQL("UPDATE observations SET used=1 WHERE group_id=? AND distinct_key=?",
                    arrayOf(task.key,c.distinct))
                db.execSQL("UPDATE study_groups SET state=?,detail=?,not_before=? WHERE id=?",
                    arrayOf<Any>(state,detail,System.currentTimeMillis()+delay,task.key))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    private fun pin(c:Context,row:JSONObject)=NexusIntegratedExecutables.retainedBinding(c,row.getString("profile"),row.getString("executableSha256"))
    private fun exact(c:Context,r:Candidate,s:CancellationSignal):JSONObject{
        val row=NexusIntegratedResults.evolutionReceipt(c,r.receiptId,r.receiptSha,s)
        val selected=if(r.profile=="K06"&&r.priorSha.isNotBlank()){
            val n=row.getJSONObject("nativeResult")
            val proof=checkNotNull(NexusOriginalInitiative.finishedMotionProof(c,n.getString("project"),r.receiptId,r.originalSha,r.receiptSha))
            finishedProjectCandidate(row,r.receiptSha,proof)
        }else candidate(row,r.receiptSha)
        require(selected==r){"The actual source evidence no longer qualifies"}
        return row
    }
    private fun raster(c:Context,saved:NexusIntegratedResults.Saved,s:CancellationSignal):Uri{
        val uri=NexusIntegratedResults.uri(c,saved)
        s.throwIfCanceled()
        require(NexusIntegratedResults.resolve(c,uri).first==saved)
        // The private generated-content provider verifies the exact held
        // descriptor during studyOriginal; no redundant media read here.
        return uri
    }
    /** A selective transformation may originate in the owner's Library,
     * not a previous generated picture. Use an exact currently authorized
     * registered digest and the ordinary read-only original provider. */
    private fun libraryRaster(c:Context,sha:String):Uri?{
        val registry=NexusRegistry(c)
        val account=com.openlocal.office.core.FgPermanentStorage.current(c)?.browser.orEmpty()
        val item=registry.voiceStudySources(sha,account).firstOrNull{row->
            row.mime.startsWith("image/")&&if(row.sourceKind=="cloud-verified")
                account.isNotBlank()&&row.accountKey==account&&registry.exactVerifiedCloudLocation(row)!=null
            else registry.localPresent(row)
        }?:return null
        return NexusLibraryProvider.uriForItem(c,item)
    }
    private fun proof(task:Task)=JSONObject().put("schema","nexus.observed-knowledge-study/1").put("profile",task.profile)
        .put("namespace",task.namespace).put("group",task.key).put("qualityAccepted",false)
        .put("observations",JSONArray(task.candidates.map{JSONObject().put("receipt",it.receiptId).put("receiptSha256",it.receiptSha)
            .put("originalSha256",it.originalSha).put("priorSha256",if(task.profile=="K06")"" else it.priorSha).put("independenceKey",it.distinct).apply{
                if(task.profile=="K06"&&it.priorSha.isNotBlank())put("finishedOriginalProofSha256",it.priorSha)
            }}))
    fun runSlice(c:Context,signal:CancellationSignal):Boolean=Store(c).use{store->
        val task=store.task()?:return@use false
        val existing=NexusKnowledgeFiles.current(c,task.namespace)
        if(existing!=null){
            require(existing.optString("profile")==task.profile&&existing.optJSONObject("autonomousStudy")?.optString("group")==task.key)
            val recorded=existing.getJSONObject("autonomousStudy").getJSONArray("observations")
            val previous=(0 until recorded.length()).map{recorded.getJSONObject(it).getString("receiptSha256")}.toSet()
            // Recover only the input receipt set actually published before
            // an interrupted queue acknowledgement.
            if(task.candidates.all{it.receiptSha in previous}){
                store.finish(task,true,"candidate","Recovered exact retained initial study",0)
                return@use true
            }
            if(task.profile=="K06"){
                store.finish(task,true,"retained","Existing exact loop study; downstream observations maintain it",0)
                return@use true
            }
            if(!NexusKnowledgeFiles.canEvolveLocally(c,existing)){
                store.finish(task,false,"awaiting-signer","New distinct production evidence retained; file-owned learner not authorized",0)
                return@use false
            }
            val batch=p.digest(proof(task))
            NexusKnowledgeFiles.studyBatchResult(c,task.namespace,batch)?.let{
                store.finish(task,true,"candidate","Recovered exact retained independent comparison",0)
                return@use true
            }
        }
        try{
            val rows=task.candidates.map{exact(c,it,signal)}
            val creator=existing?.let(NexusKnowledgeFiles::binding)?:NexusApprovedCreateEdition.open(c,"E09",null,signal)
            val provenance=proof(task)
            val batch=existing?.let{p.digest(provenance)}
            val checkedInputs=linkedMapOf<Uri,String>()
            fun current(){
                signal.throwIfCanceled()
                if(existing!=null)require(NexusKnowledgeFiles.current(c,task.namespace)?.getString("sha256")==existing.getString("sha256")){"Study predecessor changed"}
                for(e in task.candidates){
                    val bytes=checkNotNull(NexusIntegratedResults.observationReceipt(c,e.receiptId))
                    require(p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))==e.receiptSha)
                    if(e.profile=="K06"&&e.priorSha.isNotBlank()){
                        val n=JSONObject(bytes.toString(Charsets.UTF_8)).getJSONObject("nativeResult")
                        val exact=checkNotNull(NexusOriginalInitiative.finishedMotionProof(c,n.getString("project"),e.receiptId,e.originalSha,e.receiptSha))
                        require(p.digest(exact)==e.priorSha){"Finished original project changed"}
                    }
                }
                for((uri,sha) in checkedInputs){
                    if(uri.authority==c.packageName+".generated-content")require(NexusIntegratedResults.resolve(c,uri).first.sha==sha)
                    else require(NexusLibraryProvider.selectedOriginal(c,uri).sha256==sha&&libraryRaster(c,sha)==uri)
                }
            }
            fun produce():JSONObject=NexusPhoneBudget.exclusive(c,signal){
                    if(task.profile=="K06"){
                        val row=rows.single();val n=row.getJSONObject("nativeResult")
                        val source=task.candidates.single()
                        val animation=NexusIntegratedResults.sequence(c,pin(c,row),n.getString("plan"))
                        require(animation.saved.id==source.receiptId&&animation.saved.sha==source.originalSha&&
                            animation.take.studioLoop==(source.priorSha.isBlank())&&animation.take.shots.size==1)
                        checkedInputs[NexusIntegratedResults.uri(c,animation.saved)]=source.originalSha
                        val layout=n.getJSONObject("layout");val count=n.getInt("frames");val fps=n.getInt("fps")
                        require(fps in 1..240)
                        val codec=NexusAnimationFrames(layout.getInt("width"),layout.getInt("height"),count,fps)
                        require(codec.stride.toLong()*16<Runtime.getRuntime().maxMemory())
                        val expected=n.getString("orderedRgbaSha256")
                        require(p.sha.matches(expected))
                        val digest=ByteArray(32){expected.substring(it*2,it*2+2).toInt(16).toByte()}
                        val measured=if(source.priorSha.isNotBlank()){
                            val runtime=Runtime.getRuntime()
                            require(Math.multiplyExact(count.toLong(),160L)<runtime.maxMemory()-runtime.totalMemory()+runtime.freeMemory()){"Source clock fingerprint working memory unavailable"}
                            val frameHashes=ArrayList<String>(count)
                            codec.open(animation.file,digest).use{reader->
                                repeat(count){signal.throwIfCanceled();frameHashes.add(p.hex(MessageDigest.getInstance("SHA-256").digest(reader.next())))}
                                reader.finish()
                            }
                            val interval=NexusObservedAnimationCycle.detect(frameHashes,signal::throwIfCanceled)
                                ?:throw NexusObservedAnimationCycle.Inconclusive("No non-stationary exact observed raster cycle in the retained complete clock")
                            interval.json(source.originalSha,fps,count,frameHashes.first(),frameHashes[interval.last]).also{
                                provenance.put("observedCycle",it)
                            }
                            interval.last+1
                        }else count
                        NexusMotionCapacity.check(c,NexusIntegratedExecutables.retained(c,creator).admission,measured.toLong(),signal,true)
                        // Exact original compressed samples, not screenshots,
                        // temporal interpolation or recoloured preview pixels.
                        NexusPortableStage.open(c.cacheDir.canonicalFile,signal::throwIfCanceled).use{stage->
                            val frames=ArrayList<Uri>()
                            val frameRoots=ArrayList<String>()
                            codec.open(animation.file,digest).use{reader->
                                repeat(count){ordinal->
                                    signal.throwIfCanceled()
                                    reader.next(if(ordinal>=measured)null else {png->
                                        require(png.size.toLong()<=NexusPhoneBudget.spendable(stage.directory))
                                        val file=File(stage.directory,"frame-$ordinal.png")
                                        file.outputStream().use{it.write(png);it.fd.sync()}
                                        frames.add(Uri.fromFile(file))
                                        frameRoots.add(p.hex(MessageDigest.getInstance("SHA-256").digest(png)))
                                    })
                                }
                                reader.finish();require(frames.size==measured)

                            }
                            current()
                            NexusVisualKnowledge.create(c,"K06",task.purpose,frames,null,emptyList(),signal,fps,"",
                                emptyList(),emptyList(),creator,animation.take.project,beforeCommit=::current,autonomousStudy=provenance,exactOriginals=frameRoots){}
                        }
                    }else{
                        val inputs=mutableListOf<Uri>()
                        for((i,source) in task.candidates.withIndex()){
                            if(task.profile=="K02"){
                                val prior=NexusResultIndex.exactRaster(c,source.priorSha)?.let{raster(c,it,signal)}
                                    ?:checkNotNull(libraryRaster(c,source.priorSha)){"Exact before original not available"}
                                checkedInputs[prior]=source.priorSha
                                inputs.add(prior)
                            }
                            val row=rows[i];val files=row.getJSONArray("files")
                            val asset=(0 until files.length()).map(files::getJSONObject).single{it.optString("sha256")==source.originalSha&&it.optString("mime")=="image/png"}
                            val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
                                .appendPath(row.getString("profile")).appendPath(source.receiptId).appendPath(asset.getString("file")).build()
                            val after=NexusIntegratedResults.resolve(c,uri).first
                            require(after.id==source.receiptId&&after.sha==source.originalSha)
                            val output=raster(c,after,signal)
                            checkedInputs[output]=source.originalSha
                            inputs.add(output)
                        }
                        require(inputs.distinct().size==inputs.size)
                        current()
                        NexusVisualKnowledge.create(c,task.profile,task.purpose,inputs,existing,emptyList(),signal,0,"",
                            emptyList(),emptyList(),creator,null,intakeBatch=batch,beforeCommit=::current,
                            autonomousStudy=provenance.takeIf{existing==null},exactOriginals=inputs.map{checkedInputs.getValue(it)}){}
                    }
                }
            val result=if(existing==null)NexusIntegratedExecutables.learningLease(c,"E09",::produce)else produce()
            require(result.optString("namespace")==task.namespace&&result.optString("profile")==task.profile)
            val outcome=if(existing==null)"Signed native candidate retained" else if(result.optBoolean("measurementNoChange"))"No supported new measurement; previous revision retained"
                else if(result.optBoolean("selected"))"New native revision selected" else "Native comparison retained; previous revision selected"
            store.finish(task,true,"candidate","$outcome; independent acceptance not granted",0)
            true
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(inconclusive:NexusObservedAnimationCycle.Inconclusive){
            store.finish(task,true,"not-cycle",inconclusive.message.orEmpty(),0)
            true
        }
        catch(e:Exception){
            signal.throwIfCanceled()
            store.finish(task,false,"retrying",e.message.orEmpty().take(240),30L*60*1000)
            false
        }
    }
}
