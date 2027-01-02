package com.ailm.android.runtime

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.os.SystemClock
import androidx.core.database.sqlite.transaction
import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.documentfile.provider.DocumentFile
import com.ailm.android.runtime.ai.AiTaskTypes
import com.ailm.android.runtime.ai.ArtworkPairRanking
import com.ailm.android.runtime.ai.LocalAiManager
import com.ailm.android.runtime.ai.NativeInferenceCancellation
import com.ailm.android.workers.CharacterSheetIndexWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

object StandaloneRuntime {
    /** Optional host implementation for scoped cloud artwork. The same
     * Core workflow and path policy remain authoritative. Null means the
     * host does not own this URI. A non-null refusal never falls back to SAF. */
    data class NexusCloudArtworkRequest(val imageId:Int,val sourceUri:String,val sourceFolder:String,val sourceRelative:String,val bytes:Long,val sha:String,val folders:List<String>,val prefix:String,val extension:String,val automationGeneration:Long?=null,
        val reviewedSource:NexusRatingSource?=null, val decisionCurrent:(()->Boolean)?=null,
        val categoryEvidence:String?=null)
    @Volatile private var nexusArtworkCategoryEvidence:((NexusRatingSource)->String?)?=null
    @Volatile private var nexusArtworkCategoryPrediction:((NexusRatingSource,CoreOwnerArtworkAnalysis.Ref,String)->String?)?=null
    @Volatile private var nexusCloudArtworkMover: ((NexusCloudArtworkRequest)->Map<String,Any>?)? = null
    data class LibraryDuplicateSlice(val more:Boolean,val retryAt:Long=0)
    @Volatile private var nexusLibraryDuplicateDiscovery:((Set<String>?,()->Boolean)->LibraryDuplicateSlice)?=null
    fun installNexusLibraryDuplicateDiscovery(discovery:(Set<String>?,()->Boolean)->LibraryDuplicateSlice){
        nexusLibraryDuplicateDiscovery=discovery
    }
    fun discoverNexusLibraryDuplicates(expectedGeneration:Long,accounts:Set<String>?,stop:()->Boolean):LibraryDuplicateSlice{
        fun current()=automationRunIsCurrent(expectedGeneration)&&!stop()&&!Thread.currentThread().isInterrupted
        if(!current())return LibraryDuplicateSlice(false)
        val result=nexusLibraryDuplicateDiscovery?.invoke(accounts,::current)?:LibraryDuplicateSlice(false)
        return if(current())result else LibraryDuplicateSlice(false)
    }

    @Volatile private var nexusArtworkCatalogPreparation: ((() -> Boolean) -> Map<String, Any>)? = null
    @Volatile private var nexusArtworkCatalogReconciliationProbe: ((Boolean, () -> Boolean) -> Boolean)? = null

    @Volatile private var nexusOriginalReader: ((Int, Uri) -> java.io.InputStream?)? = null
    @Volatile private var nexusOriginalRecoveryReader: ((Int, Uri) -> java.io.InputStream?)? = null

    @Volatile private var ownerArtworkAnalysis: CoreOwnerArtworkAnalysis? = null
    private data class OwnerAnalysisCall(
        val ref: CoreOwnerArtworkAnalysis.Ref, val generation: Long?, val signal: android.os.CancellationSignal,
    )
    private val activeOwnerArtworkAnalysis = java.util.concurrent.atomic.AtomicReference<OwnerAnalysisCall?>()

    fun installOwnerArtworkAnalysis(port: CoreOwnerArtworkAnalysis) {
        ownerArtworkAnalysis = port
    }

    /** Called only after a same-app owner choice commits and releases the
     * control fence. Cancel an obsolete signal, never a later re-selection. */
    fun ownerArtworkAnalysisChoiceChanged() {
        val active = activeOwnerArtworkAnalysis.get()
        if (active != null && !ownerArtworkAnalysisCurrent(active.ref, active.generation))
            active.signal.cancel()
        signalCoreModelDependency()
        ownerArtworkRecognitionKnowledgeChanged()
    }

    /** After actual signed Knowledge/producer publication or owner teaching,
     * revisit only unresolved untouched native reviews whose exact prior
     * recognition scope differs. No computation runs on the writer thread. */
    private val nativeSeriesBackfillRunning=java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var nativeSeriesBackfillComplete=false
    /** One-time metadata-only cursor; never reads provider media. Each
     * accepted historical native receipt must match current exact source
     * revision and the persisted resolved subject. Existing human edits win. */
    fun nexusSeriesLibraryQuery():NexusSeriesLibraryQuery{
        ensureInitialized();requestNativeSeriesBackfill()
        return NexusSeriesLibraryQuery(database)
    }

    fun requestNativeSeriesBackfill(){
        if(!::database.isInitialized||nativeSeriesBackfillComplete||!nativeSeriesBackfillRunning.compareAndSet(false,true))return
        runtimeScope.launch(Dispatchers.IO){
            try{
                var series=true;var inferred=true
                while(series||inferred){
                    if(series)series=backfillNativeSeriesPage()
                    if(inferred)inferred=backfillInferredFamilyPage()
                    kotlinx.coroutines.yield()
                }
                nativeSeriesBackfillComplete=true
            }catch(failure:Exception){Log.w("AsterionAutomation","Native Series metadata recovery will resume.",failure)}
            finally{nativeSeriesBackfillRunning.set(false)}
        }
    }

    private fun backfillNativeSeriesPage():Boolean{
        val db=database.writableDatabase
        return db.transaction(exclusive=false){
            val state=rawQuery("SELECT after_image,complete FROM fusion_native_series_backfill WHERE slot=1",null).use{
                check(it.moveToFirst());it.getInt(0) to it.getInt(1)
            }
            if(state.second!=0)return@transaction false
            val ids=rawQuery("""SELECT DISTINCT image_id FROM fusion_native_recognition_evidence
                WHERE image_id>? ORDER BY image_id LIMIT 64""",arrayOf(state.first.toString())).use{rows->
                buildList{while(rows.moveToNext())add(rows.getInt(0))}
            }
            for(image in ids){
                val pin=readNexusRatingSource(this,image)?:continue
                val sha=pin.sha256?:continue
                val revision=ReviewProcessing.revision(image,pin)?:continue
                if(nexusArtworkCatalogStore().hasSourceConflict(image)||CoreE08Junk.suppressMembership(this,image,sha,revision))continue
                CoreOwnerArtworkEvidence.retainedGalleryProjection(this,image,sha,retain=true)
                val resolved=rawQuery("SELECT subject_index,resolved_character_id FROM fusion_image_subjects WHERE image_id=? AND status='resolved' AND resolved_character_id IS NOT NULL",
                    arrayOf(image.toString())).use{r->buildMap{while(r.moveToNext())put(r.getInt(0),r.getString(1))}}
                if(resolved.isEmpty())continue
                val accepted=mutableMapOf<Int,MutableSet<Pair<CoreOwnerArtworkAnalysis.CanonicalIdentity,String>>>()
                rawQuery("SELECT proof,evidence FROM fusion_native_recognition_evidence WHERE image_id=? AND source_revision=?",
                    arrayOf(image.toString(),revision)).use{r->
                    while(r.moveToNext()){
                        val proof=r.getString(0);val evidence=runCatching{JSONObject(r.getString(1))}.getOrNull()?:continue
                        if(evidence.optString("schema")!="nexus.core-native-recognition/1"||evidence.optString("interpretation")!="grounded-interpretation"||
                            evidence.optJSONObject("original")?.optString("sha256")!=sha||!proof.matches(Regex("[a-f0-9]{64}")))continue
                        val partial=evidence.optJSONArray("acceptedSeriesSubjects")
                        val subjects=partial?:evidence.optJSONArray("filingSubjects")?:continue
                        for(i in 0 until subjects.length()){
                            val row=subjects.optJSONObject(i)?:continue
                            val index=if(partial!=null)row.optInt("subjectIndex",-1) else i
                            val id=row.optString("identity")
                            val original=evidence.optJSONArray("subjects")?.optJSONObject(index)?:continue
                            if(resolved[index]!=id||original.optString("identity")!=id||original.optString("status")!="identified-inferred")continue
                            val name=row.optString("name");val series=row.optString("seriesCode");val title=row.optString("series")
                            if(listOf(id,name,series,title).any(String::isBlank))continue
                            accepted.getOrPut(index){linkedSetOf()}.add(CoreOwnerArtworkAnalysis.CanonicalIdentity(id,name,series,title) to proof)
                        }
                    }
                }
                for((index,evidence) in accepted){
                    val candidate=evidence.map{it.first}.distinct().singleOrNull()?:continue
                    if(rawQuery("SELECT 1 FROM fusion_native_series_membership WHERE image_id=? AND subject_index=? AND source_sha=?",
                            arrayOf(image.toString(),index.toString(),sha)).use{it.moveToFirst()})continue
                    CoreOwnerArtworkEvidence.putSeriesMembership(this,image,revision,sha,index,candidate,evidence.first().second,false)
                }
            }
            val finished=ids.size<64
            execSQL("UPDATE fusion_native_series_backfill SET after_image=?,complete=? WHERE slot=1",
                arrayOf(ids.lastOrNull()?:state.first,if(finished)1 else 0))
            !finished
        }
    }

    /** The ordinary semantic collector previously omitted two admitted
     * native representation families. Reopen only exact current retained
     * Analysis receipts, in the existing IO metadata recovery worker. The
     * original, owner edits, signed Gallery projection, model custody and
     * in-flight semantic retrieval cursor are never rewritten. */
    private fun backfillInferredFamilyPage():Boolean{
        val db=database.writableDatabase
        return db.transaction(exclusive=false){
            val state=rawQuery("SELECT after_image,complete FROM nx_e08_inferred_family_recovery WHERE slot=1",null).use{r->
                check(r.moveToFirst());r.getInt(0) to r.getInt(1)
            }
            if(state.second!=0)return@transaction false
            val ids=rawQuery("""SELECT DISTINCT image_id FROM fusion_native_recognition_evidence
                WHERE image_id>? ORDER BY image_id LIMIT 64""",arrayOf(state.first.toString())).use{rows->
                buildList{while(rows.moveToNext())add(rows.getInt(0))}}
            for(image in ids){
                val pin=readNexusRatingSource(this,image)?:continue
                val sha=pin.sha256?:continue
                val revision=ReviewProcessing.revision(image,pin)?:continue
                if(nexusArtworkCatalogStore().hasSourceConflict(image)||CoreE08Junk.suppressMembership(this,image,sha,revision))continue
                val subjectProof=CoreOwnerArtworkEvidence.retainedGalleryProjection(this,image,sha)?.proof
                rawQuery("""SELECT n.proof,n.evidence FROM fusion_native_recognition_evidence n
                    JOIN fusion_owner_analysis_evidence a ON a.image_id=n.image_id AND a.source_revision=n.source_revision
                    AND a.edition=n.edition AND a.authority=n.authority AND a.proof=n.proof
                    WHERE n.image_id=? AND n.source_revision=? ORDER BY n.edition,n.authority""",arrayOf(image.toString(),revision)).use{r->
                    while(r.moveToNext()){
                        val proof=r.getString(0);val evidence=runCatching{JSONObject(r.getString(1))}.getOrNull()?:continue
                        CoreE08InferredImageObservations.recoverFamilies(this,image,sha,proof,evidence,subjectProof)
                    }
                }
            }
            val finished=ids.size<64
            execSQL("UPDATE nx_e08_inferred_family_recovery SET after_image=?,complete=? WHERE slot=1",
                arrayOf(ids.lastOrNull()?:state.first,if(finished)1 else 0))
            !finished
        }
    }

    private val legacyOwnerSeriesRecoveryRunning=java.util.concurrent.atomic.AtomicBoolean(false)
    private data class HistoricalCorrection(val review:Long,val payload:String,val correction:String,val clock:Long,val proof:String)

    /** Only approved historical owner corrections that actually preserve a
     * source-revision witness may be migrated. A guessed old classifier
     * identity, ambiguous name, stale byte revision or unbound manual row is
     * kept historically, not stamped as native E08 recognition. */
    private fun requestLegacyOwnerSeriesRecovery(){
        if(!::database.isInitialized||!legacyOwnerSeriesRecoveryRunning.compareAndSet(false,true))return
        runtimeScope.launch(Dispatchers.IO){
            try{
                val port=ownerArtworkAnalysis?:return@launch
                val choice=ownerArtworkAnalysisSelection(false) as? CoreOwnerArtworkAnalysis.Selection.Selected?:return@launch
                val roster=port.recognitionRoster(choice.ref)?:return@launch
                val prefs=appContext.getSharedPreferences("nexus-native-owner-series-migration-v1",Context.MODE_PRIVATE)
                val scope=choice.ref.edition+":"+roster
                var cursor=if(prefs.getString("scope",null)==scope)prefs.getInt("after",0)else 0
                if(prefs.getString("scope",null)==scope&&prefs.getBoolean("complete",false))return@launch
                val db=database.writableDatabase
                while(port.selected()==choice&&!Thread.currentThread().isInterrupted){
                    val images=db.rawQuery("""SELECT DISTINCT s.image_id FROM fusion_image_subjects s
                        JOIN images i ON i.image_id=s.image_id
                        WHERE s.image_id>? AND s.status='corrected' AND s.resolved_character_id IS NOT NULL AND i.active=1
                        AND NOT EXISTS(SELECT 1 FROM fusion_native_series_membership m
                          JOIN fusion_image_fingerprints f ON f.image_id=m.image_id AND f.sha256=m.source_sha
                          WHERE m.image_id=s.image_id AND m.subject_index=s.subject_index)
                        ORDER BY s.image_id LIMIT 32""",arrayOf(cursor.toString())).use{r->
                        buildList{while(r.moveToNext())add(r.getInt(0))}}
                    for(image in images){
                        if(port.selected()!=choice||Thread.currentThread().isInterrupted)return@launch
                        val source=readNexusRatingSource(db,image)?:continue
                        val sha=source.sha256?.takeIf{it.matches(Regex("[a-f0-9]{64}"))}?:continue
                        val revision=ReviewProcessing.revision(image,source)?:continue
                        if(nexusArtworkCatalogStore().hasSourceConflict(image)||CoreE08Junk.suppressMembership(db,image,sha,revision))continue
                        val subjects=db.rawQuery("""SELECT subject_index,resolved_character_id FROM fusion_image_subjects
                            WHERE image_id=? AND status='corrected' AND resolved_character_id IS NOT NULL""",
                            arrayOf(image.toString())).use{r->buildMap{while(r.moveToNext())put(r.getInt(0),r.getString(1))}}
                        for((index,id) in subjects){
                            if(!id.matches(Regex("CH[0-9]+")))continue
                            val proof=db.rawQuery("""SELECT review_id,payload_json,correction_json,last_updated_ms FROM review_items
                                WHERE image_id=? AND image_uri=? AND review_type IN ('character_resolution','owner_analysis_review')
                                  AND status='approved' ORDER BY last_updated_ms DESC,review_id DESC""",
                                arrayOf(image.toString(),source.uri)).use{r->
                                var witness:HistoricalCorrection?=null
                                while(r.moveToNext()){
                                    val rawPayload=r.getString(1);val rawCorrection=r.getString(2)
                                    val payload=runCatching{JSONObject(rawPayload)}.getOrNull()?:continue
                                    val correction=runCatching{JSONObject(rawCorrection)}.getOrNull()?:continue
                                    if(payload.optString("processing_revision")!=revision)continue
                                    val declared=correction.optInt("subject_index",-1)
                                    val ids=correction.optJSONArray("characters")
                                    val exact=if(ids!=null&&declared==-1&&ids.length()==subjects.size&&subjects.keys.sorted()==(0 until ids.length()).toList())
                                        ids.optString(index)==id
                                        else correction.optString("character_id")==id&&(declared==index||declared==-1&&subjects.size==1&&index==0)
                                    if(!exact)continue
                                    val proof=java.security.MessageDigest.getInstance("SHA-256").digest(
                                        JSONObject().put("schema","nexus.retained-owner-series-correction/1").put("revision",revision)
                                            .put("review",r.getLong(0)).put("clock",r.getLong(3)).put("payload",rawPayload)
                                            .put("correction",rawCorrection).put("subject",index).toString().toByteArray(Charsets.UTF_8))
                                        .joinToString(""){ "%02x".format(it.toInt() and 255) }
                                    witness=HistoricalCorrection(r.getLong(0),rawPayload,rawCorrection,r.getLong(3),proof)
                                    break
                                };witness
                            }?:continue
                            val canonical=port.reviewedIdentities(choice.ref,listOf(id))?.singleOrNull()?.takeIf{it.id==id}?:continue
                            db.transaction(exclusive=false){
                                if(port.selected()!=choice||readNexusRatingSource(this,image)!=source||
                                    nexusArtworkCatalogStore().hasSourceConflict(image)||
                                    !rawQuery("""SELECT 1 FROM fusion_image_subjects WHERE image_id=? AND subject_index=?
                                        AND status='corrected' AND resolved_character_id=?""",arrayOf(image.toString(),index.toString(),id))
                                        .use{it.moveToFirst()})return@transaction
                                if(rawQuery("SELECT 1 FROM fusion_native_series_membership WHERE image_id=? AND subject_index=? AND source_sha=?",
                                    arrayOf(image.toString(),index.toString(),sha)).use{it.moveToFirst()})return@transaction
                                if(!rawQuery("""SELECT 1 FROM review_items WHERE review_id=? AND status='approved'
                                    AND payload_json=? AND correction_json=? AND last_updated_ms=?""",
                                    arrayOf(proof.review.toString(),proof.payload,proof.correction,proof.clock.toString()))
                                    .use{it.moveToFirst()})return@transaction
                                CoreOwnerArtworkEvidence.putSeriesMembership(this,image,revision,sha,index,canonical,proof.proof,true)
                            }
                        }
                    }
                    if(port.recognitionRoster(choice.ref)!=roster)return@launch
                    cursor=images.lastOrNull()?:cursor
                    val done=images.size<32
                    check(prefs.edit().putString("scope",scope).putInt("after",cursor).putBoolean("complete",done).commit())
                    if(done)break
                    kotlinx.coroutines.yield()
                }
            }catch(failure:Exception){Log.w("AsterionAutomation","Verified historical owner correction recovery deferred.",failure)}
            finally{legacyOwnerSeriesRecoveryRunning.set(false)}
        }
    }

    fun ownerArtworkRecognitionKnowledgeChanged(){
        if(!::database.isInitialized)return
        requestNativeSeriesBackfill()
        requestLegacyOwnerSeriesRecovery()
        runtimeScope.launch(Dispatchers.IO){
            runCatching{if(reconsiderNativeUnresolved()>0)wakeReviewedFiling()}
                .onFailure{Log.w("AsterionAutomation","Native reconsideration waits for the next discovery.",it)}
        }
    }

    private fun reconsiderNativeUnresolved():Int{
        if(!automationRecognitionEnabled())return 0
        val port=ownerArtworkAnalysis?:return 0
        val choice=port.selected() as? CoreOwnerArtworkAnalysis.Selection.Selected?:return 0
        if(!port.usesNativeRecognition(choice.ref))return 0
        val roster=port.recognitionRoster(choice.ref)?:return 0
        val snapshot=CoreOwnerArtworkEvidence.conceptSnapshot(database.readableDatabase,choice.ref)
        val scope=CoreOwnerArtworkEvidence.recognitionScope(choice.ref,roster,snapshot?.reviewDigest.orEmpty())
        return database.writableDatabase.transaction(exclusive=false){
            if(!automationRecognitionEnabled()||port.selected()!=choice)return@transaction 0
            CoreOwnerArtworkEvidence.requeueUnresolved(this,scope)
        }
    }

    fun installNexusOriginalReader(reader: (Int, Uri) -> java.io.InputStream?) {
        nexusOriginalReader = reader
    }

    fun installNexusOriginalRecoveryReader(reader:(Int,Uri)->java.io.InputStream?){
        nexusOriginalRecoveryReader=reader
    }

    fun installNexusArtworkCatalogPreparation(preparer: (() -> Boolean) -> Map<String, Any>) {
        nexusArtworkCatalogPreparation = preparer
    }

    fun installNexusArtworkCatalogReconciliationProbe(probe: (Boolean, () -> Boolean) -> Boolean) {
        nexusArtworkCatalogReconciliationProbe = probe
    }

    internal fun nexusArtworkCatalogNeedsReconciliation(expectedGeneration: Long, checkFrontier: Boolean): Boolean {
        val probe = nexusArtworkCatalogReconciliationProbe ?: return false
        fun current() = automationRunIsCurrent(expectedGeneration) && !Thread.currentThread().isInterrupted
        return current() && probe(checkFrontier, ::current) && current()
    }

    /** Host catalogue metadata is reconciled before the Core candidate count;
     * the callback must not acquire originals or invent source provenance. */
    fun prepareNexusArtworkCatalog(expectedGeneration: Long): Map<String, Any> {
        ensureInitialized()
        val preparer = nexusArtworkCatalogPreparation ?: return mapOf("ok" to true, "status" to "native_catalogue")
        // The host polls this from inside a SQLite import transaction.
        // Do not wait on the controller while its receipt writer waits on
        // SQLite. Poll the atomically captured durable generation instead.
        fun current() = readAutomationRunState().isCurrent(expectedGeneration) && !Thread.currentThread().isInterrupted
        if (!current()) return interruptedAutomationResult()
        val result = preparer(::current)
        return if (current()) result else interruptedAutomationResult()
    }

    fun installNexusArtworkCategoryPrediction(reader:(NexusRatingSource,CoreOwnerArtworkAnalysis.Ref,String)->String?){
        nexusArtworkCategoryPrediction=reader
    }
    fun nexusRetainedArtworkCategoryFeatures(imageId:Int,pin:NexusRatingSource):Pair<CoreOwnerArtworkAnalysis.Ref,String>?{
        ensureInitialized()
        if(pin.sha256==null||pin!=nexusRatingSource(imageId)||nexusArtworkCatalogStore().hasSourceConflict(imageId))return null
        val choice=selectedArtworkRatingEdition() as? CoreOwnerArtworkAnalysis.Selection.Selected?:return null
        if(ownerArtworkAnalysis?.usesNativeRecognition(choice.ref)!=true)return null
        val revision=ReviewProcessing.revision(imageId,pin)?:return null
        val retained=CoreOwnerArtworkEvidence.retainedLearning(database.readableDatabase,choice.ref,imageId,revision)?:return null
        val body=JSONObject(retained.evidence);val original=body.optJSONObject("original")?:return null
        if(body.optString("schema")!="nexus.core-native-recognition/1"||original.optString("sha256")!=pin.sha256||
            original.optLong("size",-1)!=pin.bytes||body.optJSONObject("learnedFeatures")?.optBoolean("learningAllowed")!=true)return null
        return (choice.ref to retained.evidence).takeIf{pin==nexusRatingSource(imageId)&&choice==selectedArtworkRatingEdition()}
    }

    fun installNexusArtworkCategoryEvidence(reader:(NexusRatingSource)->String?){
        nexusArtworkCategoryEvidence=reader
    }

    /** A category label changes only physical routing, not accepted
     * identity. Preserve the exact completed source/route in a resumable
     * queue before admitting that one image to the normal automation pass. */
    fun ownerArtworkCategoryChanged(imageId:Int,pin:NexusRatingSource):Boolean{
        ensureInitialized()
        if(pin.sha256==null||pin.account==null||pin.bytes==null||pin.bytes<=0)return false
        val desired=runCatching{nexusArtworkCategoryEvidence?.invoke(pin)}.getOrElse{return false}
        val changed=database.writableDatabase.transaction(exclusive=false){
            if(readNexusRatingSource(this,imageId)!=pin||nexusArtworkCatalogStore().hasSourceConflict(imageId))return@transaction false
            CorePreferenceEvidence.dirty(this,imageId)
            val pending=rawQuery("SELECT 1 FROM fusion_native_category_refile WHERE image_id=? AND source_sha=? AND account=? AND bytes=?",
                arrayOf(imageId.toString(),pin.sha256,pin.account,pin.bytes.toString())).use{it.moveToFirst()}
            if(pending){
                val row=rawQuery("SELECT route_json FROM fusion_native_category_refile WHERE image_id=?",arrayOf(imageId.toString())).use{it.moveToFirst();JSONObject(it.getString(0))}
                row.put("category",desired?:JSONObject.NULL)
                execSQL("UPDATE fusion_native_category_refile SET route_json=? WHERE image_id=?",arrayOf(row.toString(),imageId))
                resolutionStore.markAutomationState(imageId,"organization_pending",true,false,false)
                return@transaction true
            }
            if(!hasCompletedFiling(this,imageId,pin))return@transaction false
            val members=rawQuery("""SELECT subject_index,character_id,character_name,series_code,series_name
                FROM fusion_native_series_membership WHERE image_id=? AND source_sha=? ORDER BY subject_index""",
                arrayOf(imageId.toString(),pin.sha256)).use{r->buildList{
                    while(r.moveToNext())add(JSONObject().put("index",r.getInt(0)).put("identity",r.getString(1))
                        .put("name",r.getString(2)).put("seriesCode",r.getString(3)).put("series",r.getString(4)))
                }}
            val current=resolutionStore.currentResolvedSubjectIdentities(imageId)
            val route=if(members.isNotEmpty()&&members.associate{it.getInt("index") to it.getString("identity")}==current)
                JSONObject().put("members",JSONArray(members)).put("originalCharacter",false)
            else{
                // Historical exact accepted native result may predate the
                // indexed Series projection; no legacy roster inheritance.
                val choice=selectedArtworkRatingEdition() as? CoreOwnerArtworkAnalysis.Selection.Selected?:return@transaction false
                val revision=ReviewProcessing.revision(imageId,pin)?:return@transaction false
                val prior=CoreOwnerArtworkEvidence.retainedLearning(this,choice.ref,imageId,revision)?:return@transaction false
                val body=JSONObject(prior.evidence)
                if(body.optJSONObject("original")?.optString("sha256")!=pin.sha256||
                    body.optString("interpretation")!="grounded-interpretation")return@transaction false
                val subjects=body.optJSONArray("filingSubjects")?:JSONArray()
                val explicitOriginal=rawQuery("SELECT COUNT(*),COUNT(CASE WHEN status='original_character' THEN 1 END) FROM fusion_image_subjects WHERE image_id=?",
                    arrayOf(imageId.toString())).use{it.moveToFirst()&&it.getInt(0)==1&&it.getInt(1)==1}
                val original=body.optBoolean("originalCharacter")||explicitOriginal
                val scenery=body.optBoolean("scenery")&&CoreE08Junk.retainedRoute(body)?.scenery==true&&
                    rawQuery("SELECT 1 FROM fusion_image_subjects WHERE image_id=? LIMIT 1",arrayOf(imageId.toString())).use{!it.moveToFirst()}
                if(scenery&&!original)JSONObject().put("members",JSONArray()).put("originalCharacter",false).put("scenery",true)
                else if(original&&(subjects.length()==0||explicitOriginal))JSONObject().put("members",JSONArray()).put("originalCharacter",true)
                else if(!original&&subjects.length()>0){
                    val accepted=(0 until subjects.length()).map{i->JSONObject(subjects.getJSONObject(i).toString()).put("index",i)}
                    if(accepted.associate{it.getInt("index") to it.getString("identity")}!=current)return@transaction false
                    JSONObject().put("members",JSONArray(accepted)).put("originalCharacter",false)
                }else return@transaction false
            }
            execSQL("INSERT OR REPLACE INTO fusion_native_category_refile(image_id,source_sha,account,bytes,route_json) VALUES(?,?,?,?,?)",
                arrayOf(imageId,pin.sha256,pin.account,pin.bytes,route.put("category",desired?:JSONObject.NULL).toString()))
            resolutionStore.markAutomationState(imageId,"organization_pending",true,false,false)
            true
        }
        if(changed)wakeReviewedFiling()
        return changed
    }

    /** Category-only retry never runs inference or duplicate comparison.
     * Its explicit reviewed media category and exact accepted identity are
     * independently revalidated immediately before the conditional mover. */
    private fun categoryRefile(imageId:Int,pinned:NexusRatingSource?,generation:Long):Map<String,Any>?{
        if(!automationOrganizationEnabled())return null
        val db=database.readableDatabase
        val stored=db.rawQuery("SELECT source_sha,account,bytes,route_json FROM fusion_native_category_refile WHERE image_id=?",
            arrayOf(imageId.toString())).use{if(it.moveToFirst())listOf(it.getString(0),it.getString(1),it.getLong(2).toString(),it.getString(3))else null}?:return null
        val source=nexusRatingSource(imageId)?:return automationFingerprintSourceChanged()
        if(pinned!=null&&!pinned.matchesRevision(source))return automationFingerprintSourceChanged()
        if(source.sha256!=stored[0]||source.account!=stored[1]||source.bytes?.toString()!=stored[2]){
            // No old accepted identity can follow replacement bytes.
            database.writableDatabase.delete("fusion_native_category_refile","image_id=? AND source_sha=?",arrayOf(imageId.toString(),stored[0]))
            return null
        }
        val route=JSONObject(stored[3]);val members=route.getJSONArray("members")
        val rows=(0 until members.length()).map(members::getJSONObject)
        val choice=selectedArtworkRatingEdition() as? CoreOwnerArtworkAnalysis.Selection.Selected
        fun identityCurrent():Boolean{
            if(!automationOrganizationEnabled()||nexusRatingSource(imageId)!=source||nexusArtworkCatalogStore().hasSourceConflict(imageId)||!automationRunIsCurrent(generation))return false
            val wanted=if(route.isNull("category"))null else route.optString("category")
            if(runCatching{nexusArtworkCategoryEvidence?.invoke(source)==wanted}.getOrDefault(false).not())return false
            if(route.optBoolean("originalCharacter"))return rows.isEmpty()&&resolutionStore.currentResolvedSubjectIdentities(imageId).isEmpty()
            if(route.optBoolean("scenery")){
                val selected=choice?.ref?:return false
                val revision=ReviewProcessing.revision(imageId,source)?:return false
                val retained=CoreOwnerArtworkEvidence.retainedLearning(db,selected,imageId,revision)?:return false
                val native=CoreE08Junk.retainedRoute(JSONObject(retained.evidence))?:return false
                return rows.isEmpty()&&native.scenery&&ownerArtworkAnalysis?.routeCurrent(selected,native)==true&&
                    db.rawQuery("SELECT 1 FROM fusion_image_subjects WHERE image_id=? LIMIT 1",arrayOf(imageId.toString())).use{!it.moveToFirst()}
            }
            if(rows.associate{it.getInt("index") to it.getString("identity")}!=resolutionStore.currentResolvedSubjectIdentities(imageId))return false
            val active=choice?.let{ownerArtworkAnalysis?.reviewedIdentities(it.ref,rows.map{row->row.getString("identity")})}?:return false
            return active.size==rows.size&&active.zip(rows).all{(id,row)->
                id.id==row.optString("identity")&&id.name==row.optString("name")&&id.seriesCode==row.optString("seriesCode")&&id.seriesName==row.optString("series")}
        }
        if(!identityCurrent())return mapOf("ok" to false,"status" to "retry_required","message" to "Accepted identity or exact original is temporarily unavailable; category correction retained.")
        val record=repository.getImageRecordsByIds(listOf(imageId)).singleOrNull()?:return automationFingerprintSourceChanged()
        val prominence=db.rawQuery("SELECT subject_index,prominence FROM fusion_image_subjects WHERE image_id=?",arrayOf(imageId.toString())).use{r->
            buildMap{while(r.moveToNext())put(r.getInt(0),r.getDouble(1))}
        }
        if(rows.any{prominence[it.getInt("index")]?.let{v->v in 0.0..1.0}!=true})return mapOf("ok" to false,"status" to "retry_required","message" to "Accepted subject layout unavailable.")
        val plan=AutomationPathPolicy.plan(rows.map{row->ResolvedCharacterPathInput(row.getInt("index"),prominence.getValue(row.getInt("index")),
            row.getString("name"),row.getString("seriesCode"),row.getString("series"))},originalCharacter=route.optBoolean("originalCharacter"),scenery=route.optBoolean("scenery"))
            ?:return mapOf("ok" to false,"status" to "retry_required","message" to "Canonical route unavailable.")
        val move=hostArtworkMove(record,plan.folderSegments,plan.filenameParts.map(::safeAutomationPathSegment).joinToString(" - "),
            record.filename.substringAfterLast('.',""),generation,source,decisionCurrent=::identityCurrent)
            ?:return mapOf("ok" to false,"status" to "retry_required","message" to "Verified category filing unavailable.")
        if(!FusionOrganizationReceipt.committed(move)||move["move_id"]?.toString().isNullOrBlank()&&!verifiedCanonicalNoop(move,source))
            return mapOf("ok" to false,"status" to "retry_required","message" to (move["message"]?.toString()?:"Category correction retained."),"organization" to move)
        val done=database.writableDatabase.transaction(exclusive=false){
            val live=readNexusRatingSource(this,imageId)?:return@transaction false
            if(!automationRunIsCurrent(generation)||live.sha256!=source.sha256||live.bytes!=source.bytes||live.account!=source.account||
                live.remoteId!=source.remoteId||live.checksum!=source.checksum||live.uri!=move["uri"]||nexusArtworkCatalogStore().hasSourceConflict(imageId))return@transaction false
            if(delete("fusion_native_category_refile","image_id=? AND source_sha=? AND route_json=?",arrayOf(imageId.toString(),stored[0],stored[3]))!=1)return@transaction false
            resolutionStore.markAutomationState(imageId,"complete",true,true,false)
            true
        }
        return if(done)mapOf("ok" to true,"status" to "owner_analysis_filed","automation_state" to "complete","organization" to move,
            "workflow" to mapOf("queued_for_review" to false),"message" to "Category correction filed; accepted identity retained.")
        else interruptedAutomationResult()
    }

    fun installNexusCloudArtworkMover(mover:(NexusCloudArtworkRequest)->Map<String,Any>?) {
        nexusCloudArtworkMover=mover
    }

    private fun hostArtworkMove(record:LocalRepository.ImageRecord,folders:List<String>,prefix:String,extension:String,generation:Long?=null,
        reviewedSource:NexusRatingSource?=null, categoryEvidence:String?=null, categoryCurrent:(()->String?)?=null, decisionCurrent:(()->Boolean)?=null):Map<String,Any>? {
        val mover=nexusCloudArtworkMover?:return null
        if(Uri.parse(record.uri).authority!="com.asterion.nexus.terabox.documents")return null
        if(!automationOrganizationEnabled()||generation!=null&&!automationRunIsCurrent(generation))return interruptedAutomationResult()
        val size=record.sizeBytes?:0L
        val sha=database.readableDatabase.rawQuery(
            "SELECT f.sha256 FROM fusion_image_fingerprints f JOIN images i ON i.image_id=f.image_id "+
                "WHERE f.image_id=? AND f.source_size_bytes=? AND i.uri=? AND i.active=1 "+
                "AND ${FusionArtworkOrder.currentFingerprint} AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}",
            arrayOf(record.imageId.toString(),size.toString(),record.uri)
        ).use{if(it.moveToFirst())it.getString(0).orEmpty() else ""}
        if(size<=0||!sha.matches(Regex("[a-f0-9]{64}")))return mapOf("ok" to false,"status" to "cloud_identity_missing","message" to "Verified source fingerprint required.")
        val categorySource=reviewedSource?:nexusRatingSource(record.imageId)
        val reader=nexusArtworkCategoryEvidence
        fun liveCategory():String?{
            val pin=categorySource?.takeIf{it.uri==record.uri&&it.sha256==sha&&it.bytes==size&&it==nexusRatingSource(record.imageId)}
                ?:return null
            return (reader?.invoke(pin)?:categoryCurrent?.invoke()?.takeIf{it==categoryEvidence})
                ?.takeIf{it in setOf("artwork","cosplay")}
        }
        val verifiedCategory=liveCategory()
        val currentDecision={
            automationOrganizationEnabled()&&(generation==null||automationRunIsCurrent(generation))&&
                (decisionCurrent?.invoke()!=false)&&runCatching{liveCategory()==verifiedCategory}.getOrDefault(false)
        }
        return mover(NexusCloudArtworkRequest(record.imageId,record.uri,record.folderUri,record.relativePath,size,sha,folders.map(::safeAutomationPathSegment),prefix,extension,generation,reviewedSource,currentDecision,verifiedCategory))
            ?:mapOf("ok" to false,"status" to "cloud_unavailable","message" to "Scoped cloud routing unavailable.")
    }

    data class NexusCloudArtworkMoveProof(
        val account: String, val fromPath: String, val toPath: String,
        val objectId: Long, val bytes: Long, val checksum: String,
        val sha256: String, val modifiedAtMs: Long,
    )

    /** Only the existing exact, verified remote move/undo finalizer calls
     * this. It performs no provider request or new organization. */
    fun nexusCommitCloudArtworkPath(imageId: Int, oldUri: String, newUri: String,
        folderUri: String, parentUri: String, folderName: String, filename: String, relativePath: String,
        proof: NexusCloudArtworkMoveProof): Boolean =
        nexusArtworkCatalogStore().commitVerifiedRelocation(imageId, oldUri, newUri,
            folderUri, parentUri, folderName, filename, relativePath, proof)

    private const val RUNTIME_TRACE_TAG = "AilmTraceRuntime"
    private const val AUTOMATION_PREFS = "ailm_automation"
    private const val DIAGNOSTIC_PREFS = "ailm_diagnostic_display"
    private const val DIAGNOSTIC_CUTOFF_KEY = "hide_completed_before_ms"
    private const val AUTOMATION_STATUS_KEY = "status"
    private const val AUTOMATION_TOTAL_KEY = "total"
    private const val AUTOMATION_PROCESSED_KEY = "processed"
    private const val AUTOMATION_FAILED_KEY = "failed"
    private const val AUTOMATION_REVIEW_KEY = "review"
    private const val AUTOMATION_SKIPPED_KEY = "skipped"
    private const val AUTOMATION_CURRENT_IMAGE_KEY = "current_image_id"
    private const val AUTOMATION_MESSAGE_KEY = "message"
    private const val AUTOMATION_LAST_TOTAL_MS = "last_image_total_ms"
    private const val AUTOMATION_LAST_TIMED_IMAGE = "last_timed_image_id"
    private const val AUTOMATION_UPDATED_AT_KEY = "updated_at_ms"
    private const val AUTOMATION_PAUSE_REQUESTED_KEY = "pause_requested"
    private const val AUTOMATION_DISCOVERY_HELD = "held_between_passes_v1"
    private const val AUTOMATION_LEGACY_REVIEW_REPAIR_V1_KEY = "legacy_review_repair_v1_done"
    private const val AUTOMATION_CURSOR_ORDER_KEY = "cursor_imported_order"
    private const val AUTOMATION_CURSOR_IMAGE_KEY = "cursor_image_id"
    private const val AUTOMATION_INDEPENDENT_ORDER_KEY = "independent_order"
    private const val AUTOMATION_INDEPENDENT_ID_KEY = "independent_id"
    private const val AUTOMATION_SOURCE_WAIT_KEY = "source_wait"
    private const val AUTOMATION_SOURCE_RETRY_AT_KEY = "source_provider_retry_at_ms"
    private const val AUTOMATION_SOURCE_WAKE_AT_KEY = "source_wait_wake_at_ms"
    private const val AUTOMATION_SOURCE_WAKE_STREAK_KEY = "source_wait_next_streak"
    private const val AUTOMATION_MODEL_WAIT_KEY = "model_dependency_wait"
    private const val AUTOMATION_PROBED_KEY = "probe_completed"
    private const val AUTOMATION_CATALOG_PREPARED_KEY = "catalog_prepared"
    private const val AUTOMATION_CATALOG_ATTEMPTED_KEY = "catalog_attempted"
    private const val AUTOMATION_CATALOG_MESSAGE_KEY = "catalog_preparation_message"
    private const val AUTOMATION_FORCE_ALL_KEY = "force_all"
    private const val AUTOMATION_GENERATION_KEY = "run_generation"
    private const val AUTOMATION_COMPLETION_PASS_KEY = "completion_pass_owner_v1"
    private fun readAutomationRunState(): AutomationRunController.State {
        val prefs = appContext.getSharedPreferences(AUTOMATION_PREFS, Context.MODE_PRIVATE).all
        return AutomationRunController.State((prefs[AUTOMATION_GENERATION_KEY] as? Long) ?: 0L,
            (prefs[AUTOMATION_STATUS_KEY] as? String) ?: "idle",
            prefs[AUTOMATION_PAUSE_REQUESTED_KEY] == true,
            prefs[AUTOMATION_DISCOVERY_HELD] == true)
    }

    private val automationRuns by lazy {
        AutomationRunController(
            read = ::readAutomationRunState,
            write = { state ->
                check(automationControlEditor(state).commit()) {
                    "Could not persist automation control state."
                }
            },
        )
    }

    private val imageExtensions = setOf(
        "png", "jpg", "jpeg", "webp", "gif", "bmp", "tif", "tiff", "avif", "heif", "heic",
    )
    // Canonical per-image order. Each stage is completed before the next one is
    // scheduled, and the whole image finishes before automation advances to the
    // next library image. The execution planner selects the installed model for
    // each task (PaddleOCR, NSFW classifier, Qwen-VL, Nomic, etc.) automatically.
    private val autonomousImageStageCandidates = listOf(
        "ocr",
        "nsfw_classification",
        "embedding_generation",
        "aesthetic_scoring",
        // One Qwen-VL inference emits caption + canonical illustration tags +
        // normalized visual context + observable character attributes.
        "captioning",
    )

    private val stateMutex = Mutex()
    // A failed independent preview/maintenance coroutine must not terminate
    // the Android process or interrupt the active gallery/automation state.
    private val runtimeScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            kotlinx.coroutines.CoroutineExceptionHandler { _, error ->
                Log.e("AsterionBackground", "Background task failed; gallery preserved", error)
            },
    )
    private val thumbnailWritesInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val thumbnailProviderSlots = java.util.concurrent.Semaphore(3, true)
    // Selected-image analysis and the durable library worker share the same
    // native models and checkpoints. They must never process simultaneously.
    private val autonomousImageGate = java.util.concurrent.locks.ReentrantLock(true)

    @Volatile
    private var initialized = false
    @Volatile
    private var fusionMigrationProblem: String? = null
    private val tagRegistryLock = Any()
    private val tagRegistry = kotlinx.coroutines.flow.MutableStateFlow(
        FusionTagPreparation.preparing("Opening existing categories"),
    )
    internal val tagPreparation: kotlinx.coroutines.flow.StateFlow<FusionTagPreparation> get() = tagRegistry
    private lateinit var storageProvider: StorageProvider
    private lateinit var teraBoxClient: TeraBoxClient
    private lateinit var database: LocalDatabase
    private val libraryDatabaseLock = Any()

    // Collections may open before the rest of the runtime. Reuse its application
    // helper in either order. Never initialize models or start maintenance here.
    private fun libraryDatabase(context: Context): LocalDatabase = synchronized(libraryDatabaseLock) {
        if (!::database.isInitialized) database = LocalDatabase(context.applicationContext)
        database
    }

    fun personalNativeSlice(context:Context,stop:()->Boolean,
        consume:(CoreNativePersonalEvidence.Source)->Boolean):Boolean =
        CoreNativePersonalEvidence.advance(libraryDatabase(context).writableDatabase,stop,consume)

    fun nexusSmartCollections(context: Context): FusionSmartCollections =
        FusionSmartCollections(libraryDatabase(context))

    /** Exact canonical filter facts for a retained, already verified image.
     * K07 character/series membership and current original tags share the
     * existing accepted recognition and manual correction authority. */
    data class GalleryMembership(val seriesId:String?,val seriesName:String?,
                                 val characterId:String?,val characterName:String?)
    data class GalleryFacts(val characters:Set<String>,val series:Set<String>,val tags:Set<String>,
                            val subjectTags:List<Set<String>>,val subjectCharacters:List<String?> = emptyList(),
                            val memberships:List<GalleryMembership> = emptyList(),
                            val subjectAttributeTags:Set<String> = subjectTags.flatten().toSet(),val currentlyAnalysed:Boolean=false,
                            val inferredImageTags:Set<String> = emptySet(),
                            val inferredSubjectTags:Map<Int,Set<String>> = emptyMap())
    fun nexusGalleryFacts(context:Context,imageId:Int,sourceUri:String,includeTags:Boolean=true):GalleryFacts? {
        val db=libraryDatabase(context).readableDatabase
        val args=arrayOf(imageId.toString(),sourceUri)
        if(!db.rawQuery("SELECT 1 FROM images i WHERE i.image_id=? AND i.uri=? AND i.active=1 AND (${NexusArtworkCatalogStore.ELIGIBLE_SCOPE})",args).use{it.moveToFirst()})return null
        // Scope every arm to this exact original; do not materialize the
        // entire Library membership CTE once per Gallery image.
        val relations=db.rawQuery("""SELECT DISTINCT n.character_id,n.series_code,n.character_name,n.series_name
            FROM fusion_native_series_membership n JOIN images i ON i.image_id=n.image_id
            JOIN fusion_image_fingerprints f ON f.image_id=n.image_id AND f.sha256=n.source_sha
            WHERE n.image_id=? AND i.uri=? AND i.active=1 AND (${FusionArtworkOrder.currentFingerprint})""",
            args).use{rows->buildList{while(rows.moveToNext())add(
                GalleryMembership(rows.getString(1),rows.getString(3),rows.getString(0),rows.getString(2)))}}
        val chars=relations.mapNotNull{it.characterId}.toSet()
        val series=relations.mapNotNull{it.seriesId}.toSet()
        val source=readNexusRatingSource(db,imageId)?.takeIf{it.uri==sourceUri}
        val native=source?.sha256?.let{CoreOwnerArtworkEvidence.retainedGalleryProjection(db,imageId,it)}
        val current=native!=null
        if(!includeTags)return GalleryFacts(chars,series,emptySet(),emptyList(),memberships=relations,currentlyAnalysed=current)
        val tagRows=db.rawQuery("""SELECT DISTINCT tag_id,tag_scope FROM fusion_image_canonical_tags WHERE image_id=?
            AND tag_scope<>'character_reference' AND (source='manual' OR (?='1' AND source='e08-native' AND confidence>=0.65))""",arrayOf(imageId.toString(),if(current)"1" else "0")).use{rows->buildList{while(rows.moveToNext())add(rows.getString(0) to rows.getString(1))}}
        val tags=tagRows.map{it.first}.toSet()
        val attributeTags=tagRows.filter{it.second=="character_observed"}.map{it.first}.toSet()
        val identitiesByIndex=source?.sha256?.let{sha->db.rawQuery(
            "SELECT subject_index,character_id FROM fusion_native_series_membership WHERE image_id=? AND source_sha=?",
            arrayOf(imageId.toString(),sha)).use{r->buildMap{while(r.moveToNext())put(r.getInt(0),r.getString(1))}}}.orEmpty()
        // Same-subject filtering uses actual E08 regional evidence, not the
        // old classifier's flattened subject traits or inferred crop labels.
        val subjects=native?.subjects?.toSortedMap()?.map{(index,observed)->
            observed.intersect(attributeTags) to identitiesByIndex[index]
        }.orEmpty()
        return GalleryFacts(chars,series,tags,subjects.map{it.first},subjects.map{it.second?.takeIf(chars::contains)},relations,attributeTags,current,
            source?.sha256?.let{sha->CoreE08InferredImageObservations.retained(db,imageId,sha).map{it.term}.toSet()}.orEmpty(),
            source?.sha256?.let{sha->CoreE08InferredImageObservations.retainedSubjects(db,imageId,sha,native)
                .groupBy{checkNotNull(it.subjectIndex)}.mapValues{(_,rows)->rows.map{it.term}.toSet()}}.orEmpty())
    }
    fun nexusGalleryBannerSubjectBounds(context:Context,imageId:Int,sourceUri:String,size:Long,
                                        modified:Long,checksum:String):List<NexusGallerySubjectBounds.Bounds> =
        NexusGallerySubjectBounds.retained(libraryDatabase(context).readableDatabase,imageId,sourceUri,size,modified,checksum)

    fun nexusGalleryInferredRevision(context:Context):Long=libraryDatabase(context).readableDatabase.rawQuery("SELECT epoch FROM nx_e08_inferred_epoch WHERE slot=1",null).use{if(it.moveToFirst())it.getLong(0)else 0L}
    fun nexusGallerySeriesRevision(context:Context):String {
        val db=libraryDatabase(context).readableDatabase
        return FusionCollectionRevision.seriesStamp(db)+":"+FusionCollectionRevision.stamp(db)
    }
    fun nexusPrepareGallerySubjectFacts(context:Context,signal:android.os.CancellationSignal?=null){signal?.throwIfCanceled()}

    /** Metadata-only lookup: do not initialize recognition or materialize the original. */
    fun nexusStoredCloudArtwork(context:Context,selectedUri:String,catalogueUri:String,account:String,
        path:String,objectId:Long,bytes:Long,checksum:String):NexusArtworkCatalogStore.StoredSelection? =
        NexusArtworkCatalogStore(libraryDatabase(context)).storedSelection(
            selectedUri,catalogueUri,account,path,objectId,bytes,checksum)

    fun retireRatingPolicyArtwork(context:Context,account:String,id:Long,path:String,bytes:Long,md5:String,
                                  modified:Long,absentAt:Long){
        NexusArtworkCatalogStore(libraryDatabase(context)).retireRatingPolicyLocation(account,id,path,bytes,md5,modified,absentAt)
    }

    /** A local derived Review entry is not an approval event. Consume it
     * only after acknowledged provider cleanup of this exact indexed source;
     * preserve all explicit previous decisions and source observations. */
    fun completeVerifiedArtworkCleanup(context:Context,account:String,id:Long,path:String,bytes:Long,md5:String,
        modified:Long,sha:String,reason:String,proof:String,absentAt:Long){
        val db=libraryDatabase(context).writableDatabase
        db.transaction(exclusive=false){
            val image=rawQuery("""SELECT i.image_id FROM images i JOIN nexus_artwork_catalog_bindings b ON b.image_id=i.image_id
                JOIN fusion_image_fingerprints f ON f.image_id=i.image_id
                WHERE b.account=? AND b.remote_id=? AND b.path=? AND lower(b.checksum)=? AND i.size_bytes=?
                AND COALESCE(i.modified_at_ms,i.last_modified_ms)=? AND f.sha256=? AND COALESCE(i.scanned_at_ms,0)<=?""",
                arrayOf(account,id.toString(),path,md5,bytes.toString(),modified.toString(),sha,absentAt.toString())).use{q->
                if(q.moveToFirst())q.getInt(0)else null}?:return@transaction
            val note=JSONObject().put("automatic_cleanup",reason).put("proof",proof).put("owner_decision",false)
            // Indexed exact peer lookup, not a rescan of the entire Review
            // queue every time one duplicate leaves the catalogue.
            val peer="CASE WHEN json_valid(payload_json) THEN CAST(json_extract(payload_json,'$.duplicate_of_image_id') AS INTEGER) END"
            execSQL("CREATE INDEX IF NOT EXISTS core_cleanup_review_peer ON review_items(review_type,status,($peer))")
            val rows=rawQuery("""SELECT review_id FROM review_items WHERE image_id=? AND status='pending'
                UNION SELECT review_id FROM review_items WHERE review_type IN ('duplicate_candidate','visual_variant') AND status='pending' AND ($peer)=?""",
                arrayOf(image.toString(),image.toString())).use{q->buildList{while(q.moveToNext())add(q.getLong(0))}}
            for(review in rows){
                update("review_items",ContentValues().apply{put("status","auto_resolved");put("last_updated_ms",absentAt);put("correction_json",note.toString())},
                    "review_id=? AND status='pending'",arrayOf(review.toString()))
            }
            if(reason=="junk"){
                execSQL("CREATE TABLE IF NOT EXISTS core_verified_junk_retry(review INTEGER PRIMARY KEY,retry_at INTEGER NOT NULL)")
                execSQL("INSERT OR REPLACE INTO core_verified_junk_retry(review,retry_at) SELECT review_id,? FROM fusion_e08_junk_decisions WHERE image_id=? AND source_sha=? AND junk=1",
                    arrayOf(Long.MAX_VALUE,image,sha))
            }
        }
    }

    private lateinit var repository: LocalRepository
    private lateinit var knowledgeDatabase: KnowledgeDatabase
    private lateinit var fusionKnowledge: FusionKnowledgeReader
    private lateinit var fusionTaxonomy: FusionTaxonomyEngine
    // One immutable lookup plan per live taxonomy revision, shared across
    // 300K+ images. Avoid constructing 1,238-entry maps on every subject.
    private val observedCatalogLock = Any()
    private var observedCatalogSource: List<FusionTaxonomyEngine.Candidate>? = null
    private var observedCatalogById: Map<String, FusionTaxonomyEngine.Candidate> = emptyMap()

    private fun observedCatalog(): Map<String, FusionTaxonomyEngine.Candidate> {
        val source = fusionTaxonomy.allTags()
        return synchronized(observedCatalogLock) {
            if (observedCatalogSource !== source) {
                observedCatalogSource = source
                observedCatalogById = source.associateBy { it.id }
            }
            observedCatalogById
        }
    }

    private lateinit var resolutionStore: FusionResolutionStore
    private lateinit var localAiManager: LocalAiManager
    private val knowledgeRepository: KnowledgeRepository by lazy { KnowledgeRepository() }
    private var lastKnowledgeRebuildSignature: String? = null
    private var lastKnowledgeRebuildAtMs: Long = 0L
    private lateinit var aiWorkflowCoordinator: AiWorkflowCoordinator
    private lateinit var fusionVisualHead: FusionVisualOnlineHead
    private val fusionOnlineVocabularyLock = Any()
    private var fusionOnlineVocabularyKey: String = ""
    private var fusionOnlineVocabulary: List<String> = emptyList()
    private lateinit var appContext: Context

    private var scanStatus: String = "idle"
    private var scanRoot: String? = null
    private var scanProgress: Double = 0.0
    private var scanDiscovered: Int = 0
    private var scanCurrentFile: String? = null
    private var scanError: String? = null
    private var scanPaused: Boolean = false
    private var scanCancelled: Boolean = false
    private var scanSkipped: Int = 0
    private var lastUndoOperations: List<FileOperationPlan> = emptyList()
    private val automationFolderCache = mutableMapOf<String, String>()
    private val automationRoutingLock = Any()

    private data class FileOperationPlan(
        val action: String,
        val imageId: Int? = null,
        val sourceUri: String = "",
        val sourceName: String = "",
        val sourceFolderUri: String = "",
        val targetFolderUri: String = "",
        val targetName: String = "",
        val conflictMode: String = "rename",
        val canUndo: Boolean = true,
    )

    private class OperationConflictResolver(
        private val storageProvider: StorageProvider,
    ) {
        private val namesByFolder = mutableMapOf<String, MutableSet<String>>()

        fun hasConflict(folderUri: String, targetName: String): Boolean {
            val clean = targetName.trim()
            if (clean.isBlank() || folderUri.isBlank()) {
                return false
            }
            return folderNames(folderUri).contains(clean.lowercase())
        }

        fun reserve(folderUri: String, targetName: String) {
            val clean = targetName.trim()
            if (clean.isBlank() || folderUri.isBlank()) {
                return
            }
            folderNames(folderUri) += clean.lowercase()
        }

        private fun folderNames(folderUri: String): MutableSet<String> {
            return namesByFolder.getOrPut(folderUri) {
                storageProvider.listChildren(folderUri).map { it.name.lowercase() }.toMutableSet()
            }
        }
    }

    fun initialize(context: Context) {
        if (initialized) {
            return
        }
        runBlocking {
            stateMutex.withLock {
                if (!initialized) {
                    appContext = context.applicationContext
                    teraBoxClient = TeraBoxClient(context.applicationContext)
                    storageProvider = RoutingStorageProvider(
                        saf = SafStorageProvider(context.applicationContext),
                        teraBox = TeraBoxStorageProvider(teraBoxClient),
                    )
                    libraryDatabase(context)
                    repository = LocalRepository(database)
                    knowledgeDatabase = KnowledgeDatabase(context.applicationContext)
                    fusionTaxonomy = FusionTaxonomyEngine(database)
                    fusionKnowledge = FusionKnowledgeReader(database)
                    // The pre-reconciliation VACUUM snapshot may copy a large
                    // 300K-artwork database. Never execute it on the UI startup
                    // path, but block automation until the verified backup and
                    // additive reconciliation both complete.
                    fusionMigrationProblem = "preparing"
                    resolutionStore = FusionResolutionStore(database)
                    fusionVisualHead = FusionVisualOnlineHead(database.writableDatabase)
                    aiWorkflowCoordinator = AiWorkflowCoordinator(
                        database = database,
                        repository = repository,
                        knowledge = fusionKnowledge,
                        fusion = resolutionStore,
                        junkLearning = JunkTriageLearning(
                            appContext.getSharedPreferences(
                                "asterion_junk_triage_feedback_v1", Context.MODE_PRIVATE)),
                    )
                    localAiManager = LocalAiManager(
                        context = context.applicationContext,
                        database = database,
                        scope = runtimeScope,
                    )
                    localAiManager.initialize()
                    cleanupLegacySettings()
                    retireCoreLegacyAuthority()
                    // UI can open the existing gallery immediately. Heavy
                    // first-run backup, reconciliation and indexing are kept
                    // in the ordered background maintenance coroutine above.
                    initialized = true
                    runtimeScope.launch(Dispatchers.IO) {
                        localAiManager.modelSetup.collect { state ->
                            if (state == "idle" || state == "ready") signalCoreModelDependency()
                        }
                    }
                    // The worker must start only after all runtime collaborators
                    // (including resolutionStore) have been initialized.
                    runtimeScope.launch(Dispatchers.IO) {
                        runCatching { repository.removeLegacyScanDiscoveryReviews() }
                            .onFailure { Log.w("AsterionReview", "Review cleanup deferred", it) }
                        prepareTagRegistry()
                        // Do not compete with the same SQLite connection
                        // during the one-time VACUUM snapshot and reconciliation.
                        if (fusionMigrationProblem == null) {
                            runCatching { repository.optimizeDatabase() }
                                .onFailure { Log.w("AsterionIndexMaintenance",
                                    "Deferred optimization failed", it) }
                        }
                        runCatching { FusionDatabaseSchema.recordIntegritySnapshot(database.writableDatabase) }
                            .onFailure { Log.w("AsterionFusionMigration", "Deferred integrity snapshot failed", it) }
                        runCatching { scheduleArtworkPreviewWarmup() }
                            .onFailure { Log.w("AsterionPreviewWarmup",
                                "Preview warming deferred after migration", it) }
                        runCatching { reconcileInterruptedRelocations() }
                            .onFailure { Log.w("AsterionRelocation",
                                "Recovery review failed", it) }
                    }
                }
            }
        }
    }

    /**
     * Model packaging is deliberately outside the Android Application startup
     * transaction. Compose invokes this only after the existing Fusion gallery
     * can render; no gallery, schema or installed model data is reset.
     */
    fun beginDeferredBundledModelSetup() = Unit

    fun healthStatus(): Map<String, Any> {
        ensureInitialized()
        val problem = fusionMigrationProblem
        return when (problem) {
            null -> mapOf(
                "status" to "ok",
                "message" to "Library ready",
                "mode" to "android-standalone",
                "knowledge_documents" to knowledgeDatabase.importedDocumentHashes().size,
                "expected_knowledge_documents" to 15,
                "knowledge_sources_complete" to
                    (knowledgeDatabase.importedDocumentHashes().size >= 15),
            )
            "preparing" -> mapOf(
                "status" to "preparing",
                "message" to "Gallery ready. Preparing existing knowledge safely in the background.",
                "mode" to "android-standalone",
            )
            else -> mapOf(
                "status" to "needs_attention",
                "message" to "Knowledge migration paused to protect your library: " + problem,
                "mode" to "android-standalone",
            )
        }
    }

    fun libraryStatistics(): Map<String, Any> {
        ensureInitialized()
        val stats = repository.statistics()
        val thumbnails = repository.thumbnailStatistics()
        val status = runBlocking {
            stateMutex.withLock { scanStatus }
        }
        val scanRuns = repository.scanStatistics(limit = 20)
        val folders = repository.listFolders(includeDisabled = true)
        return mapOf(
            "total_images" to (stats["total_images"] ?: 0),
            "total_size_bytes" to (stats["total_size_bytes"] ?: 0L),
            "total_folders" to folders.size,
            "thumbnail_committed" to (thumbnails["thumbnail_committed"] ?: 0),
            "thumbnail_pending" to (thumbnails["thumbnail_pending"] ?: 0),
            "scan_status" to status,
            "recent_scans" to scanRuns,
        )
    }

    fun startScan(root: String): Map<String, Any> {
        ensureInitialized()
        val rootUri = root.trim()
        require(rootUri.isNotBlank()) { "scan root is required" }

        val existingStatus = runBlocking {
            stateMutex.withLock {
                if (scanStatus == "running" || scanStatus == "paused") {
                    snapshotStatus()
                } else {
                    scanStatus = "running"
                    scanRoot = rootUri
                    scanProgress = 0.0
                    scanDiscovered = 0
                    scanCurrentFile = null
                    scanError = null
                    scanPaused = false
                    scanCancelled = false
                    scanSkipped = 0
                    null
                }
            }
        }
        if (existingStatus != null) {
            return existingStatus
        }

        runtimeScope.launch {
            val scanStartedAt = System.currentTimeMillis()
            val scanId = repository.beginScanRun(rootUri, scanStartedAt)
            repository.registerFolder(rootUri, enabled = true)
        // Bounded scan-time HD preview warming, independent of folder enumeration.
        // WorkManager finishes everything that could not enter this channel.
        val scanPreviewQueue =
            kotlinx.coroutines.channels.Channel<Pair<String, Long?>>(capacity = 32)
        repeat(2) {
            runtimeScope.launch(Dispatchers.IO) {
                for ((imageUri, imageBytes) in scanPreviewQueue) {
                    if (automationProgress()["automation_status"] in setOf("queued", "running"))
                        continue
                    runCatching { generateIndexedArtworkPreview(imageUri, imageBytes) }
                        .onFailure { Log.w("AsterionPreviewWarmup",
                            "Scan-time preview deferred; original preserved", it) }
                }
            }
        }
            try {
                if (!storageProvider.exists(rootUri)) {
                    throw IllegalStateException("Selected SAF root is no longer available: $rootUri")
                }
                val scannedAt = scanStartedAt
                var importIndex = 0L
                var discoveredLocal = 0
                var skippedLocal = 0
                val scanClock = SystemClock.elapsedRealtime()
                var metadataElapsedMs = 0L
                var sqliteElapsedMs = 0L
                for (node in storageProvider.walkTree(rootUri)) {
                    val shouldContinue = awaitRunningState()
                    if (!shouldContinue) {
                        stateMutex.withLock {
                            scanStatus = "cancelled"
                            scanProgress = 0.0
                        }
                        repository.finishScanRun(
                            scanId = scanId,
                            folderUri = rootUri,
                            completedAtMs = System.currentTimeMillis(),
                            status = "cancelled",
                            discoveredCount = discoveredLocal,
                            skippedCount = skippedLocal,
                            errorMessage = "cancelled",
                        )
                        return@launch
                    }
                    if (node.isDirectory || !node.name.isImageName()) {
                        skippedLocal += 1
                        continue
                    }

                    importIndex += 1
                    val metadataClock = SystemClock.elapsedRealtime()
                    val metadata = extractMetadata(node)
                    metadataElapsedMs += SystemClock.elapsedRealtime() - metadataClock
                    val sqliteClock = SystemClock.elapsedRealtime()
                    val upsert = repository.upsertImage(
                        node = node,
                        folderUri = rootUri,
                        scannedAtMs = scannedAt,
                        importOrder = scannedAt * 1_000_000L + importIndex,
                        metadata = metadata,
                        metadataText = buildMetadataText(node, metadata),
                    )
                    sqliteElapsedMs += SystemClock.elapsedRealtime() - sqliteClock
                    discoveredLocal += 1
                    scanPreviewQueue.trySend(node.uri to (metadata.sizeBytes ?: node.sizeBytes))
                    if (discoveredLocal % 16 == 0) {
                        repository.updateScanProgress(scanId, discoveredLocal, skippedLocal)
                        val elapsed = SystemClock.elapsedRealtime() - scanClock
                        Log.i("AsterionScanTiming", "folder=$rootUri count=$discoveredLocal total_ms=$elapsed metadata_ms=$metadataElapsedMs sqlite_ms=$sqliteElapsedMs provider_enumeration_ms=${(elapsed-metadataElapsedMs-sqliteElapsedMs).coerceAtLeast(0L)}")
                    }

                    stateMutex.withLock {
                        scanDiscovered += 1
                        scanSkipped = skippedLocal
                        scanCurrentFile = node.uri
                        scanProgress = if (scanDiscovered < 1) 0.0 else minOf(99.0, 5.0 + (scanDiscovered * 0.5))
                    }
                }

                // A cloud scan may be incomplete; preserve indexed records and previews.
                // images_ai/images_au/images_ad keep FTS synchronized incrementally.
                // Rebuilding the entire FTS corpus on every scan does not scale
                // to six-figure libraries.
                repository.optimizeDatabase()

                stateMutex.withLock {
                    scanStatus = "completed"
                    scanProgress = 100.0
                }
                repository.finishScanRun(
                    scanId = scanId,
                    folderUri = rootUri,
                    completedAtMs = System.currentTimeMillis(),
                    status = "completed",
                    discoveredCount = discoveredLocal,
                    skippedCount = skippedLocal,
                    errorMessage = null,
                )
            } catch (t: Throwable) {
                stateMutex.withLock {
                    scanStatus = "failed"
                    scanError = t.message ?: t.javaClass.simpleName
                    scanProgress = 0.0
                }
                repository.finishScanRun(
                    scanId = scanId,
                    folderUri = rootUri,
                    completedAtMs = System.currentTimeMillis(),
                    status = "failed",
                    discoveredCount = scanDiscovered,
                    skippedCount = scanSkipped,
                    errorMessage = t.message ?: t.javaClass.simpleName,
                )
            } finally {
                scanPreviewQueue.close()
                scheduleArtworkPreviewWarmup(afterScan = true)
            }
        }

        return runBlocking {
            stateMutex.withLock { snapshotStatus() }
        }
    }

    fun scanStatus(): Map<String, Any> {
        ensureInitialized()
        return runBlocking {
            stateMutex.withLock { snapshotStatus() }
        }
    }

    fun pauseScan(): Boolean {
        ensureInitialized()
        return runBlocking {
            stateMutex.withLock {
                if (scanStatus != "running") {
                    return@withLock false
                }
                scanPaused = true
                scanStatus = "paused"
                true
            }
        }
    }

    fun resumeScan(): Boolean {
        ensureInitialized()
        return runBlocking {
            stateMutex.withLock {
                if (scanStatus != "paused") {
                    return@withLock false
                }
                scanPaused = false
                scanStatus = "running"
                true
            }
        }
    }

    fun cancelScan(): Boolean {
        ensureInitialized()
        return runBlocking {
            stateMutex.withLock {
                if (scanStatus !in setOf("running", "paused")) {
                    return@withLock false
                }
                scanCancelled = true
                scanPaused = false
                scanStatus = "cancelled"
                true
            }
        }
    }

    fun getCollections(query: String? = null, page: Int = 1, pageSize: Int = 50): List<Map<String, Any>> {
        ensureInitialized()
        return repository.collections(page,pageSize,query)
    }

    internal fun artworkFolders(query:String,page:Int,stamp:String?,covers:Boolean,
                                signal:android.os.CancellationSignal):ArtworkFolderPage{
        ensureInitialized()
        return repository.artworkFolders(query,page,30,stamp,covers,signal)
    }

    fun getLibraryImages(query: String? = null, page: Int = 1, pageSize: Int = 200): List<Map<String, Any>> {
        ensureInitialized()
        return repository.searchImages(
            LibraryQueryOptions(
                query = query,
                page = page,
                pageSize = pageSize,
                sortBy = "import_order",
                sortDirection = "desc",
            ),
        )
    }

    fun getTags(): List<String> {
        ensureInitialized()
        return repository.listStoredTags(limit = 5000)
    }

    /** One mandatory Fusion family's valid values for guided Review.
     * All values come from the native catalog; never generated by the model. */
    fun canonicalFamilyOptions(family: String): List<Map<String, String>> {
        ensureInitialized()
        val normalized = family.trim().uppercase(java.util.Locale.ROOT)
        if (!Regex("^[A-Z]{2}$").matches(normalized)) return emptyList()
        return fusionTaxonomy.familyOptions(normalized)
    }

    // Neither retries nor imports can race the verified backup or a tag edit.
    // This monitor is acquired on IO only; Compose observes immutable publications.
    private fun legacyTaxonomyFrozen() = database.readableDatabase.rawQuery(
        "SELECT 1 FROM sqlite_master WHERE type='trigger' AND name GLOB 'nexus_k07_guard_*' LIMIT 1", null,
    ).use { it.moveToFirst() }

    private fun prepareTagRegistry() = synchronized(tagRegistryLock) {
        if (legacyTaxonomyFrozen()) {
            val state = FusionTagPreparation.failed("Read-only reference", IllegalStateException(
                "K07 protects these categories. Open the signed migration status to review the active authority.",
            ))
            fusionMigrationProblem = state.message
            tagRegistry.value = state
            return@synchronized
        }
        fusionMigrationProblem = "preparing"
        fun progress(stage: String) { tagRegistry.value = FusionTagPreparation.preparing(stage) }
        progress("Verifying the library backup")
        runCatching {
            FusionMigrationBackup(appContext, database)
                .ensureBeforeReferenceReconcile()
            progress("Restoring retained categories and aliases")
            // EC / ET are absent in the owner's current Fusion
            // catalog even though the WD head has trained eye
            // classes. Restore original SE0031 IDs additively
            // after backup, before long knowledge reconciliation.
            // Never overwrite a manually authored Fusion row.
            val eyeRecovery = FusionEyeCatalogRecovery.reconcile(
                appContext, database,
            )
            fusionTaxonomy.invalidateCache()
            Log.i("AsterionFusionMigration",
                "SE0031 eye catalog restored=" + eyeRecovery["restored"] +
                    " existing=" + eyeRecovery["already_present"])
            // Restore each stored canonical JSON before migrating
            // Knowledge to Fusion. A formerly destructive schema
            // upgrade must not strand 10 of 15 saved sources.
            restoreInstalledReferenceKnowledge()
            progress("Checking the owner taxonomy against installed definitions")
            val required = seedBundledReferenceKnowledge()
            progress("Reconciling retained tags and character links")
            val migration = FusionReferenceMigration(database, knowledgeDatabase).reconcile { checked ->
                progress("Checked $checked character links")
            }
            check(migration["ok"] == true) {
                "Incomplete canonical Knowledge migration: " +
                    "missing tags=${migration["missing_tags"]}, " +
                    "characters=${migration["missing_characters"]}, " +
                    "features=${migration["missing_features"]}"
            }
            progress("Verifying the live category index")
            fusionTaxonomy.ensureContentRatingLabels()
            fusionKnowledge.refreshCharacterAliasIndex()
            fusionTaxonomy.invalidateCache()
            fusionTaxonomy.prepare(required)
        }.onSuccess { ready ->
            fusionMigrationProblem = null
            tagRegistry.value = ready
            // A previously installed model may have been blocked only by
            // the reconciliation that owned the database at cold startup.
            signalCoreModelDependency()
        }.onFailure { error ->
            val blocked = FusionTagPreparation.failed(tagRegistry.value.message, error)
            fusionMigrationProblem = blocked.message
            tagRegistry.value = blocked
            Log.e("AsterionFusionMigration", "Reference reconciliation blocked; original data retained.", error)
        }
        Unit
    }

    internal fun retryTagPreparation() {
        val failed = tagRegistry.value
        if (!initialized || !failed.blocked) return
        runtimeScope.launch(Dispatchers.IO) {
            synchronized(tagRegistryLock) {
                if (tagRegistry.value === failed) prepareTagRegistry()
            }
        }
    }

    internal fun tagEditorSuggestions(query: String): Map<String, Any> = synchronized(tagRegistryLock) {
        ensureInitialized()
        val state = tagRegistry.value
        check(state.ready) { state.message }
        try {
            fusionTaxonomy.withVerifiedIndex(state) { FusionTaxonomyLookup.suggestions(it, query) }
        } catch (error: Exception) {
            tagRegistry.value = FusionTagPreparation.failed("Reading the category index", error)
            throw error
        }
    }

    private fun editReadyTag(edit: () -> Map<String, Any>): Map<String, Any> {
        val current = tagRegistry.value
        if (!current.ready) return mapOf("ok" to false, "status" to "blocked", "message" to current.message)
        return synchronized(tagRegistryLock) {
            if (legacyTaxonomyFrozen()) return@synchronized mapOf(
                "ok" to false, "status" to "blocked", "message" to "K07 protects this read-only taxonomy.",
            )
            check(tagRegistry.value === current) { "Categories changed. Check the selected tag again." }
            var editing = false
            try {
                fusionTaxonomy.withVerifiedIndex(current) {
                    editing = true
                    edit()
                }
            } catch (error: Exception) {
                if (!editing) tagRegistry.value = FusionTagPreparation.failed("Reading the category index", error)
                throw error
            }
        }
    }

    /** Review and editor see the same verified release and all its families. */
    fun tagCategorySuggestions(query: String): Map<String, Any> = tagEditorSuggestions(query)

    fun createNativeTag(name: String, family: String): Map<String, Any> {
        ensureInitialized()
        return runCatching { editReadyTag { fusionTaxonomy.createTag(name, family) } }
            .getOrElse { mapOf("ok" to false, "status" to "invalid",
                "message" to (it.message ?: "Unable to add the tag.")) }
    }

    fun renameNativeTag(tagId: String, newName: String): Map<String, Any> {
        ensureInitialized()
        return runCatching { editReadyTag { fusionTaxonomy.renameTag(tagId, newName) } }
            .getOrElse { mapOf("ok" to false, "status" to "invalid",
                "message" to (it.message ?: "Unable to rename the tag.")) }
    }

    fun addNativeTagAlias(tagId: String, alias: String): Map<String, Any> {
        ensureInitialized()
        return runCatching { editReadyTag { fusionTaxonomy.addAlias(tagId, alias) } }
            .getOrElse { mapOf("ok" to false, "status" to "invalid",
                "message" to (it.message ?: "Unable to add an alias.")) }
    }

    fun searchByFilename(query: String, page: Int = 1, pageSize: Int = 200): List<Map<String, Any>> {
        ensureInitialized()
        return repository.searchImages(
            LibraryQueryOptions(
                query = query,
                page = page.coerceAtLeast(1),
                pageSize = pageSize.coerceIn(1, 500),
                sortBy = "filename",
                sortDirection = "asc",
            ),
        )
    }

    data class ViewerSubject(val index: Int, val identity: String?, val tags: Map<String, String>)
    data class RetainedArtworkEvidence(
        val identities:List<String>,val tags:List<String>,val provenance:String,
        val series:List<String> = emptyList(),
        val characterAttributes:List<String> = emptyList(),
        val illustrationTags:List<String> = emptyList(),
        val contentClassification:List<String> = emptyList(),
        val otherObservations:List<String> = emptyList(),
        val analysisSuggestions:List<String> = emptyList()
    )
    data class ViewerDetails(val favorite:Boolean,val subjects:List<ViewerSubject>,
        val evidence:RetainedArtworkEvidence?=null)

    /** Read only persisted, scoped observations. Never infer recognition from
     * the filename, a personal label, or results retained for an older revision. */
    fun nexusRetainedEvidence(context:Context,imageId:Int,sourceUri:String):RetainedArtworkEvidence?{
        val db=libraryDatabase(context).readableDatabase
        val state=db.rawQuery(
            """SELECT s.state,s.pipeline_complete,s.needs_review,
                s.source_modified_at_ms=COALESCE(i.modified_at_ms,i.last_modified_ms,0)
                FROM images i LEFT JOIN fusion_automation_state s ON s.image_id=i.image_id
                WHERE i.image_id=? AND i.uri=? AND i.active=1
                AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}""".trimIndent(),
            arrayOf(imageId.toString(),sourceUri)
        ).use{row->
            if(!row.moveToFirst())return null
            when{
                row.isNull(0)->"Not analysed"
                row.getInt(3)!=1->"Original changed · fresh analysis required"
                row.getInt(2)==1->"Review pending"
                row.getString(0)=="failed"->"Analysis failed"
                row.getInt(1)!=1->"Analysis incomplete"
                else->"Recorded analysis"
            }
        }
        val facts=nexusGalleryFacts(context,imageId,sourceUri,includeTags=false)?:return null
        val current=facts.currentlyAnalysed
        val subjects=facts.memberships.mapNotNull{m->m.characterName?.let{it to m.seriesName}}
        data class ObservedTag(val label:String,val scope:String)
        val observations=db.rawQuery(
            """SELECT DISTINCT t.tag_name,t.source,t.tag_scope FROM fusion_image_canonical_tags t
                WHERE t.image_id=? AND t.tag_scope!='character_reference'
                AND (t.source='manual' OR (?='1' AND t.source='e08-native' AND t.confidence>=0.65))
                ORDER BY t.tag_scope,t.source,t.tag_name""".trimIndent(),
            arrayOf(imageId.toString(),if(current)"1" else "0")).use{rows->buildList<ObservedTag>{
                while(rows.moveToNext()){
                    val label=rows.getString(0)?.takeIf{it.isNotBlank()}?:continue
                    add(ObservedTag(if(rows.getString(1)=="manual")"$label (manual)" else label,rows.getString(2)))
                }
            }}
        val selected = retainedOwnerArtworkEvidence(db,imageId,sourceUri)
        val inferred=readNexusRatingSource(db,imageId)?.sha256?.let{sha->
            CoreE08InferredImageObservations.retained(db,imageId,sha)+CoreE08InferredImageObservations.retainedSubjects(db,imageId,sha,
                CoreOwnerArtworkEvidence.retainedGalleryProjection(db,imageId,sha))
        }.orEmpty()
        val provenance=if(current) "Recorded E08 identification" else if(inferred.isNotEmpty()) "E08 inferred image observations; identity uncertain" else if(selected?.abstained==true)"E08 abstained" else "Awaiting current E08 identification"
        fun labels(scope:String)=observations.filter{it.scope==scope}.map{it.label}.distinct()
        return RetainedArtworkEvidence(subjects.map{it.first}.distinct(),
            observations.map{it.label}.distinct(),provenance,
            series=subjects.mapNotNull{it.second?.takeIf(String::isNotBlank)}.distinct(),
            characterAttributes=labels("character_observed"),
            illustrationTags=labels("illustration"),
            contentClassification=labels("content_rating"),
            otherObservations=observations.filter{it.scope !in setOf("character_observed","illustration","content_rating")}
                .map{it.label}.distinct()+inferred.map{"${it.subjectIndex?.let{index->"Subject ${index+1} · "}.orEmpty()}${it.name} (inferred association; conservative lift ${(it.confidence*100).toInt()} pp)"},
            analysisSuggestions=selected?.suggestions.orEmpty().distinct())
    }

    fun viewerDetails(imageId: Int): ViewerDetails? {
        ensureInitialized()
        val db = database.readableDatabase
        val favorite = db.rawQuery("SELECT favorite FROM images WHERE image_id=?", arrayOf(imageId.toString()))
            .use { rows -> if (rows.moveToFirst()) rows.getInt(0) != 0 else return null }
        val subjects = db.rawQuery(
            """SELECT subject_index,resolved_character_id,observations_json FROM fusion_image_subjects
                WHERE image_id=? ORDER BY subject_index""", arrayOf(imageId.toString()),
        ).use { rows -> buildList {
            while (rows.moveToNext()) {
                val observed = JSONObject(rows.getString(2))
                val tags = observed.keys().asSequence().associateWith { id -> fusionTaxonomy.tagById(id)?.name ?: id }
                val identity = rows.getString(1)?.takeIf(String::isNotBlank)
                add(ViewerSubject(rows.getInt(0), identity?.let { fusionKnowledge.resolveCharacter(it)?.canonicalName ?: it }, tags))
            }
        } }
        val source=db.rawQuery("SELECT uri FROM images WHERE image_id=? AND active=1",
            arrayOf(imageId.toString())).use{if(it.moveToFirst())it.getString(0) else null}
        val evidence=source?.let{nexusRetainedEvidence(appContext,imageId,it)}
        return ViewerDetails(favorite,subjects,evidence)
    }

    fun nexusRecommendationRevision():String=artworkViewStamp()+":"+personalLearner(appContext).revision()

    /** Actual learned preference associations, not a list of manually
     * declared interests. Both high and low ratings can change ranking.
     * Only confirmed repeated observations are admitted; topics stay local. */
    fun nexusLearnedRecommendationRevision():Long {
        ensureInitialized()
        return personalLearner(appContext).revision()
    }

    fun nexusLearnedRecommendationPreferences():Map<String,List<String>> {
        ensureInitialized()
        val learner=personalLearner(appContext)
        val revision=learner.revision()
        val established=learner.establishedFeatures()
        fun topics(positive:Boolean)=established.asSequence().filter{
            if(positive)it.meanDifference>=10.0 else it.meanDifference<=-10.0
        }.mapNotNull{fusionTaxonomy.tagById(it.id)?.name?.trim()?.takeIf(String::isNotBlank)}
            .distinct().take(100).toList()
        val result=mapOf("prefer" to topics(true),"avoid" to topics(false))
        val snapshot=appContext.getSharedPreferences("asterion_personal_topics_signed_v1",Context.MODE_PRIVATE)
        if(learner.revision()==revision&&snapshot.getLong("revision",-1L)!=revision){
            check(snapshot.edit().putLong("revision",revision)
                .putString("prefer",org.json.JSONArray(result.getValue("prefer")).toString())
                .putString("avoid",org.json.JSONArray(result.getValue("avoid")).toString())
                .commit()){"Personal recommendation profile could not be retained"}
        }
        return result
    }

    /** Bound the number of positive examples, not the number of rows inspected:
     * neither revoked folders nor an automatic score can occupy a preference slot.
     * Read persisted observations in batches, never open the original, resolve a
     * reference identity, run inference or load the viewer from this path. */
    fun nexusRecommendationTerms(): List<String> {
        ensureInitialized()
        val db=database.readableDatabase
        val stamp=FusionCollectionRevision.stamp(db)
        fun checkCurrent() {
            if(Thread.currentThread().isInterrupted)throw InterruptedException("Recommendation lookup stopped")
            check(FusionCollectionRevision.stamp(db)==stamp){"Artwork preferences changed"}
        }
        val positives=linkedMapOf<Int,Boolean>()
        val reviewed="""a.pipeline_complete=1 AND a.needs_review=0 AND a.state!='failed'
                    AND a.source_modified_at_ms=COALESCE(i.modified_at_ms,i.last_modified_ms,0)"""
        // A favorite may originate from external/provider metadata. Only
        // actual signed owner ratings are personal evidence here.
        db.rawQuery("""SELECT i.image_id,p.metadata_json,p.rating,$reviewed
            FROM fusion_image_profiles p
            CROSS JOIN images i ON i.image_id=p.image_id AND i.uri=p.source_uri
            LEFT JOIN fusion_automation_state a ON a.image_id=i.image_id
            WHERE p.rating BETWEEN 1 AND 100 AND i.active=1
            AND i.filename NOT LIKE '.%' AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}
            ORDER BY p.rating DESC,p.image_id DESC""",null).use{rows->
            while(positives.size<200&&rows.moveToNext()){
                if(Thread.currentThread().isInterrupted)throw InterruptedException("Recommendation lookup stopped")
                val json=runCatching{JSONObject(rows.getString(1).orEmpty())}.getOrNull()?:continue
                if(rows.getType(2)!=android.database.Cursor.FIELD_TYPE_INTEGER||rows.getLong(2)!in 1L..100L||
                    ArtworkAutomaticEvidence.currentOwnerScore(json,rows.getInt(2))==null)continue
                positives[rows.getInt(0)]=rows.getInt(3)==1
            }
        }
        if(positives.isEmpty())return emptyList()
        checkCurrent()
        val labels=positives.keys.associateWith{linkedSetOf<String>()}
        val slots=positives.keys.joinToString(","){"?"}
        val args=positives.keys.map{it.toString()}.toTypedArray()
        db.rawQuery("""SELECT s.image_id,c.canonical_name FROM fusion_image_subjects s
                JOIN fusion_characters c ON c.character_id=s.resolved_character_id
                WHERE s.image_id IN ($slots)""",args).use { rows ->
            while(rows.moveToNext()){
                val id=rows.getInt(0)
                if(positives[id]!=true)continue
                val name=rows.getString(1)?.trim()?.takeIf{it.isNotEmpty()}?:continue
                labels.getValue(id).add(name)
            }
        }
        checkCurrent()
        db.rawQuery("""SELECT image_id,tag_id,source FROM fusion_image_canonical_tags
                WHERE image_id IN ($slots) AND tag_scope!='character_reference'
                AND (source='manual' OR confidence>=0.65)""",args).use{rows->
            while(rows.moveToNext()){
                val id=rows.getInt(0)
                if(rows.getString(2)!="manual"&&positives[id]!=true)continue
                val tag=rows.getString(1)?:continue
                if(tag.startsWith("RT"))continue
                val name=fusionTaxonomy.tagById(tag)?.name?.trim()?.takeIf{it.isNotEmpty()}?:continue
                labels.getValue(id).add(name)
            }
        }
        val counts=linkedMapOf<String,Int>()
        for(group in labels.values)for(label in group)counts[label]=(counts[label]?:0)+1
        checkCurrent()
        return counts.entries.sortedWith(compareByDescending<Map.Entry<String,Int>>{it.value}
            .thenBy{it.key}).take(100).map{it.key}
    }

    fun setArtworkFavorite(imageId: Int, favorite: Boolean): Boolean {
        ensureInitialized()
        return database.writableDatabase.update("images", ContentValues().apply {
            put("favorite", if (favorite) 1 else 0)
        }, "image_id=?", arrayOf(imageId.toString())) == 1
    }

    fun searchByImageId(imageId: Int): Map<String, Any>? {
        ensureInitialized()
        val result = repository.searchByImageId(imageId)
        Log.d(RUNTIME_TRACE_TAG, "Runtime returned object: imageId=$imageId ${imageSummary(result)}")
        return result
    }

    fun semanticSearch(queryVector: List<Float>): List<Map<String, Any>> {
        return semanticSearch(queryVector, emptyMap())
    }

    fun semanticSearch(queryVector: List<Float>, payload: Map<String, Any> = emptyMap()): List<Map<String, Any>> {
        ensureInitialized()
        if (queryVector.isEmpty() && !payload["query"]?.toString().isNullOrBlank()) {
            @Suppress("UNCHECKED_CAST")
            val ranked = rankDescription(payload.toQueryOptions(), {true}, {_,_->})["items"] as List<Map<String,Any>>
            return ranked.take(payload["top_k"].toIntOrNullValue()?.coerceAtLeast(1) ?: ranked.size)
        }
        // External vector providers may be listwise; never merge their scores
        // across batches as if they were independent description logits.
        val candidateLimit = payload["candidate_limit"].toIntOrNullValue()?.coerceIn(1, 2_000) ?: 600
        val baseOptions = payload.toQueryOptions().copy(
            query = null,
            fullText = payload["full_text"]?.toString()?.trim()?.takeIf{it.isNotBlank()},
            sortBy = "import_order",
            sortDirection = "desc",
            page = 1,
            pageSize = candidateLimit,
        )
        val candidateRows = repository.searchImages(baseOptions)
        if (candidateRows.isEmpty()) {
            return emptyList()
        }

        val topK = payload["top_k"].toIntOrNullValue()?.coerceAtLeast(1) ?: minOf(200, candidateRows.size)
        val semanticPayload = linkedMapOf<String, Any>(
            "query" to payload["query"]?.toString()?.trim().orEmpty(),
            "top_k" to topK,
            "candidates" to candidateRows.mapNotNull { row -> row.toSemanticCandidatePayloadOrNull() },
        )
        if (queryVector.isNotEmpty()) {
            semanticPayload["query_embedding"] = queryVector.map { it.toDouble() }
        }

        val response = localAiManager.semanticSearch(semanticPayload)
        SemanticSearchResultPolicy.requireSuccess(response)
        val matches = extractSemanticMatches(response)
        if (matches.isEmpty()) {
            return emptyList()
        }

        val rowsById = candidateRows.mapNotNull { row ->
            val imageId = row["image_id"].toIntOrNullValue() ?: return@mapNotNull null
            imageId to row
        }.toMap()

        val ranked = mutableListOf<Map<String, Any>>()
        matches.forEachIndexed { index, match ->
            val imageId = match["image_id"].toIntOrNullValue() ?: SemanticSearchResultPolicy.invalidContract()
            val source = rowsById[imageId] ?: SemanticSearchResultPolicy.invalidContract()
            val enriched = source.toMutableMap()
            val score = match["score"].toDoubleOrNullValue()?.takeIf(Double::isFinite)
                ?: SemanticSearchResultPolicy.invalidContract()
            enriched["semantic_score"] = score
            enriched["semantic_rank"] = index + 1
            ranked += enriched
        }

        return ranked.distinctBy { it["image_id"] }.take(topK)
    }

    fun interface NativeArtworkRanker {
        fun rank(query:String,signal:android.os.CancellationSignal,visit:((String)->Double)->Unit):String
    }
    @Volatile private var nativeArtworkRanker:NativeArtworkRanker?=null
    fun installNativeArtworkRanker(owner:NativeArtworkRanker){nativeArtworkRanker=owner}

    private fun rankDescription(
        options: LibraryQueryOptions, stillCurrent: () -> Boolean,
        progress: (Int,Int) -> Unit,
        optionalPairModel:Boolean=false, signal:android.os.CancellationSignal=android.os.CancellationSignal(),
    ): Map<String,Any> {
        val query=requireNotNull(options.query?.trim()?.takeIf{it.isNotBlank()}){"Enter an artwork description."}
        val stamp=FusionCollectionRevision.stamp(database.readableDatabase)
        fun current() = !signal.isCanceled && stillCurrent() && stamp==FusionCollectionRevision.stamp(database.readableDatabase)
        fun checkCurrent()=check(current()) { "Artwork index or access changed. Refresh your search." }
        val base=options.copy(query=null,page=1,pageSize=ArtworkPairRanking.WINDOW)
        val coverage=repository.artworkSearchCoverage(options.includeInactive,signal)
        val count=repository.countImages(base,signal)
        val ranking=FusionArtworkRanking(200)
        val plan by lazy { localAiManager.artworkRanker() }
        progress(0,count)
        fun compareWindows(score:((String)->Double)?){
            var after=0
            while(ranking.compared<count){
                checkCurrent()
                val rows=repository.searchImages(base.copy(semanticAfterId=after),signal)
                check(rows.isNotEmpty()) { "Artwork index changed. Refresh your search." }
                val ids=rows.map{it["image_id"].toIntOrNullValue()?:SemanticSearchResultPolicy.invalidContract()}
                check(ids.first()>after && ids.zipWithNext().all { (a,b) -> a<b })
                val observed=repository.observedArtworkLabels(ids)
                val documents=rows.mapIndexed { i,row ->
                    val metadata=row["metadata"] as? Map<*,*>
                    val text=listOfNotNull(
                        observed[ids[i]]?.joinToString(", "), metadata?.get("user_tags")?.toString(),
                        metadata?.get("metadata_text")?.toString(),row["filename"]?.toString()
                    ).map{it.trim()}.filter{it.isNotBlank()}.distinct().joinToString(" ")
                    mapOf("image_id" to ids[i],"text" to if (optionalPairModel) text.take(2048) else text)
                }
                checkCurrent()
                val matches=if(score!=null)documents.map { document ->
                    checkCurrent()
                    mapOf("image_id" to document.getValue("image_id"),
                        "score" to score(document.getValue("text").toString()))
                } else {
                    check(optionalPairModel)
                    localAiManager.rankArtwork(plan,query,documents,::current)
                }
                checkCurrent()
                ranking.add(ids.toSet(),matches)
                after=ids.last()
                progress(ranking.compared,count)
            }
        }
        checkCurrent()
        val route=when {
            count==0 -> ""
            optionalPairModel -> {
                compareWindows(null)
                "Optional local pair model · "+requireNotNull(plan.model).displayName
            }
            else -> checkNotNull(nativeArtworkRanker) {
                "E07 is unavailable. Use tags or choose the optional local model."
            }.rank(query,signal){score -> compareWindows(score)}
        }
        check(ranking.compared==count)
        // Rehydrate only winners via current access checks. No stale row or
        // partial window is returned if the ranking frontier has moved.
        val items=ranking.results().mapIndexed { index,(id,score) ->
            val source=repository.searchByImageId(id) ?: error("Artwork access changed. Refresh your search.")
            source+mapOf("semantic_score" to score,"semantic_rank" to index+1,"semantic_route" to route)
        }
        checkCurrent()
        return mapOf("ok" to true,"items" to items,"count" to items.size,"view_stamp" to stamp,
            "coverage" to (coverage+mapOf("candidates" to count,"compared" to ranking.compared)))
    }

    internal fun artworkViewStamp():String {
        ensureInitialized()
        return FusionCollectionRevision.stamp(database.readableDatabase)
    }

    fun advancedSearch(payload: Map<String,Any>): Map<String,Any> =
        advancedSearch(payload,android.os.CancellationSignal(),{true},{_,_->})

    fun advancedSearch(payload: Map<String,Any>,signal:android.os.CancellationSignal,
                       stillCurrent: () -> Boolean, progress: (Int,Int) -> Unit): Map<String,Any> =
        readArtworkPage(payload,signal,stillCurrent,null,progress)

    // Only a caller retaining the exact same submitted request, full
    // coverage count and checked view may reuse the count between pages.
    internal fun readArtworkPage(payload:Map<String,Any>,signal:android.os.CancellationSignal,
                       stillCurrent:()->Boolean,previousCount:Int?,progress:(Int,Int)->Unit):Map<String,Any>{
        ensureInitialized()
        val options = payload.toQueryOptions()
        val route=payload["artwork_route"]?.toString()
        if(route=="semantic")return rankDescription(options,stillCurrent,progress,payload["optional_pair_model"]==true,signal)
        val stamp=artworkViewStamp()
        val changed="Artwork index or access changed. Refresh your search."
        fun checkCurrent(){
            signal.throwIfCanceled()
            check(stillCurrent()&&stamp==artworkViewStamp()){changed}
        }
        val expected=payload["view_stamp"] as? String
        check(expected==null||expected==stamp){changed}
        if(route!=null)require(options.page>=1&&options.pageSize in 1..200){"Choose a bounded artwork page."}
        val coverage=if(route!=null&&expected==null)
            repository.artworkSearchCoverage(options.includeInactive,signal) else emptyMap()
        checkCurrent()
        val items = repository.searchImages(options,signal)
        checkCurrent()
        val total = if(expected!=null&&previousCount!=null&&previousCount>=0)previousCount
            else repository.countImages(options,signal)
        checkCurrent()
        return mapOf(
            "ok" to true,
            "view_stamp" to stamp,
            "items" to items,
            "count" to total,
            "coverage" to coverage,
            "sort_by" to options.sortBy,
            "sort_direction" to options.sortDirection,
        )
    }

    @Volatile private var duplicateRetention:DuplicateRetention? = null
    fun installDuplicateRetention(owner:DuplicateRetention) { duplicateRetention=owner }

    internal fun duplicateStorage():FusionDuplicateStorage {
        ensureInitialized()
        return FusionDuplicateStorage(database.writableDatabase,duplicateRetention)
    }

    internal fun duplicateGroups():FusionDuplicateGroups {
        ensureInitialized()
        return FusionDuplicateGroups(database.readableDatabase)
    }

    internal fun undoDuplicate(receipt:FusionDuplicateStorage.Receipt):Boolean {
        ensureInitialized()
        return repository.undoLastReviewUpdate(receipt.reviewId,receipt.id)!=null
    }

    private val duplicateRetentionLock=Any()
    internal fun changeDuplicateStorage(receipt:FusionDuplicateStorage.Receipt,active:()->Boolean) =
        synchronized(duplicateRetentionLock) { duplicateStorage().operate(receipt,active) }

    internal fun compareDuplicate(review:Long):FusionDuplicateConsolidation.PairReview {
        ensureInitialized()
        return FusionDuplicateConsolidation(database.readableDatabase).preview(review)
    }

    internal fun consolidateDuplicate(review:FusionDuplicateConsolidation.PairReview,keeper:Int,active:()->Boolean):Long {
        ensureInitialized()
        return FusionDuplicateConsolidation(database.writableDatabase).apply(review,keeper,active) { item ->
            val uri=Uri.parse(item.source.uri)
            check(uri.scheme=="content") { "Use an authorized Library original." }
            val scoped=nexusOriginalReader?.invoke(item.id,uri)
            if(item.source.account!=null || isRemoteAiSource(item.source.uri)) {
                checkNotNull(scoped) { "A current cloud account and exact source binding are required." }
            } else scoped ?: checkNotNull(storageProvider.openInputStream(item.source.uri)) { "Original unavailable." }
        }
    }

    /** Full-category counts and single-record projection for the immersive
     * host. All actions still go through the existing exact decision paths. */
    internal fun immersiveReviewCount(filter:String):Long {
        ensureInitialized();return repository.reviewCategoryCount(filter)
    }
    internal fun immersiveReviewPosition(filter:String,id:Long):Long?{
        ensureInitialized();return repository.reviewCategoryPosition(filter,id)
    }
    internal fun immersiveReviewCase(filter:String,position:Long,id:Long?=null):Map<String,Any>?{
        ensureInitialized();return repository.reviewQueue(limit=1,filter=filter,offset=position,exactId=id).singleOrNull()
    }
    internal fun immersiveReviewHistory(limit:Int=50):List<Map<String,Any>>{
        ensureInitialized();return repository.recentReviewDecisions(limit)
    }

    /** Stages a single bound original for inspection; no consumption
     * observation, training, or catalogue mutation is created by this read. */
    internal fun immersiveReviewStage(image:Int,expected:NexusRatingSource):File?{
        ensureInitialized()
        if(expected.sha256==null||expected.bytes==null||expected.bytes<=0||
            nexusRatingSource(image)!=expected||nexusArtworkCatalogStore().hasSourceConflict(image))return null
        val row=repository.getImageRecordsByIds(listOf(image)).singleOrNull()?:return null
        if(row.uri!=expected.uri)return null
        val result=stageAiImageSource(image,expected.uri,row.filename,expected.bytes,exactReview=true)
        val file=result.file?:return null
        var keep=false
        try{
            keep=!Thread.currentThread().isInterrupted&&result.sha256==expected.sha256&&file.length()==expected.bytes&&
                nexusRatingSource(image)==expected&&!nexusArtworkCatalogStore().hasSourceConflict(image)
            return file.takeIf{keep}
        }finally{if(!keep)file.delete()}
    }

    /** Owner Keep both is a pair-specific review disposition, not a
     * rating. Bind both exact immutable revisions in the existing Review
     * transaction so subsequent verified cleanup cannot undo that choice. */
    internal fun immersiveKeepPair(reviewId:Long,first:Int,a:NexusRatingSource,second:Int,b:NexusRatingSource):Boolean{
        ensureInitialized()
        return database.writableDatabase.transaction(exclusive=false){
            val row=resolutionStore.getReviewItem(reviewId)?:return@transaction false
            if(row["status"]!="pending"||row["review_type"] !in setOf("duplicate_candidate","visual_variant")||
                (row["image_id"] as? Number)?.toInt()!=first||
                ((row["payload"] as? Map<*,*>)?.get("duplicate_of_image_id") as? Number)?.toInt()!=second||
                a.sha256==null||b.sha256==null||nexusRatingSource(first)!=a||nexusRatingSource(second)!=b)return@transaction false
            fun pin(s:NexusRatingSource)=JSONObject().put("account",s.account).put("id",s.remoteId)
                .put("path",s.path).put("sha",s.sha256).put("bytes",s.bytes).put("modified",s.modified).put("checksum",s.checksum)
            val correction=JSONObject(row["correction"] as? Map<*,*>?:emptyMap<Any,Any>()).put("review_keep_pair",
                JSONObject().put("first",pin(a)).put("second",pin(b)))
            update("review_items",ContentValues().apply{put("status","rejected");put("correction_json",correction.toString())
                put("last_updated_ms",System.currentTimeMillis())},"review_id=? AND status='pending'",arrayOf(reviewId.toString()))==1
        }
    }

    /** Read explicit rejected duplicate-pair decisions without booting a
     * recognition model. The same current provider original tuples must
     * still match; a changed file never inherits a Keep decision. */
    fun immersiveKeptCloudPair(context:Context,account:String,firstId:Long,firstPath:String,firstSha:String,
        firstBytes:Long,firstModified:Long,firstChecksum:String,secondId:Long,secondPath:String,secondSha:String,
        secondBytes:Long,secondModified:Long,secondChecksum:String):Boolean{
        val db=libraryDatabase(context).readableDatabase
        fun image(id:Long,path:String)=db.rawQuery("SELECT image_id FROM nexus_artwork_catalog_bindings WHERE account=? AND remote_id=? AND path=?",
            arrayOf(account,id.toString(),path)).use{q->if(q.moveToFirst())q.getInt(0)else null}
        val first=image(firstId,firstPath)?:return false;val second=image(secondId,secondPath)?:return false
        fun matches(value:JSONObject?,id:Long,path:String,sha:String,bytes:Long,modified:Long,checksum:String):Boolean =
            value!=null&&value.optString("account")==account&&value.optLong("id")==id&&
                value.optString("sha")==sha&&value.optLong("bytes")==bytes&&value.optString("checksum").equals(checksum,true)
        fun left(value:JSONObject?)=matches(value,firstId,firstPath,firstSha,firstBytes,firstModified,firstChecksum)
        fun right(value:JSONObject?)=matches(value,secondId,secondPath,secondSha,secondBytes,secondModified,secondChecksum)
        return db.rawQuery("""SELECT correction_json FROM review_items WHERE image_id IN (?,?)
            AND review_type IN ('duplicate_candidate','visual_variant') AND status='rejected'""",
            arrayOf(first.toString(),second.toString())).use{rows->
            while(rows.moveToNext()){
                val pair=runCatching{JSONObject(rows.getString(0)).optJSONObject("review_keep_pair")}.getOrNull()?:continue
                val a=pair.optJSONObject("first");val b=pair.optJSONObject("second")
                if(left(a)&&right(b)||left(b)&&right(a))return@use true
            }
            false
        }
    }

    internal fun immersiveReviewStatus(id:Long):String?{
        ensureInitialized();return resolutionStore.getReviewItem(id)?.get("status") as? String
    }
    internal fun immersiveReviewPending(id:Long):Boolean=immersiveReviewStatus(id)=="pending"

    fun getOlderReviewPage(beforeTime: Long, beforeId: Long, filter:String="all"): List<Map<String, Any>> {
        ensureInitialized()
        return repository.reviewQueue(limit = 250, beforeTime = beforeTime, beforeId = beforeId,filter=filter)
    }

    fun getReviewQueue(): List<Map<String, Any>> {
        ensureInitialized()
        repository.relabelLegacyVisualDuplicates()
        return repository.reviewQueue()
    }

    /**
     * User-controlled queue dismissal. Does not approve artwork, delete
     * originals, change canonical tags, or re-enter image automation.
     */
    fun discardAllPendingReviews(): Int {
        ensureInitialized()
        return repository.discardAllPendingReviews()
    }

    fun rejectOptionalReviews(itemIds:List<String>):Int = resolveOptionalReviews(itemIds,false)

    internal fun resolveOptionalReviews(itemIds:List<String>,approve:Boolean):Int {
        ensureInitialized()
        return repository.resolveOptionalReviews(itemIds,approve)
    }

    /** User-controlled review correction; never changes canonical Knowledge. */
    fun correctImageTag(
        imageId: Int, canonicalTagId: String, include: Boolean,
        subjectIndex: Int? = null,
    ): Boolean {
        ensureInitialized()
        if (imageId <= 0 || repository.getImageRecordsByIds(listOf(imageId)).isEmpty()) return false
        return synchronized(ratingEditLock) {
            val target = aiWorkflowCoordinator.correctImageTag(imageId, canonicalTagId, include, subjectIndex)
            if (target != null) {
                NativeTagFeedbackLearning(appContext.getSharedPreferences(
                    "asterion_fusion_tag_feedback_v1", Context.MODE_PRIVATE
                )).revise(imageId, canonicalTagId, include, target.subjectIndex)
                // Source- and subject-scoped owner visual correction. If the
                // frozen encoder's feature cache was evicted, the durable
                // manual tag still succeeds while model training is deferred.
                val candidate = fusionTaxonomy.tagById(canonicalTagId)
                if (candidate != null && candidate.family != "RT" &&
                    !FusionVisualLabelMapper.requiresContextConfirmation(candidate) &&
                    (target.subjectIndex != null || target.scope == "illustration")) {
                    runCatching {
                        if (target.subjectIndex != null && aiWorkflowCoordinator.overlappingSubject(imageId, target.subjectIndex)) {
                            fusionVisualHead.forget(imageId, target.subjectIndex, canonicalTagId)
                        } else fusionVisualHead.correct(imageId, target.subjectIndex, canonicalTagId, include)
                    }.onFailure { error ->
                        Log.w("AsterionFusionLearning", "Owner tag retained; visual learning deferred", error)
                    }
                }
                refreshArtworkPreference(imageId)
                // No reads of the original and no move on the editing thread.
                // Discovery still observes the saved Pause/Stop and account scope.
                if (readyOwnerRoute(imageId) != null) {
                    resolutionStore.markAutomationState(imageId,"pending",false,false,true)
                    runCatching { com.ailm.android.workers.LibraryAutomationWorker.requestLibraryDiscovery(appContext) }
                        .onFailure { Log.w("AsterionAutomation","Filing waits for the next discovery.",it) }
                }
            }
            target != null
        }
    }

    /** Owner Review actions must use the visible receipt, never just a catalogue row. */
    internal data class OwnerReviewTicket(val id: Long, val imageId: Int, val analysisKey: String)

    private fun pendingOwnerReview(ticket: OwnerReviewTicket): Map<String, Any>? =
        resolutionStore.getReviewItem(ticket.id)?.takeIf { review ->
            review["status"] == "pending" && review["review_type"] == "owner_analysis_review" &&
                (review["image_id"] as? Number)?.toInt() == ticket.imageId &&
                (review["payload"] as? Map<*, *>)?.get("analysis_key") == ticket.analysisKey &&
                ticket.analysisKey.isNotBlank()
        }

    private fun currentOwnerReviewSource(db: SQLiteDatabase, ticket: OwnerReviewTicket): NexusRatingSource? {
        val pinned = pendingOwnerReview(ticket) ?: return null
        return ownerReviewSource(db, pinned, ticket.analysisKey)
    }

    /** The specialist's normal Train/Analyze entry uses the already saved
     * exact owner observations from Core, not a second manual corpus. */
    fun reviewedE08ConceptExamples(ref:CoreOwnerArtworkAnalysis.Ref):String? {
        ensureInitialized()
        return CoreOwnerArtworkEvidence.conceptExamples(database.readableDatabase,ref)
    }

    fun reviewedE08ConceptSnapshot(ref:CoreOwnerArtworkAnalysis.Ref):CoreOwnerArtworkAnalysis.ConceptSnapshot?{
        ensureInitialized()
        return CoreOwnerArtworkEvidence.conceptSnapshot(database.readableDatabase,ref)
    }

    fun retainNativeE08RegionTeaching(ref:CoreOwnerArtworkAnalysis.Ref,rows:List<JSONObject>){
        ensureInitialized()
        database.writableDatabase.transaction(exclusive=false){
            for(row in rows)CoreOwnerArtworkEvidence.teachNativeRegion(this,ref,row)
        }
    }

    data class E08LearningSlice(val order:Long,val imageId:Int,val complete:Boolean,
                                val retry:Boolean,val learned:Boolean,val message:String,
                                val deferredProgress:Boolean=false,val nextRetryAt:Long?=null,val sourceChangeSequence:Long?=null)

    /** Read only the existing Library catalogue with an exact keyset cursor.
     * Individually blocked sources have a persistent due queue; a retained
     * source failure cannot pin an entire overnight acquisition pass. */
    fun trainE08LibrarySlice(ref:CoreOwnerArtworkAnalysis.Ref,afterOrder:Long,afterId:Int,
                             preferDeferred:Boolean=true,afterSourceChange:Long=0L,
                             signal:android.os.CancellationSignal=android.os.CancellationSignal()):E08LearningSlice{
        signal.throwIfCanceled()
        ensureInitialized()
        val port=ownerArtworkAnalysis
        if(port==null||port.selected()!=CoreOwnerArtworkAnalysis.Selection.Selected(ref)||!port.usesNativeRecognition(ref))
            return E08LearningSlice(afterOrder,afterId,false,false,false,"The selected native E08 edition is no longer available.")
        var order=afterOrder;var id=afterId
        fun editionCurrent()=port.selected()==CoreOwnerArtworkAnalysis.Selection.Selected(ref)
        fun clear(image:Int){database.writableDatabase.transaction(exclusive=false){
            CoreOwnerArtworkEvidence.clearDeferred(this,ref,image)
        }}
        fun process(item:AutomationImageCandidate,deferred:Boolean):E08LearningSlice{
            fun progress(learned:Boolean,message:String)=E08LearningSlice(
                if(deferred)order else item.importedOrder,if(deferred)id else item.imageId,false,false,learned,message,deferred)
            fun delay(priority:Int,message:String,providerRetry:Long?=null):E08LearningSlice{
                signal.throwIfCanceled()
                if(Thread.currentThread().isInterrupted)throw InterruptedException()
                if(!editionCurrent())return E08LearningSlice(order,id,false,false,false,"Identification edition changed.")
                val latest=nexusRatingSource(item.imageId)
                if(latest==null){clear(item.imageId);return progress(false,"The former Library source is no longer present.")}
                database.writableDatabase.transaction(exclusive=false){
                    CoreOwnerArtworkEvidence.deferLearning(this,ref,item.imageId,CoreE08DeferredLearning.key(item.imageId,latest),
                        priority,System.currentTimeMillis(),providerRetry)
                }
                return progress(false,message)
            }
            val revision=ReviewProcessing.revision(item.imageId,item.original)
            if(CoreOwnerArtworkEvidence.alreadyObserved(database.readableDatabase,ref,item.imageId,revision,item.original.sha256)){
                clear(item.imageId);return progress(false,"Reused an already verified Library observation.")
            }
            while(!autonomousImageGate.tryLock(250,TimeUnit.MILLISECONDS))signal.throwIfCanceled()
            try{
                signal.throwIfCanceled()
                if(!editionCurrent())return E08LearningSlice(order,id,false,false,false,"Identification edition changed.")
                if(nexusArtworkCatalogStore().hasSourceConflict(item.imageId))
                    return delay(CoreE08DeferredLearning.ORIGINAL,"Current source binding conflicts; deferred without acquiring a label.")
                val retained=CoreOwnerArtworkEvidence.retainedLearning(database.readableDatabase,ref,item.imageId,revision)
                if(retained!=null&&revision!=null){
                    fun current(){
                        signal.throwIfCanceled()
                        if(Thread.currentThread().isInterrupted||!editionCurrent()||
                            ReviewProcessing.revision(item.imageId,nexusRatingSource(item.imageId))!=revision||
                            nexusArtworkCatalogStore().hasSourceConflict(item.imageId))throw android.os.OperationCanceledException()
                    }
                    val recovered=try{current();port.recoverNativeLearning(ref,retained,signal,::current)}
                    catch(cancel:android.os.OperationCanceledException){
                        if(signal.isCanceled||Thread.currentThread().isInterrupted||!editionCurrent())throw cancel
                        return delay(CoreE08DeferredLearning.RETAINED,"Retained source changed; recheck deferred.")
                    }
                    catch(failure:Exception){
                        if(signal.isCanceled||Thread.currentThread().isInterrupted||!editionCurrent())throw failure
                        return delay(CoreE08DeferredLearning.RETAINED,"Retained feature recovery deferred; no original downloaded again.")
                    }
                    if(recovered!=null){
                        val changed=try{
                            current()
                            database.writableDatabase.transaction(exclusive=false){
                                current()
                                CoreOwnerArtworkEvidence.retainRecoveredLearning(this,ref,item.imageId,revision,retained,recovered)
                            }
                        }catch(cancel:android.os.OperationCanceledException){
                            if(signal.isCanceled||Thread.currentThread().isInterrupted||!editionCurrent())throw cancel
                            return delay(CoreE08DeferredLearning.RETAINED,"Source changed before retained feature publication; recheck deferred.")
                        }
                        val allowed=JSONObject(recovered).getJSONObject("features").optBoolean("learningAllowed")
                        if(allowed&&!CoreOwnerArtworkEvidence.alreadyObserved(database.readableDatabase,ref,item.imageId,revision,item.original.sha256))
                            return delay(CoreE08DeferredLearning.RETAINED,"Retained feature projection exists; remaining acquisition deferred.")
                        clear(item.imageId)
                        return progress(changed,if(changed)"Acquired visual learning from the exact retained observation; no original transfer."
                            else "Retained observation checked; no new eligible visual features.")
                    }
                }
                val outcome=try{runOwnerArtworkAnalysis(item.imageId,item.original,null,null,ref,trainingOnly=true,trainingSignal=signal)}
                catch(failure:Exception){
                    if(signal.isCanceled||failure is android.database.sqlite.SQLiteException||Thread.currentThread().isInterrupted||!editionCurrent())throw failure
                    val live=nexusRatingSource(item.imageId)
                    val pending=CoreOwnerArtworkEvidence.retainedLearning(database.readableDatabase,ref,item.imageId,ReviewProcessing.revision(item.imageId,live))
                    return delay(if(pending!=null)CoreE08DeferredLearning.RETAINED else CoreE08DeferredLearning.ORIGINAL,
                        "Exact acquisition deferred; continuing independent Library work.")
                }
                signal.throwIfCanceled()
                if(outcome["status"]=="training_source_undecodable"||outcome["status"]=="corrupt_review_pending"||outcome["native_acquisition_status"]=="unsupported-original-format"){
                    clear(item.imageId)
                    return progress(false,"The original requires a technical source correction; no learned sample recorded.")
                }
                if(outcome["ok"]!=true){
                    if(outcome["status"]==CoreArtworkFallbackPolicy.HOLD)
                        return E08LearningSlice(order,id,false,false,false,outcome["message"]?.toString()?.take(240)?:"Selected Identification edition is unavailable.")
                    return delay(CoreE08DeferredLearning.ORIGINAL,outcome["message"]?.toString()?.take(240)
                        ?:"Original unavailable; retry deferred without blocking other sources.",(outcome["source_retry_at_ms"] as? Number)?.toLong())
                }
                val updated=nexusRatingSource(item.imageId)
                val updatedRevision=ReviewProcessing.revision(item.imageId,updated)
                val complete=CoreOwnerArtworkEvidence.alreadyObserved(database.readableDatabase,ref,item.imageId,updatedRevision,updated?.sha256)
                if(!complete){
                    val pending=CoreOwnerArtworkEvidence.retainedLearning(database.readableDatabase,ref,item.imageId,updatedRevision)
                    if(pending!=null&&JSONObject(pending.evidence).optJSONObject("learnedFeatures")?.optBoolean("learningAllowed")!=false)
                        return delay(CoreE08DeferredLearning.RETAINED,"Native observation retained; actual visual acquisition deferred.")
                    if(pending==null){
                        // No recognition/feature receipt is not a successful
                        // learned sample. Technical referrals remain eligible
                        // after the exact source or selected edition changes.
                        return delay(CoreE08DeferredLearning.ORIGINAL,"No eligible visual acquisition retained; source deferred.")
                    }
                }
                clear(item.imageId)
                val acquired=outcome["native_population_acquired"]==true
                return progress(acquired,if(acquired)"Acquired a new verified Library original's visual features."
                    else "Original checked without new eligible visual acquisition.")
            }finally{autonomousImageGate.unlock()}
        }
        fun due():E08LearningSlice?{
            val row=CoreOwnerArtworkEvidence.deferredDue(database.readableDatabase,ref,System.currentTimeMillis())?:return null
            val source=nexusRatingSource(row.imageId)
            if(source==null){
                clear(row.imageId)
                return E08LearningSlice(order,id,false,false,false,"Removed an unavailable former source from deferred work.",true)
            }
            // Reopen the current eligible source, not a stale saved locator.
            // A changed source resets its exact retry key; old recognition
            // proof is never joined to it.
            return process(AutomationImageCandidate(row.imageId,order,source),true)
        }
        fun changed():E08LearningSlice?{
            val row=CoreOwnerArtworkEvidence.nextSourceChange(database.readableDatabase,afterSourceChange)?:return null
            val ahead=row.order>order||(row.order==order&&row.imageId>id)
            val source=nexusRatingSource(row.imageId)
            if(source==null||ahead)return E08LearningSlice(order,id,false,false,false,
                "Recorded a catalogue change; new originals remain in the regular acquisition pass.",
                deferredProgress=true,sourceChangeSequence=row.sequence)
            // Already attempted changed source? Its verified retry entry
            // owns completion; do not bypass its due time.
            if(CoreOwnerArtworkEvidence.deferredCurrent(database.readableDatabase,ref,row.imageId,CoreE08DeferredLearning.key(row.imageId,source)))
                return E08LearningSlice(order,id,false,false,false,"Changed original remains in the verified retry queue.",
                    deferredProgress=true,sourceChangeSequence=row.sequence)
            val result=process(AutomationImageCandidate(row.imageId,order,source),true)
            // Only terminal acquisition or durable deferral advances this
            // separate cursor. A selection/authority interruption does not.
            return if(result.deferredProgress)result.copy(sourceChangeSequence=row.sequence)else result
        }
        if(preferDeferred){due()?.let{return it};changed()?.let{return it}}
        val batch=resolutionStore.automationImageBatch(true,afterOrder,afterId,16)
        for(item in batch){
            signal.throwIfCanceled()
            val revision=ReviewProcessing.revision(item.imageId,item.original)
            if(CoreOwnerArtworkEvidence.alreadyObserved(database.readableDatabase,ref,item.imageId,revision,item.original.sha256)){
                if(CoreOwnerArtworkEvidence.deferredCurrent(database.readableDatabase,ref,item.imageId,CoreE08DeferredLearning.key(item.imageId,item.original)))clear(item.imageId)
                order=item.importedOrder;id=item.imageId;continue
            }
            // A process death between durable defer and preference cursor
            // publication cannot retry the same exact source immediately.
            if(CoreOwnerArtworkEvidence.deferredCurrent(database.readableDatabase,ref,item.imageId,CoreE08DeferredLearning.key(item.imageId,item.original))){
                order=item.importedOrder;id=item.imageId;continue
            }
            return process(item,false)
        }
        if(batch.isNotEmpty())return E08LearningSlice(order,id,false,false,false,"Reused or deferred earlier Library observations.")
        due()?.let{return it}
        changed()?.let{return it}
        val retryAt=CoreOwnerArtworkEvidence.nextDeferredAt(database.readableDatabase,ref)
        return if(retryAt!=null)E08LearningSlice(order,id,false,false,false,
            "Current Library pass reached its end; deferred exact sources will retry when due.",nextRetryAt=retryAt)
        else E08LearningSlice(order,id,true,false,false,"Current Library visual evidence acquired.")
    }

    /** A previously authored complete E08 lesson can be paired with the
     * exact still-authorized indexed original without choosing it again.
     * Neither a tag nor a reviewed aperture constitutes a full lesson. */
    data class E08SemanticOriginal(val imageId:Int,val sha:String,val bytes:Long)
    fun e08SemanticOriginal(sha:String,maximum:Long):E08SemanticOriginal?{
        ensureInitialized()
        require(sha.matches(Regex("[a-f0-9]{64}"))&&maximum>0)
        val db=database.readableDatabase
        return db.rawQuery("""SELECT i.image_id,i.size_bytes FROM fusion_image_fingerprints f
            JOIN images i ON i.image_id=f.image_id WHERE f.sha256=? AND ${FusionArtworkOrder.currentFingerprint}
            AND i.active=1 AND i.size_bytes<=? AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}
            ORDER BY i.image_id""",arrayOf(sha,maximum.toString())).use{rows->
            while(rows.moveToNext()){
                val id=rows.getInt(0)
                val pin=nexusRatingSource(id)
                if(pin?.sha256==sha&&pin.bytes==rows.getLong(1)&&!nexusArtworkCatalogStore().hasSourceConflict(id))
                    return@use E08SemanticOriginal(id,sha,rows.getLong(1))
            }
            null
        }
    }
    fun e08SemanticOriginalCurrent(source:E08SemanticOriginal):Boolean{
        val current=nexusRatingSource(source.imageId)
        return current?.sha256==source.sha&&current.bytes==source.bytes&&
            !nexusArtworkCatalogStore().hasSourceConflict(source.imageId)
    }
    fun <T> withE08SemanticOriginalFile(source:E08SemanticOriginal,maximum:Long,signal:android.os.CancellationSignal,body:(File)->T):T{
        ensureInitialized();signal.throwIfCanceled()
        require(source.bytes in 1..maximum&&e08SemanticOriginalCurrent(source))
        val pin=checkNotNull(nexusRatingSource(source.imageId))
        val record=repository.getImageRecordsByIds(listOf(source.imageId)).single()
        require(record.uri==pin.uri&&record.sizeBytes==source.bytes)
        val stage=stageAiImageSource(source.imageId,pin.uri,record.filename,source.bytes,exactReview=true,
            maximumBytes=maximum,cancellation=signal)
        val file=stage.file?:error("The exact reviewed Library original is temporarily unavailable.")
        try{
            signal.throwIfCanceled()
            require(stage.sha256==source.sha&&file.length()==source.bytes&&pin.matchesRevision(nexusRatingSource(source.imageId))&&e08SemanticOriginalCurrent(source))
            val result=body(file)
            require(pin.matchesRevision(nexusRatingSource(source.imageId))&&e08SemanticOriginalCurrent(source))
            signal.throwIfCanceled()
            return result
        }finally{file.delete()}
    }
    fun readE08SemanticOriginal(source:E08SemanticOriginal,maximum:Long,signal:android.os.CancellationSignal):ByteArray=
        withE08SemanticOriginalFile(source,maximum,signal){file->
            file.readBytes().also{bytes->
                require(bytes.size.toLong()==source.bytes&&MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }==source.sha)
            }
        }
    data class UnknownReconsideration(val state:String,val proof:String?=null)
    /** Re-observe a selected archived exact unknown through normal acquired
     * E08, distinct from training and filing. No requeue of completed storage
     * work, no promotion of a cohort, no preference feedback. A new accepted
     * inferred Series membership requires the actual calibrated K01 winner. */
    fun reconsiderArchivedUnknown(source:E08SemanticOriginal,priorProof:String,sourceRevision:String,
                                  ref:CoreOwnerArtworkAnalysis.Ref,fullRoster:String,characterRoster:String,
                                  signal:android.os.CancellationSignal,independent:(CoreOwnerArtworkAnalysis.KnowledgePin,File)->Boolean,
                                  beforeAccepted:(SQLiteDatabase,String)->Unit):UnknownReconsideration{
        ensureInitialized();signal.throwIfCanceled()
        if(automationPauseRequested()||!automationRecognitionEnabled())return UnknownReconsideration("deferred")
        require(listOf(priorProof,sourceRevision,fullRoster,characterRoster).all{it.matches(Regex("[a-f0-9]{64}"))})
        val port=ownerArtworkAnalysis?:return UnknownReconsideration("deferred")
        if(!autonomousImageGate.tryLock())return UnknownReconsideration("deferred")
        try{
            val pin=nexusRatingSource(source.imageId)?:return UnknownReconsideration("obsolete")
            fun eligible(db:SQLiteDatabase)=CoreUnknownReconsideration.eligible(db,source.imageId,sourceRevision,ref,priorProof,source.sha)
            if(pin.sha256!=source.sha||pin.bytes!=source.bytes||ReviewProcessing.revision(source.imageId,pin)!=sourceRevision||
                !e08SemanticOriginalCurrent(source)||!eligible(database.readableDatabase))return UnknownReconsideration("obsolete")
            if(!ownerArtworkAnalysisCurrent(ref,null)||!port.usesNativeRecognition(ref)||port.recognitionRoster(ref)!=fullRoster)
                return UnknownReconsideration("deferred")
            val request=OwnerAnalysisCall(ref,null,signal)
            if(!activeOwnerArtworkAnalysis.compareAndSet(null,request))return UnknownReconsideration("deferred")
            var stage:File?=null
            try{
                fun current(){
                    signal.throwIfCanceled()
                    if(Thread.currentThread().isInterrupted||automationPauseRequested()||!automationRecognitionEnabled()||!ownerArtworkAnalysisCurrent(ref,null)||
                        nexusRatingSource(source.imageId)!=pin||nexusArtworkCatalogStore().hasSourceConflict(source.imageId))
                        throw android.os.OperationCanceledException()
                }
                current()
                val maximum=port.verify(ref,signal,::current)
                if(source.bytes>maximum)return UnknownReconsideration("deferred")
                val record=repository.getImageRecordsByIds(listOf(source.imageId)).singleOrNull()?:return UnknownReconsideration("obsolete")
                val exact=stageAiImageSource(source.imageId,pin.uri,record.filename,source.bytes,exactReview=true,
                    maximumBytes=maximum,cancellation=signal)
                val file=exact.file?:return UnknownReconsideration("deferred")
                stage=file
                current()
                require(exact.sha256==source.sha&&file.length()==source.bytes)
                val mime=android.graphics.BitmapFactory.Options().also{it.inJustDecodeBounds=true;android.graphics.BitmapFactory.decodeFile(file.path,it)}.outMimeType.orEmpty()
                if(mime !in setOf("image/png","image/jpeg","image/webp"))return UnknownReconsideration("obsolete")
                val concepts=CoreOwnerArtworkEvidence.conceptSnapshot(database.readableDatabase,ref)
                val output=port.analyze(ref,CoreOwnerArtworkAnalysis.Original(file,source.sha,source.bytes,mime,reviewedConceptSnapshot=concepts),signal,::current)
                current()
                if(port.recognitionRoster(ref)!=fullRoster)return UnknownReconsideration("deferred")
                val actual=output.nativeRecognition?.let(::JSONObject)
                if(output.edition!=ref.edition||output.sourceSha!=source.sha||!output.receiptSha.matches(Regex("[a-f0-9]{64}"))||
                    actual==null||actual.optString("recognitionRosterDigest")!=fullRoster||actual.optString("recognitionCharacterRosterDigest")!=characterRoster)
                    return UnknownReconsideration("deferred")
                val winner=CoreUnknownReconsideration.winner(output,ref,source.sha,fullRoster,characterRoster)
                    ?:return UnknownReconsideration("attempted",output.receiptSha)
                if(!port.routeCurrent(ref,checkNotNull(output.nativeRoute))||!independent(winner.knowledge,file))
                    return UnknownReconsideration("attempted",output.receiptSha)
                val saved=withOwnerArtworkAnalysis(ref,null){
                    database.writableDatabase.transaction(exclusive=false){
                        current()
                        if(!eligible(this)||!port.routeCurrent(ref,checkNotNull(output.nativeRoute)))return@transaction false
                        // Capture other exact cohort observations before the
                        // normal evidence projection dissolves its old anchor.
                        beforeAccepted(this,output.receiptSha)
                        CoreOwnerArtworkEvidence.save(this,source.imageId,sourceRevision,ref,output,
                            CoreOwnerArtworkEvidence.nativeSuggestions(checkNotNull(output.nativeRecognition)),null,null)
                        true
                    }
                }==true
                return if(saved)UnknownReconsideration("accepted",output.receiptSha)else UnknownReconsideration("obsolete")
            }finally{
                activeOwnerArtworkAnalysis.compareAndSet(request,null)
                stage?.delete()
            }
        }finally{autonomousImageGate.unlock()}
    }
    /** Explicit owner decisions with their retained original aperture
     * support; no previously computed producer embedding is transferred. */
    /** The same transitive source-location grouping used by the raw
     * reviewed aperture partition. A query without a Review label may still
     * share a previously observed source group; never let it act as held-out
     * merely because its compressed bytes or locator changed. */
    fun e08ReviewSourceFamily(sha:String):String{
        ensureInitialized();require(sha.matches(Regex("[a-f0-9]{64}")))
        val db=database.readableDatabase
        if(!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='fusion_e08_review_source_links'",null).use{it.moveToFirst()})return sha
        return db.rawQuery("""WITH RECURSIVE linked(sha) AS(
            SELECT ? UNION SELECT second.source_sha FROM linked
            JOIN fusion_e08_review_source_links first ON first.source_sha=linked.sha
            JOIN fusion_e08_review_source_links second ON second.location_key=first.location_key
            ) SELECT MIN(sha) FROM linked""",arrayOf(sha)).use{r->require(r.moveToFirst());r.getString(0)}
    }
    fun e08RawReviewedApertures():List<JSONObject>{
        ensureInitialized()
        val db=database.readableDatabase
        val groups=db.rawQuery("""SELECT source_sha,location_key FROM fusion_e08_review_source_links
            ORDER BY source_sha,location_key""",null).use{rows->
            CoreE08SourceGroups.group(sequence{while(rows.moveToNext())yield(rows.getString(0) to rows.getString(1))})
        }
        val candidates=mutableListOf<JSONObject>()
        db.rawQuery("""SELECT edition,authority,source_sha,aperture,term,positive,proof,event,source_support_json,taxonomy_pin_json
            FROM fusion_e08_region_teaching WHERE scope='subject' AND source_support_json<>'null'
            ORDER BY source_sha,aperture,term,edition,authority""",null).use{rows->
            while(rows.moveToNext()){
                val sha=rows.getString(2)
                candidates.add(JSONObject().put("edition",rows.getString(0)).put("authority",rows.getLong(1))
                    .put("source_sha",sha).put("qualificationGroup",groups[sha]?:sha).put("aperture",rows.getString(3))
                    .put("scope","subject").put("term",rows.getString(4)).put("positive",rows.getInt(5))
                    .put("proof",rows.getString(6)).put("event",rows.getString(7))
                    .put("source_support_json",JSONObject(rows.getString(8)))
                    .put("taxonomyTermPin",if(rows.getString(9)=="null")JSONObject.NULL else JSONObject(rows.getString(9))))
            }
        }
        return candidates.groupBy{it.getString("source_sha") to it.getString("aperture")}.values.flatMap{aperture->
            // Incompatible historical supports are not one observation.
            if(aperture.map{it.getJSONObject("source_support_json").toString()}.distinct().size!=1)emptyList()
            else aperture.groupBy{it.getString("term")}.values.mapNotNull{same->
                if(same.map{it.getInt("positive")}.distinct().size!=1||
                    same.map{it.optJSONObject("taxonomyTermPin")?.optString("semanticDigest")}.distinct().size>1)null
                else same.first()
            }
        }
    }

    /** Diagnostics distinguish actual partial Review evidence from complete
     * owner-observed masks, boxes, landmarks and decoder supervision. */
    fun e08ReviewedApertureOriginalCount():Long{
        ensureInitialized()
        return database.readableDatabase.rawQuery("""SELECT COUNT(DISTINCT source_sha) FROM fusion_e08_region_teaching
            WHERE scope='subject' AND positive=1 AND source_support_json<>'null'""",null).use{it.moveToFirst();it.getLong(0)}
    }

    /** Initial E08 visual learning uses the same verified catalogue and exact
     * original reader even when E08 has no acquired semantic edition yet.
     * The callback cannot acquire filing authority or mutate Library rows. */
    /** Raw curriculum can establish the exact original digest while the
     * independent Library fingerprint is still pending. The unchanged
     * account-bound verified revision remains usable for its already-signed
     * sampled overview; no new source or locator is inferred. */
    /** Legacy raw curricula may not have retained a global sample pointer.
     * Page only currently verified authorized Library originals; a caller
     * can recover the missing compact observation once, without re-reading
     * every source whose ordinary raw sample already exists. */
    data class E08RawVerifiedPage(val after:Int,val originals:List<E08SemanticOriginal>,val complete:Boolean)
    fun e08RawVerifiedPage(after:Int,account:String?,limit:Int):E08RawVerifiedPage{
        ensureInitialized();require(after>=0&&limit>0)
        val db=database.readableDatabase
        return db.rawQuery("""SELECT i.image_id,i.size_bytes,f.sha256
            FROM fusion_image_fingerprints f JOIN images i ON i.image_id=f.image_id
            WHERE i.image_id>? AND ${FusionArtworkOrder.currentFingerprint} AND i.active=1 AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}
            ORDER BY i.image_id LIMIT ?""",arrayOf(after.toString(),limit.toString())).use{rows->
            var frontier=after;var count=0
            val accepted=buildList{while(rows.moveToNext()){
                val image=rows.getInt(0);val size=rows.getLong(1);val sha=rows.getString(2)
                frontier=image;count++
                val pin=nexusRatingSource(image)
                if(pin?.sha256==sha&&pin.bytes==size&&size>0&&(pin.account==null||pin.account==account)&&
                    !nexusArtworkCatalogStore().hasSourceConflict(image))add(E08SemanticOriginal(image,sha,size))
            }}
            E08RawVerifiedPage(frontier,accepted,count<limit)
        }
    }

    /** Scoped exact staging for a missing legacy raw overview; do not keep
     * the full original or duplicate its bytes in managed local storage. */
    fun <T> withE08RawVerifiedOriginal(source:E08SemanticOriginal,signal:android.os.CancellationSignal,block:(File)->T):T{
        ensureInitialized();signal.throwIfCanceled();require(e08SemanticOriginalCurrent(source))
        val pin=checkNotNull(nexusRatingSource(source.imageId))
        val record=repository.getImageRecordsByIds(listOf(source.imageId)).single()
        require(record.uri==pin.uri&&record.sizeBytes==source.bytes)
        val staged=stageAiImageSource(source.imageId,pin.uri,record.filename,source.bytes,exactReview=true,cancellation=signal)
        val file=staged.file?:error("The exact ordinary Library original is temporarily unavailable")
        try{
            require(staged.sha256==source.sha&&file.length()==source.bytes&&pin.matchesRevision(nexusRatingSource(source.imageId))&&e08SemanticOriginalCurrent(source))
            signal.throwIfCanceled()
            return block(file).also{
                signal.throwIfCanceled();require(pin.matchesRevision(nexusRatingSource(source.imageId))&&e08SemanticOriginalCurrent(source))
            }
        }finally{file.delete()}
    }

    fun e08RawSampleCurrent(image:Int,sha:String,bytes:Long):Boolean{
        val live=nexusRatingSource(image)?:return false
        if(live.bytes!=bytes||bytes<=0||nexusArtworkCatalogStore().hasSourceConflict(image))return false
        if(live.sha256!=null)return live.sha256==sha
        return live.account!=null&&live.remoteId!=null&&live.path!=null&&!live.checksum.isNullOrBlank()
    }
    data class E08RawOriginal(val file:File,val sha:String,val bytes:Long)
    enum class E08RawDisposition { COMPLETE, CONTINUE, EXCLUDED }
    fun trainE08RawSlice(afterOrder:Long,afterId:Int,account:String?,signal:android.os.CancellationSignal,
                         known:(Int,NexusRatingSource)->Boolean,
                         resume:(NexusRatingSource,()->Unit)->E08RawDisposition?,
                         scopeKey:String=account.orEmpty(),
                         afterSourceChange:Long=0L,
                         activeImage:Int?=null,
                         canDefer:(Int,NexusRatingSource)->Boolean={_,_->true},
                         releasePointer:(Int)->Unit={},
                         acquire:(E08RawOriginal,()->Unit)->E08RawDisposition):E08LearningSlice{
        ensureInitialized()
        val agenda=CoreE08RawLearningAgenda(database.writableDatabase,scopeKey)
        var order=afterOrder;var id=afterId
        fun eligible(pin:NexusRatingSource)=pin.account==null||pin.account==account
        fun clear(image:Int){agenda.clear(image);releasePointer(image)}
        fun process(item:AutomationImageCandidate,targeted:Boolean):E08LearningSlice{
            signal.throwIfCanceled()
            val pin=item.original
            fun progress(learned:Boolean,message:String)=E08LearningSlice(
                if(targeted)order else item.importedOrder,if(targeted)id else item.imageId,
                false,false,learned,message,deferredProgress=targeted)
            fun delay(message:String):E08LearningSlice {
                signal.throwIfCanceled()
                if(Thread.currentThread().isInterrupted)throw InterruptedException()
                // An in-flight signed update must not be reparented to an
                // unrelated source. Only defer failures outside that update.
                if(!canDefer(item.imageId,pin))return E08LearningSlice(order,id,false,true,false,message)
                val latest=nexusRatingSource(item.imageId)
                if(latest==null){clear(item.imageId);return progress(false,"The former Library source is unavailable.")}
                agenda.defer(item.imageId,CoreE08DeferredLearning.key(item.imageId,latest),System.currentTimeMillis())
                releasePointer(item.imageId)
                return progress(false,message+" Other independent Library sources may continue.")
            }
            if(!eligible(pin)||known(item.imageId,pin)){clear(item.imageId);return progress(false,"Previously retained or reserved source.")}
            if(nexusArtworkCatalogStore().hasSourceConflict(item.imageId))
                return delay("Conflicting catalogue binding remains pending.")
            val record=repository.getImageRecordsByIds(listOf(item.imageId)).singleOrNull()
                ?:return delay("Library entry changed.")
            val bytes=pin.bytes?.takeIf{it>0L}?:return delay("Waiting for verified original extent.")
            fun current(){
                signal.throwIfCanceled()
                if(Thread.currentThread().isInterrupted||!pin.matchesRevision(nexusRatingSource(item.imageId))||
                    nexusArtworkCatalogStore().hasSourceConflict(item.imageId))throw android.os.OperationCanceledException()
            }
            current()
            if(record.uri!=pin.uri||record.sizeBytes!=bytes)return delay("Library original changed.")
            // A signed retained native journal owns its exact source crops.
            // Never reopen the original merely to continue a numerical slice.
            val exactRemote=pin.account==account&&pin.account!=null&&pin.path!=null&&pin.remoteId!=null&&!pin.checksum.isNullOrBlank()
            val exactLocal=pin.account==null&&pin.sha256?.matches(Regex("[a-f0-9]{64}"))==true
            if(exactRemote||exactLocal){
                when(resume(pin,::current)){
                    E08RawDisposition.COMPLETE->{current();clear(item.imageId);return progress(true,"Retained the next visual encoder checkpoint.")}
                    E08RawDisposition.CONTINUE->{current();return E08LearningSlice(order,id,false,false,true,"Continuing from the authenticated visual learning pages…")}
                    E08RawDisposition.EXCLUDED->{clear(item.imageId);return progress(false,"Source reserved or technically unsupported.")}
                    null->Unit
                }
            }
            val staged=try{stageAiImageSource(item.imageId,pin.uri,record.filename,bytes,exactReview=true,cancellation=signal)}
                catch(failure:Exception){
                    if(signal.isCanceled||Thread.currentThread().isInterrupted||failure is android.database.sqlite.SQLiteException)throw failure
                    return delay("Exact Library original temporarily unavailable.")
                }
            val file=staged.file?:return delay("Waiting for the exact Library original.")
            try{
                current()
                val sha=staged.sha256?.takeIf{it.matches(Regex("[a-f0-9]{64}"))}
                    ?:return delay("Verified original digest unavailable.")
                if(file.length()!=bytes||pin.sha256!=null&&pin.sha256!=sha)return delay("The exact original changed.")
                return when(acquire(E08RawOriginal(file,sha,bytes),::current)){
                    E08RawDisposition.COMPLETE->{current();clear(item.imageId);progress(true,"Retained the next visual encoder checkpoint.")}
                    E08RawDisposition.CONTINUE->{current();E08LearningSlice(order,id,false,false,true,"Learning visual features from this exact original…")}
                    E08RawDisposition.EXCLUDED->{clear(item.imageId);progress(false,"Source reserved or technically unsupported.")}
                }
            }finally{file.delete()}
        }
        fun targeted(image:Int):E08LearningSlice{
            val pin=nexusRatingSource(image)
            if(pin==null){clear(image);return E08LearningSlice(order,id,false,false,false,"Former source no longer available.",deferredProgress=true)}
            return process(AutomationImageCandidate(image,order,pin),true)
        }
        // A current partial source takes precedence over every new source,
        // including a retry or a source-change event selected after the pass.
        activeImage?.let{return targeted(it)}
        val batch=resolutionStore.automationImageBatch(true,afterOrder,afterId,16)
        for(item in batch){
            signal.throwIfCanceled()
            val key=CoreE08DeferredLearning.key(item.imageId,item.original)
            if(agenda.contains(item.imageId,key)){order=item.importedOrder;id=item.imageId;continue}
            if(!eligible(item.original)||known(item.imageId,item.original)){
                clear(item.imageId);order=item.importedOrder;id=item.imageId;continue
            }
            // Process one exact original or advance one durable deferral.
            return process(item,false)
        }
        if(batch.isNotEmpty())return E08LearningSlice(order,id,false,false,false,"Reused or deferred prior exact originals.")
        val changed=CoreOwnerArtworkEvidence.nextSourceChange(database.readableDatabase,afterSourceChange)
        if(changed!=null){
            val pin=nexusRatingSource(changed.imageId)
            if(pin!=null&&agenda.contains(changed.imageId,CoreE08DeferredLearning.key(changed.imageId,pin)))
                return E08LearningSlice(order,id,false,false,false,"Changed original already has a verified retry.",deferredProgress=true,sourceChangeSequence=changed.sequence)
            val result=targeted(changed.imageId)
            return if(result.deferredProgress)result.copy(sourceChangeSequence=changed.sequence)else result
        }
        agenda.due(System.currentTimeMillis())?.let{return targeted(it)}
        val retryAt=agenda.earliest()
        return if(retryAt!=null)E08LearningSlice(order,id,false,false,false,
            "Current pass reached its end; deferred originals remain pending.",nextRetryAt=retryAt)
        else E08LearningSlice(order,id,true,false,false,"Current Library visual encoder pass completed.")
    }

    /** Hold both the approval and the catalogue writer fences until the tag
     * is persisted. Keep receipt-bound decisions out of legacy row-ID-only
     * model feedback; nothing here updates canonical Knowledge. */
    internal fun correctOwnerReviewTag(ticket: OwnerReviewTicket, tag: String, include: Boolean,
                                       subjectIndex: Int?): Boolean {
        ensureInitialized()
        var wakeFiling = false
        val changed = automationRuns.inspect {
            database.writableDatabase.transaction(exclusive = false) {
                val source=currentOwnerReviewSource(this,ticket) ?: return@transaction false
                val selected=selectedArtworkRatingEdition() as? CoreOwnerArtworkAnalysis.Selection.Selected
                val revision=ReviewProcessing.revision(ticket.imageId,source)
                val port=ownerArtworkAnalysis
                if(selected!=null&&revision!=null&&port?.usesNativeRecognition(selected.ref)==true&&tag.startsWith("RT")){
                    if(subjectIndex!=null)return@transaction false
                    val name=port?.reviewedRating(selected.ref,tag)?:return@transaction false
                    if(currentOwnerReviewSource(this,ticket)!=source)return@transaction false
                    CoreOwnerArtworkEvidence.correctNativeRating(this,ticket.imageId,source.sha256?:return@transaction false,tag,name,include)
                    CoreOwnerArtworkEvidence.teachConcept(this,ticket.imageId,revision,selected.ref,tag,include,"content_rating",null)
                }else{
                    // Native Review never authorizes a legacy taxonomy path.
                    if(selected==null||revision==null||port?.usesNativeRecognition(selected.ref)!=true)return@transaction false
                    val retained=CoreOwnerArtworkEvidence.retainedLearning(this,selected.ref,ticket.imageId,revision)
                        ?:return@transaction false
                    if(analysisReviewKey(revision,selected.ref,retained.proof)!=ticket.analysisKey)return@transaction false
                    val field=port.reviewedField(selected.ref,tag)?:return@transaction false
                    if(currentOwnerReviewSource(this,ticket)!=source)return@transaction false
                    if(!CoreOwnerArtworkEvidence.correctNativeField(this,selected.ref,ticket.imageId,revision,
                            retained,field,include,subjectIndex))return@transaction false
                    val review=pendingOwnerReview(ticket)?:return@transaction false
                    val prior=JSONObject(review["correction"] as? Map<*,*>?:emptyMap<Any,Any>())
                    // Prevent unrelated automatic reanalysis from dropping
                    // a pending, explicitly selected field correction.
                    prior.put("native_field_decisions",true)
                    check(update("review_items",ContentValues().apply{
                        put("correction_json",prior.toString());put("last_updated_ms",System.currentTimeMillis())
                    },"review_id=? AND status='pending'",arrayOf(ticket.id.toString()))==1)
                }
                // Keep the new public deferred filing action: the last
                // required correction can unblock an exact retained decision.
                if (readyOwnerRoute(ticket.imageId) != null) {
                    resolutionStore.markAutomationState(ticket.imageId, "pending", false, false, true)
                    wakeFiling = true
                }
                true
            }
        }
        if (changed && wakeFiling) wakeReviewedFiling()
        if(changed)ownerArtworkRecognitionKnowledgeChanged()
        return changed
    }

    /** Never reopen the provider URI by itself. Only the exact bytes matching
     * the pending signed Analysis receipt may reach a Review renderer. */
    internal fun ownerReviewSubjectFrame(ticket:OwnerReviewTicket,index:Int,signal:android.os.CancellationSignal):IntArray?{
        ensureInitialized()
        val db=database.readableDatabase
        val source=currentOwnerReviewSource(db,ticket)?:return null
        val approval=selectedArtworkRatingEdition() as? CoreOwnerArtworkAnalysis.Selection.Selected?:return null
        val revision=ReviewProcessing.revision(ticket.imageId,source)?:return null
        val retained=CoreOwnerArtworkEvidence.retainedLearning(db,approval.ref,ticket.imageId,revision)?:return null
        if(analysisReviewKey(revision,approval.ref,retained.proof)!=ticket.analysisKey)return null
        fun current(){
            signal.throwIfCanceled()
            check(currentOwnerReviewSource(db,ticket)==source&&selectedArtworkRatingEdition()==approval){"Exact Review subject changed"}
        }
        current()
        return ownerArtworkAnalysis?.reviewSubjectFrame(approval.ref,retained,index,signal,::current)?.also{current()}
    }

    internal fun stageOwnerReviewOriginal(ticket: OwnerReviewTicket): File? {
        ensureInitialized()
        fun selected() = automationRuns.inspect {
            val review=resolutionStore.getReviewItem(ticket.id)
            if(review?.get("review_type")==CoreE08Junk.REVIEW&&review["status"]=="pending"&&
                (review["image_id"] as? Number)?.toInt()==ticket.imageId)
                nativeJunkReviewBinding(database.readableDatabase,review,ticket.analysisKey)?.first
            else currentOwnerReviewSource(database.readableDatabase, ticket)
        }
        val pin = selected() ?: return null
        val length = pin.bytes?.takeIf { it > 0 } ?: return null
        val record = repository.getImageRecordsByIds(listOf(ticket.imageId)).singleOrNull() ?: return null
        if (record.uri != pin.uri || selected() != pin) return null
        val stage = stageAiImageSource(ticket.imageId, pin.uri, record.filename, length, exactReview = true)
        val file = stage.file ?: return null
        var keep = false
        try {
            keep = !Thread.currentThread().isInterrupted && stage.sha256 == pin.sha256 &&
                file.length() == length && selected() == pin
            return if (keep) file else null
        } finally {
            if (!keep) file.delete()
        }
    }

    /** Re-run just this still-pending revision under the current approved
     * signed edition. No fallback, move, or library pass is started. */
    internal fun retryOwnerAnalysisReview(ticket: OwnerReviewTicket): String {
        ensureInitialized()
        autonomousImageGate.lockInterruptibly()
        try {
            val current = pendingOwnerReview(ticket)
                ?: return "Review changed. Open the latest notice before retrying."
            val data = current["payload"] as? Map<*, *>
            val source = nexusRatingSource(ticket.imageId)
            val revision = ReviewProcessing.revision(ticket.imageId, source)
            if (source == null || revision == null || revision != data?.get("processing_revision") ||
                nexusArtworkCatalogStore().hasSourceConflict(ticket.imageId))
                return "This original changed or left its scope. The historical notice was not used."
            val ref = (selectedArtworkRatingEdition() as? CoreOwnerArtworkAnalysis.Selection.Selected)?.ref
                ?: return "Restore or approve an exact Analysis edition before retrying."
            if (automationRuns.inspect { currentOwnerReviewSource(database.readableDatabase, ticket) } != null)
                return "This Review already uses the current approved Analysis. Open the exact original to continue."
            val result = runOwnerArtworkAnalysis(ticket.imageId, source, null, null, ref, retryReview = ticket)
            return if (result["ok"] == true) "Analysis refreshed for this original. No file was moved."
                else result["message"]?.toString() ?: "The original was retained; analysis could not be refreshed."
        } finally {
            autonomousImageGate.unlock()
        }
    }

    private fun wakeReviewedFiling() {
        runCatching { com.ailm.android.workers.LibraryAutomationWorker.requestLibraryDiscovery(appContext) }
            .onFailure { Log.w("AsterionAutomation", "Filing waits for the next discovery.", it) }
    }

    private data class ExactOwnerDecision(
        val source: NexusRatingSource, val approval: CoreOwnerArtworkAnalysis.Selection.Selected,
        val workflow: Map<String, Any>, val deferred: ReviewedArtworkRoute.Decision?,
    )

    /** Direct canonical correction over the exact retained E08 subject
     * partition. No duplicate legacy Character/sheet index is needed. */
    private fun applySignedOwnerIdentity(db:SQLiteDatabase,ticket:OwnerReviewTicket,source:NexusRatingSource,
        ref:CoreOwnerArtworkAnalysis.Ref,correction:Map<String,Any>):Map<String,Any>?{
        val port=ownerArtworkAnalysis?:return null
        val revision=ReviewProcessing.revision(ticket.imageId,source)?:return null
        val retained=CoreOwnerArtworkEvidence.retainedLearning(db,ref,ticket.imageId,revision)?:return null
        val body=JSONObject(retained.evidence)
        if(body.optJSONObject("original")?.optString("sha256")!=source.sha256||
            analysisReviewKey(revision,ref,retained.proof)!=ticket.analysisKey)return null
        val slots=body.optJSONArray("nativeSubjectSlots")?.takeIf{it.length()>0}?:return null
        val slotRows=(0 until slots.length()).map(slots::getJSONObject)
        if(slotRows.indices.any{slotRows[it].optInt("subjectIndex",-1)!=it||slotRows[it].optString("group").isBlank()})return null
        val existing=db.rawQuery("SELECT subject_index,prominence,observations_json FROM fusion_image_subjects WHERE image_id=? ORDER BY subject_index",arrayOf(ticket.imageId.toString())).use{rows->
            buildList{while(rows.moveToNext()){
                val index=rows.getInt(0);val prominence=rows.getDouble(1);val obs=JSONObject(rows.getString(2))
                add(Triple(index,prominence,obs.keys().asSequence().mapNotNull{key->obs.optDouble(key,Double.NaN).takeIf{it.isFinite()}?.let{key to it}}.toMap()))
            }}
        }
        if(existing.map{it.first}!=slotRows.indices.toList()||existing.any{(index,prominence,_)->
            prominence!=slotRows[index].optDouble("prominence",Double.NaN)||prominence !in 0.0..1.0})return null
        if(correction["original_character"]==true){
            if(slotRows.size!=1||(correction["subject_index"] as? Number)?.toInt()?.let{it!=0}==true||
                currentOwnerReviewSource(db,ticket)!=source)return null
            CoreOwnerArtworkEvidence.withdrawOriginalIdentityLearning(db,source.sha256!!,slotRows[0].getString("group"),retained.proof)
            resolutionStore.markOriginalSubject(ticket.imageId,0)
            NexusCharacterNeeds.recordOriginalCorrection(db,ticket.imageId,source.sha256!!,revision,retained.proof)
            db.delete("fusion_native_series_membership","image_id=? AND source_sha=?",arrayOf(ticket.imageId.toString(),source.sha256!!))
            return mapOf("accepted" to true,"manual_correction" to true,"all_subjects_resolved" to true,"queued_for_review" to false,
                "original_character" to true,"resolved_characters" to emptyList<Map<String,Any>>())
        }
        val requested=when(val value=correction["characters"]){
            is List<*>->value.mapNotNull{it?.toString()?.trim()?.takeIf(String::isNotBlank)}
            else->listOfNotNull((correction["character_id"]?:correction["character_name"])?.toString()?.trim()?.takeIf(String::isNotBlank))
        }
        val explicit=(correction["subject_index"] as? Number)?.toInt()
        val indices=when{
            requested.size==1&&explicit!=null&&explicit in slotRows.indices->listOf(explicit)
            requested.size==1&&slotRows.size==1->listOf(0)
            explicit==null&&requested.size==slotRows.size->slotRows.indices.toList()
            else->return null
        }
        val identities=port.reviewedIdentities(ref,requested)?.takeIf{it.size==indices.size}?:return null
        if(currentOwnerReviewSource(db,ticket)!=source)return null
        fun row(index:Int,id:CoreOwnerArtworkAnalysis.CanonicalIdentity):Map<String,Any> = mapOf(
            "subject_index" to index,"prominence" to existing[index].second,
            "character_id" to id.id,"canonical_name" to id.name,"series_code" to id.seriesCode,"series_name" to id.seriesName)
        val corrections=indices.zip(identities).map{(index,id)->
            SubjectResolutionRecord(index,existing[index].second,existing[index].third,listOf(row(index,id)),id.id,1.0,"corrected")
        }
        if(!resolutionStore.correctSubjectIdentities(ticket.imageId,corrections))return null
        for((index,id) in indices.zip(identities)){
            CoreOwnerArtworkEvidence.putSeriesMembership(db,ticket.imageId,revision,source.sha256!!,index,id,retained.proof,true)
            CoreOwnerArtworkEvidence.teachExactNativeIdentity(db,ref,ticket.imageId,revision,retained,index,id.id)
            CoreOwnerArtworkEvidence.correctPriorIdentityVerdict(db,ref,source.sha256!!,slotRows[index].getString("group"),id.id,true,retained.proof,slotRows.size==1)
        }
        val resolved=resolutionStore.currentResolvedSubjectIdentities(ticket.imageId)
        val all=resolved.keys==slotRows.indices.toSet()
        val full=if(all)port.reviewedIdentities(ref,slotRows.indices.map{resolved.getValue(it)}) else null
        val complete=full!=null&&full.map{it.id}==slotRows.indices.map{resolved.getValue(it)}
        return mapOf("accepted" to true,"manual_correction" to true,"all_subjects_resolved" to complete,
            "queued_for_review" to !complete,
            "explicit_group_corrections" to indices.zip(identities).map{(index,id)->mapOf("group" to slotRows[index].getString("group"),"identity" to id.id)},
            "resolved_characters" to if(complete)full!!.mapIndexed{index,id->row(index,id)}
            else indices.zip(identities).map{(index,id)->row(index,id)})
    }

    /** Canonical correction and stored route decision share a single source
     * fence. No network request or worker wake is made inside this transaction. */
    /** Reject one actual proposed identity for one exact retained group.
     * This is not a declaration that all other identities are absent, or
     * that the character is original. Other subjects remain untouched. */
    internal fun rejectOwnerReviewIdentity(ticket:OwnerReviewTicket,index:Int,identity:String):Boolean{
        ensureInitialized()
        val accepted=automationRuns.inspect{
            database.writableDatabase.transaction(exclusive=false){
                val source=currentOwnerReviewSource(this,ticket)?:return@transaction false
                val approval=selectedArtworkRatingEdition() as? CoreOwnerArtworkAnalysis.Selection.Selected?:return@transaction false
                val revision=ReviewProcessing.revision(ticket.imageId,source)?:return@transaction false
                val retained=CoreOwnerArtworkEvidence.retainedLearning(this,approval.ref,ticket.imageId,revision)?:return@transaction false
                if(analysisReviewKey(revision,approval.ref,retained.proof)!=ticket.analysisKey)return@transaction false
                val body=JSONObject(retained.evidence)
                val slot=body.optJSONArray("nativeSubjectSlots")?.optJSONObject(index)?:return@transaction false
                val subject=body.optJSONArray("subjects")?.optJSONObject(index)?:return@transaction false
                if(slot.optInt("subjectIndex",-1)!=index||slot.optString("group")!=subject.optString("subject"))return@transaction false
                val actual=subject.optJSONArray("members")?:return@transaction false
                val proposed=(0 until actual.length()).any{i->
                    val member=actual.getJSONObject(i);val rank=member.optJSONObject("rankSummary")
                    listOfNotNull(rank?.optJSONObject("best"),rank?.optJSONObject("runner"),member.optJSONObject("alternateViewReview"))
                        .any{it.optString("identity")==identity}
                }
                if(!proposed||ownerArtworkAnalysis?.reviewedIdentities(approval.ref,listOf(identity))?.singleOrNull()?.id!=identity||
                    currentOwnerReviewSource(this,ticket)!=source)return@transaction false
                CoreOwnerArtworkEvidence.teachExactNativeIdentity(this,approval.ref,ticket.imageId,revision,retained,index,identity,false)
                CoreOwnerArtworkEvidence.correctPriorIdentityVerdict(this,approval.ref,source.sha256!!,slot.getString("group"),identity,false,retained.proof,body.getJSONArray("nativeSubjectSlots").length()==1)
                // Clear only the actually rejected current identity.
                val changed=update("fusion_image_subjects",ContentValues().apply{
                    putNull("resolved_character_id");put("resolution_confidence",0.0);put("status","unresolved")
                    put("updated_at_ms",System.currentTimeMillis())
                },"image_id=? AND subject_index=? AND resolved_character_id=?",
                    arrayOf(ticket.imageId.toString(),index.toString(),identity))
                if(changed>0)delete("fusion_native_series_membership","image_id=? AND source_sha=? AND subject_index=? AND character_id=?",
                    arrayOf(ticket.imageId.toString(),source.sha256!!,index.toString(),identity))
                val row=pendingOwnerReview(ticket)?:return@transaction false
                val prior=JSONObject(row["correction"] as? Map<*,*>?:emptyMap<Any,Any>())
                val rejected=prior.optJSONObject("rejected_native_identities")?:JSONObject()
                val group=slot.getString("group")
                val ids=rejected.optJSONArray(group)?:JSONArray()
                if((0 until ids.length()).none{ids.getString(it)==identity})ids.put(identity)
                rejected.put(group,ids);prior.put("rejected_native_identities",rejected)
                if(changed>0)prior.remove("reviewed_route")
                check(update("review_items",ContentValues().apply{
                    put("correction_json",prior.toString());put("last_updated_ms",System.currentTimeMillis())
                },"review_id=? AND status='pending'",arrayOf(ticket.id.toString()))==1)
                true
            }
        }
        if(accepted)ownerArtworkRecognitionKnowledgeChanged()
        return accepted
    }

    private fun applyExactOwnerIdentity(ticket: OwnerReviewTicket, correction: Map<String, Any>): ExactOwnerDecision? =
        automationRuns.inspect {
            database.writableDatabase.transaction(exclusive = false) {
                val source = currentOwnerReviewSource(this, ticket) ?: return@transaction null
                val approval = selectedArtworkRatingEdition() as? CoreOwnerArtworkAnalysis.Selection.Selected
                    ?: return@transaction null
                val row = pendingOwnerReview(ticket) ?: return@transaction null
                if(ownerArtworkAnalysis?.usesNativeRecognition(approval.ref)!=true)return@transaction null
                val workflow=applySignedOwnerIdentity(this,ticket,source,approval.ref,correction)?:return@transaction null
                if(workflow["accepted"] != true)return@transaction null
                val decision=ReviewedArtworkRoute.approved(ticket.analysisKey,workflow,
                    resolutionStore.currentResolvedSubjectIdentities(ticket.imageId))
                val prior = JSONObject(row["correction"] as? Map<*, *> ?: emptyMap<Any, Any>())
                prior.remove("reviewed_route")
                // An owner can reverse a previous explicit rejection. The
                // new positive decision retracts only that same group/ID
                // rejection; other rejected alternatives remain history.
                prior.optJSONObject("rejected_native_identities")?.let{rejected->
                    (workflow["explicit_group_corrections"] as? List<*>)?.forEach{raw->
                        val correction=raw as? Map<*,*>?:return@forEach
                        val group=correction["group"] as? String?:return@forEach
                        val identity=correction["identity"] as? String?:return@forEach
                        val old=rejected.optJSONArray(group)?:return@forEach
                        val remaining=JSONArray((0 until old.length()).map(old::getString).filter{it!=identity})
                        if(remaining.length()==0)rejected.remove(group)else rejected.put(group,remaining)
                    }
                    if(rejected.length()==0)prior.remove("rejected_native_identities")
                }
                if (decision != null) prior.put("reviewed_route", decision.encode())
                check(update("review_items", ContentValues().apply {
                    put("correction_json", prior.toString())
                    put("last_updated_ms", System.currentTimeMillis())
                }, "review_id=? AND status='pending'", arrayOf(ticket.id.toString())) == 1)
                ExactOwnerDecision(source, approval, workflow, decision)
            }
        }

    /** Native Core fingerprints provide bounded incremental visual candidates;
     * perceptual similarity is never a deletion decision. Exact full pixel
     * reconstruction runs in the host and retains distinct variations. */
    fun runVisualDuplicateCandidates(context:Context,accounts:Set<String>,keepGoing:()->Boolean,
        publisherPeers:((NexusRatingSource,Long,Int)->List<Long>)?=null,
        compare:(NexusRatingSource,NexusRatingSource,()->Boolean)->Boolean):LibraryDuplicateSlice{
        ensureInitialized()
        if(accounts.isEmpty()||!keepGoing())return LibraryDuplicateSlice(false)
        val db=database.writableDatabase
        db.execSQL("CREATE TABLE IF NOT EXISTS core_visual_cleanup_cursor(image INTEGER PRIMARY KEY,sha TEXT NOT NULL,after_peer INTEGER NOT NULL DEFAULT 0,retry_at INTEGER NOT NULL DEFAULT 0)")
        val columns=db.rawQuery("PRAGMA table_info(core_visual_cleanup_cursor)",null).use{q->
            buildSet{while(q.moveToNext())add(q.getString(1))}}
        if("publisher_after" !in columns)db.execSQL("ALTER TABLE core_visual_cleanup_cursor ADD COLUMN publisher_after INTEGER NOT NULL DEFAULT 0")
        if("publisher_complete" !in columns)db.execSQL("ALTER TABLE core_visual_cleanup_cursor ADD COLUMN publisher_complete INTEGER NOT NULL DEFAULT 0")
        val agenda=CoreVisualDuplicateAgenda(db)
        // Actual native/owner identity changes can corroborate an already
        // proved crop. Revisit only that original's indexed candidates.
        for(op in listOf("INSERT","UPDATE")){
            val changed=if(op=="UPDATE")" AND (OLD.status IS NOT NEW.status OR OLD.resolved_character_id IS NOT NEW.resolved_character_id)" else ""
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS core_visual_subject_${op.lowercase()} AFTER $op ON fusion_image_subjects
                WHEN NEW.status IN ('resolved','corrected')$changed BEGIN
                INSERT OR REPLACE INTO core_visual_cleanup_cursor(image,sha)
                    SELECT NEW.image_id,sha256 FROM fusion_image_fingerprints WHERE image_id=NEW.image_id;
                END""")
        }
        db.execSQL("CREATE TABLE IF NOT EXISTS core_visual_cleanup_seed(slot INTEGER PRIMARY KEY CHECK(slot=1),after_image INTEGER NOT NULL,complete INTEGER NOT NULL)")
        db.execSQL("INSERT OR IGNORE INTO core_visual_cleanup_seed VALUES(1,0,0)")
        for(op in listOf("INSERT","UPDATE")){
            val changed=if(op=="UPDATE")" WHEN OLD.sha256<>NEW.sha256 OR OLD.perceptual_hash<>NEW.perceptual_hash OR OLD.source_modified_ms IS NOT NEW.source_modified_ms" else ""
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS core_visual_cleanup_${op.lowercase()} AFTER $op ON fusion_image_fingerprints$changed
                BEGIN INSERT OR REPLACE INTO core_visual_cleanup_cursor(image,sha) VALUES(NEW.image_id,NEW.sha256); END""")
        }
        // 128-bit difference/average hash bands locate candidates across
        // actual source resolutions. Each indexed band is merely a hint.
        for(band in 0 until 8)db.execSQL("CREATE INDEX IF NOT EXISTS core_visual_cleanup_band_$band ON fusion_image_fingerprints(substr(perceptual_hash,${band*4+1},4),image_id)")
        val seed=db.rawQuery("SELECT after_image,complete FROM core_visual_cleanup_seed WHERE slot=1",null).use{q->
            check(q.moveToFirst());q.getInt(0) to (q.getInt(1)!=0)}
        if(!seed.second){
            val rows=db.rawQuery("SELECT image_id,sha256 FROM fusion_image_fingerprints WHERE image_id>? ORDER BY image_id LIMIT 256",
                arrayOf(seed.first.toString())).use{q->buildList{while(q.moveToNext())add(q.getInt(0) to q.getString(1))}}
            db.transaction(exclusive=false){
                for((id,sha)in rows)execSQL("INSERT OR IGNORE INTO core_visual_cleanup_cursor(image,sha) VALUES(?,?)",arrayOf(id,sha))
                execSQL("UPDATE core_visual_cleanup_seed SET after_image=?,complete=? WHERE slot=1",arrayOf(rows.lastOrNull()?.first?:seed.first,if(rows.size<256)1 else 0))
            }
        }
        val now=System.currentTimeMillis()
        data class Work(val image:Int,val sha:String,val after:Int,val publicationAfter:Long,val publicationComplete:Boolean)
        val work=db.rawQuery("SELECT image,sha,after_peer,publisher_after,publisher_complete FROM core_visual_cleanup_cursor WHERE retry_at<=? ORDER BY retry_at,image LIMIT 1",
            arrayOf(now.toString())).use{q->if(q.moveToFirst())Work(q.getInt(0),q.getString(1),q.getInt(2),q.getLong(3),q.getInt(4)!=0)else null}
        fun duePair():LibraryDuplicateSlice? {
            val pair=agenda.due(now)?:return null
            val left=readNexusRatingSource(db,pair.image);val right=readNexusRatingSource(db,pair.peer)
            if(left==null||right==null||left.sha256!=pair.sha||right.sha256!=pair.peerSha||
                left.account==null||right.account!=left.account||left.remoteId==right.remoteId){
                agenda.clear(pair);agenda.turn(false);return LibraryDuplicateSlice(true)
            }
            fun current()=keepGoing()&&left.account in accounts&&readNexusRatingSource(db,pair.image)==left&&
                readNexusRatingSource(db,pair.peer)==right&&!nexusArtworkCatalogStore().hasSourceConflict(pair.image)&&
                !nexusArtworkCatalogStore().hasSourceConflict(pair.peer)
            val done=if(current())try{compare(left,right,::current)}catch(_:Exception){false}else false
            if(!keepGoing())return LibraryDuplicateSlice(false)
            if(done)agenda.clear(pair)else agenda.defer(pair.image,pair.sha,pair.peer,pair.peerSha,now)
            agenda.turn(false)
            return LibraryDuplicateSlice(true)
        }
        if(work==null||agenda.preferRetry())duePair()?.let{return it}
        if(work==null){
            val later=db.rawQuery("SELECT MIN(retry_at) FROM core_visual_cleanup_cursor",null)
                .use{if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null}
            return LibraryDuplicateSlice(!seed.second,listOfNotNull(later,agenda.earliest()).filter{it>0L}.minOrNull()?:0L)
        }
        agenda.turn(true)
        val (id,sha,after,publicationAfter,publicationComplete)=work
        fun advance(peer:Int,done:Boolean=false,retry:Long=0L){
            if(done)db.execSQL("DELETE FROM core_visual_cleanup_cursor WHERE image=? AND sha=? AND after_peer=?",arrayOf(id,sha,after))
            else db.execSQL("UPDATE core_visual_cleanup_cursor SET after_peer=?,retry_at=? WHERE image=? AND sha=? AND after_peer=?",
                arrayOf(peer,retry,id,sha,after))
        }
        val source=readNexusRatingSource(db,id)
        if(source==null||source.sha256!=sha||source.account==null){advance(after,done=true);return LibraryDuplicateSlice(true)}
        if(source.account !in accounts){advance(after,retry=now+15*60_000L);return LibraryDuplicateSlice(true)}
        // Same independently published member is an additional retrieval
        // hint. This path can find an exact rotation or crop whose normal
        // pHash bands no longer match. Compare complete original pixels
        // exactly; the publication link itself does not authorize removal.
        if(publisherPeers!=null&&!publicationComplete){
            val candidates=publisherPeers(source,publicationAfter,64)
            fun next(remote:Long,complete:Boolean=false){
                db.execSQL("UPDATE core_visual_cleanup_cursor SET publisher_after=?,publisher_complete=? WHERE image=? AND sha=? AND publisher_after=?",
                    arrayOf(remote,if(complete)1 else 0,id,sha,publicationAfter))
            }
            for(remote in candidates){
                if(!keepGoing())return LibraryDuplicateSlice(false)
                val peer=db.rawQuery("""SELECT b.image_id FROM nexus_artwork_catalog_bindings b JOIN images i ON i.image_id=b.image_id
                    WHERE b.account=? AND b.remote_id=? AND i.active=1 AND b.image_id<>? ORDER BY b.image_id LIMIT 1""",
                    arrayOf(source.account,remote.toString(),id.toString())).use{if(it.moveToFirst())it.getInt(0)else null}?:continue
                val other=readNexusRatingSource(db,peer)?:continue
                val peerSha=other.sha256?:continue
                if(other.account!=source.account||other.remoteId==source.remoteId||peerSha==sha||agenda.contains(id,sha,peer,peerSha))continue
                fun current()=keepGoing()&&readNexusRatingSource(db,id)==source&&readNexusRatingSource(db,peer)==other&&
                    !nexusArtworkCatalogStore().hasSourceConflict(id)&&!nexusArtworkCatalogStore().hasSourceConflict(peer)
                val done=if(current())try{compare(source,other,::current)}catch(_:Exception){false}else false
                if(!keepGoing())return LibraryDuplicateSlice(false)
                if(!done)agenda.defer(id,sha,peer,peerSha,now)
                next(remote)
                return LibraryDuplicateSlice(true)
            }
            next(candidates.lastOrNull()?:publicationAfter,candidates.size<64)
            if(candidates.size>=64)return LibraryDuplicateSlice(true)
        }
        val hash=db.rawQuery("SELECT perceptual_hash FROM fusion_image_fingerprints WHERE image_id=? AND sha256=?",arrayOf(id.toString(),sha)).use{q->
            if(q.moveToFirst())q.getString(0)else ""}
        val name=db.rawQuery("SELECT filename FROM images WHERE image_id=?",arrayOf(id.toString())).use{q->if(q.moveToFirst())q.getString(0)else ""}
        if(!hash.matches(Regex("[0-9a-f]{32}"))){advance(after,done=true);return LibraryDuplicateSlice(true)}
        val bandQueries=(0 until 8).map{band->"SELECT image_id FROM fusion_image_fingerprints WHERE substr(perceptual_hash,${band*4+1},4)=? AND image_id>?"}
        val args=(0 until 8).flatMap{band->listOf(hash.substring(band*4,band*4+4),after.toString())}.toMutableList()
        // Name is an additional candidate hint, never a successful proof.
        val candidateSql=bandQueries.joinToString(" UNION ")+" UNION SELECT image_id FROM images WHERE filename=? AND image_id>?"
        args+=listOf(name,after.toString(),id.toString(),sha)
        val peers=db.rawQuery("""SELECT f.image_id,f.perceptual_hash,i.filename FROM ($candidateSql) k
            JOIN fusion_image_fingerprints f ON f.image_id=k.image_id JOIN images i ON i.image_id=f.image_id
            WHERE i.active=1 AND f.image_id<>? AND f.sha256<>? AND (${FusionArtworkOrder.currentFingerprint}) AND (${NexusArtworkCatalogStore.ELIGIBLE_SCOPE})
            ORDER BY f.image_id LIMIT 64""",args.toTypedArray()).use{q->
                buildList{while(q.moveToNext())add(Triple(q.getInt(0),q.getString(1),q.getString(2)))}}
        var edge=after
        for((peer,signature,filename)in peers){
            if(!keepGoing())return LibraryDuplicateSlice(false)
            edge=peer
            val other=readNexusRatingSource(db,peer)?:continue
            if(other.account!=source.account||other.sha256==null||other.remoteId==source.remoteId)continue
            val otherSha=checkNotNull(other.sha256)
            if(agenda.contains(id,sha,peer,otherSha))continue
            if(filename!=name&&ImageFingerprinting.perceptualHashDistance(hash,signature)>12)continue
            fun current()=keepGoing()&&readNexusRatingSource(db,id)==source&&readNexusRatingSource(db,peer)==other&&
                !nexusArtworkCatalogStore().hasSourceConflict(id)&&!nexusArtworkCatalogStore().hasSourceConflict(peer)
            if(!current()){
                if(!keepGoing())return LibraryDuplicateSlice(false)
                continue
            }
            // One comparison per slice; the exact candidate keyset resumes
            // rather than permanently capping the eligible population.
            val done=try{compare(source,other,::current)}catch(_:Exception){false}
            if(!keepGoing())return LibraryDuplicateSlice(false)
            if(!done)agenda.defer(id,sha,peer,otherSha,now)
            // A failed or not-yet-corroborated pair has its own durable
            // retry. It cannot prevent every later peer being considered.
            advance(edge)
            return LibraryDuplicateSlice(true)
        }
        if(!keepGoing())return LibraryDuplicateSlice(false)
        advance(edge,done=peers.size<64)
        return LibraryDuplicateSlice(true)
    }

    /** Separate Junk-only scene evaluation when canonical Recognition is
     * switched off. Reuse the actual selected E08 and exact original
     * fingerprint acquisition, but never invoke its recognition projection,
     * population learning, organization, or completion receipt. */
    fun runJunkOnlyArtwork(context:Context,accounts:Set<String>,keepGoing:()->Boolean):LibraryDuplicateSlice{
        ensureInitialized()
        fun enabled()=keepGoing()&&NexusAutomationPolicy.enabled(context,NexusAutomationPolicy.Feature.JUNK)&&
            !NexusAutomationPolicy.enabled(context,NexusAutomationPolicy.Feature.RECOGNITION)&&!Thread.currentThread().isInterrupted
        if(accounts.isEmpty()||!enabled())return LibraryDuplicateSlice(false)
        val port=ownerArtworkAnalysis?:return LibraryDuplicateSlice(false)
        val ref=(selectedArtworkRatingEdition() as? CoreOwnerArtworkAnalysis.Selection.Selected)?.ref?:return LibraryDuplicateSlice(false)
        if(!port.usesNativeRecognition(ref))return LibraryDuplicateSlice(false)
        val db=database.writableDatabase
        CoreE08JunkOnly.ensure(db)
        val roster=port.recognitionRoster(ref)?:return LibraryDuplicateSlice(false,System.currentTimeMillis()+15*60_000L)
        val concepts=CoreOwnerArtworkEvidence.conceptSnapshot(db,ref)
        val reviewDigest=concepts?.reviewDigest.orEmpty()
        val basis=ref.encode()+":"+roster+":"+reviewDigest+":"+accounts.sorted().joinToString(",")
        val seeded=db.transaction(exclusive=false){CoreE08JunkOnly.seed(this,basis)}
        val now=System.currentTimeMillis()
        val work=CoreE08JunkOnly.due(db,now)?:return LibraryDuplicateSlice(seeded,CoreE08JunkOnly.earliest(db)?:0)
        if(!autonomousImageGate.tryLock())return LibraryDuplicateSlice(seeded,now+60_000L)
        var completed=false
        var attempted=false
        try{
            val initial=readNexusRatingSource(db,work.image)
            if(initial==null||initial.account==null){completed=true;attempted=true}
            else if(initial.account !in accounts||initial.bytes==null||initial.bytes<=0L){
                // An unavailable account is not an absent original.
                attempted=true;completed=false
            }else{
                var verified:NexusRatingSource=checkNotNull(initial)
                val initialRevision=ReviewProcessing.revision(work.image,initial)
                if(initialRevision!=null&&CoreE08JunkOnly.checked(db,work.image,initialRevision,basis)){
                    completed=true;attempted=true
                }else if(initial.sha256!=null&&CoreE08Junk.decision(db,work.image,initial)!=null){
                    // Genuine exact owner Keep/Junk supersedes this inference.
                    completed=true;attempted=true
                }else if(enabled()){
                    val signal=android.os.CancellationSignal()
                    val request=OwnerAnalysisCall(ref,null,signal)
                    if(activeOwnerArtworkAnalysis.compareAndSet(null,request)){
                        attempted=true
                        var stage:File?=null
                        val stopped=java.util.concurrent.atomic.AtomicBoolean(false)
                        val watcher=kotlin.concurrent.thread(name="e08-junk-only-stop",isDaemon=true){
                            while(!stopped.get()){
                                if(!enabled()||!ownerArtworkAnalysisCurrent(ref,null)){signal.cancel();break}
                                try{Thread.sleep(150)}catch(_:InterruptedException){break}
                            }
                        }
                        fun current(){
                            signal.throwIfCanceled()
                            if(!enabled()||!ownerArtworkAnalysisCurrent(ref,null)||
                                !verified.matchesRevision(readNexusRatingSource(db,work.image))||
                                nexusArtworkCatalogStore().hasSourceConflict(work.image))throw android.os.OperationCanceledException()
                        }
                        try{
                            current()
                            val maximum=port.verify(ref,signal,::current)
                            val bytes=checkNotNull(initial.bytes)
                            val record=repository.getImageRecordsByIds(listOf(work.image)).singleOrNull()
                            if(bytes in 1..maximum&&record!=null&&record.uri==initial.uri&&record.sizeBytes==bytes){
                                val exact=stageAiImageSource(work.image,initial.uri,record.filename,bytes,exactReview=true,
                                    maximumBytes=maximum,cancellation=signal)
                                stage=exact.file
                                val file=stage
                                if(file!=null){
                                    current()
                                    val mime=android.graphics.BitmapFactory.Options().also{it.inJustDecodeBounds=true;android.graphics.BitmapFactory.decodeFile(file.path,it)}.outMimeType.orEmpty()
                                    if(mime in setOf("image/png","image/jpeg","image/webp")){
                                        val input=when(val before=automationImagePreflight(work.image,initial,file,exact.sha256,null,
                                            trainingOnly=true,trainingSignal=signal){publish->
                                                if(enabled())withOwnerArtworkAnalysis(ref,null){publish()}else null
                                            }){
                                            is AutomationImagePreflight.Ready->before.original
                                            is AutomationImagePreflight.Terminal->null
                                        }
                                        if(input!=null&&input.sha256==exact.sha256&&file.length()==bytes){
                                            verified=input
                                            current()
                                            val sha=checkNotNull(input.sha256)
                                            val revision=checkNotNull(ReviewProcessing.revision(work.image,input))
                                            if(CoreE08JunkOnly.checked(db,work.image,revision,basis)||CoreE08Junk.decision(db,work.image,input)!=null)completed=true
                                            else{
                                                val prior=CoreOwnerArtworkEvidence.retainedLearning(db,ref,work.image,revision)
                                                val reusable=prior?.takeIf{CoreE08Junk.verifiedObservation(it.evidence,input)&&
                                                    JSONObject(it.evidence).optString("recognitionRosterDigest")==roster&&
                                                    JSONObject(it.evidence).optString("recognitionReviewDigest")==reviewDigest}
                                                val output=if(reusable==null)port.analyze(ref,CoreOwnerArtworkAnalysis.Original(file,sha,bytes,mime,
                                                    reviewedConceptSnapshot=concepts),signal,::current)else null
                                                val raw=reusable?.evidence?:output?.nativeRecognition
                                                val receipt=reusable?.proof?:output?.receiptSha
                                                current()
                                                if(raw!=null&&receipt?.matches(Regex("[a-f0-9]{64}"))==true&&
                                                    (output==null||output.edition==ref.edition&&output.sourceSha==sha)&&
                                                    CoreE08Junk.verifiedObservation(raw,input)&&
                                                    JSONObject(raw).optString("recognitionRosterDigest")==roster&&
                                                    JSONObject(raw).optString("recognitionReviewDigest")==reviewDigest){
                                                    val scene=CoreE08Junk.suggest(db,input,ref,raw)
                                                    val text=if(scene==null||scene.kind=="promotion")
                                                        nativeJunkTextSuggestion(work.image,input,file,automationGeneration(),::current)else null
                                                    val suggestion=scene?:text
                                                    val auto=CoreE08Junk.automaticPromotionProof(raw,input,text)
                                                    current()
                                                    if(port.recognitionRoster(ref)==roster&&CoreOwnerArtworkEvidence.conceptSnapshot(db,ref)?.reviewDigest.orEmpty()==reviewDigest){
                                                        completed=withOwnerArtworkAnalysis(ref,null){
                                                            db.transaction(exclusive=false){
                                                                current()
                                                                if(readNexusRatingSource(this,work.image)!=input)return@transaction false
                                                                // Only the exact source marker and independently supported
                                                                // Junk-review projection are written here.
                                                                CoreE08JunkOnly.save(this,work.image,revision,basis,ref,receipt,
                                                                    suggestion?.let{CoreE08JunkOnly.correctionEvidence(raw)})
                                                                if(suggestion==null)
                                                                    execSQL("""UPDATE review_items SET status='auto_resolved',last_updated_ms=?
                                                                        WHERE image_id=? AND review_type=? AND comparison_key=? AND status='pending'
                                                                        AND payload_json LIKE '%"junk_only":true%'""",
                                                                        arrayOf(System.currentTimeMillis(),work.image,CoreE08Junk.REVIEW,revision))
                                                                if(suggestion!=null&&CoreE08Junk.decision(this,work.image,input)==null)
                                                                    resolutionStore.queueReview(work.image,CoreE08Junk.REVIEW,suggestion.reason,
                                                                        mapOf("processing_revision" to revision,"analysis_key" to analysisReviewKey(revision,ref,receipt),
                                                                            "junk_kind" to suggestion.kind,"junk_only" to true)+
                                                                            (auto?.let{mapOf("automatic_cleanup_proof" to it)}?:emptyMap()))
                                                                true
                                                            }
                                                        }==true
                                                    }
                                                }
                                            }
                                        }
                                    }else if(initialRevision!=null&&exact.sha256?.matches(Regex("[a-f0-9]{64}"))==true){
                                        // Verified but unsupported image format is distinct from a native observation.
                                        current()
                                        db.transaction(exclusive=false){CoreE08JunkOnly.save(this,work.image,initialRevision,basis,ref,"unsupported-format",null)}
                                        completed=true
                                    }
                                }
                            }
                        }catch(failure:Exception){
                            if(enabled()&&failure !is android.os.OperationCanceledException)
                                Log.w("CoreJunkOnly","Exact source evaluation deferred",failure)
                        }finally{
                            stopped.set(true);watcher.interrupt();stage?.delete()
                            activeOwnerArtworkAnalysis.compareAndSet(request,null)
                        }
                    }
                }
            }
        }finally{autonomousImageGate.unlock()}
        if(attempted&&enabled())CoreE08JunkOnly.finish(db,work,completed,System.currentTimeMillis())
        val due=CoreE08JunkOnly.earliest(db)
        return LibraryDuplicateSlice(enabled()&&(seeded||due!=null&&due<=System.currentTimeMillis()),due?.takeIf{it>System.currentTimeMillis()}?:0L)
    }

    /** Ordinary automatic cleanup consumes source-bound corroborated promotion
     * evidence without recording an owner acceptance or teaching from its
     * own decision. Prior explicit Junk is also a genuine cleanup decision. */
    fun runAutomaticArtworkJunkDeletion(context:Context,accounts:Set<String>,keepGoing:()->Boolean,
        remove:(NexusRatingSource,String,()->Boolean)->Boolean):LibraryDuplicateSlice{
        ensureInitialized()
        if(accounts.isEmpty()||!keepGoing())return LibraryDuplicateSlice(false)
        val db=database.writableDatabase
        db.execSQL("CREATE TABLE IF NOT EXISTS core_verified_junk_retry(review INTEGER PRIMARY KEY,retry_at INTEGER NOT NULL)")
        val now=System.currentTimeMillis()
        val ids=db.rawQuery("""SELECT r.review_id FROM review_items r LEFT JOIN core_verified_junk_retry q ON q.review=r.review_id
            WHERE (r.review_type=? AND r.status='pending' AND r.payload_json LIKE '%"automatic_cleanup_proof"%'
                OR EXISTS(SELECT 1 FROM fusion_e08_junk_decisions d WHERE d.review_id=r.review_id AND d.junk=1 AND r.status='approved'))
              AND COALESCE(q.retry_at,0)<=? ORDER BY r.review_id LIMIT 8""",arrayOf(CoreE08Junk.REVIEW,now.toString())).use{q->
                buildList{while(q.moveToNext())add(q.getLong(0))}}
        for(reviewId in ids){
            if(!keepGoing())break
            try{
                val item=resolutionStore.getReviewItem(reviewId)?:continue
                val image=(item["image_id"] as? Number)?.toInt()?:continue
                val source=readNexusRatingSource(db,image)?:continue
                val account=source.account?:continue
                if(account !in accounts||source.sha256==null||source.remoteId==null)continue
                val payload=item["payload"] as? Map<*,*>?:continue
                val key=payload["analysis_key"] as? String?:continue
                val explicit=item["status"]=="approved"&&CoreE08Junk.decision(db,image,source)==true
                val witness=if(explicit)java.security.MessageDigest.getInstance("SHA-256")
                    .digest("owner-junk:$reviewId:${source.sha256}".toByteArray()).joinToString(""){"%02x".format(it.toInt()and 255)}
                    else (payload["automatic_cleanup_proof"] as? String)?.takeIf{it.matches(Regex("[0-9a-f]{64}"))}?:continue
                fun current():Boolean{
                    if(!keepGoing()||readNexusRatingSource(db,image)!=source||nexusArtworkCatalogStore().hasSourceConflict(image))return false
                    val live=resolutionStore.getReviewItem(reviewId)?:return false
                    if(explicit)return live["status"]=="approved"&&CoreE08Junk.decision(db,image,source)==true
                    val data=live["payload"] as? Map<*,*>?:return false
                    if(live["status"]!="pending"||data["automatic_cleanup_proof"]!=witness||
                        CoreE08Junk.decision(db,image,source)!=null)return false
                    val binding=nativeJunkReviewBinding(db,live,key)?:return false
                    if(binding.first!=source)return false
                    if(data["junk_only"]==true){
                        val ref=binding.second
                        if(!ownerArtworkAnalysisCurrent(ref,null))return false
                        val port=ownerArtworkAnalysis?:return false
                        val roster=port.recognitionRoster(ref)?:return false
                        val digest=CoreOwnerArtworkEvidence.conceptSnapshot(db,ref)?.reviewDigest.orEmpty()
                        val revision=ReviewProcessing.revision(image,source)?:return false
                        if(!CoreE08JunkOnly.currentProof(db,image,revision,ref,key.substringAfterLast(':'),ref.encode()+":"+roster+":"+digest+":"))
                            return false
                    }
                    return true
                }
                if(current()&&remove(source,witness,::current)){
                    // Never teach from this automatic cleanup. The signed
                    // native observation and explicit owner judgement, if
                    // any, already have their own distinct provenance.
                    db.transaction(exclusive=false){
                        if(!explicit)update("review_items",ContentValues().apply{put("status","auto_resolved");put("last_updated_ms",System.currentTimeMillis())},
                            "review_id=? AND status='pending'",arrayOf(reviewId.toString()))
                        execSQL("INSERT OR REPLACE INTO core_verified_junk_retry VALUES(?,?)",arrayOf(reviewId,Long.MAX_VALUE))
                    }
                }
            }catch(failure:Exception){
                if(!keepGoing()||failure is android.os.OperationCanceledException)throw failure
            }finally{
                // Independent items continue even when one exact source is
                // temporarily pinned or unavailable. A verified completion
                // receipt is never reset into another dispatch.
                db.execSQL("INSERT OR IGNORE INTO core_verified_junk_retry VALUES(?,?)",arrayOf(reviewId,now+15*60_000L))
                db.execSQL("UPDATE core_verified_junk_retry SET retry_at=? WHERE review=? AND retry_at<=?",arrayOf(now+15*60_000L,reviewId,now))
            }
        }
        return LibraryDuplicateSlice(ids.size==8,if(ids.isNotEmpty())now+15*60_000L else 0L)
    }

    @Volatile private var nativeJunkDelete:((android.app.Activity,NexusRatingSource,()->Boolean,(String,String)->Unit,()->Unit)->Unit)?=null
    fun installNativeJunkDelete(action:(android.app.Activity,NexusRatingSource,()->Boolean,(String,String)->Unit,()->Unit)->Unit){
        nativeJunkDelete=action
    }
    /** Delegates only a user-initiated deletion to the existing host dialog.
     * Opening or confirming the dialog is not a successful delete receipt. */
    internal fun requestNativeJunkDeletion(activity:android.app.Activity,ticket:OwnerReviewTicket,changed:()->Unit):Boolean{
        val review=resolutionStore.getReviewItem(ticket.id)?:return false
        if(review["review_type"]!=CoreE08Junk.REVIEW||review["status"]!="pending"||
            (review["image_id"] as? Number)?.toInt()!=ticket.imageId)return false
        val (source,ref)=nativeJunkReviewBinding(database.readableDatabase,review,ticket.analysisKey)?:return false
        if(source.account.isNullOrBlank()||source.path.isNullOrBlank()||source.remoteId==null||
            source.modified==null||source.bytes==null||source.checksum.isNullOrBlank())return false
        val revision=ReviewProcessing.revision(ticket.imageId,source)?:return false
        val retained=retainedJunkEvidence(database.readableDatabase,ref,ticket.imageId,revision,ticket.analysisKey)?:return false
        val delete=nativeJunkDelete?:return false
        delete(activity,source,{
            val live=resolutionStore.getReviewItem(ticket.id)
            live!=null&&(live["image_id"] as? Number)?.toInt()==ticket.imageId&&
                nativeJunkReviewBinding(database.readableDatabase,live,ticket.analysisKey)==(source to ref)
        },{state,id->
            finishNativeJunkDeletion(ticket,source,ref,retained,state,id)
        },changed)
        return true
    }

    /** Receipt completion deliberately uses the pre-confirmed exact evidence:
     * the provider may already have removed the original from the index.
     * A failed or unknown receipt stays pending and never authorizes retry. */
    @Synchronized private fun finishNativeJunkDeletion(ticket:OwnerReviewTicket,source:NexusRatingSource,
            ref:CoreOwnerArtworkAnalysis.Ref,retained:CoreOwnerArtworkAnalysis.RetainedLearning,state:String,id:String){
        if(id.isBlank())return
        val revision=ReviewProcessing.revision(ticket.imageId,source)?:return
        if(analysisReviewKey(revision,ref,retained.proof)!=ticket.analysisKey)return
        val db=database.writableDatabase
        val completed=db.transaction(exclusive=false){
            val review=resolutionStore.getReviewItem(ticket.id)?:return@transaction false
            val payload=review["payload"] as? Map<*,*>?:return@transaction false
            if(review["review_type"]!=CoreE08Junk.REVIEW||review["status"]!="pending"||
                (review["image_id"] as? Number)?.toInt()!=ticket.imageId||
                payload["analysis_key"]!=ticket.analysisKey||payload["processing_revision"]!=revision)
                return@transaction false
            if(state!="DELETED"){
                // Keep the exact item, original, and pending decision. The
                // host cloud journal owns reconciliation, not another delete.
                val body=JSONObject(payload).put("delete_receipt",id).put("delete_state",state)
                update("review_items",ContentValues().apply{
                    put("reason","Junk deletion was not verified. Check the existing cloud operation before choosing again.")
                    put("payload_json",body.toString())
                    put("last_updated_ms",System.currentTimeMillis())
                },"review_id=? AND status='pending'",arrayOf(ticket.id.toString()))
                return@transaction false
            }
            if(!CoreE08Junk.teach(this,ticket.imageId,source,ref,ticket.id,retained.proof,retained.evidence,true))
                return@transaction false
            // The exact source has been removed, not any replacement at its
            // old path. Scope completion and membership to that original.
            val body=JSONObject(payload).put("delete_receipt",id).put("delete_state",state)
            check(update("review_items",ContentValues().apply{
                put("payload_json",body.toString());put("status","approved")
                put("last_updated_ms",System.currentTimeMillis())
            },"review_id=? AND status='pending'",arrayOf(ticket.id.toString()))==1)
            delete("fusion_native_series_membership","image_id=? AND source_sha=?",
                arrayOf(ticket.imageId.toString(),checkNotNull(source.sha256)))
            if(readNexusRatingSource(this,ticket.imageId)==source)
                resolutionStore.markAutomationState(ticket.imageId,"complete",true,true,false)
            true
        }
        if(completed)CoreE08Junk.invalidate()
    }

    /** Exact Review action: no deletion, duplicate decision or rating mutation.
     * A rejected suggestion resumes ordinary identity filing; a confirmed
     * unwanted original remains in TeraBox for deliberate file operations. */
    @Synchronized private fun decideNativeJunk(reviewId:Long,key:String,junk:Boolean,manual:Boolean=false):Boolean {
        val db=database.writableDatabase
        val changed=db.transaction(exclusive=false){
            val review=resolutionStore.getReviewItem(reviewId)?:return@transaction false
            if(review["status"]!="pending"||review["review_type"]!=(if(manual)"owner_analysis_review" else CoreE08Junk.REVIEW))
                return@transaction false
            val image=(review["image_id"] as? Number)?.toInt()?:return@transaction false
            val binding=if(manual){
                val pin=ownerReviewSource(this,review,key)?:return@transaction false
                val ref=(selectedArtworkRatingEdition() as? CoreOwnerArtworkAnalysis.Selection.Selected)?.ref?:return@transaction false
                if(ownerArtworkAnalysis?.usesNativeRecognition(ref)!=true)return@transaction false
                pin to ref
            }else nativeJunkReviewBinding(this,review,key)?:return@transaction false
            val (pin,ref)=binding
            val revision=ReviewProcessing.revision(image,pin)?:return@transaction false
            val retained=retainedJunkEvidence(this,ref,image,revision,key)?:return@transaction false
            if(analysisReviewKey(revision,ref,retained.proof)!=key)return@transaction false
            if(!CoreE08Junk.teach(this,image,pin,ref,reviewId,retained.proof,retained.evidence,junk))return@transaction false
            val applied=repository.updateReview(reviewId.toString(),if(junk)"approve" else "reject",null)
            check(applied)
            if(junk){
                // Filter out of virtual character organization, not the
                // physical Library. Existing originals/metadata stay intact.
                delete("fusion_native_series_membership","image_id=?",arrayOf(image.toString()))
                execSQL("""UPDATE review_items SET status='auto_resolved',last_updated_ms=?
                    WHERE image_id=? AND review_id<>? AND review_type='owner_analysis_review' AND status='pending'""",
                    arrayOf(System.currentTimeMillis(),image,reviewId))
                resolutionStore.markAutomationState(image,"complete",true,true,false)
            }else if(!hasCompletedFiling(this,image,pin)){
                resolutionStore.markAutomationState(image,"pending",false,false,false)
            }
            true
        }
        if(changed){CoreE08Junk.invalidate();if(!junk)wakeReviewedFiling()}
        return changed
    }

    @Synchronized
    fun updateReview(itemId: String, action: String, payload: Map<String, Any> = emptyMap()): Boolean {
        ensureInitialized()
        val normalizedItem = itemId.trim()
        val normalizedAction = action.trim().lowercase()
        if (normalizedItem.isBlank() || normalizedAction.isBlank()) return false
        if (normalizedAction == "undo") {
            val id = if (normalizedItem == "last") null else normalizedItem.toLongOrNull() ?: return false
            val undone = repository.undoLastReviewUpdate(id) ?: return false
            if(undone.second==CoreE08Junk.REVIEW||undone.second=="owner_analysis_review"){
                val db=database.writableDatabase
                db.transaction(exclusive=false){
                    if(!CoreE08Junk.forget(this,undone.first))return@transaction
                    val pin=nexusRatingSource(undone.first)
                    if(pin!=null&&!nexusArtworkCatalogStore().hasSourceConflict(undone.first))
                        resolutionStore.markAutomationState(undone.first,"pending",false,false,true)
                }
                wakeReviewedFiling()
            }
            if (undone.second == "junk_candidate") {
                JunkTriageLearning(appContext.getSharedPreferences(
                    "asterion_junk_triage_feedback_v1", Context.MODE_PRIVATE
                )).forget(undone.first)
            }
            return true
        }
        val reviewIdForAction = normalizedItem.toLongOrNull() ?: return false
        val selected=resolutionStore.getReviewItem(reviewIdForAction)?:return false
        if(selected["status"]!="pending")return false
        val selectedType=selected["review_type"]?.toString().orEmpty()
        if(selectedType==CoreE08Junk.REVIEW&&normalizedAction in setOf("approve","reject"))
            return decideNativeJunk(reviewIdForAction,payload["analysis_key"] as? String?:return false,normalizedAction=="approve")
        if(selectedType=="owner_analysis_review"&&normalizedAction=="mark_native_junk")
            return decideNativeJunk(reviewIdForAction,payload["analysis_key"] as? String?:return false,true,manual=true)
        if(normalizedAction=="dismiss_processing"){
            val updated=(payload["updated"] as? Number)?.toLong()?:return false
            if(payload["type"]!=selectedType)return false
            return repository.dismissProcessing(reviewIdForAction,selectedType,updated)
        }
        if(ReviewProcessing.processing(selectedType)&&normalizedAction!="note")return false
        val note = payload["note"]?.toString()
        if (normalizedAction == "note") return repository.saveReviewNote(normalizedItem, note.orEmpty())
        if (selectedType == "owner_analysis_review") {
            if (normalizedAction != "correct" || !currentOwnerReview(selected, payload)) return false
        }
        if (note != null && !repository.saveReviewNote(normalizedItem, note)) return false

        if(normalizedAction in setOf("approve","reject","correct") &&
            selectedType in setOf("junk_candidate","character_resolution","visual_observation_review",
                "organization_unresolved","organization_failure","runtime_failure")){
            // A legacy notice may request native reassessment, never grant
            // old classifier inference or its physical filing/deletion route.
            val image=(selected["image_id"] as? Number)?.toInt()?:return false
            val pin=nexusRatingSource(image)?:return false
            if(nexusArtworkCatalogStore().hasSourceConflict(image))return false
            resolutionStore.markAutomationState(image,"pending",false,false,true)
            wakeReviewedFiling()
            return false
        }
        if(selectedType=="owner_analysis_review"&&normalizedAction=="correct"){
            val image=(selected["image_id"] as? Number)?.toInt()?:return false
            val raw=payload["correction"]
            val correction=if(raw is Map<*,*>)raw.entries.mapNotNull{(key,value)->
                key?.toString()?.let{text->value?.let{text to it}}
            }.toMap() else payload.filterKeys{it!="reason"}
            if(correction.isEmpty())return false
            val ticket=OwnerReviewTicket(reviewIdForAction,image,payload["analysis_key"] as? String?:return false)
            val decision=applyExactOwnerIdentity(ticket,correction)?:return false
            if(decision.workflow["accepted"]!=true)return false
            ownerArtworkRecognitionKnowledgeChanged()
            if(readyOwnerRoute(image)!=null){
                resolutionStore.markAutomationState(image,"pending",false,false,true)
                wakeReviewedFiling()
            }
            return true
        }

        val reason = payload["reason"]?.toString()
        return repository.updateReview(normalizedItem, normalizedAction, reason)
    }

    fun knowledgeSummary(): Map<String, Any> {
        ensureInitialized()
        return knowledgeDatabase.summary()
    }

    fun listKnowledgePacks(): List<Map<String, Any>> {
        ensureInitialized()
        val directory = knowledgePackDirectory()
        return directory.listFiles()
            ?.filter { it.isFile && !it.name.startsWith(".") }
            ?.sortedBy { it.name.lowercase() }
            ?.map(::describeKnowledgePack)
            ?: emptyList()
    }

    /** Read-only preflight for the retained legacy workbook input. The
     * actual import still rechecks the same K07 guard under its write lock. */
    fun characterWorkbookImportAvailable(): Boolean {
        ensureInitialized()
        return synchronized(tagRegistryLock) { !legacyTaxonomyFrozen() }
    }

    fun importCharacterWorkbook(name: String, rows: List<List<String>>): List<Map<String, Any>> {
        // Avoid materializing a reference artifact that the live K07
        // authority expressly forbids. Do not bypass the commit-time guard.
        if (!characterWorkbookImportAvailable()) return listOf(mapOf("ok" to false, "status" to "blocked",
            "message" to "K07 protects these read-only reference sources. Nothing imported."))
        val source = name.removeSuffix(".xlsx").removeSuffix(".XLSX") + "-characters.json"
        return importReferenceDocuments(mapOf(source to ReferenceKnowledgeParser.characterWorkbook(rows)), source)
    }

    private fun importReferenceDocuments(documents: Map<String, String>, sourceName: String): List<Map<String, Any>> =
        synchronized(tagRegistryLock) { importReferenceDocumentsLocked(documents, sourceName) }

    private fun importReferenceDocumentsLocked(documents: Map<String, String>, sourceName: String): List<Map<String, Any>> {
        if (legacyTaxonomyFrozen()) return listOf(mapOf("ok" to false, "status" to "blocked",
            "message" to "K07 protects these read-only reference sources. Nothing imported."))
        val result = ReferenceKnowledgeImporter(knowledgeDatabase).importDocuments(documents, sourceName)
        if (result["ok"] != true) return listOf(result)
        val previous = tagRegistry.value
        tagRegistry.value = FusionTagPreparation.preparing("Reconciling imported category definitions")
        val reconciliation = runCatching {
            documents.forEach { (filename, raw) -> persistReferenceKnowledgeArtifact(filename, raw) }
            FusionMigrationBackup(appContext, database).ensureBeforeReferenceReconcile()
            val report = FusionReferenceMigration(database, knowledgeDatabase).reconcile()
            check(report["ok"] == true) {
                "Fusion reconciliation incomplete: tags=${report["missing_tags"]}, " +
                    "characters=${report["missing_characters"]}, features=${report["missing_features"]}"
            }
            fusionTaxonomy.invalidateCache()
            fusionKnowledge.refreshCharacterAliasIndex()
            resolutionStore.resetWaitingForKnowledge()
            repository.rebuildSearchIndex()
            if (previous.ready) fusionTaxonomy.republish(previous)
            else previous // An import receipt cannot replace a verified initial release.
        }
        if (reconciliation.isSuccess) {
            tagRegistry.value = reconciliation.getOrThrow()
            if (previous.ready) fusionMigrationProblem = null
            return listOf(result)
        }
        val failure = checkNotNull(reconciliation.exceptionOrNull())
        val blocked = FusionTagPreparation.failed("Reconciling imported categories", failure)
        fusionMigrationProblem = blocked.message
        tagRegistry.value = blocked
        Log.e("AsterionFusionMigration", "Reference Knowledge accepted but Fusion reconciliation failed", failure)
        return listOf(result, mapOf("ok" to false, "stage" to "fusion_reconciliation",
            "message" to fusionMigrationProblem.orEmpty(), "sources_preserved" to documents.size))
    }

    fun importKnowledgePackDocuments(uris: List<Uri>): List<Map<String, Any>> {
        ensureInitialized()
        if (uris.isEmpty()) return emptyList()

        val referenceResults = mutableListOf<Map<String, Any>>()
        val rawReferenceDocuments = linkedMapOf<String, String>()
        val ordinaryUris = mutableListOf<Uri>()

        uris.distinct().forEach { uri ->
            val filename = safeKnowledgePackFileName(uri)

            if (isZipKnowledgeDocument(uri, filename)) {
                val decoded = runCatching {
                    appContext.contentResolver.openInputStream(uri)?.use {
                        ReferenceKnowledgeImporter.readZipDocuments(it)
                    } ?: error("Unable to read reference archive")
                }
                decoded.onSuccess { documents ->
                    // Reject a conflicting selection as a whole; no silent filename overwrite.
                    if (documents.any { (name, raw) -> rawReferenceDocuments[name]?.let { it != raw } == true }) {
                        referenceResults += mapOf("ok" to false, "message" to "Conflicting reference document names", "filename" to filename)
                    } else rawReferenceDocuments.putAll(documents)
                }.onFailure { error ->
                    referenceResults += mapOf("ok" to false, "message" to (error.message ?: "Invalid reference archive"), "filename" to filename)
                }
                return@forEach
            }

            val raw = if (isJsonKnowledgeDocument(uri, filename)) {
                readKnowledgeDocumentText(uri)
            } else {
                null
            }
            if (raw != null && ReferenceKnowledgeParser.looksLikeReferenceDocument(filename, raw)) {
                val prior = rawReferenceDocuments[filename]
                if (prior != null && prior != raw) referenceResults += mapOf(
                    "ok" to false, "message" to "Conflicting reference document names", "filename" to filename,
                ) else rawReferenceDocuments[filename] = raw
            } else {
                ordinaryUris += uri
            }
        }

        if (referenceResults.any { it["ok"] == false }) return referenceResults
        if (rawReferenceDocuments.isNotEmpty()) {
            val sourceName = if (rawReferenceDocuments.size == 1) {
                rawReferenceDocuments.keys.first()
            } else {
                "selected-reference-jsons"
            }
            referenceResults += importReferenceDocuments(rawReferenceDocuments, sourceName)
        }

        if (ordinaryUris.isEmpty()) return referenceResults

        val directory = knowledgePackDirectory()
        val temporaryPacks = ordinaryUris.map { uri ->
            copyKnowledgePackToTemporaryFile(uri, directory)?.let { temporary ->
                uri to temporary
            } ?: return referenceResults + listOf(
                mapOf(
                    "ok" to false,
                    "message" to "Unable to read selected Knowledge Pack.",
                    "filename" to safeKnowledgePackFileName(uri),
                ),
            )
        }

        try {
            val incoming = temporaryPacks.map { (uri, temporary) ->
                validateKnowledgePack(temporary, safeKnowledgePackFileName(uri))
            }
            val installed = directory.listFiles()
                ?.filter { it.isFile && !it.name.startsWith(".") }
                ?.mapNotNull { file -> describeKnowledgePackOrNull(file) }
                ?: emptyList()

            val placed = mutableListOf<KnowledgePackDescriptor>()
            val copied = mutableListOf<File>()
            val results = mutableListOf<Map<String, Any>>()

            incoming.forEachIndexed { index, pack ->
                if (!pack.ok) {
                    results += mapOf(
                        "ok" to false,
                        "message" to (pack.error ?: "Knowledge Pack validation failed."),
                        "filename" to pack.filename,
                    )
                    return@forEachIndexed
                }

                duplicateKnowledgePack(pack, installed + placed)?.let { reason ->
                    results += mapOf(
                        "ok" to false,
                        "message" to reason,
                        "filename" to pack.filename,
                    )
                    return@forEachIndexed
                }

                val destination = availableKnowledgePackFile(directory, pack.filename)
                try {
                    temporaryPacks[index].second.copyTo(destination, overwrite = false)
                } catch (_: Throwable) {
                    results += mapOf(
                        "ok" to false,
                        "message" to "Unable to install Knowledge Pack.",
                        "filename" to pack.filename,
                    )
                    return@forEachIndexed
                }

                val verified = validateKnowledgePack(destination, destination.name)
                if (!verified.ok || verified.contentHash != pack.contentHash) {
                    destination.delete()
                    results += mapOf(
                        "ok" to false,
                        "message" to (verified.error ?: "Unable to verify copied Knowledge Pack."),
                        "filename" to destination.name,
                    )
                    return@forEachIndexed
                }

                copied += destination
                placed += verified
                results += mapOf("ok" to true, "pack" to describeKnowledgePack(destination))
            }

            if (copied.isNotEmpty()) {
                val rebuildResult = runCatching { rebuildFusionFromInstalledKnowledgePacks() }
                if (rebuildResult.isFailure) {
                    val warning = rebuildResult.exceptionOrNull()?.message ?: "Fusion rebuild failed after install."
                    results.replaceAll { result -> result + mapOf("warning" to warning) }
                }
            }

            return referenceResults + results
        } finally {
            temporaryPacks.forEach { (_, temporary) -> temporary.delete() }
        }
    }

    fun previewKnowledgePack(filename: String): Map<String, Any> {
        ensureInitialized()
        val pack = findKnowledgePack(filename) ?: return mapOf(
            "ok" to false,
            "message" to "Knowledge Pack not found.",
        )
        return mapOf("ok" to true, "pack" to describeKnowledgePack(pack))
    }

    fun previewKnowledgePackDocument(raw: String, filename: String): Map<String, Any> {
        ensureInitialized()
        if (ReferenceKnowledgeParser.looksLikeReferenceDocument(filename, raw)) {
            return runCatching {
                val parsed = ReferenceKnowledgeParser.parseDocuments(mapOf(filename to raw))
                mapOf(
                    "ok" to true,
                    "message" to "Reference Knowledge JSON preview succeeded.",
                    "filename" to filename,
                    "pack_id" to "reference-json",
                    "pack_name" to filename.substringBeforeLast('.', filename),
                    "version" to "reference-json",
                    "knowledge_type" to "reference_json",
                    "entries" to (parsed.series.size + parsed.tags.size + parsed.characters.size),
                    "series_entries" to parsed.series.size,
                    "tag_entries" to parsed.tags.size,
                    "character_entries" to parsed.characters.size,
                )
            }.getOrElse { error ->
                mapOf(
                    "ok" to false,
                    "message" to (error.message ?: "Reference Knowledge JSON preview failed."),
                    "filename" to filename,
                )
            }
        }
        return runCatching {
            val parsed = knowledgeRepository.parseAndValidate(raw)
            mapOf(
                "ok" to true,
                "message" to "Knowledge pack preview succeeded.",
                "filename" to filename,
                "pack_id" to parsed.packId,
                "pack_name" to parsed.packName.ifBlank { parsed.packId },
                "version" to parsed.version,
                "knowledge_type" to parsed.knowledgeType,
                "author" to parsed.author,
                "creation_date" to parsed.creationDate,
                "description" to parsed.description,
                "dependencies" to parsed.dependencies,
                "supported_categories" to parsed.supportedCategories,
                "entries" to parsed.entries.size,
            )
        }.getOrElse { error ->
            mapOf(
                "ok" to false,
                "message" to (error.message ?: "Knowledge Pack validation failed."),
                "filename" to filename,
            )
        }
    }

    fun validateKnowledgePackDocument(raw: String, filename: String): Map<String, Any> {
        ensureInitialized()
        if (ReferenceKnowledgeParser.looksLikeReferenceDocument(filename, raw)) {
            return runCatching {
                val parsed = ReferenceKnowledgeParser.parseDocuments(mapOf(filename to raw))
                mapOf(
                    "ok" to true,
                    "message" to "Reference Knowledge JSON validation succeeded.",
                    "filename" to filename,
                    "pack_id" to "reference-json",
                    "pack_name" to filename.substringBeforeLast('.', filename),
                    "version" to "reference-json",
                    "knowledge_type" to "reference_json",
                    "entries" to (parsed.series.size + parsed.tags.size + parsed.characters.size),
                    "series_entries" to parsed.series.size,
                    "tag_entries" to parsed.tags.size,
                    "character_entries" to parsed.characters.size,
                )
            }.getOrElse { error ->
                mapOf(
                    "ok" to false,
                    "message" to (error.message ?: "Reference Knowledge JSON validation failed."),
                    "filename" to filename,
                )
            }
        }
        return runCatching {
            val parsed = knowledgeRepository.parseAndValidate(raw)
            mapOf(
                "ok" to true,
                "message" to "Knowledge pack validation succeeded.",
                "filename" to filename,
                "pack_id" to parsed.packId,
                "pack_name" to parsed.packName.ifBlank { parsed.packId },
                "version" to parsed.version,
                "knowledge_type" to parsed.knowledgeType,
                "entries" to parsed.entries.size,
                "supported_categories" to parsed.supportedCategories,
                "dependencies" to parsed.dependencies,
            )
        }.getOrElse { error ->
            mapOf(
                "ok" to false,
                "message" to (error.message ?: "Knowledge Pack validation failed."),
                "filename" to filename,
            )
        }
    }

    fun replaceKnowledgePackDocument(filename: String, uri: Uri): Map<String, Any> {
        ensureInitialized()
        val target = findKnowledgePack(filename) ?: return mapOf(
            "ok" to false,
            "message" to "Knowledge Pack not found.",
        )
        val directory = knowledgePackDirectory()
        val temporary = copyKnowledgePackToTemporaryFile(uri, directory)
            ?: return mapOf("ok" to false, "message" to "Unable to read selected Knowledge Pack.")
        try {
            val incoming = validateKnowledgePack(temporary, safeKnowledgePackFileName(uri))
            if (!incoming.ok) {
                return mapOf("ok" to false, "message" to (incoming.error ?: "Knowledge Pack validation failed."))
            }
            val installed = directory.listFiles()
                ?.filter { it.isFile && it != target && !it.name.startsWith(".") }
                ?.mapNotNull(::describeKnowledgePackOrNull)
                ?: emptyList()
            duplicateKnowledgePack(incoming, installed)?.let { reason ->
                return mapOf("ok" to false, "message" to reason)
            }

            val destination = availableKnowledgePackFile(directory, incoming.filename)
            val copied = runCatching {
                temporary.copyTo(destination, overwrite = false)
            }.isSuccess
            if (!copied) {
                return mapOf("ok" to false, "message" to "Unable to copy replacement Knowledge Pack.")
            }
            val verified = validateKnowledgePack(destination, destination.name)
            if (!verified.ok || verified.contentHash != incoming.contentHash) {
                destination.delete()
                return mapOf("ok" to false, "message" to (verified.error ?: "Unable to verify copied Knowledge Pack."))
            }
            refreshKnowledgePackReferences()
            if (!target.delete()) {
                destination.delete()
                return mapOf("ok" to false, "message" to "Unable to remove replaced Knowledge Pack.")
            }
            return mapOf("ok" to true, "pack" to describeKnowledgePack(destination))
        } finally {
            if (temporary.exists()) {
                temporary.delete()
            }
        }
    }

    fun removeKnowledgePack(filename: String): Boolean {
        ensureInitialized()
        return findKnowledgePack(filename)?.delete() == true
    }

    fun listDownloads(): List<Map<String, Any>> {
        ensureInitialized()
        val dir = File(appContext.filesDir, "downloads")
        return listLocalArtifacts(dir, kind = "download")
    }

    fun listPlugins(): List<Map<String, Any>> {
        ensureInitialized()
        val dir = File(appContext.filesDir, "plugins")
        return listLocalArtifacts(dir, kind = "plugin")
    }

    fun localAiOverview(): Map<String, Any> {
        ensureInitialized()
        return localAiManager.overview()
    }

    fun localAiExecutionChain(): Map<String, Any> {
        ensureInitialized()
        return localAiManager.executionChain()
    }

    fun detectAiHardwareProfile(): Map<String, Any> {
        ensureInitialized()
        return localAiManager.detectHardwareProfile()
    }

    fun latestAiHardwareProfile(): Map<String, Any> {
        ensureInitialized()
        return localAiManager.latestHardwareProfile()
    }

    fun listAiBackends(): List<Map<String, Any>> {
        ensureInitialized()
        return localAiManager.listBackends()
    }

    fun registerAvailableAiModel(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        return localAiManager.registerAvailableModel(payload)
    }

    fun listAvailableAiModels(): List<Map<String, Any>> {
        ensureInitialized()
        return localAiManager.listAvailableModels()
    }

    fun listInstalledAiModels(): List<Map<String, Any>> {
        ensureInitialized()
        return localAiManager.listInstalledModels()
    }

    /** Explicit local Models action: use only the already shipped classifier.
     * Scheduling its existing installer does not verify/assign a user model,
     * run inference, or acquire a package from a network provider. */
    internal fun requestBundledArtworkClassifierSetup(): Boolean = false

    internal val localModelSetup get() = localAiManager.modelSetup
    internal fun installedModelChoices(): List<Map<String, Any>> {
        ensureInitialized()
        return localAiManager.installedModelChoices()
    }
    internal fun localModelSetupProblem(): String = localAiManager.modelSetupProblem

    fun importLocalAiModel(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        return localAiManager.importLocalModel(payload)
    }

    fun registerAiModelDownload(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        return localAiManager.registerModelDownload(payload)
    }

    internal fun recoverRegisteredAiModelDownloads(): Boolean {
        ensureInitialized()
        return localAiManager.recoverRegisteredModelDownloads()
    }

    fun downloadAiModel(installId: String): Map<String, Any> {
        ensureInitialized()
        return localAiManager.downloadRegisteredModel(installId)
    }

    fun verifyInstalledAiModel(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        return localAiManager.verifyInstalledModel(payload)
    }

    fun activateInstalledAiModel(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        return localAiManager.activateInstalledModel(payload).also {
            val task = it["task_type"]?.toString().orEmpty()
            if (it["ok"] == true && task in setOf("", "tag_prediction", "nsfw_classification"))
                signalCoreModelDependency()
        }
    }

    fun removeAiModel(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        return localAiManager.removeModel(payload)
    }

    fun detectAiModelUpdates(): List<Map<String, Any>> {
        ensureInitialized()
        return localAiManager.detectModelUpdates()
    }

    fun enqueueAiTask(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        return localAiManager.enqueueTask(payload)
    }

    /** Terminate superseded native requests without cancelling a later Resume. */
    fun cancelActiveAutomationInference(beforeGeneration: Long) {
        activeOwnerArtworkAnalysis.get()?.let {
            if (it.generation != null && it.generation < beforeGeneration) it.signal.cancel()
        }
        if (::localAiManager.isInitialized) localAiManager.cancelActiveAutomationInference(beforeGeneration)
    }

    fun resetActiveAutomationInferenceCancellation() {
        if (::localAiManager.isInitialized) localAiManager.resetActiveAutomationInferenceCancellation()
    }

    fun cancelAiTask(taskId: String): Boolean {
        ensureInitialized()
        return localAiManager.cancelTask(taskId.trim())
    }

    fun pauseAiTask(taskId: String): Boolean {
        ensureInitialized()
        return localAiManager.pauseTask(taskId.trim())
    }

    fun resumeAiTask(taskId: String): Boolean {
        ensureInitialized()
        return localAiManager.resumeTask(taskId.trim())
    }

    fun retryAiTask(taskId: String): Boolean {
        ensureInitialized()
        return localAiManager.retryTask(taskId.trim())
    }

    /**
     * Hide completed historical task diagnostics on demand without deleting
     * model tasks, their dependencies, or evidentiary execution history.
     * Running, paused and pending tasks always remain visible.
     */
    fun clearFinishedAiDiagnostics(): Map<String, Any> {
        ensureInitialized()
        val cutoff = System.currentTimeMillis()
        val persisted = appContext.getSharedPreferences(DIAGNOSTIC_PREFS, Context.MODE_PRIVATE)
            .edit().putLong(DIAGNOSTIC_CUTOFF_KEY, cutoff).commit()
        return mapOf("ok" to persisted, "hidden_before_ms" to cutoff,
            "message" to if (persisted) "Completed diagnostics hidden; execution records and automation progress preserved."
            else "Could not save diagnostics visibility.")
    }

    private fun diagnosticCutoff(): Long =
        appContext.getSharedPreferences(DIAGNOSTIC_PREFS, Context.MODE_PRIVATE)
            .getLong(DIAGNOSTIC_CUTOFF_KEY, 0L)

    fun listAiTasks(limit: Int = 200): List<Map<String, Any>> {
        ensureInitialized()
        val cutoff = diagnosticCutoff()
        return localAiManager.listTasks(limit).filter { task ->
            task["status"]?.toString() in setOf("running", "pending", "paused") ||
                ((task["updated_at_ms"] as? Number)?.toLong() ?: 0L) > cutoff
        }
    }

    fun resumeAiQueue(): Boolean {
        ensureInitialized()
        localAiManager.resumeQueue()
        return true
    }

    internal fun wakeAiQueue() {
        ensureInitialized()
        localAiManager.wakeQueue()
    }

    fun pauseAiQueueForAutomation() {
        ensureInitialized()
        localAiManager.pauseQueueForAutomation()
    }

    internal suspend fun awaitAutomationAiQueueIdle(timeoutMs: Long, keepWaiting: () -> Boolean): Boolean {
        ensureInitialized()
        return localAiManager.awaitAutomationQueueIdle(timeoutMs, keepWaiting)
    }

    fun resumeAiQueueAfterAutomation() {
        ensureInitialized()
        localAiManager.resumeQueueAfterAutomation()
    }

    fun pauseAiQueue(): Boolean {
        ensureInitialized()
        localAiManager.pauseQueue()
        return true
    }

    fun listAiInstallRuns(limit: Int = 100): List<Map<String, Any>> {
        ensureInitialized()
        return localAiManager.listInstallRuns(limit)
    }

    fun listAiExecutionSessions(limit: Int = 200): List<Map<String, Any>> {
        ensureInitialized()
        val cutoff = diagnosticCutoff()
        return localAiManager.listExecutionSessions(limit).filter { session ->
            session["status"]?.toString() in setOf("running", "pending", "paused") ||
                ((session["updated_at_ms"] as? Number)?.toLong() ?: 0L) > cutoff
        }
    }

    fun listAiExecutionEvents(sessionId: String, limit: Int = 500): List<Map<String, Any>> {
        ensureInitialized()
        return localAiManager.listExecutionEvents(sessionId.trim(), limit)
    }

    fun listAiRuntimeHealthSnapshots(limit: Int = 200): List<Map<String, Any>> {
        ensureInitialized()
        return localAiManager.listRuntimeHealthSnapshots(limit)
    }

    fun aiSettings(): Map<String, Any> {
        ensureInitialized()
        return localAiManager.getSettings()
    }

    fun updateAiSettings(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        return localAiManager.updateSettings(payload)
    }

    fun listAiPlugins(enabledOnly: Boolean? = null): List<Map<String, Any>> {
        ensureInitialized()
        return localAiManager.listPlugins(enabledOnly)
    }

    fun registerAiPlugin(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        return localAiManager.registerPlugin(payload)
    }

    fun listAiCapabilities(providerId: String = ""): List<Map<String, Any>> {
        ensureInitialized()
        return localAiManager.listCapabilities(providerId)
    }

    fun registerAiCapability(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        return localAiManager.registerCapability(payload)
    }

    fun listAiCacheEntries(limit: Int = 200): List<Map<String, Any>> {
        ensureInitialized()
        return localAiManager.listCacheEntries(limit)
    }

    fun upsertAiCacheEntry(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        return localAiManager.upsertCacheEntry(payload)
    }

    fun pruneAiCache(): Map<String, Any> {
        ensureInitialized()
        return localAiManager.pruneCache()
    }

    fun validateLocalAiInfrastructure(): Map<String, Any> {
        ensureInitialized()
        return localAiManager.validateInfrastructure()
    }

    fun runAiPipeline(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val task=payload["task_type"]?.toString()
        if(task in retiredIdentificationTasks)return runNativeIdentificationRequest(payload)
        val prepared = prepareAiPipelinePayload(payload)
        try {
            val response = localAiManager.runPipeline(prepared)
            applyPipelineSideEffects(prepared, response)
            return response
        } finally {
            cleanupPreparedRemoteImage(prepared)
        }
    }

    fun runAiBatchPipeline(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val rawItems = (payload["items"] as? List<*>)
            ?.mapNotNull { (it as? Map<*, *>)?.toStringAnyMap() }
            ?: emptyList()
        if (rawItems.isEmpty()) {
            return mapOf("ok" to false, "status" to "invalid", "message" to "items are required")
        }

        if(rawItems.any{it["task_type"]?.toString() in retiredIdentificationTasks ||
            (it["stages"] as? List<*>)?.any{stage->stage?.toString() in retiredIdentificationTasks}==true})
            return mapOf("ok" to false,"status" to "native_identification_required",
                "message" to "Use ordinary E08 Automation for the indexed Library.")
        val preparedItems = mutableListOf<Map<String, Any>>()
        try {
            // Clean already staged files even if a later item fails preparation.
            rawItems.forEach { preparedItems += prepareAiPipelinePayload(it) }
            val batchPayload = linkedMapOf<String, Any>()
            batchPayload.putAll(payload)
            batchPayload["items"] = preparedItems

            val response = localAiManager.runBatchPipeline(batchPayload)
            val responseItems = (response["items"] as? List<*>)
                ?.mapNotNull { (it as? Map<*, *>)?.toStringAnyMap() }
                ?: emptyList()
            preparedItems.forEachIndexed { index, prepared ->
                val item = responseItems.getOrNull(index) ?: return@forEachIndexed
                val itemResult = (item["result"] as? Map<*, *>)?.toStringAnyMap() ?: return@forEachIndexed
                applyPipelineSideEffects(prepared, itemResult)
            }
            return response
        } finally {
            preparedItems.forEach(::cleanupPreparedRemoteImage)
        }
    }

    fun runMultiStageAiPipeline(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        if(payload["task_type"]?.toString() in retiredIdentificationTasks ||
            (payload["stages"] as? List<*>)?.any{it?.toString() in retiredIdentificationTasks}==true)
            return runNativeIdentificationRequest(payload)
        val prepared = prepareAiPipelinePayload(payload)
        try {
            val response = localAiManager.runMultiStagePipeline(prepared)
            applyPipelineSideEffects(prepared, response)
            return response
        } finally {
            cleanupPreparedRemoteImage(prepared)
        }
    }

    /** Progress text can be updated by real stages without resetting durable counters. */
    fun updateAutomationStage(stage: String, expectedGeneration: Long) {
        ensureInitialized()
        automationRuns.mutate(expectedGeneration) {
            val prefs = appContext.getSharedPreferences(AUTOMATION_PREFS, Context.MODE_PRIVATE)
            if (prefs.getString(AUTOMATION_STATUS_KEY, "") == "running") {
                prefs.edit().putString(AUTOMATION_MESSAGE_KEY, stage)
                    .putLong(AUTOMATION_UPDATED_AT_KEY, System.currentTimeMillis()).apply()
                // The stage names contain only stage labels and internal image IDs.
                // This is observable in release builds through adb logcat.
                Log.i("AsterionAutomation", "stage=" + stage.take(160))
                activityReceipt.get()?.stage(stage)
            }
        }
    }

    private fun <T> commitAutomationResult(generation: Long?, action: () -> T): T? {
        if (generation == null) return action()
        var result: T? = null
        return if (automationRuns.mutate(generation) { result = action() }) result else null
    }

    private fun interruptedAutomationResult(): Map<String, Any> = mapOf(
        "ok" to false, "status" to "interrupted",
        "message" to "Automation paused, stopped, or superseded; unfinished image retained for retry.",
        "automation_state" to "retry_required", "automation_stage_failures" to 0,
    )

    fun runAutonomousImageWorkflow(payload: Map<String, Any>): Map<String, Any> {
        autonomousImageGate.lockInterruptibly()
        try { return runAutonomousImageWorkflowLocked(payload) }
        finally { autonomousImageGate.unlock() }
    }

    // A real worker owns this handle only while it is executing the exact
    // image. Independent manual analysis and other lanes never borrow it.
    private val activityReceipt=ThreadLocal<NexusAutomationActivityJournal.Handle?>()
    private val activityPriorTags=ThreadLocal<List<String>?>()
    private fun activityFacts(imageId:Int,source:NexusRatingSource):NexusAutomationActivityJournal.Detail {
        val facts=nexusGalleryFacts(appContext,imageId,source.uri)
        val tags=database.readableDatabase.rawQuery("""SELECT DISTINCT tag_name FROM fusion_image_canonical_tags
            WHERE image_id=? AND tag_scope<>'character_reference' AND
            (source='manual' OR (?='1' AND source='e08-native' AND confidence>=0.65)) ORDER BY tag_name""",
            arrayOf(imageId.toString(),if(facts?.currentlyAnalysed==true)"1" else "0")).use{rows->
                buildList{while(rows.moveToNext())rows.getString(0)?.takeIf(String::isNotBlank)?.let(::add)}
            }
        val identity=facts?.memberships?.mapNotNull{m->listOfNotNull(m.characterName,m.seriesName)
            .filter(String::isNotBlank).joinToString(" · ").takeIf(String::isNotBlank)}
            ?.distinct()?.joinToString(" / ").orEmpty()
        val inferred=source.sha256?.let{sha->val db=database.readableDatabase
            CoreE08InferredImageObservations.retained(db,imageId,sha)+CoreE08InferredImageObservations.retainedSubjects(db,imageId,sha,
                CoreOwnerArtworkEvidence.retainedGalleryProjection(db,imageId,sha))
        }.orEmpty()
        return NexusAutomationActivityJournal.Detail(identity=identity,tags=tags+inferred.map{"${it.subjectIndex?.let{index->"Subject ${index+1} · "}.orEmpty()}${it.name} (inferred)"})
    }
    private fun activitySource(pin:NexusRatingSource)=NexusAutomationActivityJournal.Source(
        pin.uri,pin.path?:android.net.Uri.parse(pin.uri).lastPathSegment?:pin.uri,
        "image",pin.account.orEmpty(),pin.remoteId?:0L,pin.bytes?:-1L,pin.modified?:0L,pin.checksum.orEmpty())

    internal fun runAutomationOriginal(
        imageId: Int, generation: Long, selected: NexusRatingSource,
        completionStep: AutomationSourcePolicy.CompletionStep,
    ): Map<String, Any> {
        val before=runCatching{activityFacts(imageId,selected)}.getOrNull()
        val handle=NexusAutomationActivityJournal.begin(appContext,activitySource(selected),
            "Recognition","Checking exact original",before?:NexusAutomationActivityJournal.Detail())
        val prior=activityReceipt.get()
        val priorTags=activityPriorTags.get()
        activityReceipt.set(handle);activityPriorTags.set(before?.tags)
        try{
            val result=runAutomationOriginalWork(imageId,generation,selected,completionStep)
            val state=result["automation_state"]?.toString()
            val status=result["status"]?.toString()
            val outcome=when{
                status=="interrupted"->"interrupted"
                state=="complete"->"complete"
                state=="review_pending"->if(runCatching{database.readableDatabase.rawQuery(
                    "SELECT 1 FROM review_items r WHERE r.image_id=? AND r.status='pending' AND ("+ReviewProcessing.where("decisions")+") LIMIT 1",
                    arrayOf(imageId.toString())).use{it.moveToFirst()}}.getOrDefault(false))"review" else "unresolved"
                state=="organization_pending"||state=="observation_saved"->"unresolved"
                state=="retry_required"||status=="runtime_failure"->"failed"
                else->"unresolved"
            }
            val live=runCatching{nexusRatingSource(imageId)}.getOrNull()?.takeIf{
                it.account==selected.account&&it.remoteId==selected.remoteId&&it.bytes==selected.bytes&&
                    it.checksum==selected.checksum&&(it.uri==selected.uri||selected.remoteId!=null)
            }
            val after=live?.let{runCatching{activityFacts(imageId,it)}.getOrNull()}
            val oldTags=before?.tags.orEmpty()
            val added=after?.tags.orEmpty().filterNot(oldTags::contains)
            val destination=if(outcome=="complete"&&status=="owner_analysis_filed")live?.path else null
            val stage=when{
                destination!=null->"Filed and verified"
                outcome=="complete"->"Analysis complete"
                outcome=="review"->"Review needed"
                outcome=="failed"->"Processing failed; retry retained"
                outcome=="interrupted"->"Processing interrupted"
                else->"Processing pending"
            }
            handle?.finish(stage,outcome,NexusAutomationActivityJournal.Detail(
                identity=after?.identity,tags=before?.tags,addedTags=added,destination=destination,
                note=result["message"]?.toString()))
            return result
        }catch(failure:Exception){
            handle?.finish(if(Thread.currentThread().isInterrupted)"Processing interrupted" else "Processing failed",
                if(Thread.currentThread().isInterrupted)"interrupted" else "failed",
                NexusAutomationActivityJournal.Detail(note=failure.javaClass.simpleName))
            throw failure
        }finally{activityReceipt.set(prior);activityPriorTags.set(priorTags);handle?.close()}
    }

    private fun runAutomationOriginalWork(
        imageId: Int, generation: Long, selected: NexusRatingSource,
        completionStep: AutomationSourcePolicy.CompletionStep,
    ): Map<String, Any> {
        require(completionStep.imageId == imageId)
        autonomousImageGate.lockInterruptibly()
        try {
            if (!selected.matchesRevision(nexusRatingSource(imageId))) return automationFingerprintSourceChanged()
            val result = runAutonomousImageWorkflowLocked(
                mapOf("image_id" to imageId, "automation_generation" to generation), selected, completionStep,
            )
            val stageMissing = result["status"] == "verified_stage_unavailable"
            val exceedsAnalysisGrant = result["status"] == OWNER_ANALYSIS_ORIGINAL_LIMIT
            if (!stageMissing && !exceedsAnalysisGrant && result["status"] != "source_identity_conflict") return result
            // A missing stage or detected identity mismatch is not completed
            // analysis. If the catalogue itself changed, re-page instead.
            // If its exact selection is intact, record this attempted revision
            // for a later retry; it is no longer an unattempted pending change.
            return commitAutomationResult(generation) {
                val db = database.writableDatabase
                db.transaction(exclusive = false) {
                    val current = readNexusRatingSource(db, imageId)
                    if (current == null || !selected.matchesRevision(current))
                        return@transaction mapOf<String, Any>("ok" to false, "status" to "catalogue_row_displaced")
                    val message = when {
                        exceedsAnalysisGrant -> result["message"]?.toString()
                            ?: "This original exceeds the selected Analysis edition’s verified input allowance."
                        stageMissing -> "Verified analysis input unavailable. Original retained for another pass."
                        else -> "Original could not be verified against its catalogue entry. Original retained for retry."
                    }
                    val stage = when {
                        exceedsAnalysisGrant -> OWNER_ANALYSIS_ORIGINAL_LIMIT
                        stageMissing -> "verified_stage_unavailable"
                        else -> "source_identity_conflict"
                    }
                    resolutionStore.recordProcessing(imageId, ReviewProcessing.Attempt("source_unavailable",
                        ReviewProcessing.revision(imageId, current), emptySet(),
                        mapOf("source_open" to stage), message))
                    resolutionStore.markAutomationState(imageId, "retry_required", false, false, true, message)
                    mapOf<String, Any>("ok" to false, "status" to "retry_required", "automation_state" to "retry_required",
                        "automation_skipped" to 1, "message" to message)
                }
            } ?: interruptedAutomationResult()
        } finally { autonomousImageGate.unlock() }
    }

    /** Recheck after waiting for the analysis gate and at each existing
     * cancellation boundary. A reused catalogue id is not a selection. */
    fun runSelectedArtworkWorkflow(imageId:Int,pinned:NexusRatingSource):Map<String,Any> {
        autonomousImageGate.lockInterruptibly()
        try {
            return runAutonomousImageWorkflowLocked(mapOf("image_id" to imageId,
                "retain_original_location" to true, "independent_request" to true),pinned)
        } finally { autonomousImageGate.unlock() }
    }

    /** Owner retries just this failed observation. Admission follows the
     * existing serialized image gate; never dispatch filing or start a batch. */
    internal fun retryAnalysisNotice(id:Long,image:Int,type:String,updated:Long,revision:String):String{
        ensureInitialized()
        require(type in ReviewProcessing.analysis&&image>0&&id>0&&updated>0&&revision.isNotBlank())
        autonomousImageGate.lockInterruptibly()
        try {
            val review=checkNotNull(resolutionStore.getReviewItem(id))
            val payload=review["payload"] as? Map<*,*>
            check(review["status"]=="pending"&&review["review_type"]==type&&
                (review["image_id"] as? Number)?.toInt()==image&&
                (review["updated_at_ms"] as? Number)?.toLong()==updated&&payload?.get("processing_revision")==revision)
            val source=checkNotNull(nexusRatingSource(image))
            check(ReviewProcessing.revision(image,source)==revision&&!nexusArtworkCatalogStore().hasSourceConflict(image))
            val result=runAutonomousImageWorkflowLocked(mapOf("image_id" to image,
                "retain_original_location" to true,"independent_request" to true),source)
            val current=resolutionStore.getReviewItem(id)
            if(!source.matchesRevision(nexusRatingSource(image))||result["status"]=="source_identity_conflict")
                return "The selected source changed. Reopen its details."
            if(result["status"]=="interrupted")return "Analysis stopped. The original was not moved."
            if(current?.get("status")!="auto_resolved")
                return "The failed stage has not been verified. Check Processing for details."
            return if(result["ok"]==true&&result["automation_state"]!="retry_required")
                "The failed stage recovered. Check Decisions for any remaining choices. No file was moved."
            else "The selected stage recovered. Another step still needs attention."
        }finally{autonomousImageGate.unlock()}
    }

    private fun runAutonomousImageWorkflowLocked(
        payload: Map<String, Any>, pinned: NexusRatingSource? = null,
        completionStep: AutomationSourcePolicy.CompletionStep? = null,
    ): Map<String, Any> {
        ensureInitialized()
        val imageId = payload["image_id"].toIntOrNullValue()
            ?: return mapOf("ok" to false, "status" to "invalid", "message" to "image_id is required")
        val retainLocation = payload["retain_original_location"] == true
        val followsLibraryRun = payload["independent_request"] != true
        val generation = if (followsLibraryRun) {
            (payload["automation_generation"] as? Number)?.toLong() ?: automationGeneration()
        } else null
        if(generation!=null&&!retainLocation&&automationOrganizationEnabled())categoryRefile(imageId,pinned,generation)?.let{return it}
        if(generation!=null&&!automationRecognitionEnabled())return interruptedAutomationResult()
        when (val choice = ownerArtworkAnalysisSelection(generation != null)) {
            CoreOwnerArtworkAnalysis.Selection.Unselected -> Unit
            CoreOwnerArtworkAnalysis.Selection.Held -> return holdForSelectedOwnerAnalysis()
            is CoreOwnerArtworkAnalysis.Selection.Selected ->
                return runOwnerArtworkAnalysis(imageId, pinned, generation, completionStep, choice.ref)
        }
        return holdForCoreAnalysis()
    }

    /** Own organization cursor, independent of automatic recognition. Each
     * admitted route has existing source-bound E08 or explicit owner proof;
     * neither a disabled feature nor a relocation retry invents another
     * observation or consumes the recognition pass cursor. */
    internal fun processRetainedOrganization(generation:Long,accounts:Set<String>?,stop:()->Boolean):LibraryDuplicateSlice {
        ensureInitialized()
        fun active()=!stop()&&!Thread.currentThread().isInterrupted&&automationRunIsCurrent(generation)&&automationOrganizationEnabled()
        if(!active()||accounts?.isEmpty()==true)return LibraryDuplicateSlice(false)
        val prefs=appContext.getSharedPreferences("native_retained_organization_v1",Context.MODE_PRIVATE)
        val after=prefs.getInt("after",0)
        val args=mutableListOf(after.toString())
        val scope=if(accounts==null)"" else {
            args.addAll(accounts.sorted());" AND b.account IN ("+accounts.joinToString(","){"?"}+")"
        }
        val ids=database.readableDatabase.rawQuery("""SELECT i.image_id FROM images i
            JOIN fusion_automation_state s ON s.image_id=i.image_id
            JOIN nexus_artwork_catalog_bindings b ON b.image_id=i.image_id
            WHERE i.image_id>? AND i.active=1 AND (${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}) AND (
                s.state='organization_pending' OR EXISTS(SELECT 1 FROM fusion_native_category_refile q WHERE q.image_id=i.image_id)
                OR (s.state IN ('pending','review_pending') AND EXISTS(SELECT 1 FROM review_items r
                    WHERE r.image_id=i.image_id AND r.status='pending' AND r.review_type='owner_analysis_review'
                    AND instr(r.correction_json,'"reviewed_route"')>0)))"""+scope+" ORDER BY i.image_id LIMIT 8",args.toTypedArray()).use{r->
            buildList{while(r.moveToNext())add(r.getInt(0))}}
        for(image in ids){
            if(!active())return LibraryDuplicateSlice(false)
            if(!autonomousImageGate.tryLock())return LibraryDuplicateSlice(true)
            try{
                if(!active())return LibraryDuplicateSlice(false)
                val source=nexusRatingSource(image)
                if(source!=null&&!nexusArtworkCatalogStore().hasSourceConflict(image)){
                    if(categoryRefile(image,source,generation)==null)fileRetainedOrganization(image,source,generation,::active)
                }
                if(!active())return LibraryDuplicateSlice(false)
                check(prefs.edit().putInt("after",image).commit())
            }finally{autonomousImageGate.unlock()}
        }
        if(ids.size==8)return LibraryDuplicateSlice(true)
        if(active())check(prefs.edit().putInt("after",0).commit())
        return LibraryDuplicateSlice(false)
    }

    private fun fileRetainedOrganization(image:Int,source:NexusRatingSource,generation:Long,active:()->Boolean){
        val db=database.readableDatabase
        val port=ownerArtworkAnalysis?:return
        val choice=selectedArtworkRatingEdition() as? CoreOwnerArtworkAnalysis.Selection.Selected?:return
        if(!port.usesNativeRecognition(choice.ref)||!active()||CoreE08Junk.decision(db,image,source)==true)return
        val revision=ReviewProcessing.revision(image,source)?:return
        fun anyReview()=db.rawQuery("SELECT 1 FROM review_items WHERE image_id=? AND status='pending' LIMIT 1",arrayOf(image.toString())).use{it.moveToFirst()}
        fun requeueChangedAuthority(){
            // Only already pending, exact recognized originals affected by a
            // genuinely available changed authority need another observation.
            // Never reopen the Library or override a pending owner decision.
            if(!automationRecognitionEnabled()||!active()||port.recognitionRoster(choice.ref)==null||anyReview())return
            database.writableDatabase.transaction(exclusive=false){
                if(!active()||!automationRecognitionEnabled()||nexusRatingSource(image)!=source||selectedArtworkRatingEdition()!=choice||anyReview())return@transaction
                val pending=rawQuery("SELECT 1 FROM fusion_automation_state WHERE image_id=? AND state='organization_pending'",arrayOf(image.toString())).use{it.moveToFirst()}
                if(pending)resolutionStore.markAutomationState(image,"pending",false,false,false)
            }
        }
        val saved=CoreOwnerArtworkEvidence.read(db,image,revision,choice.ref)?:run{requeueChangedAuthority();return}
        val retained=CoreOwnerArtworkEvidence.retainedLearning(db,choice.ref,image,revision)?:run{requeueChangedAuthority();return}
        if(saved.abstained||saved.receipt!=retained.proof)return
        val raw=JSONObject(retained.evidence)
        if(raw.optJSONObject("original")?.optString("sha256")!=source.sha256)return
        val reviewed=readyOwnerRoute(image)
        fun acceptedSubjectsCurrent(route:CoreOwnerArtworkAnalysis.NativeRoute):Boolean {
            if(route.scenery)return db.rawQuery("SELECT 1 FROM fusion_image_subjects WHERE image_id=? LIMIT 1",arrayOf(image.toString())).use{!it.moveToFirst()}
            if(route.originalCharacter)return resolutionStore.currentResolvedSubjectIdentities(image).isEmpty()
            val accepted=raw.optJSONArray("acceptedSeriesSubjects")?:return false
            val rows=(0 until accepted.length()).map(accepted::getJSONObject)
            val identities=rows.associate{it.getInt("subjectIndex") to it.getString("identity")}
            // A newly corrected identity or a changed partition cannot be
            // silently replaced by the old inferred filing decision.
            return identities.size==rows.size&&identities==resolutionStore.currentResolvedSubjectIdentities(image)&&
                route.subjects.map{it.identity}.sorted()==identities.values.sorted()
        }
        val native=if(reviewed==null&&!anyReview())CoreE08Junk.retainedRoute(raw)?.takeIf{
            acceptedSubjectsCurrent(it)&&port.routeCurrent(choice.ref,it)
        }else null
        if(reviewed==null&&native==null&&!anyReview()){
            val roster=port.recognitionRoster(choice.ref)
            if(roster!=null&&roster!=raw.optString("recognitionRosterDigest"))requeueChangedAuthority()
        }
        val plan=reviewed?.plan()?:native?.let{route->AutomationPathPolicy.plan(route.subjects.mapIndexed{index,subject->
            ResolvedCharacterPathInput(index,subject.prominence,subject.name,subject.seriesCode,subject.seriesName)
        },originalCharacter=route.originalCharacter,scenery=route.scenery)}?:return
        val record=repository.getImageRecordsByIds(listOf(image)).singleOrNull()?:return
        fun current():Boolean = active()&&nexusRatingSource(image)==source&&selectedArtworkRatingEdition()==choice&&
            !nexusArtworkCatalogStore().hasSourceConflict(image)&&CoreE08Junk.decision(db,image,source)!=true&&
            (if(reviewed!=null)readyOwnerRoute(image)==reviewed else native!=null&&acceptedSubjectsCurrent(native)&&port.routeCurrent(choice.ref,native)&&
                CoreOwnerArtworkEvidence.read(db,image,revision,choice.ref)?.receipt==saved.receipt&&!anyReview())
        if(!current())return
        val move=hostArtworkMove(record,plan.folderSegments,plan.filenameParts.map(::safeAutomationPathSegment).joinToString(" - "),
            record.filename.substringAfterLast('.',""),generation,source,decisionCurrent=::current)?:return
        if(!FusionOrganizationReceipt.committed(move)||move["move_id"]?.toString().isNullOrBlank()&&!verifiedCanonicalNoop(move,source)){
            // A retry can uncover a genuine companion/identity ambiguity.
            // Only that explicit classification enters Review; provider or
            // verification failures leave the independent filing agenda.
            if(move["status"]=="cloud_review_required"&&!anyReview()&&current())
                database.writableDatabase.transaction(exclusive=false){
                    if(!active()||!automationOrganizationEnabled()||nexusRatingSource(image)!=source||
                        selectedArtworkRatingEdition()!=choice||anyReview()||nexusArtworkCatalogStore().hasSourceConflict(image)||
                        CoreOwnerArtworkEvidence.read(this,image,revision,choice.ref)?.receipt!=saved.receipt)return@transaction
                    resolutionStore.queueReview(image,"owner_analysis_review",
                        move["message"]?.toString()?.take(240)?:"The verified original has an unresolved organization ambiguity.",
                        mapOf("processing_revision" to revision,"analysis_key" to analysisReviewKey(revision,choice.ref,saved.receipt),
                            "suggestions" to CoreOwnerArtworkEvidence.nativeSuggestions(retained.evidence),
                            "native_recognition" to retained.evidence))
                    resolutionStore.markAutomationState(image,"review_pending",true,false,true)
                }
            return
        }
        // The exact committed move is a historical fact even if its owner
        // switch changes after the remote operation. Reconcile only the
        // verified destination and never initiate another mutation here.
        database.writableDatabase.transaction(exclusive=false){
            val live=readNexusRatingSource(this,image)?:return@transaction
            if(live.uri!=move["uri"]||live.account!=source.account||live.remoteId!=source.remoteId||live.bytes!=source.bytes||
                live.sha256!=source.sha256||live.checksum!=source.checksum||nexusArtworkCatalogStore().hasSourceConflict(image))return@transaction
            val nextRevision=ReviewProcessing.revision(image,live)?:return@transaction
            // Move existing exact receipt revision joins, not the recognition
            // outputs or population/owner learning themselves.
            if(nextRevision!=revision){
                for((table,fields,proofField) in listOf(
                    Triple("fusion_owner_analysis_evidence","proof,score,suggestions,abstained","proof"),
                    Triple("fusion_native_recognition_evidence","proof,evidence","proof"),
                    Triple("fusion_e08_feature_projection_state","prior_proof,source_sha,learning_allowed,image_required,subject_required","prior_proof"),
                    Triple("fusion_e08_feature_recovery","prior_proof,source_sha,features","prior_proof")))
                    execSQL("INSERT OR IGNORE INTO $table(image_id,source_revision,edition,authority,$fields) "+
                        "SELECT image_id,?,edition,authority,$fields FROM $table WHERE image_id=? AND source_revision=? AND $proofField=?",
                        arrayOf(nextRevision,image,revision,saved.receipt))
                execSQL("UPDATE fusion_e08_recognition_attempt_scope SET source_revision=? WHERE image_id=? AND source_revision=?",
                    arrayOf(nextRevision,image,revision))
                execSQL("UPDATE fusion_native_series_membership SET source_revision=? WHERE image_id=? AND source_revision=? AND source_sha=?",
                    arrayOf(nextRevision,image,revision,source.sha256))
            }
            resolutionStore.markAutomationState(image,"complete",true,true,false)
            execSQL("UPDATE review_items SET status='auto_resolved',last_updated_ms=? WHERE image_id=? AND review_type='owner_analysis_review' AND status='pending'",
                arrayOf(System.currentTimeMillis(),image))
        }
    }

    /** Recover the owner's existing explicit ratings from retained current
     * evidence once, by keyset. No original read or catalogue regeneration.
     * Newly rated or newly verified originals enter through the normal live
     * edit/fingerprint path; this only migrates historical supervision. */
    internal fun recoverHistoricalPersonalRatings(generation:Long,stop:()->Boolean):Boolean {
        ensureInitialized()
        val progress=appContext.getSharedPreferences("core_personal_rating_history_v1",Context.MODE_PRIVATE)
        if(progress.getBoolean("complete",false))return false
        fun active()=!stop()&&!Thread.currentThread().isInterrupted&&automationRunIsCurrent(generation)
        if(!active())return false
        val after=progress.getInt("after",0)
        val rows=database.readableDatabase.rawQuery("""SELECT p.image_id,i.uri
            FROM fusion_image_profiles p JOIN images i ON i.image_id=p.image_id AND i.uri=p.source_uri
            WHERE p.image_id>? AND p.rating BETWEEN -100 AND 100 AND i.active=1
            AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}
            ORDER BY p.image_id LIMIT 32""",arrayOf(after.toString())).use{cursor->
            buildList{while(cursor.moveToNext())add(cursor.getInt(0) to cursor.getString(1))}
        }
        val learner=personalLearner(appContext)
        for((id,uri) in rows){
            if(!active())return false
            synchronized(ratingEditLock){
                database.writableDatabase.transaction(exclusive=false){
                    val sample=personalInput(this,id,uri)
                    val revision=ReviewProcessing.revision(id,sample?.source)
                    if(active()&&sample?.manual!=null&&revision!=null&&
                        (sample.tags.isNotEmpty()||ArtworkVisualPreferenceModel.valid(sample.pixels))){
                        learner.revise(id,sample.manual,0,sample.tags,sample.pixels,
                            reusePriorVisual=false,sourceRevision=revision)
                    }
                }
            }
            if(!active())return false
            if(commitAutomationResult(generation){check(progress.edit().putInt("after",id).commit())}==null)return false
        }
        if(rows.size<32){
            if(commitAutomationResult(generation){check(progress.edit().putBoolean("complete",true).commit())}==null)return false
            if(active())runCatching{nexusLearnedRecommendationPreferences()}
            return false
        }
        if(active())runCatching{nexusLearnedRecommendationPreferences()}
        return active()
    }

    /** Exact byte fingerprints, geometry and conservative duplicate review
     * do not need a semantic model. Keep this durable work separate from
     * the inference cursor and never certify completed recognition. */
    internal data class IndependentFingerprintSlice(val completed:Int,val more:Boolean,val retryAt:Long=0L)
    internal fun prepareIndependentFingerprints(generation:Long,allowCloud:Boolean,accounts:Set<String>?,
                                               stop:()->Boolean):IndependentFingerprintSlice{
        ensureInitialized()
        if(!automationRunIsCurrent(generation)||stop())return IndependentFingerprintSlice(0,false)
        val prefs=appContext.getSharedPreferences("core_independent_fingerprints",Context.MODE_PRIVATE)
        val cursor=prefs.getInt("after",0)
        val cloud="i.uri LIKE 'content://com.asterion.nexus.terabox.documents/%'"
        val args=ArrayList<String>()
        args.add(cursor.toString())
        val scope=when{
            !allowCloud||accounts?.isEmpty()==true->" AND NOT ($cloud)"
            accounts!=null->{
                args.addAll(accounts.sorted())
                " AND (NOT ($cloud) OR EXISTS(SELECT 1 FROM nexus_artwork_catalog_bindings nb "+
                    "WHERE nb.image_id=i.image_id AND nb.account IN ("+accounts.joinToString(","){"?"}+")))"
            }
            else->""
        }
        val candidates=database.readableDatabase.rawQuery("""SELECT i.image_id FROM images i
            WHERE i.image_id>? AND i.active=1 AND i.size_bytes>0 AND i.mime_type LIKE 'image/%'
              AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE} AND ${NexusArtworkCatalogStore.VISUAL_BINDING}
              AND (NOT EXISTS(SELECT 1 FROM fusion_image_fingerprints f WHERE f.image_id=i.image_id
                  AND ${FusionArtworkOrder.currentFingerprint}) OR
                  (EXISTS(SELECT 1 FROM fusion_image_fingerprints f WHERE f.image_id=i.image_id
                    AND ${FusionArtworkOrder.currentFingerprint} AND f.personal_visual_json IS NULL)
                   AND EXISTS(SELECT 1 FROM fusion_image_profiles p WHERE p.image_id=i.image_id
                    AND p.source_uri=i.uri AND p.rating BETWEEN -100 AND 100
                    AND instr(p.metadata_json,'"precision_overall_set":true')>0)))"""+scope+" ORDER BY i.image_id LIMIT 8",
            args.toTypedArray()).use{r->buildList{while(r.moveToNext())add(r.getInt(0))}}
        fun current()=!stop()&&!Thread.currentThread().isInterrupted&&automationRunIsCurrent(generation)
        fun advance(id:Int)=commitAutomationResult(generation){check(prefs.edit().putInt("after",id).commit())}!=null
        if(candidates.isEmpty()){
            advance(0)
            return IndependentFingerprintSlice(0,false)
        }
        val deadline=SystemClock.elapsedRealtime()+45_000L
        var completed=0
        for(id in candidates){
            if(!current())return IndependentFingerprintSlice(completed,false)
            if(completed>0&&SystemClock.elapsedRealtime()>=deadline)return IndependentFingerprintSlice(completed,true)
            autonomousImageGate.lockInterruptibly()
            var staged:File?=null
            try{
                if(!current())return IndependentFingerprintSlice(completed,false)
                val selected=nexusRatingSource(id)
                val record=repository.getImageRecordsByIds(listOf(id)).firstOrNull()
                if(selected==null||record==null||nexusArtworkCatalogStore().hasSourceConflict(id)){
                    if(!advance(id))return IndependentFingerprintSlice(completed,false)
                    continue
                }
                val source=if(requiresAiStaging(record.uri))stageAiImageSource(id,record.uri,record.filename,
                    record.sizeBytes?:0L,exactReview=true)else null
                staged=source?.file
                if(source!=null&&staged==null){
                    if(AutomationSourcePolicy.unavailable(source.errorCode)||source.errorCode==AutomationSourcePolicy.STAGING_STORAGE)
                        return IndependentFingerprintSlice(completed,true,source.retryAtMs.takeIf{it>0L}?:System.currentTimeMillis()+60_000L)
                    if(!advance(id))return IndependentFingerprintSlice(completed,false)
                    continue
                }
                if(!current())return IndependentFingerprintSlice(completed,false)
                // No model, tags, identity or organization approval are
                // invented here. The same verified original preflight used
                // by Core owns SHA, dimensions and duplicate referrals.
                val result=automationImagePreflight(id,selected,staged,source?.sha256,null){publish->
                    if(!current())null else commitAutomationResult(generation,publish)
                }
                val fresh=nexusRatingSource(id)
                if(current()&&fresh!=null&&selected.matchesRevision(fresh)&&fresh.sha256!=null){
                    refreshArtworkPreference(id,expected=fresh,stillCurrent=::current)
                    completed++
                }
                if(!advance(id))return IndependentFingerprintSlice(completed,false)
            }finally{
                staged?.delete()
                autonomousImageGate.unlock()
            }
        }
        if(candidates.size<8){advance(0);return IndependentFingerprintSlice(completed,false)}
        return IndependentFingerprintSlice(completed,true)
    }

    /** Similar/copy lookup only needs the original fingerprint. If the
     * independent catalogue pass has not reached this particular file, read
     * its exact bound bytes using the same serialized preflight. This never
     * invokes Analysis, estimates a rating, or moves an original. */
    fun nexusPrepareComparisonFingerprint(imageId:Int,expected:NexusRatingSource,
                                          personalEvidence:Boolean=false):NexusRatingSource?{
        ensureInitialized()
        fun ready(selected:NexusRatingSource):Boolean {
            if(selected.sha256==null)return false
            if(!personalEvidence)return true
            return database.readableDatabase.rawQuery("""SELECT 1 FROM fusion_image_fingerprints f
                JOIN images i ON i.image_id=f.image_id
                WHERE f.image_id=? AND f.sha256=? AND ${FusionArtworkOrder.currentFingerprint}
                AND f.personal_visual_json IS NOT NULL""",
                arrayOf(imageId.toString(),selected.sha256)).use{it.moveToFirst()}
        }
        nexusRatingSource(imageId)?.takeIf{expected.matchesRevision(it)&&ready(it)}?.let{return it}
        autonomousImageGate.lockInterruptibly()
        var staged:File?=null
        try{
            if(Thread.currentThread().isInterrupted)return null
            val selected=nexusRatingSource(imageId)?.takeIf{expected.matchesRevision(it)}?:return null
            if(ready(selected))return selected
            val record=repository.getImageRecordsByIds(listOf(imageId)).firstOrNull()?:return null
            if(nexusArtworkCatalogStore().hasSourceConflict(imageId)||record.uri!=selected.uri||
                record.sizeBytes!=selected.bytes)return null
            if(AutomationSourcePolicy.isCloud(record.uri)&&!nexusArtworkCatalogStore().matchesVerifiedBoundOriginal(
                    imageId,selected.uri,selected.account?:return null,selected.path?:return null,
                    selected.remoteId?:return null,selected.bytes?:return null,selected.checksum?:return null))return null
            val source=if(requiresAiStaging(record.uri))stageAiImageSource(imageId,record.uri,record.filename,
                record.sizeBytes?:0L,exactReview=true)else null
            staged=source?.file
            if(source!=null&&staged==null)return null
            automationImagePreflight(imageId,selected,staged,source?.sha256,null){publish->
                if(Thread.currentThread().isInterrupted)null else publish()
            }
            return nexusRatingSource(imageId)?.takeIf{selected.matchesRevision(it)&&it.sha256!=null}?.also{
                if(personalEvidence&&!Thread.currentThread().isInterrupted)
                    refreshArtworkPreference(imageId,expected=it)
            }
        }finally{
            staged?.delete()
            autonomousImageGate.unlock()
        }
    }

    private sealed interface AutomationImagePreflight {
        data class Ready(val original: NexusRatingSource) : AutomationImagePreflight
        data class Terminal(val outcome: Map<String, Any>) : AutomationImagePreflight
    }

    private data class DuplicatePreflightPass(
        val generation: Long, val step: AutomationSourcePolicy.CompletionStep, val producer: String,
    )

    private fun automationImagePreflight(
        imageId: Int, expected: NexusRatingSource, stagedRemote: File?,
        stagedSha256: String?, ticket: CoreArtworkFallbackPolicy.Ticket,
        completionStep: AutomationSourcePolicy.CompletionStep?,
    ): AutomationImagePreflight = automationImagePreflight(imageId, expected, stagedRemote, stagedSha256,
        ticket.generation?.let { generation -> completionStep?.let {
            DuplicatePreflightPass(generation,it,CoreAutomationCompletionStore.duplicateProducer(ticket))
        } }) {
        withCoreArtworkAuthority(ticket, it)
    }

    private fun automationImagePreflight(
        imageId: Int, expected: NexusRatingSource, stagedRemote: File?,
        stagedSha256: String?, duplicatePass: DuplicatePreflightPass?,
        trainingOnly:Boolean=false,
        trainingSignal:android.os.CancellationSignal?=null,
        publish: (() -> AutomationImagePreflight) -> AutomationImagePreflight?,
    ): AutomationImagePreflight {
        fun displaced() = AutomationImagePreflight.Terminal(automationFingerprintSourceChanged())
        fun interrupted() = AutomationImagePreflight.Terminal(interruptedAutomationResult())
        val record = repository.getImageRecordsByIds(listOf(imageId)).firstOrNull() ?: return displaced()
        // The Stage belongs to the admitted catalogue row even on the first
        // fingerprint, not whichever revision now uses the same ID and URI.
        val selected = nexusRatingSource(imageId)
            ?.takeIf { expected.matchesRevision(it) && it.uri == record.uri && it.bytes == record.sizeBytes }
            ?: return displaced()
        val parsed = Uri.parse(record.uri)
        val localFile = stagedRemote ?: parsed.takeIf { it.scheme.equals("file", true) }
            ?.path?.let(::File)
        val inspection = if (localFile != null) {
            ImageFingerprinting.inspectLocal(localFile, record.sizeBytes ?: 0L,
                stagedSha256.takeIf { stagedRemote != null },trainingSignal)
        } else {
            ImageFingerprinting.inspect(
                storage = storageProvider, uri = record.uri,
                reportedSizeBytes = record.sizeBytes ?: 0L,
                cancellation=trainingSignal,
            )
        }
        if (Thread.currentThread().isInterrupted||trainingSignal?.isCanceled==true) return interrupted()
        val fingerprint = inspection.fingerprint
        if (selected.sha256 != null && fingerprint != null && fingerprint.sha256 != selected.sha256)
            return displaced()

        // File I/O is over. Check and write against the same SQLite snapshot:
        // the source catalogue has its own writer, independent of Core's run lock.
        return publish {
            database.writableDatabase.transaction(exclusive = false) {
                val current = nexusRatingSource(imageId) ?: return@transaction displaced()
                val sameBytes = current.sha256 == null || fingerprint?.sha256 == current.sha256 ||
                    (fingerprint == null && current == selected)
                if (!selected.matchesRevision(current) || !sameBytes ||
                    nexusArtworkCatalogStore().hasSourceConflict(imageId)) return@transaction displaced()
                val outcome = applyAutomationImageInspection(imageId, record, current, inspection,trainingOnly) { peerId, notice ->
                    val pass = duplicatePass ?: return@applyAutomationImageInspection
                    check(pass.step.imageId == imageId)
                    val owner = completionPassOwner(pass.generation,remember=true)
                        ?: error("The exact comparison pass owner is unavailable.")
                    val link = CoreAutomationCompletionStore.DuplicateLink(imageId,peerId,notice.id)
                    CoreAutomationCompletionStore.save(this,owner,pass.step,
                        CoreAutomationCompletionStore.bindDuplicateReferral(link,notice.pairRevision,pass.producer))
                }
                if (outcome != null) return@transaction AutomationImagePreflight.Terminal(outcome)
                val original = nexusRatingSource(imageId)?.takeIf {
                    // Legacy rows without a verified extent or clock can
                    // finish analysis, but cannot supply a visual cache key.
                    fingerprint != null && current.matchesRevision(it) &&
                        (it.sha256 == null || it.sha256 == fingerprint.sha256)
                } ?: return@transaction displaced()
                AutomationImagePreflight.Ready(original)
            }
        } ?: interrupted()
    }

    private fun automationFingerprintSourceChanged(): Map<String, Any> =
        mapOf("ok" to false, "status" to "source_identity_conflict",
            "automation_state" to "retry_required", "automation_skipped" to 1,
            "message" to "Source changed during fingerprint validation; previous evidence retained.")

    private fun applyAutomationImageInspection(
        imageId: Int,
        record: LocalRepository.ImageRecord,
        selected: NexusRatingSource,
        inspection: ImageFingerprintInspection,
        trainingOnly:Boolean=false,
        saveDuplicateReferral: (Int, ExactNotice) -> Unit,
    ): Map<String, Any>? {
        if (inspection.status == "unreadable") {
            if(trainingOnly)return mapOf("ok" to false,"status" to "training_source_unavailable",
                "message" to "Original unavailable for learning; existing filing and Review unchanged.")
            // Loss of SAF permission and cloud-provider outages can look like
            // missing files. An unreadable source must never be retired.
            val sourceProvider = Uri.parse(record.uri).authority?.take(80).orEmpty().ifBlank {
                if (TeraBoxUris.isTeraBox(record.uri)) "terabox" else "local_file"
            }
            val failureCode = inspection.failureCode.ifBlank { "stream_or_decode_unavailable" }
            val message = "Image source unavailable (provider=$sourceProvider, code=$failureCode); original retained for retry."
            resolutionStore.recordProcessing(imageId,ReviewProcessing.Attempt("source_unavailable",
                ReviewProcessing.revision(imageId,selected),emptySet(),
                mapOf("source_open" to ReviewProcessing.stage(failureCode)),"Original unavailable for analysis."))
            resolutionStore.markAutomationState(
                imageId = imageId, state = "retry_required",
                pipelineComplete = false, organizationComplete = false,
                needsReview = true, lastError = message,
            )
            return mapOf(
                "ok" to false, "status" to "retry_required", "message" to message,
                "automation_stage_failures" to 0,
                "automation_state" to "retry_required", "automation_skipped" to 1,
                "source_provider" to sourceProvider, "source_failure_code" to failureCode,
            )
        }

        val fingerprint = inspection.fingerprint
        if (inspection.status == "invalid_image" || fingerprint == null) {
            if(trainingOnly)return mapOf("ok" to false,"status" to "training_source_undecodable",
                "message" to "The original could not be decoded for learning; existing filing and Review unchanged.")
            resolutionStore.recordProcessing(imageId,ReviewProcessing.Attempt("unreadable_image",
                ReviewProcessing.revision(imageId,selected),emptySet(),
                mapOf("decode" to ReviewProcessing.stage(inspection.failureCode.ifBlank{"native_decoder_rejected_source"})),
                "Image decoding failed; original retained for review."))
            resolutionStore.markAutomationState(
                imageId = imageId, state = "review_pending",
                pipelineComplete = false, organizationComplete = false,
                needsReview = true, lastError = "Image decoding failed.",
            )
            return mapOf(
                "ok" to false, "status" to "corrupt_review_pending",
                "message" to "Original image preserved; decoding issue sent to Review.",
                "workflow" to mapOf("queued_for_review" to true),
                "organization" to mapOf("ok" to true, "status" to "unchanged"),
                "automation_stage_failures" to 0,
                "automation_state" to "review_pending",
            )
        }

        if (!nexusRecordImageGeometry(imageId, selected, fingerprint.width, fingerprint.height))
            return automationFingerprintSourceChanged()
        if(!trainingOnly&&(selected.sha256==null||selected.sha256==fingerprint.sha256)){
            val revision=ReviewProcessing.revision(imageId,selected)
            if(revision!=null)for(type in listOf("source_unavailable","unreadable_image")){
                resolutionStore.recordProcessing(imageId,ReviewProcessing.Attempt(type,revision,
                    setOf("source_open","decode"),emptyMap(),"Original decoded."))
            }
        }
        // Train acquires each actual SHA once; it is not the Core
        // duplicate/visual-variant organization pass. Do not make a human
        // referral from merely selecting a training original.
        fun duplicatesEnabled()=!trainingOnly&&NexusAutomationPolicy.enabled(appContext,NexusAutomationPolicy.Feature.DUPLICATES)
        val exact = if(!duplicatesEnabled())null else resolutionStore.findExactDuplicate(imageId, fingerprint.sha256)
        val visual = if (duplicatesEnabled()&&exact == null) {
            resolutionStore
                .perceptualDuplicateCandidates(
                    imageId = imageId,
                    width = fingerprint.width,
                    height = fingerprint.height,
                )
                .firstOrNull { candidate ->
                    ImageFingerprinting.isConservativeVisualDuplicate(
                        current = fingerprint,
                        candidate = candidate,
                    )
                }
        } else {
            null
        }
        // A perceptual hash compares luminance patterns, not skin palette,
        // character variants, clothing recolors or minor composition changes.
        // A visually similar work is a distinct original until the owner says
        // otherwise: continue rating + full Fusion tagging. It is never a dupe.
        if (visual != null&&duplicatesEnabled()) {
            resolutionStore.queueReview(
                imageId = imageId,
                reviewType = "visual_variant",
                reason = "Visually similar to image #${visual.imageId}; both originals retained. " +
                    "You can describe the visible difference and keep them independent.",
                payload = mapOf(
                    "duplicate_of_image_id" to visual.imageId,
                    "similarity_kind" to "perceptual_only",
                    "action" to "compare_not_duplicate",
                ),
            )
        }
        val duplicate = exact
        if (duplicate != null&&duplicatesEnabled()) {
            if(!resolutionStore.upsertImageFingerprint(
                imageId = imageId, sha256 = fingerprint.sha256,
                perceptualHash = fingerprint.perceptualHash,
                width = fingerprint.width, height = fingerprint.height,
                sizeBytes = fingerprint.sizeBytes,
                sourceModifiedMs=selected.modified,capturedLocal=fingerprint.capturedLocal,personalVisual=fingerprint.personalVisual,
                sourceCurrent={selected.matchesRevision(nexusRatingSource(imageId))},
            )) return automationFingerprintSourceChanged()
            val first=nexusRatingSource(imageId) ?: return automationFingerprintSourceChanged()
            val second=nexusRatingSource(duplicate.imageId) ?: return automationFingerprintSourceChanged()
            if(first.sha256!=fingerprint.sha256 || second.uri!=duplicate.uri ||
                nexusArtworkCatalogStore().hasSourceConflict(duplicate.imageId))
                return automationFingerprintSourceChanged()
            if(!duplicatesEnabled())return null
            val notice=queueExactComparison(imageId,first,duplicate.imageId,second)
                ?:return automationFingerprintSourceChanged()
            if(!notice.pending)return null
            resolutionStore.markAutomationState(
                imageId = imageId, state = "review_pending",
                pipelineComplete = false, organizationComplete = false,
                needsReview = true, lastError = "Exact duplicate requires owner review; original retained.",
            )
            saveDuplicateReferral(duplicate.imageId,notice)
            return mapOf(
                "ok" to true, "status" to "duplicate_review_pending",
                "message" to "Exact duplicate retained for owner comparison; no file moved or deleted.",
                "duplicate_kind" to "exact",
                "duplicate_of_image_id" to duplicate.imageId,
                "duplicate_of_uri" to duplicate.uri,
                "workflow" to mapOf("queued_for_review" to true),
                "organization" to mapOf("ok" to true, "status" to "unchanged"),
                "automation_stage_failures" to 0,
                "automation_state" to "review_pending",
            )
        }

        if(!resolutionStore.upsertImageFingerprint(
            imageId = imageId,
            sha256 = fingerprint.sha256,
            perceptualHash = fingerprint.perceptualHash,
            width = fingerprint.width,
            height = fingerprint.height,
            sizeBytes = fingerprint.sizeBytes,
            sourceModifiedMs=selected.modified,capturedLocal=fingerprint.capturedLocal,personalVisual=fingerprint.personalVisual,
            sourceCurrent={selected.matchesRevision(nexusRatingSource(imageId))},
        )) return automationFingerprintSourceChanged()
        return null
    }

    internal data class ExactNotice(val id:Long,val pending:Boolean,val pairRevision:String)

    /** A late fingerprint of the older image and a later re-scan of the
     * newer image must identify the same pair. Keep the existing high-ID
     * first order so already confirmed decisions still match. */
    internal fun queueExactComparison(leftId:Int,left:NexusRatingSource,
                                      rightId:Int,right:NexusRatingSource):ExactNotice? {
        ensureInitialized()
        if(leftId==rightId || left.uri==right.uri || left.sha256?.matches(Regex("[a-f0-9]{64}"))!=true ||
            left.sha256!=right.sha256 || (left.bytes?:0L)<=0L || left.bytes!=right.bytes ||
            (left.account!=null && left.account==right.account && left.remoteId==right.remoteId))return null
        val firstId=maxOf(leftId,rightId)
        val secondId=minOf(leftId,rightId)
        val first=if(firstId==leftId)left else right
        val second=if(firstId==leftId)right else left
        val revision=FusionDuplicateConsolidation.revision(firstId,first,secondId,second)
        return database.writableDatabase.transaction(exclusive=false) {
            if(nexusRatingSource(firstId)!=first || nexusRatingSource(secondId)!=second)return@transaction null
            resolutionStore.queueReview(
                imageId = firstId, reviewType = "duplicate_candidate",
                reason = "Exact bytes also exist as image $secondId; both originals retained for your decision.",
                payload = mapOf(
                    "duplicate_kind" to "exact",
                    "duplicate_of_image_id" to secondId,
                    "duplicate_of_uri" to second.uri,
                    "pair_revision" to revision,
                    "action" to "compare_originals",
                    "owner_approval_required" to true,
                ),
            )
            rawQuery("""SELECT review_id,status,payload_json FROM review_items WHERE image_id=?
                AND review_type='duplicate_candidate' AND image_uri=? AND comparison_key=?""",
                arrayOf(firstId.toString(),first.uri,revision)).use{r->
                check(r.moveToFirst() && JSONObject(r.getString(2)).optString("pair_revision")==revision)
                ExactNotice(r.getLong(0),r.getString(1)=="pending",revision)
            }
        }
    }

    private data class NativeTaggerModel(
        val id: String, val version: String, val labels: List<String>, val packageHash: String,
        val matchingTaxonomyLabels: Int,
    )

    private const val OWNER_ANALYSIS_ORIGINAL_LIMIT = "owner_analysis_original_limit"

    /** Separate owner-signed analyzer path using the same exact Core original
     * staging, account/fingerprint proof, saved pass, and review progression. */
    private fun runOwnerArtworkAnalysis(
        imageId: Int, selected: NexusRatingSource?, generation: Long?,
        completionStep: AutomationSourcePolicy.CompletionStep?, ref: CoreOwnerArtworkAnalysis.Ref,
        retryReview: OwnerReviewTicket? = null,
        trainingOnly:Boolean=false,
        trainingSignal:android.os.CancellationSignal?=null,
    ): Map<String, Any> {
        require(!trainingOnly||(generation==null&&completionStep==null&&retryReview==null))
        require(trainingSignal==null||trainingOnly)
        trainingSignal?.throwIfCanceled()
        if(generation!=null&&!automationRecognitionEnabled())return interruptedAutomationResult()
        val port = ownerArtworkAnalysis ?: return holdForSelectedOwnerAnalysis()
        if (withOwnerArtworkAnalysis(ref,generation, remember = true) { true } != true)
            return holdForSelectedOwnerAnalysis()
        val admission = nexusRatingSource(imageId) ?: return automationFingerprintSourceChanged()
        if (selected?.matchesRevision(admission) == false ||
            (AutomationSourcePolicy.isCloud(admission.uri) && admission.account.isNullOrBlank()))
            return automationFingerprintSourceChanged()
        val record = repository.getImageRecordsByIds(listOf(imageId)).firstOrNull()
            ?: return automationFingerprintSourceChanged()
        if (record.uri != admission.uri || record.sizeBytes != admission.bytes ||
            (record.modifiedAtMs ?: record.lastModifiedMs) != admission.modified)
            return automationFingerprintSourceChanged()
        val signal = trainingSignal ?: android.os.CancellationSignal()
        val request = OwnerAnalysisCall(ref,generation,signal)
        check(activeOwnerArtworkAnalysis.compareAndSet(null,request))
        var verified = admission
        var temporary: File? = null
        fun scopeCurrent() = !Thread.currentThread().isInterrupted &&
            !signal.isCanceled && (generation==null||automationRecognitionEnabled())&& ownerArtworkAnalysisCurrent(ref,generation)
        fun current() {
            if (!scopeCurrent() || !verified.matchesRevision(nexusRatingSource(imageId)))
                throw android.os.OperationCanceledException()
        }
        try {
            current()
            // Reject an unreadable or displaced edition before opening the
            // owner's original. No fallback is substituted after selection.
            val maximumOriginal = try {
                port.verify(ref,signal,::current).also { require(it > 0) }
            }
            catch (cancelled: android.os.OperationCanceledException) { return interruptedAutomationResult() }
            catch (failure: Exception) {
                if (!scopeCurrent()) return interruptedAutomationResult()
                if (failure is android.database.sqlite.SQLiteException) throw failure
                return holdForSelectedOwnerAnalysis()
            }
            current()
            fun overGrant() = mapOf("ok" to false, "status" to OWNER_ANALYSIS_ORIGINAL_LIMIT,
                "message" to "This original exceeds the selected Analysis edition’s verified input allowance. The original was kept.")
            // Apply this edition’s existing signed allowance before reading or
            // staging the original. Never substitute a resized file or preview.
            if ((admission.bytes ?: 0L) > maximumOriginal) return overGrant()
            val staged = if (requiresAiStaging(admission.uri))
                stageAiImageSource(imageId,admission.uri,record.filename,admission.bytes ?: 0L,
                    maximumBytes = maximumOriginal, cancellation=trainingSignal) else null
            temporary = staged?.file
            current()
            if (staged != null && temporary == null) {
                if (staged.errorCode == OWNER_ANALYSIS_ORIGINAL_LIMIT) return overGrant()
                val provider = Uri.parse(admission.uri).authority.orEmpty().ifBlank { "local_file" }
                if (staged.errorCode == AutomationSourcePolicy.STAGING_STORAGE)
                    return mapOf("ok" to false, "status" to AutomationSourcePolicy.STAGING_STORAGE,
                        "message" to "Waiting for storage for the same selected original.")
                if (AutomationSourcePolicy.unavailable(staged.errorCode))
                    return mapOf("ok" to false, "status" to "source_offline",
                        "source_failure_code" to staged.errorCode, "source_provider" to provider,
                        "source_retry_at_ms" to staged.retryAtMs, "automation_skipped" to 1)
                return automationFingerprintSourceChanged()
            }

            if (temporary == null && Uri.parse(admission.uri).takeIf { it.scheme.equals("file",true) }
                    ?.path?.let { File(it).length() > maximumOriginal } == true) return overGrant()

            val duplicatePass = if (generation != null && completionStep != null)
                DuplicatePreflightPass(generation,completionStep,CoreAutomationCompletionStore.duplicateProducer(ref)) else null
            val input = when (val preflight = automationImagePreflight(imageId,admission,temporary,staged?.sha256,duplicatePass,trainingOnly,trainingSignal) {
                    publish -> if(scopeCurrent())withOwnerArtworkAnalysis(ref,generation){
                        if(scopeCurrent())publish()else AutomationImagePreflight.Terminal(interruptedAutomationResult())
                    }else null
                }) {
                is AutomationImagePreflight.Ready -> preflight.original
                is AutomationImagePreflight.Terminal -> return preflight.outcome
            }
            verified = input
            current()
            val file = temporary ?: Uri.parse(input.uri).takeIf { it.scheme.equals("file",true) }
                ?.path?.let(::File) ?: return mapOf("ok" to false,"status" to "verified_stage_unavailable")
            val sha = input.sha256 ?: return automationFingerprintSourceChanged()
            val bytes = input.bytes?.takeIf { it > 0L } ?: return automationFingerprintSourceChanged()
            if(trainingOnly&&CoreOwnerArtworkEvidence.alreadyObserved(database.readableDatabase,ref,imageId,
                    ReviewProcessing.revision(imageId,input),sha))return mapOf("ok" to true,
                "status" to "native_learning_duplicate","native_population_acquired" to false,
                "message" to "Exact original visual acquisition already retained.")
            // The raw learned route has its own verified static-raster
            // decoder; the signed native original format contract must not
            // incorrectly prevent that route from observing other formats.
            val ordinaryRaster=port.ordinaryRasterAdmission(ref,file,signal,::current)
            val mime=CoreE08OriginalAdmission.mime(ordinaryRaster){
                android.graphics.BitmapFactory.Options().also {
                    it.inJustDecodeBounds = true
                    android.graphics.BitmapFactory.decodeFile(file.path,it)
                }.outMimeType
            }.orEmpty()
            if (mime.isEmpty()) {
                if(trainingOnly)return mapOf("ok" to false,"status" to "training_source_undecodable",
                    "message" to "Unsupported training original retained without changing Core filing or Review.")
                if (retryReview != null) return mapOf("ok" to false, "status" to "unreadable_image",
                    "message" to "The original was retained; its format is not supported by this Analysis.")
                return withOwnerArtworkAnalysis(ref,generation) {
                    if (Thread.currentThread().isInterrupted || signal.isCanceled)
                        return@withOwnerArtworkAnalysis interruptedAutomationResult()
                    val pass = if (generation != null && completionStep != null)
                        completionPassOwner(generation,remember=true) else null
                    database.writableDatabase.transaction(exclusive = false) {
                        val live = readNexusRatingSource(this,imageId)
                        if (input != live || nexusArtworkCatalogStore().hasSourceConflict(imageId))
                            return@transaction automationFingerprintSourceChanged()
                        val revision = ReviewProcessing.revision(imageId,input)
                            ?: return@transaction automationFingerprintSourceChanged()
                        resolutionStore.recordProcessing(imageId,ReviewProcessing.Attempt(
                            "unreadable_image",revision,emptySet(),
                            mapOf("decode" to "unsupported_native_original"),
                            "The selected Analysis edition needs a supported image format. Original retained."))
                        resolutionStore.markAutomationState(imageId,"review_pending",false,false,true)
                        // This exits before native inference. If Android stops
                        // before the prefs cursor write, the row is no longer
                        // eligible, so preserve the referral with that write.
                        if (pass != null && completionStep != null)
                            CoreAutomationCompletionStore.save(this,pass,completionStep,
                                CoreAutomationCompletionStore.bindUnsupportedOwnerOriginal(revision,ref))
                        ownerArtworkReview("Selected original has no supported Analysis format.")+
                            mapOf("native_acquisition_status" to "unsupported-original-format")
                    }
                } ?: interruptedAutomationResult()
            }
            if (generation != null) updateAutomationStage("Analysing exact original #$imageId with Asterion Analysis",generation)
            val concepts=if(port.usesNativeRecognition(ref))CoreOwnerArtworkEvidence.conceptSnapshot(database.readableDatabase,ref) else null
            val priorDecision=if(generation!=null&&completionStep!=null&&retryReview==null&&port.usesNativeRecognition(ref))
                readyOwnerRoute(imageId) else null
            val junkDecision=if(port.usesNativeRecognition(ref))CoreE08Junk.decision(database.readableDatabase,imageId,input)else null
            val priorOutput=if(priorDecision!=null||junkDecision==false)run {
                val revision=ReviewProcessing.revision(imageId,input)?:return@run null
                val retained=CoreOwnerArtworkEvidence.retainedLearning(database.readableDatabase,ref,imageId,revision)?:return@run null
                val saved=CoreOwnerArtworkEvidence.read(database.readableDatabase,imageId,revision,ref)?:return@run null
                if(retained.proof!=saved.receipt)return@run null
                if(priorDecision!=null&&(saved.abstained||analysisReviewKey(revision,ref,saved.receipt)!=priorDecision.key))return@run null
                val evidence=JSONObject(retained.evidence)
                if(evidence.optJSONObject("original")?.optString("sha256")!=sha)return@run null
                if(database.readableDatabase.rawQuery("SELECT 1 FROM nx_e08_semantic_inference_cursor WHERE image_id=? AND finished=0",
                    arrayOf(imageId.toString())).use{it.moveToFirst()})return@run null
                val reuseRoute=if(priorDecision==null){
                    if(evidence.optString("recognitionRosterDigest")!=port.recognitionRoster(ref)||
                        evidence.optString("recognitionReviewDigest")!=concepts?.reviewDigest.orEmpty())return@run null
                    CoreE08Junk.retainedRoute(evidence)?.takeIf{port.routeCurrent(ref,it)}
                }else null
                CoreOwnerArtworkAnalysis.Result(ref.edition,sha,saved.receipt,emptyList(),saved.score,saved.abstained,retained.evidence,reuseRoute)
            }else null
            val output = priorOutput ?: port.analyze(ref,CoreOwnerArtworkAnalysis.Original(file,sha,bytes,mime,
                reviewedConceptSnapshot=concepts,analysisImageId=imageId),signal,::current)
            current()
            val semanticReceipt=output.nativeRecognition?.let(::JSONObject)
            if(semanticReceipt!=null&&CoreE08InferredImageObservations.requiresSubjectRestart(database.readableDatabase,imageId,sha,output.receiptSha,semanticReceipt)){
                val retained=withOwnerArtworkAnalysis(ref,generation){
                    database.writableDatabase.transaction(exclusive=false){
                        current()
                        if(input!=nexusRatingSource(imageId)||output.edition!=ref.edition||output.sourceSha!=sha||
                            nexusArtworkCatalogStore().hasSourceConflict(imageId))return@transaction false
                        CoreE08InferredImageObservations.restartSubjectWindow(this,imageId)
                        true
                    }
                }==true
                if(!retained)return interruptedAutomationResult()
                return mapOf("ok" to true,"status" to "semantic_retrieval_pending","automation_state" to "observation_saved",
                    "automation_skipped" to 1,"message" to "Signed subject correspondence changed; resuming the exact semantic roster from its first window.")
            }
            if(CoreE08InferredImageObservations.hasPendingPage(output.nativeRecognition)){
                // Partial semantic evidence is durable without replacing a
                // previous exact signed identity, dispatching a move, or
                // opening Review solely because of a resource window.
                val body=JSONObject(checkNotNull(output.nativeRecognition)).getJSONObject("ordinarySemanticCandidates")
                val retained=withOwnerArtworkAnalysis(ref,generation){
                    database.writableDatabase.transaction(exclusive=false){
                        current()
                        if(input!=nexusRatingSource(imageId)||output.edition!=ref.edition||output.sourceSha!=sha||
                            nexusArtworkCatalogStore().hasSourceConflict(imageId))return@transaction false
                        CoreE08InferredImageObservations.replace(this,imageId,sha,output.receiptSha,body)
                        CoreE08InferredImageObservations.stageSubjects(this,imageId,sha,checkNotNull(semanticReceipt))
                        true
                    }
                }==true
                if(!retained)return interruptedAutomationResult()
                return mapOf("ok" to true,"status" to "semantic_retrieval_pending",
                    "automation_state" to "observation_saved","automation_skipped" to 1,
                    "message" to "Exact semantic observation window saved; remaining models stay eligible for automatic continuation.")
            }
            val waitingGeometry=output.nativeRecognition?.let(::JSONObject)?.let{raw->
                raw.opt("ordinaryWeakSemanticOnly")==true&&raw.optJSONObject("ordinarySemanticCandidates")?.opt("semanticModelsAvailable")==false
            }==true
            if(waitingGeometry&&generation!=null&&completionStep!=null&&retryReview==null){
                // First-use unlabelled component discovery is productive,
                // but an untrained semantic bank cannot make every image
                // a manual identity-review task. Keep the actual evidence,
                // defer only identity authority, and let a new roster wake
                // these exact originals without overwriting prior filing.
                val raw=checkNotNull(output.nativeRecognition)
                val retained=withOwnerArtworkAnalysis(ref,generation){
                    database.writableDatabase.transaction(exclusive=false){
                        current()
                        if(input!=nexusRatingSource(imageId)||output.edition!=ref.edition||output.sourceSha!=sha||
                            nexusArtworkCatalogStore().hasSourceConflict(imageId))return@transaction false
                        val revision=ReviewProcessing.revision(imageId,input)?:return@transaction false
                        CoreOwnerArtworkEvidence.save(this,imageId,revision,ref,output,CoreOwnerArtworkEvidence.nativeSuggestions(raw),null,null)
                        if(!hasCompletedFiling(this,imageId,input))
                            resolutionStore.markAutomationState(imageId,"waiting_for_knowledge",false,false,false,"e08-semantic-bank-not-yet-qualified")
                        true
                    }
                }==true
                if(!retained)return interruptedAutomationResult()
                return mapOf("ok" to true,"status" to "semantic_bank_learning","automation_state" to "waiting_for_knowledge",
                    "automation_skipped" to 1,"message" to "Pixel component evidence saved. Semantic competence is still being acquired independently.")
            }
            // Same verified original and native descriptor: no additional
            // download or model dependency. OCR is optional existing local
            // enrichment, never required for independent E08 recognition.
            var automaticJunkProof:String?=null
            val nativeJunk=if(!trainingOnly&&generation!=null&&completionStep!=null&&
                retryReview==null&&junkDecision==null&&port.usesNativeRecognition(ref))
                output.nativeRecognition?.takeIf{CoreE08Junk.verifiedObservation(it,input)}?.let{raw->
                    val semantic=runCatching{CoreE08Junk.suggest(database.readableDatabase,input,ref,raw)}.getOrNull()
                    val text=if(semantic==null||semantic.kind=="promotion")nativeJunkTextSuggestion(imageId,input,temporary,generation,::current)else null
                    automaticJunkProof=CoreE08Junk.automaticPromotionProof(raw,input,text)
                    semantic?:text
                }else null
            current()
            if(nativeJunk!=null||junkDecision==true&&!trainingOnly&&generation!=null&&completionStep!=null){
                val retained=withOwnerArtworkAnalysis(ref,generation){
                    database.writableDatabase.transaction(exclusive=false){
                        if(input!=nexusRatingSource(imageId)||nexusArtworkCatalogStore().hasSourceConflict(imageId))
                            return@transaction false
                        val revision=ReviewProcessing.revision(imageId,input)?:return@transaction false
                        val pass=if(generation!=null&&completionStep!=null)completionPassOwner(generation,remember=true)else null
                        CoreOwnerArtworkEvidence.save(this,imageId,revision,ref,output,
                            output.nativeRecognition?.let(CoreOwnerArtworkEvidence::nativeSuggestions).orEmpty(),pass,completionStep)
                        delete("fusion_native_series_membership","image_id=?",arrayOf(imageId.toString()))
                        if(nativeJunk!=null){
                            val key=analysisReviewKey(revision,ref,output.receiptSha)
                            execSQL("""UPDATE review_items SET status='auto_resolved',last_updated_ms=?
                                WHERE image_id=? AND status='pending' AND (review_type='owner_analysis_review' OR
                                    (review_type=? AND comparison_key<>?))""",
                                arrayOf(System.currentTimeMillis(),imageId,CoreE08Junk.REVIEW,revision))
                            resolutionStore.queueReview(imageId,CoreE08Junk.REVIEW,nativeJunk.reason,
                                mapOf("processing_revision" to revision,"analysis_key" to key,"junk_kind" to nativeJunk.kind)+
                                    (automaticJunkProof?.let{mapOf("automatic_cleanup_proof" to it)}?:emptyMap()))
                            resolutionStore.markAutomationState(imageId,"review_pending",true,false,true)
                        }else resolutionStore.markAutomationState(imageId,"complete",true,true,false)
                        true
                    }
                }
                if(retained!=true)return interruptedAutomationResult()
                return if(nativeJunk!=null)ownerArtworkReview(nativeJunk.reason)
                    else mapOf("ok" to true,"status" to "native_junk_retained","automation_state" to "complete",
                        "message" to "Previously confirmed Junk retained without further filing.")
            }
            // The retained decision was taken on this exact prior observation.
            // A fresh abstention cannot dispatch that decision. Cloud I/O is
            // outside the SQLite transaction and the generation lock.
            val mayFile = generation != null && completionStep != null && !output.abstained &&
                output.sourceSha == sha && output.edition == ref.edition && output.receiptSha.matches(Regex("[0-9a-f]{64}")) &&
                !hasCompletedFiling(database.readableDatabase,imageId,input)
            val deferred = if(mayFile)readyOwnerRoute(imageId)else null
            val nativeRoute = output.nativeRoute?.takeIf{mayFile&&deferred==null&&port.routeCurrent(ref,it)}
            val nativePlan = nativeRoute?.let{ route->
                AutomationPathPolicy.plan(route.subjects.mapIndexed{index,subject->
                    ResolvedCharacterPathInput(index,subject.prominence,subject.name,subject.seriesCode,subject.seriesName)
                },originalCharacter=route.originalCharacter,scenery=route.scenery)
            }
            // Persist the native source-bound evidence before cloud mutation,
            // but never advance the image cursor until the mover has verified
            // the destination and reconciled the original.
            if(nativePlan!=null){
                val retained=withOwnerArtworkAnalysis(ref,generation){
                    database.writableDatabase.transaction(exclusive=false){
                        if(input!=nexusRatingSource(imageId)||nexusArtworkCatalogStore().hasSourceConflict(imageId))
                            return@transaction false
                        val revision=ReviewProcessing.revision(imageId,input)?:return@transaction false
                        CoreOwnerArtworkEvidence.save(this,imageId,revision,ref,output,
                            CoreOwnerArtworkEvidence.nativeSuggestions(checkNotNull(output.nativeRecognition)),null,null)
                        true
                    }
                }
                if(retained!=true)return interruptedAutomationResult()
                val observed=runCatching{activityFacts(imageId,input)}.getOrNull()
                val originalTags=activityPriorTags.get().orEmpty()
                activityReceipt.get()?.stage("Retained identified tags",
                    observed?.copy(tags=originalTags,addedTags=observed.tags.orEmpty().filterNot(originalTags::contains))
                        ?:NexusAutomationActivityJournal.Detail())
            }
            // Every verified actual native observation can enroll an
            // already owner-corrected category, even if identity filing is
            // unresolved. Optional category learning cannot disrupt identity.
            val predict=output.nativeRecognition?.let{raw->nexusArtworkCategoryPrediction?.let{reader->
                { if(scopeCurrent()&&nexusRatingSource(imageId)==input)
                    runCatching{reader(input,ref,raw)}.getOrNull() else null }
            }}
            val category=predict?.invoke()
            val plan = deferred?.plan() ?: nativePlan
            fun sceneryCurrent()=nativeRoute?.scenery!=true||database.readableDatabase.rawQuery(
                "SELECT 1 FROM fusion_image_subjects WHERE image_id=? LIMIT 1",arrayOf(imageId.toString())).use{!it.moveToFirst()}
            val move = if (plan != null && generation != null && automationOrganizationEnabled() && record.uri == input.uri&&sceneryCurrent()) {
                val prefix = plan.filenameParts.map(::safeAutomationPathSegment).joinToString(" - ")
                current()
                activityReceipt.get()?.stage("Filing verified identification")
                hostArtworkMove(record,plan.folderSegments,prefix,record.filename.substringAfterLast('.',""),generation,
                    input,categoryEvidence=category,categoryCurrent=predict) {
                    scopeCurrent()&&automationOrganizationEnabled()&&nexusRatingSource(imageId)==input&&
                        (if(deferred!=null)readyOwnerRoute(imageId)==deferred
                        else nativeRoute!=null&&sceneryCurrent()&&port.routeCurrent(ref,nativeRoute))
                }
            } else null
            val committed = move != null && FusionOrganizationReceipt.committed(move) &&
                (!move["move_id"]?.toString().isNullOrBlank() ||
                    verifiedCanonicalNoop(move,input))
            var alreadyFiled = false
            var organizationPending=false
            var populationAcquired=false
            val saved = withOwnerArtworkAnalysis(ref,generation) {
                if (Thread.currentThread().isInterrupted || signal.isCanceled || (generation!=null&&!automationRecognitionEnabled()&&!committed)) return@withOwnerArtworkAnalysis false
                val pass = if (generation != null && completionStep != null)
                    completionPassOwner(generation,remember=true) else null
                database.writableDatabase.transaction(exclusive = false) {
                    val live = nexusRatingSource(imageId)
                    if (input != live && !committed) return@transaction false
                    if (live == null || output.sourceSha != sha || output.edition != ref.edition ||
                        nexusArtworkCatalogStore().hasSourceConflict(imageId)) return@transaction false
                    if (committed && (move?.get("uri") != live.uri || input.account != live.account ||
                            input.remoteId != live.remoteId || input.bytes != live.bytes || input.checksum != live.checksum ||
                            live.sha256 != sha || (input.uri == live.uri && input != live))) return@transaction false
                    val revision = ReviewProcessing.revision(imageId,live) ?: return@transaction false
                    val retryNotice = retryReview?.let(::pendingOwnerReview)
                    if (retryReview != null &&
                        (retryNotice?.get("payload") as? Map<*, *>)?.get("processing_revision") != revision)
                        return@transaction false
                    // Native E08 has already evaluated the actual K07 families.
                    // Keep the subject-local evidence separate rather than
                    // remapping its canonical IDs through the legacy Fusion table.
                    val labels = output.nativeRecognition?.let(CoreOwnerArtworkEvidence::nativeSuggestions).orEmpty()
                    populationAcquired=CoreOwnerArtworkEvidence.save(this,imageId,revision,ref,output,labels,pass,completionStep)
                    if(generation!=null&&!trainingOnly)execSQL("""UPDATE review_items SET status='auto_resolved',last_updated_ms=?
                        WHERE image_id=? AND review_type=? AND comparison_key<>? AND status='pending'""",
                        arrayOf(System.currentTimeMillis(),imageId,CoreE08Junk.REVIEW,revision))
                    // An explicit retry refreshes only the still-current notice;
                    // ordinary selected-image analysis only saves observations.
                    if (generation != null || retryReview != null) {
                        alreadyFiled = committed || hasCompletedFiling(this, imageId, live)
                        if (committed) {
                            resolutionStore.markAutomationState(imageId,"complete",true,true,false)
                            execSQL("""UPDATE review_items SET status='auto_resolved',last_updated_ms=?
                                WHERE image_id=? AND review_type='owner_analysis_review' AND status='pending'""",
                                arrayOf(System.currentTimeMillis(),imageId))
                        } else if (!alreadyFiled && generation!=null && plan!=null && sceneryCurrent()&&
                            (!automationOrganizationEnabled()||move?.get("status")!="cloud_review_required")) {
                            // Recognition and learning are complete even if
                            // the provider is offline, a move needs its
                            // journal reconciled, or organization is paused.
                            // The verified filing lane reopens the retained
                            // decision; technical failures are not Review.
                            organizationPending=true
                            resolutionStore.markAutomationState(imageId,"organization_pending",true,false,false)
                        } else if (!alreadyFiled) {
                            val stable=output.nativeRecognition?.let{raw->runCatching{
                                val body=JSONObject(raw)
                                if(body.optJSONObject("invariantPartitionGroups")?.optBoolean("complete")!=true)null
                                else body.optJSONArray("acceptedSeriesSubjects")?.let{rows->
                                    (0 until rows.length()).mapNotNull{rows.optJSONObject(it)?.optString("name")?.takeIf(String::isNotBlank)}.distinct()
                                }
                            }.getOrNull()}.orEmpty()
                            resolutionStore.queueReview(imageId, "owner_analysis_review",
                                if (move != null) move["message"]?.toString()?.take(240) ?: "Review the configured destination."
                                else if (stable.isNotEmpty()) "Recognized "+stable.joinToString(", ")+". Their Series memberships are retained; other subject groupings need Review before filing."
                                else if (output.abstained) "Analysis could not identify this original. Check its identity and required tags."
                                else "Check identity and required tags before filing. Analysis suggestions are unconfirmed.",
                                mapOf("processing_revision" to revision,
                                    "analysis_key" to analysisReviewKey(revision, ref, output.receiptSha),
                                    "suggestions" to if (output.abstained&&output.nativeRecognition?.let{JSONObject(it).optBoolean("ordinaryWeakSemanticOnly")}!=true)
                                        emptyList() else labels,
                                    "native_recognition" to output.nativeRecognition.orEmpty()))
                            resolutionStore.markAutomationState(imageId,"review_pending",false,false,true)
                        } else if (retryReview != null && retryNotice != null) {
                            val retained = (retryNotice["correction"] as? Map<*, *>)?.entries.orEmpty()
                                .mapNotNull { (key, value) -> if (key is String && value != null) key to value else null }.toMap()
                            resolutionStore.completeReview(retryReview.id, "auto_resolved", retained)
                        }
                    }
                    true
                }
            } ?: false
            if (!saved) return interruptedAutomationResult()
            if(organizationPending)return mapOf("ok" to true,"status" to "native_organization_pending",
                "automation_state" to "organization_pending","native_population_acquired" to populationAcquired,
                "message" to "Exact recognition saved; verified organization remains pending.")
            if (committed && move != null) return mapOf(
                "ok" to true, "status" to "owner_analysis_filed", "automation_state" to "complete",
                "organization" to move, "workflow" to mapOf("queued_for_review" to false),
                "message" to if(nativeRoute!=null)"Identified artwork filed and verified on TeraBox." else "Reviewed artwork filed and verified on TeraBox.")
            if (alreadyFiled || (generation == null && retryReview == null)) return mapOf(
                "ok" to true, "status" to "owner_analysis_retained",
                "automation_state" to if (alreadyFiled) "complete" else "observation_saved",
                "workflow" to mapOf("queued_for_review" to false),
                "native_population_acquired" to populationAcquired,
                "message" to if (output.abstained) "Analysis abstained. Original retained."
                    else "Analysis saved. Existing filing retained.")
            return ownerArtworkReview(if (output.abstained) "Asterion Analysis had insufficient evidence for this original."
                else "Verified Asterion Analysis observations saved. No original was moved.")
        } catch (_: android.os.OperationCanceledException) {
            return interruptedAutomationResult()
        } catch (failure: LinkageError) {
            return if (scopeCurrent()) holdForSelectedOwnerAnalysis() else interruptedAutomationResult()
        } catch (failure: Exception) {
            if (!scopeCurrent() || !verified.matchesRevision(nexusRatingSource(imageId)))
                return interruptedAutomationResult()
            throw failure
        } finally {
            activeOwnerArtworkAnalysis.compareAndSet(request,null)
            temporary?.let { cleanupPreparedRemoteImage(mapOf("_asterion_staged_remote_path" to it.absolutePath)) }
        }
    }

    /** Reopen a pending, explicitly reviewed identity on its original bytes.
     * A manual correction may outlive replacement bytes. A move grant may not. */
    private fun readyOwnerRoute(imageId:Int): ReviewedArtworkRoute.Decision? {
        val pin = nexusRatingSource(imageId) ?: return null
        if (pin.account.isNullOrBlank() || pin.sha256 == null || nexusArtworkCatalogStore().hasSourceConflict(imageId)) return null
        val choice = selectedArtworkRatingEdition() as? CoreOwnerArtworkAnalysis.Selection.Selected ?: return null
        val db = database.readableDatabase
        val json = db.rawQuery("""SELECT r.correction_json FROM review_items r
            WHERE r.image_id=? AND r.status='pending' AND r.review_type='owner_analysis_review'
              AND NOT EXISTS (SELECT 1 FROM review_items other WHERE other.image_id=r.image_id
                  AND other.status='pending' AND other.review_id<>r.review_id)
            LIMIT 1""",arrayOf(imageId.toString())).use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: return null
        val route = try { JSONObject(json).optJSONObject("reviewed_route") }
            catch (_: org.json.JSONException) { null } ?: return null
        val revision = ReviewProcessing.revision(imageId,pin) ?: return null
        val saved = CoreOwnerArtworkEvidence.read(db,imageId,revision,choice.ref) ?: return null
        if(saved.abstained)return null
        if(ownerArtworkAnalysis?.usesNativeRecognition(choice.ref)!=true)return null
        val explicitOriginal=route.optBoolean("originalCharacter")&&db.rawQuery(
            "SELECT COUNT(*),COUNT(CASE WHEN status='original_character' THEN 1 END) FROM fusion_image_subjects WHERE image_id=?",
            arrayOf(imageId.toString())).use{it.moveToFirst()&&it.getInt(0)==1&&it.getInt(1)==1}
        if(!explicitOriginal&&!resolutionStore.allSubjectIdentitiesResolved(imageId))return null
        val decision = ReviewedArtworkRoute.read(route,analysisReviewKey(revision,choice.ref,saved.receipt),
            resolutionStore.currentResolvedSubjectIdentities(imageId)) ?: return null
        if(!explicitOriginal){
            val current=ownerArtworkAnalysis?.reviewedIdentities(choice.ref,decision.subjects.map{it.id})?:return null
            if(current.size!=decision.subjects.size||current.zip(decision.subjects).any{(a,z)->
                a.id!=z.id||a.name!=z.name||a.seriesCode!=z.series||a.seriesName!=z.title})return null
        }
        val rating=resolutionStore.currentImageCanonicalTags(imageId).filter {
                it.tagId.startsWith("RT") && it.scope != "character_reference"
            }.singleOrNull()?:return null
        if(ownerArtworkAnalysis?.reviewedRating(choice.ref,rating.tagId)==null)return null
        return decision.takeIf { selectedArtworkRatingEdition() == choice && nexusRatingSource(imageId) == pin }
    }

    /** A verified cloud no-op is a terminal result only for the same
     * exact original URI. The normal publication transaction additionally
     * verifies the live source revision; no legacy "unchanged" receipt is accepted. */
    private fun verifiedCanonicalNoop(result:Map<String,Any>,source:NexusRatingSource):Boolean =
        FusionOrganizationReceipt.verifiedNoop(result,source.uri,source.sha256,source.account)
    private fun hasCompletedFiling(db: SQLiteDatabase, imageId: Int, pin: NexusRatingSource): Boolean =
        db.rawQuery("""
            SELECT 1 FROM fusion_automation_state WHERE image_id=? AND state='complete'
              AND source_modified_at_ms=? AND pipeline_complete=1 AND organization_complete=1
        """.trimIndent(),arrayOf(imageId.toString(),(pin.modified ?: 0L).toString())).use { it.moveToFirst() }

    /** Classification feedback binds exact saved native evidence, even
     * after a newer edition is selected. It never grants a stale filing route. */
    private fun retainedJunkEvidence(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,image:Int,revision:String,key:String):CoreOwnerArtworkAnalysis.RetainedLearning?{
        val proof=key.substringAfterLast(':')
        return CoreOwnerArtworkEvidence.retainedLearning(db,ref,image,revision)?.takeIf{it.proof==proof}
            ?:CoreE08JunkOnly.retained(db,image,revision,ref,proof)
    }

    private fun nativeJunkReviewBinding(db:SQLiteDatabase,review:Map<String,Any>,key:String):
        Pair<NexusRatingSource,CoreOwnerArtworkAnalysis.Ref>?{
        if(review["review_type"]!=CoreE08Junk.REVIEW||review["status"]!="pending")return null
        val image=(review["image_id"] as? Number)?.toInt()?:return null
        val data=review["payload"] as? Map<*,*>?:return null
        if(data["analysis_key"]!=key)return null
        val pin=readNexusRatingSource(db,image)?.takeIf{it.sha256!=null}?:return null
        val revision=ReviewProcessing.revision(image,pin)?:return null
        if(data["processing_revision"]!=revision||nexusArtworkCatalogStore().hasSourceConflict(image))return null
        val pieces=key.split(':')
        if(pieces.size!=4||pieces[0]!=revision||!pieces[1].matches(Regex("[a-f0-9]{64}"))||
            !pieces[3].matches(Regex("[a-f0-9]{64}")))return null
        val authority=pieces[2].toLongOrNull()?.takeIf{it>0}?:return null
        val ref=CoreOwnerArtworkAnalysis.Ref(pieces[1],authority)
        val evidence=retainedJunkEvidence(db,ref,image,revision,key)?:return null
        if(evidence.proof!=pieces[3]||!CoreE08Junk.verifiedObservation(evidence.evidence,pin)||
            readNexusRatingSource(db,image)!=pin)return null
        return pin to ref
    }

    @Volatile private var junkOcrReadiness:Pair<Long,Boolean>?=null
    private fun nativeJunkTextSuggestion(imageId:Int,input:NexusRatingSource,stage:File?,generation:Long,
                                         current:()->Unit):CoreE08Junk.Suggestion? {
        current()
        val result=try{
            val now=SystemClock.elapsedRealtime()
            val ready=junkOcrReadiness?.takeIf{now-it.first in 0L..60_000L}?.second
                ?: (localAiManager.taskExecutionReadiness(listOf("ocr"),imageInputTasks=setOf("ocr"))["ready"]==true)
                    .also{junkOcrReadiness=now to it}
            if(!ready)return null
            val exact=prepareAiPipelinePayload(mapOf("image_id" to imageId,"task_type" to "ocr",
                "automation_generation" to generation),VerifiedAutomationInput(input.uri,stage,input.bytes))?:return null
            current()
            localAiManager.runMultiStagePipeline(exact+mapOf("stages" to listOf("ocr"),"direct_automation_dispatch" to true,
                "priority" to 1000,"continue_on_stage_error" to true,"max_retries" to 0))
        }catch(e:android.os.OperationCanceledException){throw e}
        catch(e:InterruptedException){Thread.currentThread().interrupt();throw android.os.OperationCanceledException()}
        catch(_:Exception){return null}
        current()
        val stages=(result["stages"] as? List<*>)?.mapNotNull{it as? Map<*, *>}.orEmpty()
        if(stages.none{it["stage_type"]=="ocr"&&it["status"]=="succeeded"})return null
        val outputs=result["stage_outputs"] as? Map<*, *>?:return null
        val ocr=(outputs["ocr"] as? Map<*, *>)?.toStringAnyMap()?:return null
        return CoreE08Junk.textSuggestion(ocr.resultMap()["text"]?.toString().orEmpty())
    }

    private fun analysisReviewKey(revision: String, ref: CoreOwnerArtworkAnalysis.Ref, receipt: String) =
        revision + ":" + ref.encode() + ":" + receipt

    private fun currentOwnerReview(review: Map<String, Any>, action: Map<String, Any>): Boolean {
        val key = action["analysis_key"] as? String ?: return false
        return ownerReviewSource(database.readableDatabase, review, key) != null
    }

    private fun ownerReviewSource(db: SQLiteDatabase, review: Map<String, Any>, actionKey: String): NexusRatingSource? {
        val image = (review["image_id"] as? Number)?.toInt() ?: return null
        val data = review["payload"] as? Map<*, *> ?: return null
        if (actionKey.isBlank() || actionKey != data["analysis_key"]) return null
        val choice = selectedArtworkRatingEdition() as? CoreOwnerArtworkAnalysis.Selection.Selected ?: return null
        val source = readNexusRatingSource(db, image)?.takeIf { it.sha256 != null } ?: return null
        val revision = ReviewProcessing.revision(image, source) ?: return null
        if (revision != data["processing_revision"] || nexusArtworkCatalogStore().hasSourceConflict(image)) return null
        val evidence = CoreOwnerArtworkEvidence.read(db, image, revision, choice.ref) ?: return null
        val key = analysisReviewKey(revision, choice.ref, evidence.receipt)
        return source.takeIf { key == data["analysis_key"] && key == actionKey &&
            choice == selectedArtworkRatingEdition() && source == readNexusRatingSource(db, image) }
    }

    private fun ownerArtworkReview(message: String): Map<String,Any> =
        mapOf("ok" to true,"status" to "owner_analysis_retained","automation_state" to "review_pending",
            "workflow" to mapOf("queued_for_review" to true),"message" to message)

    /** Select a native ONNX classification head with live Fusion family coverage. */
    private fun resolvedNativeTaggerModel(onlyCoreFallback: CoreArtworkFallbackPolicy.Pin? = null): NativeTaggerModel? {
        val taxonomy = fusionTaxonomy.allTags()
        if (taxonomy.isEmpty()) return null
        val installed = if (onlyCoreFallback != null)
            listOfNotNull(localAiManager.bundledCoreFallbackRecord()).filter {
                CoreArtworkFallbackPolicy.installed(it) == onlyCoreFallback
            } else localAiManager.listInstalledModels()
        return installed.asSequence().mapNotNull { model ->
            val id = model["model_id"]?.toString().orEmpty()
            val version = model["version"]?.toString().orEmpty()
            val metadata = model["metadata"] as? Map<*, *> ?: return@mapNotNull null
            val contracts = metadata["inference_contracts"] as? Map<*, *>
                ?: return@mapNotNull null
            val classifier = contracts["tag_prediction"] as? Map<*, *>
                ?: return@mapNotNull null
            val decoder = classifier["output_decoder"] as? Map<*, *>
                ?: return@mapNotNull null
            if (decoder["type"]?.toString() != "classification") return@mapNotNull null
            val labels = (decoder["labels"] as? List<*>)
                ?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotBlank) }
                .orEmpty()
            if (labels.isEmpty()) return@mapNotNull null
            // Declaring a tag_prediction head does not mean that its actual
            // labels correspond to the user's Fusion corpus. Reject unrelated
            // image classifiers that would otherwise run on every image.
            val matched = FusionVisualLabelMapper.candidateHeadLabels(taxonomy, labels).size
            if (matched == 0) return@mapNotNull null
            if (localAiManager.modelTaskExecutionReadiness(id, version, "tag_prediction")["ready"] != true) {
                return@mapNotNull null
            }
            NativeTaggerModel(id, version, labels, model["hash_sha256"]?.toString().orEmpty(), matched)
        }.maxWithOrNull(compareBy<NativeTaggerModel> { FusionNsfwRatingPolicy.supportsArtworkHead(it.id, it.labels) }
            .thenBy { it.matchingTaxonomyLabels })
    }

    internal fun releaseAutomationModelMemory() {
        com.ailm.android.runtime.ai.OnnxRuntimeClient.releaseTaggerSession()
    }

    private fun resolvedAutonomousImageStages(): List<String> {
        val execution = localAiManager.taskExecutionReadiness(
            autonomousImageStageCandidates,
            imageInputTasks = setOf("embedding_generation"),
        )
        val taskPlans = (execution["tasks"] as? Map<*, *>).orEmpty()
        return autonomousImageStageCandidates.filter { stage ->
            (taskPlans[stage] as? Map<*, *>)?.get("ready") == true
        }
    }

    private fun relocationJournalStage(
        imageId: Int,
        sourceUri: String,
        folderUri: String,
        targetName: String,
        destinationUri: String,
        phase: String,
    ) {
        val values = ContentValues().apply {
            put("image_id", imageId)
            put("source_uri", sourceUri)
            put("target_folder_uri", folderUri)
            put("target_name", targetName)
            put("destination_uri", destinationUri)
            put("phase", phase)
            put("updated_at_ms", System.currentTimeMillis())
        }
        val saved = database.writableDatabase.insertWithOnConflict(
            "automation_relocation_journal", null, values, SQLiteDatabase.CONFLICT_REPLACE,
        )
        check(saved >= 0L) { "Could not journal verified artwork relocation" }
    }

    private fun pendingRelocationStage(imageId: Int): String? =
        database.readableDatabase.rawQuery(
            "SELECT phase FROM automation_relocation_journal WHERE image_id = ? LIMIT 1",
            arrayOf(imageId.toString()),
        ).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun clearRelocationJournal(imageId: Int) {
        database.writableDatabase.delete(
            "automation_relocation_journal", "image_id = ?", arrayOf(imageId.toString()),
        )
    }

    /**
     * Recovery never silently destroys either copy. An interrupted move is
     * surfaced in Review and blocked from creating another duplicate.
     * A later explicit recovery may compare both checksums to finish safely.
     */
    private fun reconcileInterruptedRelocations() {
        val pending = mutableListOf<Pair<Int, String>>()
        database.readableDatabase.rawQuery(
            "SELECT image_id, phase FROM automation_relocation_journal ORDER BY updated_at_ms LIMIT 200",
            emptyArray(),
        ).use { cursor ->
            while (cursor.moveToNext()) pending += cursor.getInt(0) to cursor.getString(1)
        }
        pending.forEach { (imageId, phase) ->
            resolutionStore.queueReview(
                imageId = imageId,
                reviewType = "relocation_interrupted",
                reason = "An artwork relocation was interrupted at phase '$phase'. Original and verified copies were not automatically deleted.",
                payload = mapOf("phase" to phase, "requires_reconciliation" to true),
            )
        }
    }

    /**
     * Preserve the original until the new copy is fully verified and the
     * catalog path update has committed. A crash may leave an extra copy,
     * never an image with neither source nor destination.
     */
    private fun commitVerifiedAutomationRelocation(
        imageId: Int,
        record: LocalRepository.ImageRecord,
        targetFolder: String,
        targetName: String,
        relativeFolder: String,
        relativePath: String,
        generation: Long? = null,
        decisionCurrent:(()->Boolean)? = null,
    ): Map<String, Any> {
        fun runCurrent() = automationOrganizationEnabled()&&(generation == null || automationRunIsCurrent(generation))&&
            decisionCurrent?.invoke()!=false
        if (!runCurrent()) return interruptedAutomationResult()
        val previousPhase = pendingRelocationStage(imageId)
        if (previousPhase != null) {
            resolutionStore.queueReview(
                imageId, "relocation_interrupted",
                "Existing unresolved relocation '$previousPhase' requires reconciliation before retry.",
                mapOf("phase" to previousPhase),
            )
            return mapOf(
                "ok" to false, "status" to "relocation_recovery_required",
                "message" to "Previous move has an unresolved journal. No additional copy created.",
            )
        }
        commitAutomationResult(generation) {
            if(!runCurrent())return@commitAutomationResult null
            relocationJournalStage(imageId, record.uri, targetFolder, targetName, "", "prepared")
        } ?: return interruptedAutomationResult()
        if (!runCurrent()) {
            clearRelocationJournal(imageId)
            return interruptedAutomationResult()
        }
        val copy = storageProvider.copy(record.uri, targetFolder, targetName)
        val copiedUri = copy.uri?.takeIf(String::isNotBlank)
        if (!copy.ok || copiedUri == null || copiedUri == record.uri) {
            relocationJournalStage(imageId, record.uri, targetFolder, targetName,
                copiedUri.orEmpty(), "copy_failed")
            return mapOf(
                "ok" to false, "status" to "copy_failed",
                "message" to copy.message.ifBlank { "Unable to create safe destination copy." },
            )
        }

        relocationJournalStage(imageId, record.uri, targetFolder, targetName, copiedUri, "copied")
        fun cancelUncommittedCopy(): Map<String, Any> {
            // This is only the new copy created by this operation; the owner
            // original and the catalogue still refer to record.uri.
            val cleaned = storageProvider.delete(copiedUri).ok
            if (cleaned) clearRelocationJournal(imageId) else {
                relocationJournalStage(imageId, record.uri, targetFolder, targetName,
                    copiedUri, "cancelled_copy_cleanup_pending")
                resolutionStore.queueReview(imageId, "relocation_interrupted",
                    "Automation interrupted; original retained and unfinished destination cleanup requires retry.",
                    mapOf("source_uri" to record.uri, "destination_uri" to copiedUri))
            }
            return interruptedAutomationResult()
        }
        if (!runCurrent()) return cancelUncommittedCopy()
        // Size-only verification is insufficient for cloud-backed SAF copies.
        val sourceSha = ImageFingerprinting.contentSha256(storageProvider, record.uri)
        val copySha = ImageFingerprinting.contentSha256(storageProvider, copiedUri)
        if (!runCurrent()) return cancelUncommittedCopy()
        if (sourceSha == null || copySha == null || sourceSha != copySha) {
            val cleanup = storageProvider.delete(copiedUri)
            if (cleanup.ok) clearRelocationJournal(imageId)
            else relocationJournalStage(imageId, record.uri, targetFolder, targetName,
                copiedUri, "integrity_failed_cleanup_pending")
            return mapOf(
                "ok" to false, "status" to "copy_integrity_failed",
                "message" to "Destination integrity verification failed; source retained." +
                    if (cleanup.ok) "" else " A partial destination copy may require cleanup.",
            )
        }

        relocationJournalStage(imageId, record.uri, targetFolder, targetName, copiedUri, "verified")
        val updated = commitAutomationResult(generation) {
            if(!runCurrent())return@commitAutomationResult null
            runCatching {
            repository.updateImagePathAndClearThumbnails(
                imageId = imageId,
                newUri = copiedUri,
                newFilename = targetName,
                newFolderUri = targetFolder,
                newParentUri = targetFolder,
                newFolderName = relativeFolder.substringAfterLast('/'),
                newRelativePath = relativePath,
                newModifiedAtMs = System.currentTimeMillis(),
                oldUri = record.uri,
            )
        }.getOrDefault(false) } ?: return cancelUncommittedCopy()
        if (!updated) {
            // This is a destination copy created during this operation. The
            // original is still the catalog source and must be preserved.
            val cleanup = storageProvider.delete(copiedUri)
            if (cleanup.ok) clearRelocationJournal(imageId)
            else relocationJournalStage(imageId, record.uri, targetFolder, targetName,
                copiedUri, "catalog_failed_cleanup_pending")
            return mapOf(
                "ok" to false, "status" to "database_update_failed",
                "message" to "Catalog update failed; original retained." +
                    if (cleanup.ok) "" else " Untracked copy may remain at $copiedUri",
            )
        }

        relocationJournalStage(imageId, record.uri, targetFolder, targetName, copiedUri, "catalog_committed")
        // The catalog now points at the verified destination. Failure to
        // remove the old original is an explicit review, never silent success.
        val sourceCleanup = commitAutomationResult(generation) {
            if(runCurrent())storageProvider.delete(record.uri) else null
        }
        val sourceCleaned = sourceCleanup?.ok == true
        if (!sourceCleaned) {
            relocationJournalStage(imageId, record.uri, targetFolder, targetName,
                copiedUri, "source_cleanup_pending")
            resolutionStore.queueReview(
                imageId = imageId,
                reviewType = "source_cleanup_pending",
                reason = "Destination verified and indexed; original source remains at " + record.uri,
                payload = mapOf("source_uri" to record.uri, "destination_uri" to copiedUri),
            )
        }
        if (sourceCleaned) clearRelocationJournal(imageId)
        return mapOf(
            "ok" to true,
            "status" to "organized",
            "uri" to copiedUri,
            "source_cleanup_pending" to !sourceCleaned,
            "message" to if (sourceCleaned) "Destination verified; original safely relocated."
                else "Destination verified; old source retained and queued for review.",
        )
    }

    private fun organizeAutonomousImage(imageId: Int, workflow: Map<String, Any>, generation: Long? = null,
                                        reviewedSource: NexusRatingSource? = null,
                                        decisionCurrent: (() -> Boolean)? = null): Map<String, Any> {
        if ((generation != null && !automationRunIsCurrent(generation))||decisionCurrent?.invoke()==false)
                return interruptedAutomationResult()
        if (workflow["queued_for_review"] == true) {
            return mapOf(
                "ok" to true,
                "status" to "unchanged",
                "message" to "Identity is below threshold; file remains in place for Review.",
            )
        }

        if (workflow["content_route_terminal"] == true) {
            val folders = (workflow["content_route_folders"] as? List<*>)
                ?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotBlank) }
                .orEmpty()
            val prefix = workflow["content_route_filename_prefix"]?.toString()?.trim().orEmpty()
            if (folders.isNotEmpty() && prefix.isNotBlank()) {
                return organizeContentCategory(
                    imageId = imageId,
                    folderSegments = folders,
                    filenamePrefix = prefix,
                    route = workflow["content_route"]?.toString().orEmpty(),
                    generation = generation,
                    reviewedSource = reviewedSource,
                    decisionCurrent = decisionCurrent,
                )
            }
        }


        val originalCharacter = workflow["original_character"] == true
        val resolvedCharacters = (workflow["resolved_characters"] as? List<*>)
            ?.mapNotNull { raw ->
                (raw as? Map<*, *>)?.entries
                    ?.mapNotNull { (key, value) -> key?.toString()?.let { text -> value?.let { text to it } } }
                    ?.toMap()
            }
            .orEmpty()

        if (!originalCharacter && resolvedCharacters.isEmpty()) {
            return mapOf(
                "ok" to true,
                "status" to "unchanged",
                "message" to "No high-confidence Character Knowledge identity; file left in place.",
            )
        }

        val record = repository.getImageRecordsByIds(listOf(imageId)).firstOrNull()
            ?: return mapOf("ok" to false, "status" to "missing", "message" to "Image record not found.")
        val roots = repository.listFolders(includeDisabled = false)
            .mapNotNull { it["folder_uri"]?.toString()?.trim()?.takeIf(String::isNotBlank) }
        val root = roots
            .filter { candidate ->
                record.uri.startsWith(candidate) ||
                    record.folderUri.startsWith(candidate) ||
                    record.parentUri.startsWith(candidate)
            }
            .maxByOrNull(String::length)
            ?: roots.singleOrNull()
            ?: record.folderUri
        if (root.isBlank()) {
            return mapOf("ok" to false, "status" to "no_root", "message" to "No writable library root is available.")
        }

        val extension = record.filename.substringAfterLast('.', "").takeIf(String::isNotBlank).orEmpty()
        val pathInputs = resolvedCharacters.mapNotNull { character ->
            val canonicalName = character["canonical_name"]?.toString()?.trim().orEmpty()
            val seriesCode = character["series_code"]?.toString()?.trim().orEmpty()
            val seriesName = character["series_name"]?.toString()?.trim().orEmpty()
            if (canonicalName.isBlank() || seriesCode.isBlank() || seriesName.isBlank()) {
                null
            } else {
                ResolvedCharacterPathInput(
                    subjectIndex = (character["subject_index"] as? Number)?.toInt() ?: Int.MAX_VALUE,
                    prominence = (character["prominence"] as? Number)?.toDouble()?.coerceIn(0.0, 1.0) ?: 0.0,
                    canonicalName = canonicalName,
                    seriesCode = seriesCode,
                    seriesName = seriesName,
                )
            }
        }
        val pathPlan = AutomationPathPolicy.plan(
            characters = pathInputs,
            originalCharacter = originalCharacter,
            originalCharacterClusterId = workflow["original_character_cluster_id"]?.toString().orEmpty(),
        ) ?: return mapOf(
            "ok" to true,
            "status" to "unchanged",
            "message" to "Resolved character is missing canonical Character Knowledge path data.",
        )

        val cloudPrefix = pathPlan.filenameParts.map(::safeAutomationPathSegment).joinToString(" - ")
        hostArtworkMove(record,pathPlan.folderSegments,cloudPrefix,extension,generation,reviewedSource,decisionCurrent=decisionCurrent)?.let { return it }
        if (reviewedSource != null) return mapOf("ok" to false, "status" to "cloud_unavailable",
            "message" to "The reviewed TeraBox original is unavailable.")

        var targetFolder = root
        val safeFolderSegments = mutableListOf<String>()
        pathPlan.folderSegments.forEach { rawSegment ->
            if ((generation != null && !automationRunIsCurrent(generation))||decisionCurrent?.invoke()==false)
                return interruptedAutomationResult()
            val safeSegment = safeAutomationPathSegment(rawSegment)
            targetFolder = getOrCreateAutomationFolder(targetFolder, safeSegment)
                ?: return unavailableAutomationFolder(pathPlan.folderSegments,safeSegment)
            safeFolderSegments += safeSegment
        }
        val relativeFolder = safeFolderSegments.joinToString("/")
        val prefix = pathPlan.filenameParts
            .map(::safeAutomationPathSegment)
            .joinToString(" - ")
        val primarySeries = pathPlan.primarySeries
        val primaryCharacter = pathPlan.primaryCharacter

        val sequence = nextAutomationSequenceNumber(targetFolder, prefix, extension)
        val stem = prefix + " " + sequence
        val targetName = if (extension.isBlank()) stem else stem + "." + extension

        if (record.folderUri == targetFolder && record.filename == targetName) {
            return mapOf(
                "ok" to true,
                "status" to "already_organized",
                "folder" to relativeFolder,
                "filename" to targetName,
            )
        }

        val committed = commitVerifiedAutomationRelocation(
            imageId = imageId, record = record,
            targetFolder = targetFolder, targetName = targetName,
            relativeFolder = relativeFolder,
            relativePath = relativeFolder + "/" + targetName,
            generation = generation, decisionCurrent=decisionCurrent,
        )
        if (committed["ok"] != true) return committed

        return mapOf(
            "ok" to true,
            "source_cleanup_pending" to (committed["source_cleanup_pending"] == true),
            "status" to "organized",
            "series" to primarySeries,
            "character" to primaryCharacter,
            "characters" to resolvedCharacters,
            "original_character" to originalCharacter,
            "folder" to relativeFolder,
            "filename" to targetName,
            "sequence" to sequence,
            "uri" to committed["uri"]?.toString().orEmpty(),
        )
    }

    private fun organizeContentCategory(
        imageId: Int,
        folderSegments: List<String>,
        filenamePrefix: String,
        route: String,
        generation: Long? = null,
        reviewedSource: NexusRatingSource? = null,
        decisionCurrent: (() -> Boolean)? = null,
    ): Map<String, Any> {
        if ((generation != null && !automationRunIsCurrent(generation))||decisionCurrent?.invoke()==false)
                return interruptedAutomationResult()
        val record = repository.getImageRecordsByIds(listOf(imageId)).firstOrNull()
            ?: return mapOf("ok" to false, "status" to "missing", "message" to "Image record not found.")
        val roots = repository.listFolders(includeDisabled = false)
            .mapNotNull { it["folder_uri"]?.toString()?.trim()?.takeIf(String::isNotBlank) }
        val root = roots
            .filter { candidate ->
                record.uri.startsWith(candidate) ||
                    record.folderUri.startsWith(candidate) ||
                    record.parentUri.startsWith(candidate)
            }
            .maxByOrNull(String::length)
            ?: roots.singleOrNull()
            ?: record.folderUri
        if (root.isBlank()) {
            return mapOf("ok" to false, "status" to "no_root", "message" to "No writable library root is available.")
        }

        val cloudExtension=record.filename.substringAfterLast('.', "")
        hostArtworkMove(record,folderSegments,safeAutomationPathSegment(filenamePrefix),cloudExtension,generation,
            reviewedSource,decisionCurrent=decisionCurrent)?.let { return it }
        if (reviewedSource != null) return mapOf("ok" to false, "status" to "cloud_unavailable",
            "message" to "The reviewed TeraBox original is unavailable.")

        var targetFolder = root
        val safeSegments = mutableListOf<String>()
        folderSegments.forEach { raw ->
            if ((generation != null && !automationRunIsCurrent(generation))||decisionCurrent?.invoke()==false)
                return interruptedAutomationResult()
            val safe = safeAutomationPathSegment(raw)
            targetFolder = getOrCreateAutomationFolder(targetFolder, safe)
                ?: return unavailableAutomationFolder(folderSegments,safe)
            safeSegments += safe
        }

        val extension = record.filename.substringAfterLast('.', "").takeIf(String::isNotBlank).orEmpty()
        val prefix = safeAutomationPathSegment(filenamePrefix)
        val sequence = nextAutomationSequenceNumber(targetFolder, prefix, extension)
        val stem = prefix + " " + sequence
        val targetName = if (extension.isBlank()) stem else stem + "." + extension

        if (record.folderUri == targetFolder && record.filename == targetName) {
            return mapOf(
                "ok" to true,
                "status" to "already_routed",
                "route" to route,
                "folder" to safeSegments.joinToString("/"),
                "filename" to targetName,
            )
        }

        val relativeFolder = safeSegments.joinToString("/")
        val committed = commitVerifiedAutomationRelocation(
            imageId = imageId, record = record,
            targetFolder = targetFolder, targetName = targetName,
            relativeFolder = relativeFolder,
            relativePath = if (relativeFolder.isBlank()) targetName else relativeFolder + "/" + targetName,
            generation = generation, decisionCurrent=decisionCurrent,
        )
        return if (committed["ok"] == true) {
            mapOf(
                "ok" to true, "status" to "routed_content",
                "route" to route, "folder" to relativeFolder,
                "filename" to targetName, "uri" to committed["uri"]?.toString().orEmpty(),
                "source_cleanup_pending" to (committed["source_cleanup_pending"] == true),
            )
        } else committed

    }

    private fun unavailableAutomationFolder(path: List<String>,name: String):Map<String,Any> {
        if(nexusCloudArtworkMover==null)return mapOf("ok" to false,"status" to "folder_failed",
            "message" to "Unable to create automation folder '" + name + "'.")
        val proposed=path.joinToString("/") { safeAutomationPathSegment(it) }
        return mapOf("ok" to true,"status" to "destination_missing","folder" to proposed,
            "message" to "Proposed folder "+proposed+". The original stays in its current folder.")
    }

    private fun getOrCreateAutomationFolder(parentUri: String, rawName: String): String? =
        synchronized(automationRoutingLock) {
            val name = safeAutomationPathSegment(rawName)
            val normalizedName = name.lowercase()
            val key = parentUri + "|" + normalizedName
            automationFolderCache[key]?.let { return@synchronized it }
            val db = database.writableDatabase
            val previous = db.rawQuery(
                "SELECT folder_uri FROM automation_folder_lookup WHERE parent_uri = ? AND folder_name = ?",
                arrayOf(parentUri, normalizedName),
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            val found = if (previous != null && storageProvider.exists(previous)) previous else {
                storageProvider.findDirectory(parentUri, name)?.uri ?: if (nexusCloudArtworkMover == null) {
                    storageProvider.createFolder(parentUri, name).takeIf { it.ok }?.uri
                } else null
            }
            if (found != null) {
                db.execSQL(
                    "INSERT OR REPLACE INTO automation_folder_lookup(parent_uri, folder_name, folder_uri) VALUES (?, ?, ?)",
                    arrayOf(parentUri, normalizedName, found),
                )
                automationFolderCache[key] = found
            }
            found
        }

    private fun nextAutomationSequenceNumber(targetFolder: String, prefix: String, extension: String): Int =
        synchronized(automationRoutingLock) {
            val normalizedPrefix = prefix.lowercase()
            val normalizedExtension = extension.lowercase()
            val db = database.writableDatabase
            val recorded = db.rawQuery(
                "SELECT next_sequence FROM automation_filename_counters WHERE folder_uri = ? AND filename_prefix = ? AND extension = ?",
                arrayOf(targetFolder, normalizedPrefix, normalizedExtension),
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else null }
            val next = recorded ?: run {
                // Enumerate siblings only once per new prefix instead of once per image.
                val escapedPrefix = Regex.escape(prefix)
                val escapedExtension = extension.takeIf(String::isNotBlank)?.let { "\\." + Regex.escape(it) }.orEmpty()
                val matcher = Regex("^" + escapedPrefix + "\\s+(\\d+)" + escapedExtension + "$", RegexOption.IGNORE_CASE)
                (storageProvider.listChildren(targetFolder).asSequence()
                    .filter { !it.isDirectory }
                    .mapNotNull { matcher.matchEntire(it.name)?.groupValues?.getOrNull(1)?.toIntOrNull() }
                    .maxOrNull() ?: 0) + 1
            }
            db.execSQL(
                "INSERT OR REPLACE INTO automation_filename_counters(folder_uri, filename_prefix, extension, next_sequence) VALUES (?, ?, ?, ?)",
                arrayOf(targetFolder, normalizedPrefix, normalizedExtension, next + 1),
            )
            next
        }

    private fun safeAutomationPathSegment(raw: String): String {
        val cleaned = raw
            .replace(Regex("[<>:\"/\\\\|?*\\u0000-\\u001F]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.')
        return cleaned.ifBlank { "Unsorted" }.take(96).trim().ifBlank { "Unsorted" }
    }

    private fun scheduleCharacterSheetIndexing() {
        val request = OneTimeWorkRequestBuilder<CharacterSheetIndexWorker>()
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(appContext).enqueueUniqueWork(
            CharacterSheetIndexWorker.UNIQUE_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    fun indexPendingCharacterSheets(limit: Int = 50): Map<String, Any> {
        ensureInitialized()
        val pending = resolutionStore.pendingCharacterSheets(limit.coerceIn(1, 250))
        if (pending.isEmpty()) {
            return mapOf(
                "ok" to true,
                "indexed" to 0,
                "failed" to 0,
                "remaining" to 0,
                "message" to "Canonical character sheet visual index is current.",
            )
        }

        var indexed = 0
        var failed = 0
        pending.forEach { sheet ->
            val characterId = sheet["character_id"].orEmpty()
            val sourceKey = sheet["source_uri"].orEmpty()
            val assetPath = sourceKey.substringBeforeLast('#', sourceKey)
            if (characterId.isBlank() || assetPath.isBlank()) {
                failed += 1
                if (characterId.isNotBlank()) {
                    resolutionStore.failCharacterSheetIndex(characterId, "Character sheet index entry is missing an asset path.", retryable = false)
                }
                return@forEach
            }

            val response = localAiManager.runPipeline(
                mapOf(
                    "task_type" to "embedding_generation",
                    "stages" to listOf("embedding_generation"),
                    "path" to assetPath,
                    "image_path" to assetPath,
                    "max_retries" to 1,
                ),
            )
            val result = (response["result"] as? Map<*, *>)?.toStringAnyMap().orEmpty()
            val embedding = (result["embedding"] as? List<*>)
                ?.mapNotNull { (it as? Number)?.toDouble() }
                .orEmpty()

            if (response["ok"] == true && embedding.isNotEmpty()) {
                resolutionStore.replaceCanonicalSheetEvidence(
                    characterId = characterId,
                    sourceUri = sourceKey,
                    embedding = embedding,
                )
                resolutionStore.completeCharacterSheetIndex(characterId, sourceKey)
                indexed += 1
            } else {
                val message = response["message"]?.toString().orEmpty()
                    .ifBlank { "Embedding generation returned no character-sheet vector." }
                resolutionStore.failCharacterSheetIndex(characterId, message, retryable = true)
                failed += 1
            }
        }

        val remaining = resolutionStore.characterSheetIndexRemaining()
        return mapOf(
            "ok" to (failed == 0),
            "indexed" to indexed,
            "failed" to failed,
            "remaining" to remaining,
            "message" to if (remaining == 0) {
                "Canonical character sheet visual index is current."
            } else {
                "Character sheet indexing can continue in another batch."
            },
        )
    }

    fun countPendingCharacterSheetIndexes(): Int {
        ensureInitialized()
        return resolutionStore.characterSheetIndexRemaining()
    }

    fun countAutomationImages(
        forceAll: Boolean = false,
        failedOnly: Boolean = retryingFailedImages(),
        afterImportedOrder: Long? = null,
        afterImageId: Int? = null,
    ): Int {
        ensureInitialized()
        return resolutionStore.countAutomationImages(forceAll, failedOnly, afterImportedOrder, afterImageId)
    }

    fun automationImageBatch(
        forceAll: Boolean,
        afterImportedOrder: Long,
        afterImageId: Int,
        limit: Int = 16,
    ): List<AutomationImageCandidate> {
        ensureInitialized()
        return resolutionStore.automationImageBatch(forceAll, afterImportedOrder, afterImageId, limit, retryingFailedImages())
    }

    internal fun countAutomationPass(forceAll: Boolean, failedOnly: Boolean,
                                     pass: AutomationSourcePolicy.Cursor): Int {
        ensureInitialized()
        return resolutionStore.countAutomationImages(forceAll, failedOnly, pass = pass)
    }

    internal fun hasChangedCheckedAutomationPrefix(main:AutomationSourcePolicy.Key, checkedAccounts:Set<String>):Boolean {
        ensureInitialized()
        return resolutionStore.hasChangedCheckedPrefix(main, checkedAccounts)
    }

    internal fun automationPassBatch(forceAll: Boolean, pass: AutomationSourcePolicy.Cursor,
                                     limit: Int, independentOnly: Boolean,
                                     checkedAccounts:Set<String>? = null): List<AutomationImageCandidate> {
        ensureInitialized()
        return resolutionStore.automationImageBatch(forceAll, pass.main.order, pass.main.id, limit,
            retryingFailedImages(), pass.independent, independentOnly, checkedAccounts)
    }

    private fun retryingFailedImages(): Boolean =
        appContext.getSharedPreferences(AUTOMATION_PREFS, Context.MODE_PRIVATE).getBoolean("failed_only", false)

    /** A pre-generation Android request may restore the initial cursor only
     * from matching, pristine epoch-zero evidence. This does not reset
     * saved flags, visual checkpoints, or previously recorded evidence. */
    internal fun restoreLegacyAutomationCursor(requestForceAll: Any?): Boolean {
        ensureInitialized()
        var restored = false
        automationRuns.mutate(0L) {
            if (!AutomationStartPolicy.legacyInitialPage(automationCheckpoint(), requestForceAll)) return@mutate
            check(appContext.getSharedPreferences(AUTOMATION_PREFS, Context.MODE_PRIVATE).edit()
                .putLong(AUTOMATION_CURSOR_ORDER_KEY, -1L)
                .putInt(AUTOMATION_CURSOR_IMAGE_KEY, 0)
                .commit()) { "Could not restore the initial automation cursor." }
            restored = true
        }
        return restored
    }

    /** Record both an actual intake attempt and its verified completion.
     * Partial intake permits independent eligible work without certifying the
     * catalogue as complete. Pause/Stop still invalidate late publications. */
    fun markAutomationCatalogPrepared(expectedGeneration: Long, total: Int, message: String,
        prepared: Boolean = true): Boolean {
        ensureInitialized()
        return automationRuns.mutate(expectedGeneration) {
            check(appContext.getSharedPreferences(AUTOMATION_PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(AUTOMATION_CATALOG_ATTEMPTED_KEY, true)
                .putBoolean(AUTOMATION_CATALOG_PREPARED_KEY, prepared)
                .putInt(AUTOMATION_TOTAL_KEY, total.coerceAtLeast(0))
                .putString(AUTOMATION_CATALOG_MESSAGE_KEY, message)
                .putLong(AUTOMATION_UPDATED_AT_KEY, System.currentTimeMillis()).commit()) {
                "Could not save artwork catalogue preparation checkpoint."
            }
        }
    }

    /** WorkManager acknowledgment is not processing evidence. A handoff
     * only sets the nonterminal phase and optional exact recount; both
     * cursors, counters and an existing source/model wait remain intact. */
    internal fun retainAutomationContinuation(expectedGeneration: Long, total: Int?, message: String): Boolean {
        ensureInitialized()
        return automationRuns.publish(expectedGeneration, "queued") { state ->
            val previous = automationProgress()
            val pref = appContext.getSharedPreferences(AUTOMATION_PREFS, Context.MODE_PRIVATE)
            val edit = pref.edit().putString(AUTOMATION_STATUS_KEY, state.status)
            if (total != null) edit.putInt(AUTOMATION_TOTAL_KEY, total.coerceAtLeast(0))
            if (AutomationSourcePolicy.waitingReason(previous) == null &&
                AutomationStartPolicy.modelHold(previous) == null) edit
                .putString(AUTOMATION_MESSAGE_KEY, message)
                .putLong(AUTOMATION_UPDATED_AT_KEY, System.currentTimeMillis())
            check(edit.commit()) { "Could not retain the automation continuation." }
        }
    }

    /** WorkManager receipts only change the notice, never the saved source
     * wait, its retry stamp/deadline, or either image cursor. */
    internal fun updateAutomationSourceWaitNotice(expected: Long, reason: String, message: String): Boolean {
        ensureInitialized()
        var sameWait = false
        return automationRuns.mutate(expected) {
            if (AutomationSourcePolicy.waitingReason(automationProgress()) != reason) return@mutate
            val prefs = appContext.getSharedPreferences(AUTOMATION_PREFS, Context.MODE_PRIVATE)
            check(prefs.edit().putString(AUTOMATION_MESSAGE_KEY, message).commit()) {
                "Could not update the automation source wait notice."
            }
            sameWait = true
        } && sameWait
    }

    /** Hold an invalid page without changing either cursor, inferred
     * scope, or prior image results. Never overwrite an owner control. */
    internal fun holdUnverifiedAutomationScope(expectedGeneration: Long): Boolean {
        ensureInitialized()
        return automationRuns.publish(expectedGeneration, "blocked") { state ->
            val prefs = appContext.getSharedPreferences(AUTOMATION_PREFS, Context.MODE_PRIVATE)
            val message = "The saved artwork scope could not be verified. No originals were processed on this attempt."
            if (prefs.all[AUTOMATION_STATUS_KEY] == state.status && prefs.all[AUTOMATION_MESSAGE_KEY] == message)
                return@publish
            check(prefs.edit().putString(AUTOMATION_STATUS_KEY, state.status)
                .putString(AUTOMATION_MESSAGE_KEY, message).commit()) { "Could not retain the unverified automation scope." }
        }
    }

    fun automationCheckpoint(): Map<String, Any> {
        ensureInitialized()
        val snapshot = appContext.getSharedPreferences(AUTOMATION_PREFS, Context.MODE_PRIVATE).all
        val order = snapshot[AUTOMATION_CURSOR_ORDER_KEY] as? Long ?: -1L
        val id = snapshot[AUTOMATION_CURSOR_IMAGE_KEY] as? Int ?: 0
        val independentOrder = snapshot[AUTOMATION_INDEPENDENT_ORDER_KEY] as? Long
        val independentId = snapshot[AUTOMATION_INDEPENDENT_ID_KEY] as? Int
        val noIndependent = AUTOMATION_INDEPENDENT_ORDER_KEY !in snapshot && AUTOMATION_INDEPENDENT_ID_KEY !in snapshot
        val independentValid = noIndependent || (independentOrder != null && independentId != null &&
            independentId >= 0 && AutomationSourcePolicy.Key(independentOrder, independentId) >= AutomationSourcePolicy.Key(order, id))
        val flagsPresent = snapshot[AUTOMATION_FORCE_ALL_KEY] is Boolean && snapshot["failed_only"] is Boolean
        val legacyInitial = flagsPresent && AUTOMATION_CURSOR_ORDER_KEY !in snapshot &&
            AUTOMATION_CURSOR_IMAGE_KEY !in snapshot && noIndependent &&
            listOf(AUTOMATION_PROBED_KEY, AUTOMATION_CATALOG_ATTEMPTED_KEY, AUTOMATION_CATALOG_PREPARED_KEY,
                AUTOMATION_MODEL_WAIT_KEY).all { it !in snapshot || snapshot[it] == false } &&
            (AUTOMATION_SOURCE_WAIT_KEY !in snapshot || snapshot[AUTOMATION_SOURCE_WAIT_KEY] == "") &&
            listOf(AUTOMATION_TOTAL_KEY, AUTOMATION_PROCESSED_KEY, AUTOMATION_FAILED_KEY, AUTOMATION_SKIPPED_KEY,
                AUTOMATION_REVIEW_KEY, AUTOMATION_CURRENT_IMAGE_KEY, AUTOMATION_LAST_TIMED_IMAGE).all {
                it !in snapshot || snapshot[it] == 0
            }
        return mapOf(
            "checkpoint_present" to (AUTOMATION_CURSOR_IMAGE_KEY in snapshot),
            // A missing scope must not be interpreted as a pending-only
            // selection just because the display values below have defaults.
            "retained_worker_scope" to (snapshot[AUTOMATION_CURSOR_ORDER_KEY] is Long &&
                snapshot[AUTOMATION_CURSOR_IMAGE_KEY] is Int && id >= 0 && flagsPresent && independentValid),
            "legacy_initial_scope" to legacyInitial,
            "cursor_order" to order,
            "cursor_id" to id,
            "independent_order" to (independentOrder ?: order),
            "independent_id" to (independentId ?: id),
            "probed" to (snapshot[AUTOMATION_PROBED_KEY] == true),
            "catalog_prepared" to (snapshot[AUTOMATION_CATALOG_PREPARED_KEY] == true),
            "catalog_attempted" to (snapshot[AUTOMATION_CATALOG_ATTEMPTED_KEY] == true),
            "catalog_message" to (snapshot[AUTOMATION_CATALOG_MESSAGE_KEY] as? String).orEmpty(),
            "force_all" to (snapshot[AUTOMATION_FORCE_ALL_KEY] == true),
            "failed_only" to (snapshot["failed_only"] == true),
        )
    }

    private const val CORE_OWNER_ANALYSIS_RUN = "core_owner_analysis_pass_v1"
    private const val CORE_WD_APPROVED = "core_wd_fallback_approved_v1"
    private const val CORE_WD_RUN = "core_wd_fallback_pass_v1"
    private const val CORE_WD_REV = "core_wd_fallback_authority_v1"

    private fun coreModelPrefs() = appContext.getSharedPreferences(AUTOMATION_PREFS, Context.MODE_PRIVATE)

    /** Retired pre-E08 approvals cannot authorize any new process or write.
     * Keep historical bytes, receipt rows and feedback; revoke only execution
     * authority. Existing native receipts are rechecked against current E08. */
    internal fun <T> withCoreArtworkAuthority(ticket: CoreArtworkFallbackPolicy.Ticket, action: () -> T): T? = null
    internal fun coreArtworkAuthorityCurrent(ticket: CoreArtworkFallbackPolicy.Ticket): Boolean = false

    internal suspend fun setCoreWdFallback(expectedGeneration: Long, expectedAuthority: Long, enable: Boolean): String =
        "The legacy classifier is retired. Automation uses E08 and its signed Knowledge."

    /** One-time execution-authority retirement, not a catalogue reset. The
     * persisted cursor, pending jobs, owner corrections and evidence survive. */
    private fun retireCoreLegacyAuthority() {
        val prefs=coreModelPrefs()
        if(prefs.getBoolean("native_e08_only_v1",false))return
        check(prefs.edit().remove(CORE_WD_APPROVED).remove(CORE_WD_RUN).remove(CORE_WD_REV)
            .remove(CORE_OWNER_ANALYSIS_RUN).putBoolean("native_e08_only_v1",true).commit())
    }

    private fun ownerArtworkAnalysisSelection(includeHeldPass: Boolean): CoreOwnerArtworkAnalysis.Selection {
        val port=ownerArtworkAnalysis ?: return CoreOwnerArtworkAnalysis.Selection.Unselected
        val picked=port.selected()
        return if(picked is CoreOwnerArtworkAnalysis.Selection.Selected && !port.usesNativeRecognition(picked.ref))
            CoreOwnerArtworkAnalysis.Selection.Held else picked
    }

    /** Pin each admitted original's exact producer. An accepted E08 successor
     * can take the next original without resetting a multi-million-file pass. */
    private fun <T> withOwnerArtworkAnalysis(
        ref: CoreOwnerArtworkAnalysis.Ref, generation: Long?, remember: Boolean = false, action: () -> T,
    ): T? = automationRuns.inspect { state ->
        if (generation != null && !state.isCurrent(generation)) return@inspect null
        val selected = ownerArtworkAnalysisSelection(generation != null)
        if (selected !is CoreOwnerArtworkAnalysis.Selection.Selected || selected.ref != ref)
            return@inspect null
        action()
    }

    private fun ownerArtworkAnalysisCurrent(ref: CoreOwnerArtworkAnalysis.Ref, generation: Long?): Boolean =
        withOwnerArtworkAnalysis(ref,generation) { true } == true

    private fun holdForSelectedOwnerAnalysis() = holdForCoreAnalysis()

    private fun holdForCoreAnalysis() = mapOf(
        "ok" to false, "status" to CoreArtworkFallbackPolicy.HOLD,
        "missing_stages" to listOf("native_visual_tagger"),
        "recognition_mode" to "native_e08",
        "message" to "E08 Identification or signed Knowledge is unavailable. Saved originals and progress are retained for automatic retry.",
    )

    private val automationReadinessSnapshot = ReadinessSnapshotCache<Map<String, Any>>(5_000L) {
        android.os.SystemClock.elapsedRealtime()
    }

    fun invalidateAutomationReadiness() = automationReadinessSnapshot.invalidate()

    private fun signalCoreModelDependency() {
        invalidateAutomationReadiness()
        runtimeScope.launch(Dispatchers.IO) {
            runCatching { com.ailm.android.workers.LibraryAutomationWorker.requestModelDependencyWake(appContext) }
                .onFailure { Log.w("AsterionAutomation", "Core model wake deferred; worker recovery remains scheduled.", it) }
        }
    }

    /** Fresh local checks only: this observation cannot acquire another
     * model, start an installer, or run inference. */
    internal fun automationModelDependencyReady(): Boolean =
        AutomationStartPolicy.decide(computeAutomationReadiness(includeHeldPass = true)) == AutomationStartPolicy.Decision.RUN

    /** Run only before an immediate model wake, outside controller and
     * admission locks. Native checks metadata/signature, never an artwork. */
    internal fun proveOwnerAnalysisDependencyWake(expectedGeneration: Long): Boolean {
        val selected = ownerArtworkAnalysisSelection(includeHeldPass = true)
        if (!automationModelDependencyReady()) return false
        return CoreOwnerAnalysisWakeProof.permits(selected, { expected ->
            !Thread.currentThread().isInterrupted && automationRunIsCurrent(expectedGeneration) &&
                ownerArtworkAnalysisSelection(includeHeldPass = true) == expected
        }) { ref, requireCurrent ->
            val port = checkNotNull(ownerArtworkAnalysis)
            port.verify(ref, android.os.CancellationSignal(), requireCurrent)
        }
    }

    fun automationReadiness(): Map<String, Any> {
        val result=automationReadinessSnapshot.get {
            computeAutomationReadiness(includeHeldPass = AutomationStartPolicy.retainsExistingPage(
                automationProgress()["automation_status"].toString()))
        }
        val missing=(result["missing_stages"] as? List<*>)?.filterIsInstance<String>()
            ?.filter{it.matches(Regex("[a-z_]{1,60}"))}?.take(16).orEmpty()
        appContext.getSharedPreferences(AUTOMATION_PREFS,Context.MODE_PRIVATE).edit()
            .putString("bridge_readiness_state",result["state"]?.toString()?.takeIf{it in setOf("ready","blocked","initializing")} ?: "unavailable")
            .putString("bridge_missing_stages",missing.joinToString(","))
            .putBoolean("bridge_character_knowledge_ready",result["character_knowledge_ready"]==true)
            .putString("bridge_model_install_state",if(result["ready"]==true)"ready" else "waiting_e08")
            .putLong("bridge_readiness_observed_at_ms",System.currentTimeMillis()).apply()
        return result
    }

    /** Bounded read-only diagnostic snapshot; no model initialization, content
     * paths, credentials, inference or owner artwork are exposed. The existing
     * signed Control endpoint authenticates the caller before invoking it. */
    @JvmStatic fun bridgeAutomationEvidence(context:Context):JSONObject {
        val prefs=context.getSharedPreferences(AUTOMATION_PREFS,Context.MODE_PRIVATE)
        val snapshot=JSONObject().put("status",prefs.getString(AUTOMATION_STATUS_KEY,"idle")
            ?.takeIf{it.matches(Regex("[a-z_]{1,40}"))} ?: "unavailable")
            .put("total",prefs.getInt(AUTOMATION_TOTAL_KEY,0))
            .put("processed",prefs.getInt(AUTOMATION_PROCESSED_KEY,0))
            .put("failed",prefs.getInt(AUTOMATION_FAILED_KEY,0))
            .put("review",prefs.getInt(AUTOMATION_REVIEW_KEY,0))
            .put("skipped",prefs.getInt(AUTOMATION_SKIPPED_KEY,0))
            .put("updated_at_ms",prefs.getLong(AUTOMATION_UPDATED_AT_KEY,0))
            .put("current_image_id",prefs.getInt(AUTOMATION_CURRENT_IMAGE_KEY,0))
            .put("cursor_image_id",prefs.getInt(AUTOMATION_CURSOR_IMAGE_KEY,0))
            .put("input_probe_completed",prefs.getBoolean(AUTOMATION_PROBED_KEY,false))
            .put("last_timed_image_id",prefs.getInt(AUTOMATION_LAST_TIMED_IMAGE,0))
            .put("last_image_duration_ms",prefs.getLong(AUTOMATION_LAST_TOTAL_MS,0))
            .put("last_visual_tag_count",prefs.getInt("automation_last_visual_tags",0))
            .put("last_content_rating_count",prefs.getInt("automation_last_content_ratings",0))
            .put("last_tagging_state",prefs.getString("automation_last_tagging_state","")
                ?.takeIf{it.matches(Regex("[a-z_]{0,40}"))} ?: "unavailable")
            .put("pause_requested",prefs.getBoolean(AUTOMATION_PAUSE_REQUESTED_KEY,false))
        val readinessAt=prefs.getLong("bridge_readiness_observed_at_ms",0)
        if(readinessAt>0) snapshot.put("readiness_snapshot",JSONObject()
            .put("state",prefs.getString("bridge_readiness_state","unavailable"))
            .put("missing_stages",JSONArray(prefs.getString("bridge_missing_stages","").orEmpty().split(",").filter{it.isNotBlank()}))
            .put("character_knowledge_ready",prefs.getBoolean("bridge_character_knowledge_ready",false))
            .put("model_install_state",prefs.getString("bridge_model_install_state","unavailable"))
            .put("observed_at_ms",readinessAt))
        // The real intake records aggregate counts at its start/end. Reading
        // this bounded snapshot does not initialize models or scan a library
        // each time the authenticated Control caller requests status.
        val catalogue=context.getSharedPreferences("nexus_artwork_catalog_intake_v1",Context.MODE_PRIVATE)
        if(catalogue.contains("updated_at_ms")){
            val intake=JSONObject().put("snapshot_scope","last_observed_intake")
                .put("status",catalogue.getString("status","unavailable")
                    ?.takeIf{it in setOf("preparing","completed","interrupted","failed")} ?: "unavailable")
            for(key in listOf("updated_at_ms","registered_rows","changed_rows","excluded_rows",
                "visited_rows","conflict_rows_this_run","completed_accounts_this_run","catalogue_generation",
                "core_total_images","core_active_images","catalogue_bindings","catalogue_conflicts",
                "connected_accounts","complete_accounts","core_eligible_pending","core_eligible_all")){
                if(catalogue.contains(key))intake.put(key,catalogue.getLong(key,0L))
            }
            catalogue.getString("error_type","")?.takeIf{it.matches(Regex("[A-Za-z0-9_]{1,80}"))}
                ?.let{intake.put("error_type",it)}
            snapshot.put("catalogue_intake",intake)
        }
        val states=runCatching{
            WorkManager.getInstance(context).getWorkInfos(androidx.work.WorkQuery.Builder
                .fromUniqueWorkNames(listOf(com.ailm.android.workers.LibraryAutomationWorker.UNIQUE_WORK_NAME))
                .addStates(listOf(androidx.work.WorkInfo.State.ENQUEUED,
                    androidx.work.WorkInfo.State.RUNNING, androidx.work.WorkInfo.State.BLOCKED))
                .build()).get(1500,TimeUnit.MILLISECONDS)
                .groupingBy{it.state.name}.eachCount()
        }.getOrNull()
        snapshot.put("worker_state_verified",states!=null)
        if(states!=null)snapshot.put("active_worker_states",JSONObject(states))
        return snapshot
    }

    private fun computeAutomationReadiness(includeHeldPass: Boolean): Map<String, Any> {
        ensureInitialized()
        retireCoreLegacyAuthority()
        val primary = ownerArtworkAnalysisSelection(includeHeldPass)
        if(primary !is CoreOwnerArtworkAnalysis.Selection.Selected)return holdForCoreAnalysis()+mapOf(
            "ready" to false,"state" to "blocked","stages" to emptyList<String>(),
            "character_knowledge_ready" to false)
        // A signed first E08 edition can be selected before its ordinary
        // recovery has installed the runtime. Actual verify() reopens it,
        // checks the K07/K01 roster and fails closed before touching originals.
        return mapOf("ready" to true,"state" to "ready","stages" to listOf("owner_core_analysis"),
            "missing_stages" to emptyList<String>(),"recognition_mode" to "native_e08",
            "character_knowledge_ready" to false,
            "message" to "Using E08 Identification and signed Knowledge. Exact evidence is checked before filing.")
    }

    /** A cold worker starts in the same process as reference reconciliation.
     * Hold catalogue writes only while that migration owns the database.
     * Visual model checks are independent of metadata discovery. */
    internal fun automationMigrationActive() = fusionMigrationProblem == "preparing"

    /** A malformed record or provider exception may not poison a whole
     * keyset. Persist an exact per-original outcome before advancing it. */
    internal fun recordAutomationException(
        imageId: Int, expected: NexusRatingSource, generation: Long, failure: Exception,
    ): Map<String, Any> {
        val message = "Artwork analysis interrupted by ${failure.javaClass.simpleName}. Original kept for retry."
        return commitAutomationResult(generation) {
            database.writableDatabase.transaction(exclusive = false) {
                if (!expected.matchesRevision(nexusRatingSource(imageId))) return@transaction automationFingerprintSourceChanged()
                resolutionStore.recordProcessing(imageId, ReviewProcessing.Attempt(
                    "runtime_failure", ReviewProcessing.revision(imageId, expected), emptySet(),
                    mapOf("analysis" to "exception"), message,
                ))
                resolutionStore.markAutomationState(imageId, "retry_required", false, false, true, message)
                mapOf("ok" to false, "status" to "runtime_failure", "automation_state" to "retry_required",
                    "automation_failure_signature" to failure.javaClass.simpleName)
            }
        } ?: return interruptedAutomationResult()
    }

    fun automationGeneration(): Long {
        ensureInitialized()
        return automationRuns.snapshot().generation
    }

    fun automationRunIsCurrent(generation: Long): Boolean {
        ensureInitialized()
        return NexusAutomationPolicy.masterEnabled(appContext)&&automationRuns.isCurrent(generation)
    }

    private fun automationRecognitionEnabled()=NexusAutomationPolicy.enabled(appContext,NexusAutomationPolicy.Feature.RECOGNITION)
    private fun automationOrganizationEnabled()=NexusAutomationPolicy.enabled(appContext,NexusAutomationPolicy.Feature.ORGANIZATION)

    suspend fun <T> withAutomationAdmission(action: suspend () -> T): T {
        ensureInitialized()
        return automationRuns.admit(action)
    }

    private fun automationControlEditor(
        state: AutomationRunController.State,
        message: String? = null,
    ): android.content.SharedPreferences.Editor =
        appContext.getSharedPreferences(AUTOMATION_PREFS, Context.MODE_PRIVATE).edit()
            .putLong(AUTOMATION_GENERATION_KEY, state.generation)
            .putString(AUTOMATION_STATUS_KEY, state.status)
            .remove(AUTOMATION_SOURCE_WAIT_KEY)
            .remove(AUTOMATION_SOURCE_WAKE_AT_KEY)
            .remove(AUTOMATION_SOURCE_WAKE_STREAK_KEY)
            .remove(AUTOMATION_MODEL_WAIT_KEY)
            .putBoolean(AUTOMATION_PAUSE_REQUESTED_KEY, state.paused)
            .putBoolean(AUTOMATION_DISCOVERY_HELD, state.heldBetweenPasses)
            .putString(AUTOMATION_MESSAGE_KEY, message ?: if (state.heldBetweenPasses)
                "Automatic discovery is off. Resume to check new or changed originals."
                else when (state.status) {
                "paused" -> "Paused; current image checkpoint retained."
                "stopped" -> "Stopped by user; current image checkpoint retained."
                else -> "Automation queued."
            })
            .putLong(AUTOMATION_UPDATED_AT_KEY, System.currentTimeMillis())

    /** Save the entire queued intent in one durable preference transaction.
     * A recovery request is registered before this method is called. */
    fun prepareAutomationRun(
        expectedGeneration: Long,
        resetCheckpoint: Boolean,
        forceAll: Boolean,
        failedOnly: Boolean,
        total: Int,
        processed: Int,
        failed: Int,
        review: Int,
        skipped: Int,
        message: String,
        expectedStatus: String? = null,
    ): Long? {
        ensureInitialized()
        return automationRuns.begin(expectedGeneration, expectedStatus) { state ->
            if (resetCheckpoint && forceAll) database.writableDatabase.delete("fusion_visual_checkpoints", null, null)
            val editor = automationControlEditor(state, message)
                .putInt(AUTOMATION_TOTAL_KEY, total.coerceAtLeast(0))
                .putInt(AUTOMATION_PROCESSED_KEY, processed.coerceAtLeast(0))
                .putInt(AUTOMATION_FAILED_KEY, failed.coerceAtLeast(0))
                .putInt(AUTOMATION_REVIEW_KEY, review.coerceAtLeast(0))
                .putInt(AUTOMATION_SKIPPED_KEY, skipped.coerceAtLeast(0))
            if (resetCheckpoint) editor
                .putLong(AUTOMATION_COMPLETION_PASS_KEY, state.generation)
                .remove(CORE_OWNER_ANALYSIS_RUN)
                .remove(CORE_WD_RUN)
                .remove(AUTOMATION_INDEPENDENT_ORDER_KEY)
                .remove(AUTOMATION_INDEPENDENT_ID_KEY)
                .putLong(AUTOMATION_CURSOR_ORDER_KEY, -1L)
                .putInt(AUTOMATION_CURSOR_IMAGE_KEY, 0)
                .putBoolean(AUTOMATION_PROBED_KEY, false)
                .putBoolean(AUTOMATION_CATALOG_PREPARED_KEY, false)
                .putBoolean(AUTOMATION_CATALOG_ATTEMPTED_KEY, false)
                .remove(AUTOMATION_CATALOG_MESSAGE_KEY)
                .putBoolean(AUTOMATION_FORCE_ALL_KEY, forceAll)
                .putBoolean("failed_only", failedOnly)
                .putInt(AUTOMATION_CURRENT_IMAGE_KEY, 0)
            check(editor.commit()) { "Could not persist automation start intent and checkpoint." }
        }
    }

    fun requestAutomationPause(): Long {
        ensureInitialized()
        val generation = automationRuns.interrupt(paused = true).generation
        cancelActiveAutomationInference(generation)
        return generation
    }

    fun stopAutomationRun(): Long {
        ensureInitialized()
        val generation = automationRuns.interrupt(paused = false).generation
        cancelActiveAutomationInference(generation)
        return generation
    }

    internal fun interruptDisplayedAutomation(expected: Long, paused: Boolean): Long? {
        ensureInitialized()
        val generation = automationRuns.interruptDisplayed(expected, paused)?.generation ?: return null
        cancelActiveAutomationInference(generation)
        return generation
    }

    fun registerAutomationWork(expectedGeneration: Long, operation: () -> Unit): Boolean {
        ensureInitialized()
        return automationRuns.mutate(expectedGeneration, operation)
    }

    fun finishAutomationControl(expectedGeneration: Long, operation: () -> Unit): Boolean {
        ensureInitialized()
        return automationRuns.forGeneration(expectedGeneration, operation)
    }

    fun automationPauseRequested(): Boolean {
        ensureInitialized()
        return automationRuns.snapshot().paused
    }

    /** Shared owner control for independent nonvisual Library work. Resource
     * deferral of artwork is not a permanent ban on unrelated processing. */
    fun automationOwnerHeld():Boolean {
        ensureInitialized()
        val state=automationRuns.snapshot()
        return state.paused||state.status=="stopped"
    }

    fun repairLegacyIncompleteAutomationStates(): Int {
        ensureInitialized()
        requestNativeSeriesBackfill()
        requestLegacyOwnerSeriesRecovery()
        val reconsidered=runCatching{reconsiderNativeUnresolved()}.getOrDefault(0)
        val prefs = appContext.getSharedPreferences(AUTOMATION_PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(AUTOMATION_LEGACY_REVIEW_REPAIR_V1_KEY, false)) {
            return reconsidered
        }
        val repaired = resolutionStore.requeueLegacyReviewPendingWithoutSubjects()
        prefs.edit().putBoolean(AUTOMATION_LEGACY_REVIEW_REPAIR_V1_KEY, true).apply()
        return repaired+reconsidered
    }

    fun automationStatus(): Map<String, Any> = automationProgress() + mapOf(
        "automation_pending_review_count" to repository.countPendingReviews(),
        "automation_pending_decision_count" to repository.countPendingOwnerReviews(),
    )

    /** Never block Start, Pause, Stop or worker admission on a live Review
     * count during large catalogue imports. Missing is distinct from zero. */
    internal fun automationProgress(): Map<String, Any> {
        ensureInitialized()
        // SharedPreferences#getAll returns one snapshot under its internal
        // lock. Never read a generation/status and counters from separate
        // transactions while a start, pause or checkpoint is committing.
        val snapshot = appContext.getSharedPreferences(AUTOMATION_PREFS, Context.MODE_PRIVATE).all
        fun integer(key: String) = (snapshot[key] as? Number)?.toInt() ?: 0
        fun long(key: String) = (snapshot[key] as? Number)?.toLong() ?: 0L
        fun string(key: String) = snapshot[key] as? String ?: ""
        return mapOf(
            "automation_generation" to long(AUTOMATION_GENERATION_KEY),
            "automation_held_between_passes" to (snapshot[AUTOMATION_DISCOVERY_HELD] == true),
            "automation_status" to string(AUTOMATION_STATUS_KEY).ifBlank { "idle" },
            "automation_total" to integer(AUTOMATION_TOTAL_KEY),
            "automation_processed" to integer(AUTOMATION_PROCESSED_KEY),
            "automation_failed" to integer(AUTOMATION_FAILED_KEY),
            "automation_review" to integer(AUTOMATION_REVIEW_KEY),
            "automation_skipped" to integer(AUTOMATION_SKIPPED_KEY),
            "automation_current_image_id" to integer(AUTOMATION_CURRENT_IMAGE_KEY),
            "automation_source_wait" to string(AUTOMATION_SOURCE_WAIT_KEY),
            "automation_source_retry_at_ms" to long(AUTOMATION_SOURCE_RETRY_AT_KEY),
            "automation_source_wake_at_ms" to long(AUTOMATION_SOURCE_WAKE_AT_KEY),
            "automation_source_wake_streak" to ((snapshot[AUTOMATION_SOURCE_WAKE_STREAK_KEY] as? Int) ?: -1),
            "automation_model_wait" to (snapshot[AUTOMATION_MODEL_WAIT_KEY] == true),
            "automation_message" to string(AUTOMATION_MESSAGE_KEY),
            "automation_updated_at_ms" to long(AUTOMATION_UPDATED_AT_KEY),
            "automation_catalog_prepared" to (snapshot[AUTOMATION_CATALOG_PREPARED_KEY] == true),
            "automation_catalog_attempted" to (snapshot[AUTOMATION_CATALOG_ATTEMPTED_KEY] == true),
            "automation_last_image_ms" to long(AUTOMATION_LAST_TOTAL_MS),
            "automation_last_timed_image_id" to integer(AUTOMATION_LAST_TIMED_IMAGE),
            "automation_last_visual_tags" to integer("automation_last_visual_tags"),
            "automation_last_content_ratings" to integer("automation_last_content_ratings"),
            "automation_last_tagging_state" to string("automation_last_tagging_state"),
        )
    }

    /** Call under the owner fence. A receipt belongs to the saved two-cursor
     * pass, not its cancellation generation. Only a real checkpoint reset
     * changes this owner. An upgrade without an anchor must not guess
     * ownership of older, unbound receipts. */
    private fun completionPassOwner(generation: Long, remember: Boolean = false): Long? {
        val prefs = coreModelPrefs()
        val saved = prefs.all[AUTOMATION_COMPLETION_PASS_KEY]
        if (saved != null) return (saved as? Long)?.takeIf { it in 0L..generation }
        if (!remember) return null
        // Durably pin before the first receipt write on an upgraded pass.
        check(prefs.edit().putLong(AUTOMATION_COMPLETION_PASS_KEY, generation).commit()) {
            "Could not retain the Core completion pass owner."
        }
        return generation
    }

    /** If Fusion committed a real completion but Android stopped before the
     * preference checkpoint, account for it once without reopening the bytes. */
    internal fun recoverAutomationCompletion(generation: Long): Boolean {
        ensureInitialized()
        val verifiedPrimary = verifyOwnerArtworkReceipt(generation)
        return automationRuns.mutate(generation) {
            val checkpoint = automationCheckpoint()
            if (!AutomationStartPolicy.savedPageScope(checkpoint)) return@mutate
            val before = AutomationSourcePolicy.cursor(checkpoint)
            val completionOwner = completionPassOwner(generation) ?: return@mutate
            database.writableDatabase.transaction(exclusive = false) {
                val primary = ownerArtworkAnalysisSelection(includeHeldPass = true)
                if (primary !is CoreOwnerArtworkAnalysis.Selection.Unselected) {
                    if (primary is CoreOwnerArtworkAnalysis.Selection.Selected && primary.ref == verifiedPrimary &&
                        ownerArtworkAnalysisCurrent(primary.ref,generation)) {
                        val comparison = CoreAutomationCompletionStore.pending(this,completionOwner,before)
                            ?.let { pendingDuplicateReferral(this,it,CoreAutomationCompletionStore.duplicateProducer(primary.ref)) }
                        if (comparison != null) {
                            publishRecoveredCoreStep(generation,comparison,reviewed = true)
                            return@transaction
                        }
                        val receipt = CoreOwnerArtworkEvidence.pending(this,completionOwner,before,primary.ref)
                        if (receipt != null) {
                            val image = receipt.step.imageId
                            val source = readNexusRatingSource(this,image)
                            if (source != null && ReviewProcessing.revision(image,source) == receipt.sourceRevision) {
                                val organizationPending=rawQuery("SELECT 1 FROM fusion_automation_state WHERE image_id=? AND state='organization_pending'",arrayOf(image.toString())).use{it.moveToFirst()}
                                publishRecoveredCoreStep(generation,receipt.step,reviewed = !organizationPending&&!hasCompletedFiling(this,image,source),deferred=organizationPending)
                                return@transaction
                            }
                        }
                        val referred = pendingUnsupportedOwnerReferral(this,completionOwner,before,primary.ref)
                            ?: return@transaction
                        publishRecoveredCoreStep(generation,referred,reviewed = true)
                    }
                    return@transaction
                }
            }
        }
    }

    /** The comparison row is canonically attached to the larger ID;
     * the worker cursor must still account for the original it attempted. */
    private fun pendingDuplicateReferral(
        db: SQLiteDatabase, receipt: CoreAutomationCompletionStore.Receipt, producer: String,
    ): AutomationSourcePolicy.CompletionStep? {
        if (!receipt.reviewed) return null
        val link = CoreAutomationCompletionStore.duplicateLink(receipt.revision) ?: return null
        if (link.processedId != receipt.step.imageId) return null
        val firstId = maxOf(link.processedId, link.peerId)
        val secondId = minOf(link.processedId, link.peerId)
        val first = readNexusRatingSource(db,firstId) ?: return null
        val second = readNexusRatingSource(db,secondId) ?: return null
        if (first.uri == second.uri || first.sha256?.matches(Regex("[a-f0-9]{64}")) != true ||
            first.sha256 != second.sha256 || (first.bytes ?: 0L) <= 0L || first.bytes != second.bytes ||
            (first.account != null && first.account == second.account && first.remoteId == second.remoteId) ||
            nexusArtworkCatalogStore().hasSourceConflict(firstId) ||
            nexusArtworkCatalogStore().hasSourceConflict(secondId)) return null
        val revision = FusionDuplicateConsolidation.revision(firstId,first,secondId,second)
        if (receipt.revision != CoreAutomationCompletionStore.bindDuplicateReferral(link,revision,producer)) return null
        val current = db.rawQuery("""
            SELECT image_uri,comparison_key,payload_json FROM review_items
            WHERE review_id=? AND image_id=? AND status='pending' AND review_type='duplicate_candidate'
        """.trimIndent(),arrayOf(link.noticeId.toString(),firstId.toString())).use { row ->
            if (!row.moveToFirst() || row.getString(0) != first.uri || row.getString(1) != revision) false
            else runCatching { JSONObject(row.getString(2)) }.getOrNull()?.let { payload ->
                payload.optString("duplicate_kind") == "exact" && payload.opt("duplicate_of_image_id") == secondId &&
                    payload.optString("duplicate_of_uri") == second.uri && payload.optString("pair_revision") == revision
            } == true
        }
        return receipt.step.takeIf { current }
    }

    private fun pendingUnsupportedOwnerReferral(
        db: SQLiteDatabase, owner: Long, before: AutomationSourcePolicy.Cursor,
        ref: CoreOwnerArtworkAnalysis.Ref,
    ): AutomationSourcePolicy.CompletionStep? {
        val referral = CoreAutomationCompletionStore.pending(db,owner,before)
            ?.takeIf { it.reviewed } ?: return null
        val image = referral.step.imageId
        val original = readNexusRatingSource(db,image)?.takeIf { it.sha256 != null } ?: return null
        if (nexusArtworkCatalogStore().hasSourceConflict(image)) return null
        val revision = ReviewProcessing.revision(image,original) ?: return null
        return referral.step.takeIf {
            referral.revision == CoreAutomationCompletionStore.bindUnsupportedOwnerOriginal(revision,ref)
        }
    }

    /** Recheck a pending owner's exact package outside the generation lock.
     * This never opens an original or repeats inference. Publication below
     * rechecks the same selection and both cursor predecessors. */
    private fun verifyOwnerArtworkReceipt(generation: Long): CoreOwnerArtworkAnalysis.Ref? {
        val selected = ownerArtworkAnalysisSelection(includeHeldPass = true)
            as? CoreOwnerArtworkAnalysis.Selection.Selected ?: return null
        if (!ownerArtworkAnalysisCurrent(selected.ref,generation)) return null
        val saved = automationCheckpoint()
        if (!AutomationStartPolicy.savedPageScope(saved)) return null
        val owner = completionPassOwner(generation) ?: return null
        val db = database.readableDatabase
        val before = AutomationSourcePolicy.cursor(saved)
        val duplicate = CoreAutomationCompletionStore.pending(db,owner,before)
            ?.let { pendingDuplicateReferral(db,it,CoreAutomationCompletionStore.duplicateProducer(selected.ref)) }
        if (CoreOwnerArtworkEvidence.pending(db,owner,before,selected.ref) == null &&
            pendingUnsupportedOwnerReferral(db,owner,before,selected.ref) == null && duplicate == null) return null
        val port = ownerArtworkAnalysis ?: return null
        return try {
            port.verify(selected.ref,android.os.CancellationSignal()) {
                if (!ownerArtworkAnalysisCurrent(selected.ref,generation) || Thread.currentThread().isInterrupted)
                    throw android.os.OperationCanceledException()
            }
            selected.ref
        } catch (_: android.os.OperationCanceledException) { null }
        catch (_: LinkageError) { null }
        catch (failure: Exception) {
            if (failure is android.database.sqlite.SQLiteException) throw failure
            null
        }
    }

    private fun publishRecoveredCoreStep(
        generation: Long, step: AutomationSourcePolicy.CompletionStep, reviewed: Boolean,deferred:Boolean=false,
    ) {
        val old = automationProgress()
        // An outstanding hold owns its observed timestamp for Retry.
        if (AutomationSourcePolicy.waitingReason(old) != null || AutomationStartPolicy.modelHold(old) != null)
            return
        fun count(field: String) = (old["automation_$field"] as Int)
        val processed = Math.addExact(count("processed"), 1)
        val next = step.after
        check(updateAutomationStatus(
            status = old["automation_status"].toString(),
            total = maxOf(processed, count("total")), processed = processed, failed = count("failed"),
            review = Math.addExact(count("review"), if (reviewed) 1 else 0),
            skipped = Math.addExact(count("skipped"),if(deferred)1 else 0), currentImageId = step.imageId,
            message = "Recovered a saved Core result; no analysis repeated.",
            cursorOrder = next.main.order, cursorImageId = next.main.id,
            independentOrder = next.independent.order, independentId = next.independent.id,
            expectedGeneration = generation, sourceWait = old["automation_source_wait"].toString(),
            modelWait = old["automation_model_wait"] == true,
        )) { "Verified image checkpoint was superseded." }
    }

    fun updateAutomationStatus(
        status: String,
        total: Int,
        processed: Int,
        failed: Int,
        review: Int = 0,
        skipped: Int = 0,
        currentImageId: Int = 0,
        message: String = "",
        cursorOrder: Long? = null,
        cursorImageId: Int? = null,
        expectedGeneration: Long,
        independentOrder: Long? = null,
        independentId: Int? = null,
        sourceWait: String = "",
        modelWait: Boolean = false,
        sourceRetryAtMs: Long = 0L,
        sourceWakeDelayMs: Long? = null,
        sourceWakeStreak: Int? = null,
    ): Boolean {
        ensureInitialized()
        return automationRuns.publish(expectedGeneration, status) { state ->
            val now = System.currentTimeMillis()
            val editor = appContext.getSharedPreferences(AUTOMATION_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(AUTOMATION_STATUS_KEY, state.status)
                .putLong(AUTOMATION_GENERATION_KEY, state.generation)
                .putBoolean(AUTOMATION_PAUSE_REQUESTED_KEY, state.paused)
                .putInt(AUTOMATION_TOTAL_KEY, total.coerceAtLeast(0))
                .putInt(AUTOMATION_PROCESSED_KEY, processed.coerceAtLeast(0))
                .putInt(AUTOMATION_FAILED_KEY, failed.coerceAtLeast(0))
                .putInt(AUTOMATION_REVIEW_KEY, review.coerceAtLeast(0))
                .putInt(AUTOMATION_SKIPPED_KEY, skipped.coerceAtLeast(0))
                .putInt(AUTOMATION_CURRENT_IMAGE_KEY, currentImageId.coerceAtLeast(0))
                .putString(AUTOMATION_MESSAGE_KEY, message)
                .putString(AUTOMATION_SOURCE_WAIT_KEY, sourceWait)
                .putBoolean(AUTOMATION_MODEL_WAIT_KEY, modelWait)
                .putLong(AUTOMATION_UPDATED_AT_KEY, now)
            // The local successor belongs to this typed wait, not to the
            // provider's longer shared deadline. Save it before any enqueue.
            require((sourceWakeDelayMs == null) == (sourceWakeStreak == null))
            if (sourceWakeDelayMs != null && sourceWakeStreak != null) {
                require(state.status == "queued" && !modelWait &&
                    AutomationSourcePolicy.validSourceWake(sourceWait, sourceWakeDelayMs, sourceWakeStreak))
                editor.putLong(AUTOMATION_SOURCE_WAKE_AT_KEY, Math.addExact(now, sourceWakeDelayMs))
                    .putInt(AUTOMATION_SOURCE_WAKE_STREAK_KEY, sourceWakeStreak)
            } else {
                editor.remove(AUTOMATION_SOURCE_WAKE_AT_KEY).remove(AUTOMATION_SOURCE_WAKE_STREAK_KEY)
            }
            // The TeraBox service deadline covers every scope and survives
            // control changes; successful local work cannot erase it.
            if (sourceRetryAtMs > 0L) editor.putLong(AUTOMATION_SOURCE_RETRY_AT_KEY,
                maxOf(sourceRetryAtMs, AutomationSourcePolicy.cooldownDeadline(automationProgress())))
            if (cursorOrder != null && cursorImageId != null) {
                require((independentOrder == null) == (independentId == null))
                editor.putLong(AUTOMATION_INDEPENDENT_ORDER_KEY, independentOrder ?: cursorOrder)
                    .putInt(AUTOMATION_INDEPENDENT_ID_KEY, independentId ?: cursorImageId)
                // Durable per-image cursor prevents losing progress on abrupt process death.
                check(editor.putLong(AUTOMATION_CURSOR_ORDER_KEY, cursorOrder)
                    .putInt(AUTOMATION_CURSOR_IMAGE_KEY, cursorImageId).commit()) {
                    "Could not save image processing checkpoint."
                }
            } else {
                check(editor.commit()) { "Could not persist automation progress." }
            }
        }
    }

    fun runKnowledgePackExecution(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val prepared = prepareAiPipelinePayload(payload + mapOf("task_type" to "knowledge_pack_execution"))
        val response = localAiManager.executeKnowledgePack(prepared)
        applyPipelineSideEffects(prepared, response)
        return response
    }

    fun ensureBundledBookOcr(): Boolean {
        ensureInitialized()
        return localAiManager.ensureBundledBookOcr()
    }

    fun runOcrPipeline(payload: Map<String, Any>): Map<String, Any> {
        return runAiPipeline(payload + mapOf("task_type" to "ocr"))
    }

    fun runCaptioningPipeline(payload: Map<String, Any>): Map<String, Any> {
        return runAiPipeline(payload + mapOf("task_type" to "captioning"))
    }

    /**
     * Native character suggestions are derived exclusively from real visual
     * classifier scores and the installed Fusion character feature index.
     * Image-wide evidence cannot identify a specific person in a group; do
     * not fabricate subject boxes, identity confidence or automatic matches.
     */
    private val retiredIdentificationTasks=setOf("tag_prediction","character_recognition","series_recognition",
        "artist_recognition","classification","detection","face_feature_extraction","embedding_generation",
        "duplicate_detection","nsfw_classification")

    fun runCharacterRecognitionPipeline(payload: Map<String, Any>): Map<String, Any> = runNativeIdentificationRequest(payload)
    fun runSeriesRecognitionPipeline(payload: Map<String, Any>): Map<String, Any> = runNativeIdentificationRequest(payload)
    fun runArtistRecognitionPipeline(payload: Map<String, Any>): Map<String, Any> = runNativeIdentificationRequest(payload)
    fun runTagPredictionPipeline(payload: Map<String, Any>): Map<String, Any> = runNativeIdentificationRequest(payload)

    private fun runNativeIdentificationRequest(payload:Map<String,Any>):Map<String,Any>{
        ensureInitialized()
        val id=payload["image_id"].toIntOrNullValue() ?: return mapOf("ok" to false,"status" to "invalid",
            "message" to "Identification requires an exact indexed original.")
        val pinned=nexusRatingSource(id) ?: return automationFingerprintSourceChanged()
        return runSelectedArtworkWorkflow(id,pinned)
    }

    /** Manually enabled SP does not become a fabricated classifier score. */
    private fun userEnabledSpecies(imageId: Int): Set<String> =
        resolutionStore.currentImageCanonicalTags(imageId)
            .asSequence()
            .filter { it.source == "manual" && it.tagId.startsWith("SP") }
            .map { it.tagId.uppercase(java.util.Locale.ROOT) }
            .toSet()

    /** Only real fixed-head scores are allowed into the native Fusion mapper. */
    private fun mapNativeClassifierToFusion(
        response: Map<String, Any>,
        model: NativeTaggerModel?,
        verifiedSpeciesIds: Set<String> = emptySet(),
        subjectScoped: Boolean = false,
        sceneryOrder: Boolean = false,
        imageId: Int? = null,
        subjectIndex: Int? = null,
        cacheFeature: Boolean = true,
    ): Map<String, Any> {
        val raw = (response["raw_result"] as? Map<*, *>)
            ?.entries?.mapNotNull { (key, value) ->
                key?.toString()?.let { text -> value?.let { text to it } }
            }?.toMap().orEmpty()
        val scoredLabels = (raw.resultMap()["scored_tags"] as? List<*>).orEmpty()
            .mapNotNull { item ->
                val row = item as? Map<*, *> ?: return@mapNotNull null
                val label = row["tag"]?.toString()?.trim().orEmpty()
                val confidence = (row["score"] as? Number)?.toDouble() ?: return@mapNotNull null
                label.takeIf(String::isNotBlank)?.let { FusionVisualLabelMapper.LabelScore(it, confidence) }
            }
        // Real WD pooled features are emitted by the pinned second ONNX
        // output. Never substitute text labels, names, or class probabilities.
        val feature = FusionVisualLinearMath.readFeature(raw.resultMap()["fusion_feature_vector"] as? List<*>)
        val localScores = if (cacheFeature && feature != null &&
                model?.id == "asterion-wd-vit-tagger-v3") {
            runCatching {
                val hash = model.packageHash.lowercase(java.util.Locale.ROOT)
                if (imageId != null) fusionVisualHead.cache(
                    imageId, if (subjectScoped) subjectIndex else null, hash, feature)
                fusionVisualHead.predict(
                    if (subjectScoped) subjectIndex ?: 0 else null, hash, feature)
            }.getOrElse { error ->
                Log.w("AsterionFusionLearning", "Visual head unavailable; fixed model preserved", error)
                emptyMap()
            }.filterKeys(observedCatalog()::containsKey)
        } else emptyMap()
        val scores = scoredLabels.filterNot { it.label.startsWith("__wd_") ||
            it.label in localScores.keys } +
            localScores.map { (id, score) -> FusionVisualLabelMapper.LabelScore(id, score) }
        val vocabulary = if (localScores.isEmpty()) model?.labels.orEmpty() else {
            val current = model?.labels.orEmpty()
            val signature = (model?.packageHash ?: "") + ":" +
                localScores.keys.sorted().joinToString(",")
            synchronized(fusionOnlineVocabularyLock) {
                if (signature != fusionOnlineVocabularyKey) {
                    fusionOnlineVocabularyKey = signature
                    fusionOnlineVocabulary = (current + localScores.keys).distinct()
                }
                fusionOnlineVocabulary
            }
        }
        val mapped = FusionVisualLabelMapper(fusionTaxonomy).evaluate(
            scores = scores,
            modelVocabulary = vocabulary,
            modelId = model?.id ?: "no_native_tagger",
            // WD ViT v3 uses multi-label outputs; this conservative starting
            // threshold still needs calibration against the 10-image device set.
            minimumScore = if (model?.id == "asterion-wd-vit-tagger-v3") 0.32 else 0.76,
            minimumScoreById = localScores.keys.associateWith {
                FusionVisualLinearMath.ADMISSION
            },
            verifiedSpeciesIds = verifiedSpeciesIds,
            subjectScoped = subjectScoped,
            sceneryOrder = sceneryOrder,
        )
        // Preserve verified native artwork-rating evidence separately from
        // general visual tag candidates. Qwen text cannot populate this field.
        val artworkHeadScores = if (model?.id == "asterion-wd-vit-tagger-v3" && response["ok"] == true)
            FusionNsfwRatingPolicy.artworkHeadScores(
                scoredLabels.map { it.label to it.confidence }, model.labels,
            ) else null
        val rating = if (artworkHeadScores != null)
            FusionNsfwRatingPolicy.evaluateArtworkHead(
                scoredLabels.map { it.label to it.confidence }, model!!.labels,
            ) else null
        val medium = VisualMediumPolicy.fromNativeScores(
            scores = scoredLabels.map { it.label to it.confidence },
            modelVocabulary = model?.labels.orEmpty(),
            modelId = model?.id.orEmpty(),
        )
        val nativeMedium: Map<String, Any> = medium?.let { observation ->
            mapOf(
                "visual_medium" to mapOf(
                    "kind" to observation.medium,
                    "confidence" to observation.confidence,
                    "evidence" to observation.evidence,
                ),
            )
        } ?: emptyMap()
        val nativeRating: Map<String, Any> = rating?.let { evidence ->
            mapOf(
                "artwork_rating" to mapOf(
                    "canonical_name" to evidence.canonicalName,
                    "confidence" to evidence.confidence,
                    "originating_class" to evidence.originatingClass,
                ),
            )
        } ?: emptyMap()
        val nativeRatingReceipt: Map<String, Any> = artworkHeadScores?.let { scores ->
            mapOf("artwork_rating_head" to mapOf(
                "status" to "evaluated", "model_id" to model!!.id,
                "model_version" to model.version, "model_hash" to model.packageHash,
                "scores" to scores,
            ))
        } ?: emptyMap()
        val calibrated = NativeTagFeedbackLearning(
            appContext.getSharedPreferences("asterion_fusion_tag_feedback_v1", Context.MODE_PRIVATE)
        ).calibrate(mapped + mapOf("online_fusion_ids" to localScores.keys.toList()),
            if (model?.id == "asterion-wd-vit-tagger-v3") 0.40 else 0.82)
        return calibrated + nativeMedium + nativeRating + nativeRatingReceipt
    }

    /**
     * Real pixel-region evidence for characters. YOLO detects people, then
     * the existing WD specialist classifies crops; no generated language
     * labels or whole-image confidences are assigned to multiple people.
     * One large unobstructed subject may reuse the already executed WD pass.
     * A model failure leaves a visible Review reason and does not move files.
     */
    private fun runVisualStage(checkpoint: VisualStageCheckpoint?, stage: String, payload: Map<String, Any>): Map<String, Any> {
        checkpoint?.read(stage)?.let { return it }
        val output = localAiManager.runPipeline(payload)
        val raw = output["raw_result"] as? Map<*, *>
        val result = (raw?.get("result") as? Map<*, *>) ?: raw
        val scores = result?.get("scored_tags") as? List<*>
        val features = result?.get("fusion_feature_vector") as? List<*>
        if (output["ok"] == true && !scores.isNullOrEmpty())
            checkpoint?.save(stage, scores, features)
        return output
    }

    private fun stableSubjectIndices(imageId: Int, regions: List<AnimePersonBoxDecoder.Region>): List<Int>? {
        val db = database.readableDatabase
        val stored = mutableSetOf<Int>()
        db.rawQuery("SELECT subject_index FROM fusion_image_subjects WHERE image_id=?",
            arrayOf(imageId.toString())).use { rows ->
            while (rows.moveToNext()) stored += rows.getInt(0)
        }
        val previous = mutableMapOf<Int, AnimePersonBoxDecoder.Region>()
        db.rawQuery("SELECT metadata_json FROM fusion_image_profiles WHERE image_id=?",
            arrayOf(imageId.toString())).use { rows ->
            if (rows.moveToFirst()) {
                val anchors = org.json.JSONObject(rows.getString(0).orEmpty().ifBlank { "{}" })
                    .optJSONArray("native_subject_regions")
                for (i in 0 until (anchors?.length() ?: 0)) {
                    val anchor = anchors?.optJSONObject(i) ?: return null
                    val bounds = anchor.optJSONArray("bbox") ?: return null
                    val id = anchor.optInt("subject_index", -1)
                    if (bounds.length() != 4 || id < 0 || id in previous) return null
                    previous[id] = AnimePersonBoxDecoder.Region(bounds.getInt(0), bounds.getInt(1),
                        bounds.getInt(2), bounds.getInt(3), 0.0)
                }
            }
        }
        return SubjectRegionAssociation.indices(regions, previous, stored)
    }

    private fun classifyDetectedSubjects(
        prepared: Map<String, Any>,
        imageId: Int?,
        model: NativeTaggerModel,
        stopOnAutomationCancel: Boolean = false,
        deadlineElapsedMs: Long? = null,
        checkpoint: VisualStageCheckpoint? = null,
        coreAuthority: CoreArtworkFallbackPolicy.Ticket? = null,
    ): Map<String, Any> {
        val generation = (prepared["automation_generation"] as? Number)?.toLong()
        fun runCurrent(): Boolean = !Thread.currentThread().isInterrupted &&
            (coreAuthority == null || coreArtworkAuthorityCurrent(coreAuthority)) &&
            (!stopOnAutomationCancel || (generation != null && automationRunIsCurrent(generation)))
        if (!runCurrent()) return mapOf("subjects" to emptyList<Any>(),
            "subject_detection_status" to "interrupted", "subject_detection_incomplete" to true)
        val sourcePath = sequenceOf(
            "image_uri", "file_path", "image_path", "path", "uri",
        ).mapNotNull { prepared[it]?.toString()?.takeIf(String::isNotBlank) }
            .map { it.removePrefix("file://") }
            .firstOrNull { File(it).isFile }
            ?: return mapOf("subjects" to emptyList<Map<String, Any>>(),
                "subject_detection_status" to "no_local_source")
        return runCatching {
            val detector = AnimePersonDetector(appContext)
            val detectorBudgetMs = deadlineElapsedMs?.let { it - SystemClock.elapsedRealtime() }
                ?.coerceAtMost(6_000L) ?: 6_000L
            if (detectorBudgetMs <= 0L) return@runCatching mapOf<String, Any>(
                "subjects" to emptyList<Any>(), "subject_detection_status" to "deadline_exhausted",
                "subject_detection_incomplete" to true,
            )
            val detected = detector.detect(File(sourcePath),
                automationGeneration = if (stopOnAutomationCancel) generation else null,
                timeoutMs = detectorBudgetMs, coreAuthority = coreAuthority)
            detected.use { detection ->
                val cropDirectory = File(appContext.cacheDir, "subject_observations")
                val totalArea = (detection.bitmap.width.toLong() * detection.bitmap.height).coerceAtLeast(1L)
                // Every detected character owns its own subject tag space.
                // Serial, bounded native inference prevents model overlap;
                // no other character's observations can fill its families.
                val all = detection.regions.sortedByDescending { it.area }
                val indices = if (imageId == null) all.indices.toList() else stableSubjectIndices(imageId, all)
                if (indices == null) return@use mapOf<String, Any>(
                    "subjects" to emptyList<Any>(), "subject_detection_status" to "subject_association_review",
                    "detected_subject_count" to all.size, "subject_detection_incomplete" to true,
                    "subject_failure_code" to "previous_subject_regions_could_not_be_matched",
                )
                val analysisDeadline = if (all.size > 1 && deadlineElapsedMs != null) {
                    maxOf(deadlineElapsedMs, SystemClock.elapsedRealtime() +
                        (all.size * 5_500L).coerceAtMost(32_000L))
                } else deadlineElapsedMs
                val catalog = observedCatalog()
                val observations = mutableListOf<Map<String, Any>>()
                val haveIndexedVisualSheets = resolutionStore.hasAnyValidatedCharacterEvidence()
                var cropPasses = 0
                var upperRecoveryPasses = 0
                var embeddingPasses = 0
                val cropFailures = mutableMapOf<Int, String>()
                var cropError = ""
                for ((position, box) in all.withIndex()) {
                    val index = indices[position]
                    if (!runCurrent()) break
                    if (analysisDeadline != null &&
                        SystemClock.elapsedRealtime() >= analysisDeadline - 750L) break
                    val overlaps = detection.regions.any { other ->
                        other !== box && AnimePersonBoxDecoder.intersectionOverUnion(box, other) >= 0.18
                    }
                    // Even a large detected person can have foreground
                    // decorations/plants inside the uncropped full image.
                    // Never treat global WD labels as subject-local anatomy.
                    val fusionTags = try {
                        val crop = detector.crop(detection, box, cropDirectory)
                        try {
                            cropPasses++
                            val source = prepared.filterKeys {
                                it !in setOf("image_id", "_asterion_staged_remote_path",
                                    "original_uri", "remote_source_uri")
                            } + mapOf(
                                "image_uri" to crop.absolutePath,
                                "uri" to crop.absolutePath,
                                "image_path" to crop.absolutePath,
                                "file_path" to crop.absolutePath,
                                "source_path" to crop.absolutePath,
                                "path" to crop.absolutePath,
                                "task_type" to "tag_prediction",
                                "stages" to listOf("tag_prediction"),
                                "fusion_candidate_labels" to FusionVisualLabelMapper.candidateHeadLabels(
                                    fusionTaxonomy.allTags(), model.labels),
                                "model_id" to model.id,
                                "version" to model.version,
                                "direct_automation_dispatch" to true,
                                "timeout_ms" to (analysisDeadline?.let {
                                    (it - SystemClock.elapsedRealtime()).coerceIn(800L, 4_500L)
                                } ?: 120_000L),
                                "max_retries" to 0,
                            )
                            val response = runVisualStage(checkpoint, "subject/${box.bounds().joinToString(",")}",
                                source)
                            if (response["ok"] == true) {
                                mapNativeClassifierToFusion(
                                    response, model,
                                    // An image-level manual species must not be
                                    // attached to each person in a group.
                                    if (detection.regions.size == 1 && imageId != null)
                                        userEnabledSpecies(imageId) else emptySet(),
                                    subjectScoped = true,
                                    imageId = imageId,
                                    subjectIndex = index,
                                    cacheFeature = !overlaps,
                                )
                            } else {
                                throw IllegalStateException(response["status"]?.toString() ?: "subject_crop_failed")
                            }
                        } finally {
                            crop.delete()
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (storage: SQLiteException) {
                        throw storage
                    } catch (failure: Exception) {
                        cropError = failure.javaClass.simpleName
                        cropFailures[index] = cropError
                        Log.w("AsterionSubjects", "Subject crop unavailable at index " + index, failure)
                        continue
                    }
                    val rawScoped = (fusionTags["scored_tags"] as? List<*>)
                        .orEmpty().mapNotNull { item ->
                            val row = item as? Map<*, *> ?: return@mapNotNull null
                            val id = row["tag"]?.toString().orEmpty()
                            val candidate = catalog[id] ?: return@mapNotNull null
                            val score = (row["score"] as? Number)?.toDouble() ?: return@mapNotNull null
                            if (!score.isFinite() || score !in 0.0..1.0 ||
                                (!FusionVisualLabelMapper.acceptsRegion(candidate, true))) return@mapNotNull null
                            mapOf<String, Any>(
                                "id" to id, "confidence" to score,
                                "visible" to true,
                                "evidence" to "wd_vit_v3_subject_crop_verified",
                            )
                        }.toMutableList()
                    // Only a still-missing upper-character family triggers
                    // ONE additional focused WD inference; reuse the same
                    // native model session and stop when the 10s deadline
                    // cannot accommodate another bounded inference.
                    val primaryScores = rawScoped.associate { record ->
                        record.getValue("id").toString() to
                            (record.getValue("confidence") as Number).toDouble()
                    }
                    if (PrimaryFocusRecoveryPolicy.shouldAttempt(
                            existing = primaryScores,
                            overlappingOtherSubject = overlaps,
                            remainingMs = analysisDeadline?.minus(
                                SystemClock.elapsedRealtime()) ?: 0L,
                            width = box.width, height = box.height,
                        )) {
                        runCatching {
                            val focused = detector.cropUpperSubject(
                                detection, box, cropDirectory)
                            try {
                                val remaining = (analysisDeadline?.minus(
                                    SystemClock.elapsedRealtime()) ?: 0L).coerceAtLeast(0L)
                                if (remaining >= 2_200L) {
                                    val inputs = prepared.filterKeys {
                                        it !in setOf("image_id", "_asterion_staged_remote_path",
                                            "original_uri", "remote_source_uri")
                                    } + mapOf(
                                        "image_uri" to focused.absolutePath,
                                        "uri" to focused.absolutePath,
                                        "image_path" to focused.absolutePath,
                                        "file_path" to focused.absolutePath,
                                        "source_path" to focused.absolutePath,
                                        "path" to focused.absolutePath,
                                        "task_type" to "tag_prediction",
                                        "stages" to listOf("tag_prediction"),
                                        "fusion_candidate_labels" to FusionVisualLabelMapper.candidateHeadLabels(
                                            fusionTaxonomy.allTags(), model.labels),
                                        "model_id" to model.id,
                                        "version" to model.version,
                                        "direct_automation_dispatch" to true,
                                        "timeout_ms" to (remaining - 450L).coerceIn(700L, 2_000L),
                                        "max_retries" to 0,
                                    )
                                    upperRecoveryPasses++
                                    val focusedResult = runVisualStage(checkpoint, "upper/${box.bounds().joinToString(",")}",
                                        inputs)
                                    if (focusedResult["ok"] == true) {
                                        val mapped = mapNativeClassifierToFusion(
                                            focusedResult, model,
                                            if (detection.regions.size == 1 && imageId != null)
                                                userEnabledSpecies(imageId) else emptySet(),
                                            subjectScoped = true,
                                            imageId = imageId,
                                            subjectIndex = index,
                                            cacheFeature = false,
                                        )
                                        (mapped["scored_tags"] as? List<*>).orEmpty()
                                            .forEach { entry ->
                                                val tag = entry as? Map<*, *> ?: return@forEach
                                                val id = tag["tag"]?.toString().orEmpty()
                                                val family = id.take(2)
                                                val score = (tag["score"] as? Number)?.toDouble()
                                                    ?: return@forEach
                                                val previous = rawScoped
                                                    .filter { it["id"]?.toString()?.startsWith(family) == true }
                                                    .maxOfOrNull {
                                                        (it["confidence"] as? Number)?.toDouble()
                                                            ?: 0.0
                                                    } ?: 0.0
                                                // A focused crop is useful only
                                                // when clearly better than the
                                                // existing person-wide result.
                                                if (!PrimaryFocusRecoveryPolicy.acceptFocusedEvidence(
                                                        family, previous, score) ||
                                                    catalog[id] == null) return@forEach
                                                // Focused evidence supplements the same
                                                // person's original crop. Do not erase
                                                // other genuine same-family values
                                                // (heterochromia, multicolor hair,
                                                // multiple hairstyles) to store one tag.
                                                val focusedRecord = mapOf<String, Any>(
                                                    "id" to id, "confidence" to score,
                                                    "visible" to true,
                                                    "evidence" to
                                                        "wd_vit_v3_primary_upper_focus_verified",
                                                )
                                                val oldIndex = rawScoped.indexOfFirst {
                                                    it["id"] == id
                                                }
                                                if (oldIndex < 0) rawScoped += focusedRecord
                                                else if (((rawScoped[oldIndex]["confidence"] as? Number)
                                                        ?.toDouble() ?: 0.0) < score) {
                                                    rawScoped[oldIndex] = focusedRecord
                                                }
                                            }
                                    }
                                }
                            } finally {
                                focused.delete()
                            }
                        }.onFailure { error ->
                            if (error is kotlinx.coroutines.CancellationException || error is SQLiteException ||
                                error is Error) throw error
                            Log.w("AsterionSubjects",
                                "Optional bounded upper-subject recovery unavailable", error)
                        }
                    }
                    // A real crop may still produce competing WD labels.
                    // Resolve conflicts before both the success gate and the
                    // persisted Fusion evidence see these attributes.
                    val candidateScores = rawScoped.associate { record ->
                        record.getValue("id").toString() to
                            (record.getValue("confidence") as Number).toDouble()
                    }
                    val cropConsistency = SubjectTagConsistencyPolicy.reconcile(
                        candidateScores,
                        candidateScores.keys.associateWith { id ->
                            catalog[id]?.name.orEmpty()
                        },
                        nativeSubjectCrop = true,
                    )
                    val scoped = rawScoped.filter { item ->
                        !overlaps && item["id"]?.toString().orEmpty() in cropConsistency.accepted.keys
                    }
                    val withheld = if (overlaps) candidateScores.keys.associateWith { "subject_overlap_review" }
                        else cropConsistency.withheld
                    // Finished character sheets are indexed with the same
                    // configured image-embedding stage. Compare only a crop
                    // belonging to one detected person; a group-wide vector
                    // must never be copied to every person.
                    val visualEmbedding: List<Double> =
                        if (haveIndexedVisualSheets && !overlaps &&
                            (analysisDeadline == null ||
                                SystemClock.elapsedRealtime() < analysisDeadline - 1_500L)) {
                            try {
                                val crop = detector.crop(detection, box, cropDirectory)
                                try {
                                    val request = if (runCurrent()) AutomationSubjectEmbeddingRequest.create(
                                        crop.absolutePath, stopOnAutomationCancel, generation,
                                        analysisDeadline?.let { it - SystemClock.elapsedRealtime() },
                                    ) else null
                                    val response = request?.let(localAiManager::runPipeline).orEmpty()
                                    val result = (response["result"] as? Map<*, *>)
                                        ?.toStringAnyMap().orEmpty()
                                    val rawVector = (result["embedding"] as? List<*>)
                                        ?.mapNotNull { (it as? Number)?.toDouble() }.orEmpty()
                                    if (runCurrent() && response["ok"] == true &&
                                        rawVector.size in 16..8192 &&
                                        rawVector.all(Double::isFinite)) {
                                        embeddingPasses++
                                        rawVector
                                    } else emptyList()
                                } finally {
                                    crop.delete()
                                }
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (storage: SQLiteException) {
                                throw storage
                            } catch (error: Exception) {
                                Log.w("AsterionSubjects", "Identity embedding unavailable for subject $index", error)
                                emptyList()
                            }
                        } else emptyList()
                    val rawRegion = box.bounds()
                    observations += mapOf(
                        "subject_index" to index,
                        "bbox" to rawRegion,
                        "prominence" to (box.area.toDouble() / totalArea).coerceIn(0.0, 1.0),
                        "detection_confidence" to box.score,
                        "attributes" to scoped,
                        "withheld_attributes" to withheld.map { (id, reason) ->
                            mapOf("id" to id, "reason" to reason, "score" to candidateScores[id])
                        },
                        // Each person gets its own ordered family audit from
                        // the crop, never from another group member.
                        "role_review_choices" to (if (overlaps) emptyList<Any>() else fusionTags["role_review_choices"] ?: emptyList<Any>()),
                        "family_coverage" to NativeSubjectEvidencePolicy.finalCoverage(
                            fusionTags["family_coverage"], scoped.map { it.getValue("id").toString() }.toSet(),
                            withheld.keys, overlaps,
                        ),
                        "visual_embedding" to visualEmbedding,
                        "unverified_overlap" to overlaps,
                        "evidence_source" to "native_wd_subject_crop",
                        "recognition_status" to when {
                            overlaps -> "overlapping_subjects_review"
                            scoped.isEmpty() -> "no_supported_subject_attributes"
                            else -> "observed"
                        },
                    )
                }
                val completedIndices = observations.mapTo(hashSetOf()) { it["subject_index"] }
                val missing = all.indices.filter { indices[it] !in completedIndices }
                val missingFamilies = if (missing.isEmpty()) emptyList() else {
                    val families = catalog.values.filter { FusionVisualLabelMapper.acceptsRegion(it, true) }
                        .groupingBy { it.family }.eachCount()
                    FusionTagFamilyOrder.ordered(families.keys, characterFamilies = catalog.values
                        .filter(CharacterProfileCompleteness::isCharacterAttribute).map { it.family }.toSet())
                        .map { family -> mapOf("family" to family, "candidate_count" to families.getValue(family),
                            "visual_candidate_comparisons" to 0, "accepted_count" to 0,
                            "comparison_complete" to false, "status" to "crop_unavailable",
                            "observation_outcome" to "visually_indeterminate") }
                }
                val failedSubjects = missing.map { position ->
                    val index = indices[position]
                    mapOf("subject_index" to index, "bbox" to all[position].bounds(),
                        "reason" to (cropFailures[index] ?: "crop_not_processed"),
                        "family_coverage" to missingFamilies)
                }
                mapOf<String, Any>(
                    "subjects" to observations,
                    "failed_subject_audits" to failedSubjects,
                    "subject_detection_status" to detection.status,
                    "subject_detector_id" to "deepghs-anime-person-v1.1-n",
                    "subject_source_extent" to listOf(detection.bitmap.width,detection.bitmap.height),
                    "subject_count" to observations.size,
                    "detected_subject_count" to detection.regions.size,
                    "subject_detection_incomplete" to (observations.size < all.size),
                    "subject_failure_code" to
                        (if (cropError.isNotEmpty()) cropError else if (observations.size < all.size)
                            "incomplete_subject_crops" else ""),
                    "subject_crop_inference_count" to cropPasses,
                    "subject_upper_recovery_inference_count" to upperRecoveryPasses,
                    "subject_embedding_count" to embeddingPasses,
                    "subject_evidence_requires_review" to
                        (observations.size < all.size ||
                            observations.any { it["unverified_overlap"] == true }),
                )
            }
        }.getOrElse { error ->
            if (error is kotlinx.coroutines.CancellationException || error is SQLiteException ||
                error is Error) throw error
            Log.w("AsterionSubjects",
                "subject_detection_failed type=${error.javaClass.simpleName}")
            mapOf("subjects" to emptyList<Map<String, Any>>(),
                "subject_detection_status" to "failed_review_required",
                "subject_failure_code" to error.javaClass.simpleName)
        }
    }

    fun runMetadataExtractionPipeline(payload: Map<String, Any>): Map<String, Any> {
        return runAiPipeline(payload + mapOf("task_type" to "metadata_extraction"))
    }

    fun runPromptGenerationPipeline(payload: Map<String, Any>): Map<String, Any> {
        return runAiPipeline(payload + mapOf("task_type" to "prompt_generation"))
    }

    fun runEmbeddingGenerationPipeline(payload: Map<String, Any>): Map<String, Any> {
        return runAiPipeline(payload + mapOf("task_type" to "embedding_generation"))
    }

    fun runDuplicateDetectionPipeline(payload: Map<String, Any>): Map<String, Any> {
        return runAiPipeline(payload + mapOf("task_type" to "duplicate_detection"))
    }

    fun runClassificationPipeline(payload: Map<String, Any>): Map<String, Any> {
        return runAiPipeline(payload + mapOf("task_type" to "classification"))
    }

    fun runDetectionPipeline(payload: Map<String, Any>): Map<String, Any> {
        return runAiPipeline(payload + mapOf("task_type" to "detection"))
    }

    fun runFaceFeatureExtractionPipeline(payload: Map<String, Any>): Map<String, Any> {
        return runAiPipeline(payload + mapOf("task_type" to "face_feature_extraction"))
    }

    fun addTeraBoxLibraryRoot(path: String = "/"): Map<String, Any> {
        ensureInitialized()
        val status = teraBoxClient.connectionStatus()
        if (status["connected"] != true) {
            return mapOf("ok" to false, "message" to "Connect TeraBox first.")
        }
        val normalized = path.trim().ifBlank { "/" }.let { if (it.startsWith('/')) it else "/$it" }
        val uri = teraBoxClient.uri(normalized)
        repository.registerFolder(uri, enabled = true)
        return mapOf(
            "ok" to true,
            "folder_uri" to uri,
            "message" to "TeraBox library root added: $normalized",
        )
    }

    fun listLibraryFolders(includeDisabled: Boolean = true): List<Map<String, Any>> {
        ensureInitialized()
        return repository.listFolders(includeDisabled = includeDisabled)
    }

    fun addLibraryFolder(folderUri: String): Boolean {
        ensureInitialized()
        val uri = folderUri.trim()
        if (uri.isBlank()) {
            return false
        }
        repository.registerFolder(uri, enabled = true)
        return true
    }

    /**
     * Imports images exposed through Android's document picker (including cloud
     * providers such as TeraBox when they register for ACTION_OPEN_DOCUMENT)
     * into a writable SAF library. Cloud document URIs are copied locally first
     * so later rename/move organization is fully under Asterion's control.
     */
    fun importCloudImages(uris: List<Uri>, targetRootUri: String): Map<String, Any> {
        ensureInitialized()
        val root = targetRootUri.trim()
        if (root.isBlank()) {
            return mapOf("ok" to false, "imported" to 0, "failed" to uris.size, "message" to "Choose a writable library folder first.")
        }
        if (!storageProvider.exists(root)) {
            return mapOf("ok" to false, "imported" to 0, "failed" to uris.size, "message" to "Selected library folder is no longer available.")
        }

        val importFolderName = "Cloud Imports"
        val importFolder = storageProvider.listChildren(root)
            .firstOrNull { node -> node.isDirectory && node.name.equals(importFolderName, ignoreCase = true) }
            ?.uri
            ?: storageProvider.createFolder(root, importFolderName).takeIf { it.ok }?.uri
            ?: return mapOf("ok" to false, "imported" to 0, "failed" to uris.size, "message" to "Unable to create Cloud Imports folder.")

        var imported = 0
        var failed = 0
        val failures = mutableListOf<String>()

        uris.distinctBy(Uri::toString).forEach { sourceUri ->
            val source = DocumentFile.fromSingleUri(appContext, sourceUri)
            val sourceName = source?.name
                ?.trim()
                ?.takeIf(String::isNotBlank)
                ?: sourceUri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty().ifBlank { "cloud_image" }

            if (!sourceName.isImageName()) {
                failed += 1
                failures += "$sourceName: unsupported image type"
                return@forEach
            }

            val copied = runCatching {
                storageProvider.copy(sourceUri.toString(), importFolder, sourceName)
            }.getOrElse { error ->
                StorageWriteResult(ok = false, message = error.message ?: error.javaClass.simpleName)
            }

            if (copied.ok) {
                imported += 1
            } else {
                failed += 1
                failures += "$sourceName: " + copied.message.ifBlank { "copy failed" }
            }
        }

        val scan = if (imported > 0) synchronizeFolderIncremental(root) else emptyMap()
        return mapOf(
            "ok" to (imported > 0 && failed == 0),
            "imported" to imported,
            "failed" to failed,
            "import_folder_uri" to importFolder,
            "scan" to scan,
            "failures" to failures,
            "message" to when {
                imported == 0 -> "No cloud images were imported."
                failed == 0 -> "Imported $imported cloud image(s)."
                else -> "Imported $imported cloud image(s); $failed failed."
            },
        )
    }

    fun setLibraryFolderEnabled(folderUri: String, enabled: Boolean): Boolean {
        ensureInitialized()
        return repository.setFolderEnabled(folderUri, enabled)
    }

    fun removeLibraryFolder(folderUri: String): Boolean {
        ensureInitialized()
        return repository.removeFolder(folderUri)
    }

    fun rescanFolder(folderUri: String): Map<String, Any> {
        ensureInitialized()
        return synchronizeFolderIncremental(folderUri)
    }

    fun rescanEnabledFolders(): List<Map<String, Any>> {
        ensureInitialized()
        val folders = repository.listFolders(includeDisabled = false)
        val responses = mutableListOf<Map<String, Any>>()
        for (folder in folders) {
            val uri = folder["folder_uri"]?.toString().orEmpty()
            if (uri.isBlank()) {
                continue
            }
            responses += synchronizeFolderIncremental(uri)
        }
        return responses
    }

    private fun synchronizeFolderIncremental(folderUri: String): Map<String, Any> {
        val normalizedUri = folderUri.trim()
        if (normalizedUri.isBlank()) {
            return mapOf("ok" to false, "status" to "invalid", "message" to "folder_uri is required")
        }
        if (!storageProvider.exists(normalizedUri)) {
            return mapOf("ok" to false, "status" to "missing", "message" to "Selected SAF root is no longer available: $normalizedUri")
        }

        val startedAt = System.currentTimeMillis()
        val scanId = repository.beginScanRun(normalizedUri, startedAt)
        var importIndex = 0L
        var synced = 0
        var skipped = 0
        val scanClock = SystemClock.elapsedRealtime()
        var metadataElapsedMs = 0L
        var sqliteElapsedMs = 0L

        // Bounded scan-time HD preview warming, independent of folder enumeration.
        // WorkManager finishes everything that could not enter this channel.
        val scanPreviewQueue =
            kotlinx.coroutines.channels.Channel<Pair<String, Long?>>(capacity = 32)
        repeat(2) {
            runtimeScope.launch(Dispatchers.IO) {
                for ((imageUri, imageBytes) in scanPreviewQueue) {
                    if (automationProgress()["automation_status"] in setOf("queued", "running"))
                        continue
                    runCatching { generateIndexedArtworkPreview(imageUri, imageBytes) }
                        .onFailure { Log.w("AsterionPreviewWarmup",
                            "Scan-time preview deferred; original preserved", it) }
                }
            }
        }

        return try {
            for (node in storageProvider.walkTree(normalizedUri)) {
                if (node.isDirectory || !node.name.isImageName()) {
                    skipped += 1
                    continue
                }

                importIndex += 1
                val metadataClock = SystemClock.elapsedRealtime()
                val metadata = extractMetadata(node)
                metadataElapsedMs += SystemClock.elapsedRealtime() - metadataClock
                val sqliteClock = SystemClock.elapsedRealtime()
                val upsert = repository.upsertImage(
                    node = node,
                    folderUri = normalizedUri,
                    scannedAtMs = startedAt,
                    importOrder = startedAt * 1_000_000L + importIndex,
                    metadata = metadata,
                    metadataText = buildMetadataText(node, metadata),
                )
                sqliteElapsedMs += SystemClock.elapsedRealtime() - sqliteClock
                synced += 1
                scanPreviewQueue.trySend(node.uri to (metadata.sizeBytes ?: node.sizeBytes))
                if (synced % 16 == 0) {
                    repository.updateScanProgress(scanId, synced, skipped)
                    val elapsed = SystemClock.elapsedRealtime() - scanClock
                    Log.i("AsterionScanTiming", "folder=$normalizedUri count=$synced total_ms=$elapsed metadata_ms=$metadataElapsedMs sqlite_ms=$sqliteElapsedMs provider_enumeration_ms=${(elapsed-metadataElapsedMs-sqliteElapsedMs).coerceAtLeast(0L)}")
                }
            }

            // Rounder/TeraBox listings may be partial; never retire absent cloud records.
            // FTS triggers update incrementally; no O(N) rebuild is needed here.
            repository.optimizeDatabase()
            repository.finishScanRun(
                scanId = scanId,
                folderUri = normalizedUri,
                completedAtMs = System.currentTimeMillis(),
                status = "completed",
                discoveredCount = synced,
                skippedCount = skipped,
                errorMessage = null,
            )
            mapOf(
                "ok" to true,
                "status" to "completed",
                "folder_uri" to normalizedUri,
                "discovered_count" to synced,
                "skipped_count" to skipped,
                "synchronization_mode" to "incremental",
            )
        } catch (t: Throwable) {
            repository.finishScanRun(
                scanId = scanId,
                folderUri = normalizedUri,
                completedAtMs = System.currentTimeMillis(),
                status = "failed",
                discoveredCount = synced,
                skippedCount = skipped,
                errorMessage = t.message ?: t.javaClass.simpleName,
            )
            mapOf(
                "ok" to false,
                "status" to "failed",
                "folder_uri" to normalizedUri,
                "message" to (t.message ?: t.javaClass.simpleName),
                "discovered_count" to synced,
                "skipped_count" to skipped,
                "synchronization_mode" to "incremental",
            )
        } finally {
            scanPreviewQueue.close()
            scheduleArtworkPreviewWarmup(afterScan = true)
        }
    }

    /** Avoid repeatedly opening a provider already proven unavailable. */
    fun deferUnavailableAutomationSource(imageId: Int, provider: String) {
        ensureInitialized()
        resolutionStore.markAutomationState(
            imageId = imageId,
            state = "retry_required",
            pipelineComplete = false,
            organizationComplete = false,
            needsReview = true,
            lastError = "Source provider $provider was unavailable in this pass; original retained for retry.",
        )
    }

    /**
     * Rating and HD-preview generation are valid immediately after indexing,
     * even before the first recognition/organize run creates a Fusion profile.
     * The INSERT is idempotent and copies the existing indexed source identity;
     * no original file or previous manual correction is modified.
     */
    private fun ensureArtworkRatingProfile(imageId: Int): Boolean {
        if (imageId <= 0) return false
        database.writableDatabase.execSQL(
            """
            INSERT OR IGNORE INTO fusion_image_profiles
                (image_id,source_uri,thumbnail_uri,favorite,rating,tags_text,metadata_json,updated_at_ms)
            SELECT image_id,uri,uri,favorite,rating,tags_text,'{}',?
            FROM images i WHERE i.image_id=? AND i.active=1 AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}
            """.trimIndent(),
            arrayOf(System.currentTimeMillis(), imageId),
        )
        return database.readableDatabase.rawQuery(
            "SELECT EXISTS(SELECT 1 FROM fusion_image_profiles WHERE image_id=? LIMIT 1)",
            arrayOf(imageId.toString()),
        ).use { it.moveToFirst() && it.getInt(0) == 1 }
    }

    /** Stable, versioned decoded-pixel vector; no invented values for missing images. */
    internal fun artworkVisualFeatures(json: org.json.JSONObject): List<Double> {
        val array = json.optJSONArray("artwork_visual_features_v1") ?: return emptyList()
        val values = (0 until array.length()).map { array.optDouble(it, Double.NaN) }
        return if (ArtworkVisualPreferenceModel.valid(values)) values else emptyList()
    }

    fun nexusVisualPageCurrent(page:NexusVisualPage):Boolean=page.stamp==artworkViewStamp()

    fun nexusVisualPage(imageId:Int?,filename:String,cursor:NexusVisualCursor?,
                        expected:NexusRatingSource?):NexusVisualPage {
        ensureInitialized()
        return FusionVisualSearchIndex(database.writableDatabase).page(imageId,filename,cursor,expected)
    }

    fun nexusVisualSimilar(imageId: Int, limit: Int = 40): Map<String, Any> {
        ensureInitialized()
        val index=FusionVisualSearchIndex(database.writableDatabase)
        index.recoverCached()
        val stamp=FusionCollectionRevision.stamp(database.readableDatabase)
        val result = index.similar(imageId,limit)
        val matches = result.matches.mapNotNull { match ->
            repository.searchImages(LibraryQueryOptions(imageId=match.imageId,page=1,pageSize=1))
                .firstOrNull()?.plus("visual_score" to match.score)
        }
        check(stamp==FusionCollectionRevision.stamp(database.readableDatabase)){
            "Artwork or access changed during comparison. Refresh and retry."
        }
        return mapOf("indexed" to result.indexed, "compared" to result.compared, "matches" to matches)
    }

    fun nexusArtworkId(uri:String,sha256:String?):Int?{
        ensureInitialized()
        val db=database.readableDatabase
        fun unique(sql:String,args:Array<String>):Int?=db.rawQuery(sql,args).use{cursor->
            if(!cursor.moveToFirst())null else {
                val id=cursor.getInt(0)
                check(!cursor.moveToNext()){ "Multiple Core identities require review" }
                id
            }
        }
        val direct=unique("SELECT image_id FROM images WHERE uri=? LIMIT 2",arrayOf(uri))
        if(direct!=null){
            check(!nexusArtworkCatalogStore().hasSourceConflict(direct)) {
                "Cloud source identity needs reconciliation; previous recognition is retained."
            }
            // Do not turn a disabled existing binding into a missing source:
            // a missing result can trigger fresh registration.
            check(db.rawQuery("SELECT 1 FROM images i WHERE i.image_id=? AND i.active=1 AND "+
                NexusArtworkCatalogStore.ELIGIBLE_SCOPE,arrayOf(direct.toString())).use{it.moveToFirst()}){
                "Artwork is no longer available from this source."
            }
            return direct
        }
        if(sha256==null||!sha256.matches(Regex("[0-9a-f]{64}")))return null
        return unique("SELECT f.image_id FROM fusion_image_fingerprints f JOIN images i ON f.image_id=i.image_id WHERE f.sha256=? AND ${FusionArtworkOrder.currentFingerprint} AND i.active=1 AND "+
            NexusArtworkCatalogStore.ELIGIBLE_SCOPE+" LIMIT 2",arrayOf(sha256))
    }

    /** Host intake uses the same durable native records and eligibility query. */
    fun nexusArtworkCatalogStore(): NexusArtworkCatalogStore {
        ensureInitialized()
        return NexusArtworkCatalogStore(database)
    }

    fun nexusArtworkCatalogStats(): Map<String, Any> = nexusArtworkCatalogStore().statistics()

    /** Update only technical bounds proven from the exact selected original.
     * Never create a recognition result, change a rating, or relink an identity. */
    fun nexusRecordImageGeometry(imageId:Int,expected:NexusRatingSource,width:Int,height:Int):Boolean{
        ensureInitialized()
        if(width<=0||height<=0||nexusArtworkCatalogStore().hasSourceConflict(imageId))return false
        val values=ContentValues().apply{
            put("width",width);put("height",height)
            put("resolution_text","${width}×${height}")
            put("aspect_ratio",width.toDouble()/height)
            put("orientation",when{width>height->"landscape";height>width->"portrait";else->"square"})
        }
        val db=database.writableDatabase
        db.beginTransaction()
        try {
            if(!expected.matchesRevision(nexusRatingSource(imageId)))return false
            val updated=db.update("images",values,
                "image_id=? AND uri=? AND active=1",arrayOf(imageId.toString(),expected.uri))==1
            if(updated)db.setTransactionSuccessful()
            return updated
        } finally {db.endTransaction()}
    }

    /** Add the selected original to the native catalogue without copying or moving it. */
    fun nexusRegisterSelectedArtwork(uri: String, folder: String, name: String, mime: String, bytes: Long): Int {
        ensureInitialized()
        require(Uri.parse(uri).scheme == "content" && mime.startsWith("image/") && bytes > 0 && name.isNotBlank())
        nexusArtworkId(uri, null)?.let { return it }
        val timestamp = System.currentTimeMillis()
        val ext = name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
        val node = StorageNode(uri, name, false, bytes, null, folder.ifBlank { null })
        val metadata = ScanMetadata(null, null, null, null, bytes, ext, mime, null, null, null,
            FolderUriUtils.displayName(folder), name, timestamp)
        val db = database.writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val result = repository.upsertImage(node, folder, timestamp, timestamp * 1_000_000L,
                metadata, metadataText = buildMetadataText(node, metadata), detectRename = false)
            check(result.imageId > 0&&nexusArtworkId(uri,null)==result.imageId){"Artwork source unavailable"}
            db.setTransactionSuccessful()
            return result.imageId
        } finally { db.endTransaction() }
    }

    /** A rating sheet is tied to this revision, not just a reusable row id.
     * Include the provider binding even when a Library URI resolved by hash. */
    data class NexusRatingSource(
        val uri:String, val bytes:Long?, val modified:Long?, val sha256:String?,
        val account:String?, val path:String?, val remoteId:Long?, val checksum:String?
    ) {
        // Analysis may establish the first fingerprint. A known digest may
        // never disappear or change, and every other source field is fixed.
        fun matchesRevision(current:NexusRatingSource?):Boolean =
            current!=null && (this==current || (sha256==null && copy(sha256=current.sha256)==current))
    }

    /** Independently verified full cloud bytes, not a decoded Core image
     * fingerprint or learned descriptor. Used only for an explicit owner's
     * exact rating when the image decoder/ordinary study is not yet ready. */
    data class NexusExactRatingProof(val sha256:String,val readbackAt:Long)
    @Volatile private var nexusExactCloudRatingProof:((NexusRatingSource)->NexusExactRatingProof?)?=null
    @Volatile private var nexusVerifyExactCloudRatingProof:((NexusRatingSource,()->Boolean,()->Boolean)->NexusExactRatingProof?)?=null
    @Volatile private var nexusConfirmedCloudRatingDeparture:((NexusRatingSource)->Boolean)?=null
    @Volatile private var nexusCloudRatingRestoreException:((NexusRatingSource)->Boolean)?=null
    fun installNexusExactCloudRatingProof(read:(NexusRatingSource)->NexusExactRatingProof?,
        confirmedDeparture:(NexusRatingSource)->Boolean,
        restoreException:(NexusRatingSource)->Boolean,
        verify:(NexusRatingSource,()->Boolean,()->Boolean)->NexusExactRatingProof?){
        nexusExactCloudRatingProof=read
        nexusConfirmedCloudRatingDeparture=confirmedDeparture
        nexusCloudRatingRestoreException=restoreException
        nexusVerifyExactCloudRatingProof=verify
    }

    @Volatile private var nexusExactCloudRatingAuthority:((NexusRatingSource)->List<PersonalRating.Decision>)?=null
    fun installNexusExactCloudRatingAuthority(reader:(NexusRatingSource)->List<PersonalRating.Decision>){
        nexusExactCloudRatingAuthority=reader
    }
    private fun exactCloudRatingDecisions(source:NexusRatingSource):List<PersonalRating.Decision>?{
        if(source.account==null)return emptyList()
        if(source.remoteId==null||source.remoteId<=0||source.path.isNullOrBlank()||source.bytes==null||source.bytes<=0||
            source.modified==null||source.modified<=0||source.checksum?.matches(Regex("[0-9a-fA-F]{32}"))!=true)return null
        return nexusExactCloudRatingAuthority?.invoke(source)
    }
    private fun coreCurrentOwnerAuthority(db:SQLiteDatabase,image:Int,source:NexusRatingSource,
                                           shared:CorePreferenceEvidence.OwnerJudgement?):ArtworkPolicyRatingAuthority.Result?{
        val exact=exactCloudRatingDecisions(source)?:return null
        val profile=db.rawQuery("SELECT rating,metadata_json FROM fusion_image_profiles WHERE image_id=? AND source_uri=?",
            arrayOf(image.toString(),source.uri)).use{r->if(r.moveToFirst())r.getInt(0) to JSONObject(r.getString(1).orEmpty().ifBlank{"{}"}) else null}
        return ArtworkPolicyRatingAuthority.resolve(profile?.second,profile?.first,shared,exact)
    }

    fun nexusRatingSource(imageId:Int):NexusRatingSource? {
        ensureInitialized()
        return readNexusRatingSource(database.readableDatabase,imageId)
    }

    private fun readNexusRatingSource(db:SQLiteDatabase,imageId:Int):NexusRatingSource? =
        db.rawQuery(
            """SELECT i.uri,i.size_bytes,COALESCE(i.modified_at_ms,i.last_modified_ms),
                    NULLIF(f.sha256,''),b.account,b.path,b.remote_id,b.checksum
                FROM images i
                LEFT JOIN fusion_image_fingerprints f ON f.image_id=i.image_id AND ${FusionArtworkOrder.currentFingerprint}
                LEFT JOIN nexus_artwork_catalog_bindings b ON b.image_id=i.image_id
                WHERE i.image_id=? AND i.active=1 AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}""".trimIndent(),
            arrayOf(imageId.toString())
        ).use { row ->
            if(!row.moveToFirst())null else {
                fun number(column:Int)=if(row.isNull(column))null else row.getLong(column)
                NexusRatingSource(row.getString(0),number(1),number(2),row.getString(3),
                    row.getString(4),row.getString(5),number(6),row.getString(7))
            }
        }

    private fun retainedOwnerArtworkEvidence(db: SQLiteDatabase, imageId: Int, uri: String,
        selection:CoreOwnerArtworkAnalysis.Selection=selectedArtworkRatingEdition(),verifySelection:Boolean=true): CoreOwnerArtworkEvidence.Saved? {
        val choice=selection as? CoreOwnerArtworkAnalysis.Selection.Selected ?: return null
        val original = readNexusRatingSource(db,imageId)?.takeIf { it.uri == uri && it.sha256 != null } ?: return null
        val revision = ReviewProcessing.revision(imageId,original) ?: return null
        val stored = CoreOwnerArtworkEvidence.read(db,imageId,revision,choice.ref) ?: return null
        return stored.takeIf { (!verifySelection||selectedArtworkRatingEdition()==choice) && readNexusRatingSource(db,imageId) == original }
    }

    private fun selectedArtworkRatingEdition():CoreOwnerArtworkAnalysis.Selection =
        ownerArtworkAnalysisSelection(includeHeldPass=false)

    private data class OwnerRatingRead(val choice:CoreOwnerArtworkAnalysis.Selection,
                                       val evidence:CoreOwnerArtworkEvidence.Saved?){
        fun project()=CoreOwnerArtworkRating.project(choice,
            evidence?.let{CoreOwnerArtworkRating.Observation(it.score,it.abstained)})
    }

    private fun nativeRatingLearner(context:Context,choice:CoreOwnerArtworkAnalysis.Selection.Selected) =
        ArtworkPreferenceLearning(context.applicationContext.getSharedPreferences(
            "asterion_native_art_preference_signed_"+choice.ref.edition,Context.MODE_PRIVATE))

    private fun retainedOwnerArtworkRating(db:SQLiteDatabase,imageId:Int,uri:String,
        choice:CoreOwnerArtworkAnalysis.Selection=selectedArtworkRatingEdition(),verifySelection:Boolean=true):OwnerRatingRead{
        val observed=if(choice is CoreOwnerArtworkAnalysis.Selection.Selected)
            retainedOwnerArtworkEvidence(db,imageId,uri,choice,verifySelection)else null
        check(!verifySelection||selectedArtworkRatingEdition()==choice){"The approved Analysis edition changed. Retry from the original."}
        return OwnerRatingRead(choice,observed)
    }

    /** A different URI is acceptable only for a verified content lookup.
     * A stale fingerprint is not evidence that a replacement is the original. */
    fun nexusLocalRatingSource(imageId:Int,uri:String,sha256:String?):NexusRatingSource? =
        nexusRatingSource(imageId)?.takeIf { source ->
            (source.uri==uri || (source.account==null && sha256!=null && source.sha256==sha256)) &&
                (sha256==null || source.sha256==null || source.sha256==sha256)
        }

    /** Read the owner's explicit overall score without deriving automatic
     * quality, reading image pixels, rebuilding features or writing a profile.
     * Losing access is not equivalent to observing a successful clear. */
    fun manualArtworkRating(imageId:Int):Int {
        ensureInitialized()
        return database.readableDatabase.rawQuery(
            """SELECT p.rating,p.metadata_json FROM images i
               LEFT JOIN fusion_image_profiles p ON i.image_id=p.image_id
               WHERE i.image_id=? AND i.active=1 AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}""".trimIndent(),
            arrayOf(imageId.toString())
        ).use { row ->
            check(row.moveToFirst()){"Rating source unavailable. Reopen the original."}
            val json=JSONObject(row.getString(1).orEmpty().ifBlank{"{}"})
            if(!json.optBoolean("precision_overall_set",false)||json.optString("precision_overall_scale")!=PersonalRating.SCHEMA)PersonalRating.UNRATED else {
                check(!row.isNull(0)&&PersonalRating.isScore(row.getInt(0))){"Invalid saved rating"}
                row.getInt(0)
            }
        }
    }

    /** The exact selected revision, not merely an image id, owns this
     * current rating or explicit clear. Historical replacement scores remain
     * displayable separately but cannot override a current generic decision. */
    fun nexusCurrentArtworkRatingDecision(imageId:Int,expected:NexusRatingSource):PersonalRating.Decision? {
        ensureInitialized();val db=database.readableDatabase
        check(readNexusRatingSource(db,imageId)==expected){"Rating source changed. Reopen the original."}
        val decision=db.rawQuery("SELECT rating,metadata_json FROM fusion_image_profiles WHERE image_id=?",
            arrayOf(imageId.toString())).use{row->
            if(!row.moveToFirst())null else ArtworkAutomaticEvidence.currentOwnerDecision(
                JSONObject(row.getString(1).orEmpty().ifBlank{"{}"}),if(row.isNull(0))PersonalRating.UNRATED else row.getInt(0))
        }
        check(readNexusRatingSource(db,imageId)==expected){"Rating source changed. Reopen the original."}
        return decision
    }

    /** A verified legacy original can be associated with an exact active
     * Core URI only if its saved original fingerprint still matches. */
    fun nexusArtworkFingerprintMatches(imageId:Int,uri:String,sha256:String):Boolean{
        ensureInitialized()
        if(!sha256.matches(Regex("[0-9a-f]{64}")))return false
        return database.readableDatabase.rawQuery(
            """SELECT 1 FROM images i JOIN fusion_image_fingerprints f ON f.image_id=i.image_id
                WHERE i.image_id=? AND i.uri=? AND i.active=1 AND f.sha256=?
                AND ${FusionArtworkOrder.currentFingerprint}
                AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}
                LIMIT 1""".trimIndent(),arrayOf(imageId.toString(),uri,sha256)
        ).use { it.moveToFirst() } && !nexusArtworkCatalogStore().hasSourceConflict(imageId)
    }

    /** Quick rating and Info are retained-only. Never start a recognition job,
     * write a profile, fetch an original or replace an explicit manual score.
     * The same two personal learners and residual combiner serve full metadata. */
    data class GalleryRatingSuggestion(val score:Int,val label:String)
    fun nexusRetainedRatingSuggestion(context: Context, imageId: Int, sourceUri: String): String =
        nexusRetainedRatingAssessment(context,imageId,sourceUri)?.label
            ?: "Suggested personal rating unavailable · awaiting genuine owner evidence."
    fun nexusRetainedRatingAssessment(context:Context,imageId:Int,sourceUri:String,display:Boolean=true):GalleryRatingSuggestion? {
        require(imageId > 0 && sourceUri.isNotBlank())
        val db=libraryDatabase(context).readableDatabase
        val original=readNexusRatingSource(db,imageId)?.takeIf{it.uri==sourceUri&&it.sha256?.matches(Regex("[0-9a-f]{64}"))==true}?:return null
        val owner=retainedOwnerArtworkRating(db,imageId,sourceUri)
        val assessment=currentPreferenceSuggestion(context,db,imageId,sourceUri,owner,allowProvisional=display)
        check(readNexusRatingSource(db,imageId)==original&&retainedOwnerArtworkRating(db,imageId,sourceUri)==owner){"The approved Analysis evidence or original changed. Retry from the original."}
        return assessment?.let{GalleryRatingSuggestion(it.score,it.label)}
    }

    private data class PersonalInput(val source:NexusRatingSource,val manual:Int?,
                                     val tags:List<String>,val pixels:List<Double>)
    private fun personalLearner(context:Context)=ArtworkPreferenceLearning(context.applicationContext.getSharedPreferences(
        "asterion_personal_signed_v1",Context.MODE_PRIVATE))
    /** A selected rating can use the technical original reader before the
     * independent catalogue cursor reaches it. No semantic model is required. */
    fun nexusPersonalEvidenceUseful(context:Context,imageId:Int):Boolean =
        PersonalRating.isScore(manualArtworkRating(imageId)) ||
            personalLearner(context).examples()>=ArtworkVisualPreferenceModel.MIN_EXAMPLES


    /** Read actual current original descriptors and explicit labels. The
     * independent learner is not an alternate semantic Analysis executable;
     * unverified automatic characteristics are never its supervision. */
    private fun personalInput(db:SQLiteDatabase,imageId:Int,uri:String):PersonalInput?{
        val source=readNexusRatingSource(db,imageId)?.takeIf{it.uri==uri&&it.sha256?.matches(Regex("[0-9a-f]{64}"))==true}?:return null
        data class Data(val manual:Int?,val pixels:List<Double>,val reviewed:Boolean)
        val data=db.rawQuery("""SELECT p.rating,p.metadata_json,f.personal_visual_json,
                ${FusionArtworkOrder.reviewedOriginal}
            FROM images i JOIN fusion_image_fingerprints f ON f.image_id=i.image_id AND ${FusionArtworkOrder.currentFingerprint}
            LEFT JOIN fusion_image_profiles p ON p.image_id=i.image_id AND p.source_uri=i.uri
            LEFT JOIN fusion_automation_state s ON s.image_id=i.image_id
            WHERE i.image_id=? AND i.uri=? AND i.active=1 AND f.sha256=? AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}""",
            arrayOf(imageId.toString(),uri,checkNotNull(source.sha256))).use{row->
            if(!row.moveToFirst())null else{
                val json=runCatching{JSONObject(row.getString(1).orEmpty().ifBlank{"{}"})}.getOrNull()
                val manual=if(row.isNull(0)||json==null)null else ArtworkAutomaticEvidence.currentOwnerScore(json,row.getInt(0))
                val pixels=runCatching{
                    val values=org.json.JSONArray(row.getString(2).orEmpty())
                    List(values.length()){i->values.getDouble(i)}
                }.getOrDefault(emptyList()).takeIf(ArtworkVisualPreferenceModel::valid)
                    ?:json?.takeIf{row.getInt(3)==1}?.let(::artworkVisualFeatures).orEmpty()
                Data(manual,pixels,row.getInt(3)==1)
            }
        }?:return null
        val tags=db.rawQuery("""SELECT tag_id FROM fusion_image_canonical_tags
            WHERE image_id=? AND tag_scope!='character_reference' AND tag_id NOT LIKE 'RT%'
            AND (source='manual' OR (?=1 AND confidence BETWEEN 0.65 AND 1.0)) ORDER BY tag_id""",
            arrayOf(imageId.toString(),if(data.reviewed)"1" else "0")).use{rows->
            buildList{while(rows.moveToNext())add(rows.getString(0))}
        }
        if(readNexusRatingSource(db,imageId)!=source)return null
        return PersonalInput(source,data.manual,tags,data.pixels)
    }
    private fun preferenceWork(db:SQLiteDatabase,image:Int,uri:String,includeTierFacts:Boolean=false):CorePreferenceEvidence.Work? {
        val pin=readNexusRatingSource(db,image)?.takeIf{it.uri==uri&&it.sha256?.matches(Regex("[0-9a-f]{64}"))==true}?:return null
        val reviewed=db.rawQuery("""SELECT ${FusionArtworkOrder.reviewedOriginal} FROM images i
            LEFT JOIN fusion_automation_state s ON s.image_id=i.image_id
            LEFT JOIN fusion_image_fingerprints f ON f.image_id=i.image_id
            WHERE i.image_id=? AND i.uri=?""",arrayOf(image.toString(),uri)).use{it.moveToFirst()&&it.getInt(0)==1}
        val facets=mutableListOf<CorePreferenceEvidence.Facet>()
        val tierIdentities=mutableListOf<CorePreferenceEvidence.TierIdentity>()
        fun aliases(raw:String?)=runCatching{val a=org.json.JSONArray(raw.orEmpty().ifBlank{"[]"});List(a.length()){a.optString(it)}.filter(String::isNotBlank).distinct().sorted()}.getOrDefault(emptyList())
        val tierClassifications=if(includeTierFacts)db.rawQuery("""SELECT DISTINCT tag_name FROM fusion_image_canonical_tags
            WHERE image_id=? AND tag_scope='content_rating' AND
            (source='manual' OR (?='1' AND confidence BETWEEN 0.65 AND 1.0))""",
            arrayOf(image.toString(),if(reviewed)"1" else "0")).use{r->buildSet{
                while(r.moveToNext())r.getString(0)?.takeIf(String::isNotBlank)?.let(::add)
            }}else emptySet()
        db.rawQuery("""SELECT DISTINCT tag_name,tag_scope FROM fusion_image_canonical_tags
            WHERE image_id=? AND tag_scope NOT IN ('character_reference','content_rating') AND tag_id NOT LIKE 'RT%'
            AND (source='manual' OR (?='1' AND confidence BETWEEN 0.65 AND 1.0))""",
            arrayOf(image.toString(),if(reviewed)"1" else "0")).use{r->
            while(r.moveToNext())r.getString(0)?.takeIf{it.isNotBlank()}?.let{
                facets+=CorePreferenceEvidence.Facet("observed",if(r.getString(1)=="character_observed")"attribute" else "tag",it)
            }
        }
        if(reviewed)db.rawQuery("""SELECT DISTINCT c.canonical_name,series.canonical_title,c.character_id,series.series_code,c.localized_name,c.romaji_name,series.aliases_json FROM fusion_image_subjects s
            JOIN fusion_characters c ON c.character_id=s.resolved_character_id
            LEFT JOIN fusion_series series ON series.series_code=c.primary_series_code
            WHERE s.image_id=?""",arrayOf(image.toString())).use{r->
            while(r.moveToNext()){
                r.getString(0)?.takeIf{it.isNotBlank()}?.let{facets+=CorePreferenceEvidence.Facet("subject","character",it)}
                r.getString(1)?.takeIf{it.isNotBlank()}?.let{facets+=CorePreferenceEvidence.Facet("subject","series",it)}
                if(includeTierFacts&&!r.isNull(0)&&!r.isNull(2)){
                    val id=r.getString(2)
                    val alternatives=db.rawQuery("SELECT alias_value FROM fusion_character_aliases WHERE character_id=?",arrayOf(id)).use{q->
                        buildList{while(q.moveToNext())add(q.getString(0))}
                    }
                    val names=(alternatives+listOfNotNull(r.getString(4),r.getString(5))).filter(String::isNotBlank).distinct().sorted()
                    tierIdentities+=CorePreferenceEvidence.TierIdentity("characters",id,r.getString(0),names)
                }
                if(includeTierFacts&&!r.isNull(1)&&!r.isNull(3))tierIdentities+=CorePreferenceEvidence.TierIdentity("series",r.getString(3),r.getString(1),aliases(r.getString(6)))
            }
        }
        if(includeTierFacts)db.rawQuery("""SELECT DISTINCT t.tag_id,t.canonical_name FROM fusion_image_canonical_tags g
            JOIN fusion_tags t ON t.tag_id=g.tag_id WHERE g.image_id=? AND g.tag_scope<>'character_reference'
            AND (g.source='manual' OR (?='1' AND g.confidence BETWEEN 0.65 AND 1.0))""",
            arrayOf(image.toString(),if(reviewed)"1" else "0")).use{r->while(r.moveToNext()){
                val id=r.getString(0);val name=r.getString(1)
                val names=db.rawQuery("SELECT alias_value FROM fusion_tag_aliases WHERE tag_id=?",arrayOf(id)).use{q->
                    buildList{while(q.moveToNext())add(q.getString(0))}
                }.filter(String::isNotBlank).distinct().sorted()
                if(id.isNotBlank()&&name.isNotBlank())tierIdentities+=CorePreferenceEvidence.TierIdentity("tags",id,name,names)
            }}
        val category=runCatching{nexusArtworkCategoryEvidence?.invoke(pin)}.getOrNull()?.takeIf{it in setOf("artwork","cosplay")}
        return if(readNexusRatingSource(db,image)==pin)CorePreferenceEvidence.Work(checkNotNull(pin.sha256),facets.distinct(),category,reviewed,tierIdentities.distinct(),tierClassifications) else null
    }

    /** Exact digest lookup for generic Library evidence. Multiple retained
     * Core aliases contribute only agreed factual facets, not extra votes. */
    fun retainedPreferenceWork(context:Context,sha:String,includeTierFacts:Boolean=false):CorePreferenceEvidence.Work? {
        if(!sha.matches(Regex("[0-9a-f]{64}")))return null
        val db=libraryDatabase(context).readableDatabase
        var result:CorePreferenceEvidence.Work?=null
        db.rawQuery("""SELECT i.image_id,i.uri FROM fusion_image_fingerprints f JOIN images i ON i.image_id=f.image_id
            WHERE f.sha256=? AND i.active=1 AND ${FusionArtworkOrder.currentFingerprint} AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}
            ORDER BY i.image_id""",arrayOf(sha)).use{r->
            while(r.moveToNext()){
                val work=preferenceWork(db,r.getInt(0),r.getString(1),includeTierFacts)?:continue
                val old=result
                result=if(old==null)work else old.copy(
                    facets=old.facets.intersect(work.facets.toSet()).toList(),
                    category=old.category?.takeIf{it==work.category},
                    identitiesReviewed=old.identitiesReviewed&&work.identitiesReviewed,
                    tierIdentities=old.tierIdentities.intersect(work.tierIdentities.toSet()).toList(),
                    tierClassifications=old.tierClassifications.intersect(work.tierClassifications))
            }
        }
        return result
    }

    /** Defer the exact provider identity/revision belonging to Core, not
     * every byte-equal cloud alias. This is a protective routing check,
     * never evidence that the binding's old path is still the current path. */
    fun hasExactCoreRatingSource(context:Context,sha:String,account:String,objectId:Long,path:String,bytes:Long,modified:Long,md5:String):Boolean{
        if(!sha.matches(Regex("[0-9a-f]{64}"))||!path.startsWith('/')||objectId<=0||bytes<=0||modified<=0||
            !md5.matches(Regex("[0-9a-f]{32}")))return false
        val db=libraryDatabase(context).readableDatabase
        return db.rawQuery("""SELECT 1 FROM images i JOIN fusion_image_fingerprints f ON f.image_id=i.image_id
            JOIN nexus_artwork_catalog_bindings b ON b.image_id=i.image_id
            WHERE i.active=1 AND f.sha256=? AND ${FusionArtworkOrder.currentFingerprint} AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}
            AND b.account=? AND b.remote_id=? AND i.size_bytes=? AND COALESCE(i.modified_at_ms,i.last_modified_ms)=?
            AND LOWER(b.checksum)=? LIMIT 1""",arrayOf(sha,account,objectId.toString(),bytes.toString(),modified.toString(),md5)).use{it.moveToFirst()}
    }
    /** Even before fingerprinting, a current exact provider object must
     * not bypass Core Keep/conflict/owner authority just because its path
     * changed and catalogue intake has not yet processed the move. Require
     * the same positive identity, extent, modification clock and checksum.
     * The ordinary Core delta rebinds the same ID; actual Core dispatch
     * still requires the updated authorized path and live provider proof.
     * A reused path, changed revision or unrelated alias is not a match. */
    fun hasExactCoreCloudRatingBinding(context:Context,account:String,objectId:Long,path:String,bytes:Long,modified:Long,md5:String):Boolean{
        if(!path.startsWith('/')||objectId<=0||bytes<=0||modified<=0||!md5.matches(Regex("[0-9a-f]{32}")))return false
        val db=libraryDatabase(context).readableDatabase
        return db.rawQuery("""SELECT 1 FROM images i JOIN nexus_artwork_catalog_bindings b ON b.image_id=i.image_id
            WHERE i.active=1 AND b.account=? AND b.remote_id=? AND i.size_bytes=?
            AND COALESCE(i.modified_at_ms,i.last_modified_ms)=? AND lower(b.checksum)=? LIMIT 1""",
            arrayOf(account,objectId.toString(),bytes.toString(),modified.toString(),md5)).use{it.moveToFirst()}
    }
    /** Shared Gallery preference can supply the actual displayed estimate
     * when current Core cannot predict. This read-only guard never overrides
     * Core's deliberate Keep, source conflict, or a supported native display. */
    fun nexusSharedRatingFallbackAllowed(context:Context,imageId:Int,sourceUri:String):Boolean{
        val db=libraryDatabase(context).readableDatabase
        if(!db.rawQuery("SELECT 1 FROM images i WHERE image_id=? AND uri=? AND active=1 AND (${NexusArtworkCatalogStore.ELIGIBLE_SCOPE})",
                arrayOf(imageId.toString(),sourceUri)).use{it.moveToFirst()})return false
        if(db.rawQuery("SELECT 1 FROM fusion_low_rating_kept WHERE image_id=?",arrayOf(imageId.toString())).use{it.moveToFirst()})return false
        if(NexusArtworkCatalogStore(libraryDatabase(context)).hasSourceConflict(imageId))return false
        return nexusRetainedRatingAssessment(context,imageId,sourceUri)==null
    }

    /** Transfer one exact Registry dirty event before its acknowledgement.
     * Queue only the current Core source identity and its derived projection.
     * If fingerprinting is still pending, its existing completion trigger
     * later requeues the projection with the same actual exact authority. */
    fun enqueueCoreRatingPolicyCloud(context:Context,account:String,objectId:Long,bytes:Long,modified:Long,md5:String):Boolean{
        if(objectId<=0||bytes<=0||modified<=0||!md5.matches(Regex("[0-9a-f]{32}")))return false
        val db=libraryDatabase(context).writableDatabase
        db.beginTransactionNonExclusive()
        try{
            db.execSQL("""CREATE TABLE IF NOT EXISTS core_auto_rating_pending(
                sequence INTEGER PRIMARY KEY AUTOINCREMENT,image_id INTEGER NOT NULL UNIQUE,retry_after INTEGER NOT NULL DEFAULT 0)""")
            db.execSQL("CREATE INDEX IF NOT EXISTS core_auto_rating_due ON core_auto_rating_pending(retry_after,sequence)")
            val image=db.rawQuery("""SELECT i.image_id FROM images i JOIN nexus_artwork_catalog_bindings b ON b.image_id=i.image_id
                WHERE i.active=1 AND b.account=? AND b.remote_id=? AND i.size_bytes=? AND COALESCE(i.modified_at_ms,i.last_modified_ms)=?
                AND lower(b.checksum)=? LIMIT 1""",
                arrayOf(account,objectId.toString(),bytes.toString(),modified.toString(),md5)).use{r->if(r.moveToFirst())r.getInt(0)else null}
            if(image!=null){
                db.delete("core_auto_rating_pending","image_id=?",arrayOf(image.toString()))
                db.execSQL("INSERT INTO core_auto_rating_pending(image_id,retry_after) VALUES(?,0)",arrayOf(image))
                CorePreferenceEvidence.queueCandidate(db,image)
            }
            db.setTransactionSuccessful()
            return image!=null
        }finally{db.endTransaction()}
    }
    /** A genuine later owner rating just released an exact Restore
     * exception. Wake its own current Core aliases without rescanning
     * unrelated originals or fabricating a new preference observation. */
    fun enqueueCoreRatingPolicyOriginal(context:Context,sha:String){
        if(!sha.matches(Regex("[0-9a-f]{64}")))return
        val db=libraryDatabase(context).writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val sources="""SELECT i.image_id FROM images i JOIN fusion_image_fingerprints f ON f.image_id=i.image_id
                JOIN nexus_artwork_catalog_bindings b ON b.image_id=i.image_id
                WHERE f.sha256=? AND i.active=1 AND ${FusionArtworkOrder.currentFingerprint}"""
            db.execSQL("DELETE FROM core_auto_rating_pending WHERE image_id IN ($sources)",arrayOf(sha))
            db.execSQL("INSERT INTO core_auto_rating_pending(image_id,retry_after) SELECT image_id,0 FROM ($sources)",arrayOf(sha))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun coreRatingPolicyHashes(context:Context,after:String,threshold:Int,limit:Int):List<String>{
        val db=libraryDatabase(context).readableDatabase
        return db.rawQuery("""SELECT DISTINCT sha FROM core_preference_candidates WHERE sha>?
            AND (score BETWEEN -100 AND ? OR owner_score BETWEEN -100 AND ?) ORDER BY sha LIMIT ?""",
            arrayOf(after,(threshold-1).toString(),(threshold-1).toString(),limit.toString())).use{q->
            buildList{while(q.moveToNext())add(q.getString(0))}}
    }
    fun coreRatingPolicyPotential(context:Context,sha:String,threshold:Int):Boolean{
        return libraryDatabase(context).readableDatabase.rawQuery("""SELECT 1 FROM core_preference_candidates
            WHERE sha=? AND (score BETWEEN -100 AND ? OR owner_score BETWEEN -100 AND ?) LIMIT 1""",
            arrayOf(sha,(threshold-1).toString(),(threshold-1).toString())).use{it.moveToFirst()}
    }
    data class CoreRatingAliasDirty(val sequence:Long,val sha:String,val potential:Boolean)
    fun dueCoreRatingPolicyAliases(context:Context,threshold:Int,limit:Int):List<CoreRatingAliasDirty>{
        val db=libraryDatabase(context).readableDatabase
        return db.rawQuery("""SELECT q.sequence,q.sha,EXISTS(SELECT 1 FROM core_preference_candidates p WHERE p.sha=q.sha
            AND (p.score BETWEEN -100 AND ? OR p.owner_score BETWEEN -100 AND ?))
            FROM core_rating_policy_alias_dirty q ORDER BY q.sequence LIMIT ?""",
            arrayOf((threshold-1).toString(),(threshold-1).toString(),limit.toString())).use{q->
            buildList{while(q.moveToNext())add(CoreRatingAliasDirty(q.getLong(0),q.getString(1),q.getInt(2)!=0))}}
    }
    fun ackCoreRatingPolicyAlias(context:Context,sequence:Long){
        libraryDatabase(context).writableDatabase.delete("core_rating_policy_alias_dirty","sequence=?",arrayOf(sequence.toString()))
    }

    /** The candidate index is a projection, never a label. A dependency
     * invalidation touches only matching candidates; first coverage uses a
     * persisted keyset, with no original downloads or classification. */
    private fun advanceCorePreferenceCandidates(context:Context,db:SQLiteDatabase,port:CorePreferenceEvidence.Port,
                                                stop:()->Boolean):Boolean {
        var progress=false
        val current=port.revision()
        val domains=db.rawQuery("SELECT DISTINCT domain FROM core_preference_candidates ORDER BY domain",null).use{r->
            buildList{while(r.moveToNext())add(r.getString(0))}
        }
        for(domain in domains){
            if(stop())return progress
            data class Cursor(val complete:Long,val target:Long,val after:String)
            val state=db.rawQuery("SELECT completed,target,after_term FROM core_preference_dependency_cursor WHERE domain=?",arrayOf(domain)).use{r->
                if(r.moveToFirst())Cursor(r.getLong(0),r.getLong(1),r.getString(2)) else Cursor(0,0,"")}
            if(state.complete>=current)continue
            val target=if(state.target>state.complete)state.target else current
            val terms=port.changedThrough(domain,state.complete,target,state.after,128)
            db.beginTransactionNonExclusive()
            try {
                for(term in terms){
                    db.execSQL("INSERT OR IGNORE INTO core_preference_fanout(domain,term,revision,last_image,pending_revision) VALUES(?,?,?,0,0)",arrayOf(domain,term,target))
                    db.execSQL("UPDATE core_preference_fanout SET pending_revision=max(pending_revision,?) WHERE domain=? AND term=? AND revision<?",arrayOf(target,domain,term,target))
                }
                db.execSQL("INSERT OR REPLACE INTO core_preference_dependency_cursor(domain,completed,target,after_term) VALUES(?,?,?,?)",
                    if(terms.size<128)arrayOf(domain,target,target,"") else arrayOf(domain,state.complete,target,terms.last()))
                db.setTransactionSuccessful()
                progress=true
            }finally{db.endTransaction()}
        }
        if(stop())return progress
        data class Fanout(val domain:String,val term:String,val revision:Long,val after:Int)
        val fanout=db.rawQuery("SELECT domain,term,revision,last_image FROM core_preference_fanout ORDER BY revision,domain,term LIMIT 1",null).use{r->
            if(r.moveToFirst())Fanout(r.getString(0),r.getString(1),r.getLong(2),r.getInt(3)) else null}
        if(fanout!=null){
            db.beginTransactionNonExclusive()
            try {
                val range=CorePreferenceEvidence.dependencyRange(fanout.term)
                val affected=if(range==null)db.rawQuery("SELECT image_id FROM core_preference_candidate_terms WHERE domain=? AND term=? AND image_id>? ORDER BY image_id LIMIT 256",
                    arrayOf(fanout.domain,fanout.term,fanout.after.toString())).use{r->buildList{while(r.moveToNext())add(r.getInt(0))}}
                else db.rawQuery("""SELECT DISTINCT image_id FROM core_preference_candidate_terms
                    WHERE domain=? AND (term=? OR (term>=? AND term<?)) AND image_id>? ORDER BY image_id LIMIT 256""",
                    arrayOf(fanout.domain,fanout.term,range.first,range.second,fanout.after.toString())).use{r->buildList{while(r.moveToNext())add(r.getInt(0))}}
                for(image in affected)CorePreferenceEvidence.queueCandidate(db,image)
                if(affected.size<256){
                    val pending=db.rawQuery("SELECT pending_revision FROM core_preference_fanout WHERE domain=? AND term=? AND revision=?",
                        arrayOf(fanout.domain,fanout.term,fanout.revision.toString())).use{r->if(r.moveToFirst())r.getLong(0)else 0L}
                    if(pending>fanout.revision)db.execSQL("UPDATE core_preference_fanout SET revision=?,last_image=0,pending_revision=0 WHERE domain=? AND term=? AND revision=?",
                        arrayOf(pending,fanout.domain,fanout.term,fanout.revision))
                    else db.delete("core_preference_fanout","domain=? AND term=? AND revision=?",arrayOf(fanout.domain,fanout.term,fanout.revision.toString()))
                }else db.execSQL("UPDATE core_preference_fanout SET last_image=? WHERE domain=? AND term=? AND revision=?",
                    arrayOf(affected.last(),fanout.domain,fanout.term,fanout.revision))
                db.setTransactionSuccessful();progress=true
            }finally{db.endTransaction()}
        }
        if(stop())return progress
        // A canonical character/series correction changes the exact facts of
        // its linked originals even if no image profile or tag row changed.
        // Bound each slice to that identity and preserve a racing newer job.
        data class IdentityFanout(val revision:Long,val kind:String,val entity:String,val after:Int)
        val identity=db.rawQuery("SELECT revision,kind,entity,last_image FROM core_preference_identity_fanout ORDER BY revision LIMIT 1",null).use{r->
            if(r.moveToFirst())IdentityFanout(r.getLong(0),r.getString(1),r.getString(2),r.getInt(3))else null}
        if(identity!=null){
            db.beginTransactionNonExclusive()
            try{
                val affected=when(identity.kind){
                    "character"->db.rawQuery("SELECT DISTINCT image_id FROM fusion_image_subjects WHERE resolved_character_id=? AND image_id>? ORDER BY image_id LIMIT 128",
                        arrayOf(identity.entity,identity.after.toString())).use{r->buildList{while(r.moveToNext())add(r.getInt(0))}}
                    "series"->db.rawQuery("""SELECT DISTINCT s.image_id FROM fusion_characters c JOIN fusion_image_subjects s ON s.resolved_character_id=c.character_id
                        WHERE c.primary_series_code=? AND s.image_id>? ORDER BY s.image_id LIMIT 128""",arrayOf(identity.entity,identity.after.toString())).use{r->buildList{while(r.moveToNext())add(r.getInt(0))}}
                    else->emptyList()
                }
                for(image in affected)CorePreferenceEvidence.queueCandidate(db,image)
                if(affected.size<128){
                    val pending=db.rawQuery("SELECT pending FROM core_preference_identity_fanout WHERE revision=?",arrayOf(identity.revision.toString())).use{r->r.moveToFirst()&&r.getInt(0)!=0}
                    if(db.delete("core_preference_identity_fanout","revision=?",arrayOf(identity.revision.toString()))==1&&pending){
                        // Allocate a fresh order key, so repeated corrections
                        // cannot monopolize the older independent identities.
                        db.execSQL("INSERT OR IGNORE INTO core_preference_identity_fanout(kind,entity) VALUES(?,?)",arrayOf(identity.kind,identity.entity))
                    }
                }else db.execSQL("UPDATE core_preference_identity_fanout SET last_image=? WHERE revision=?",arrayOf(affected.last(),identity.revision))
                db.setTransactionSuccessful();progress=true
            }finally{db.endTransaction()}
        }
        if(stop())return progress
        // An updated common model may change suggested ratings without a
        // new owner judgement. Refresh only existing derivative candidates
        // with a resumable keyset, never the originals/classifier or ratings.
        val generation=port.predictionGeneration()
        if(generation.isNotBlank()){
            db.beginTransactionNonExclusive()
            try{
                val state=db.rawQuery("SELECT generation,last_image FROM core_preference_model_refresh WHERE singleton=1",null).use{r->
                    if(r.moveToFirst())r.getString(0) to r.getLong(1)else "" to 0L}
                val after=if(state.first==generation)state.second else 0L
                if(after>=0){
                    val rows=db.rawQuery("SELECT image_id FROM core_preference_candidates WHERE image_id>? ORDER BY image_id LIMIT 24",arrayOf(after.toString())).use{r->buildList{while(r.moveToNext())add(r.getInt(0))}}
                    for(image in rows)CorePreferenceEvidence.queueCandidate(db,image)
                    db.execSQL("INSERT OR REPLACE INTO core_preference_model_refresh VALUES(1,?,?)",arrayOf(generation,rows.lastOrNull()?.toLong()?:-1L))
                    progress=true
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        if(stop())return progress
        val cursor=db.rawQuery("SELECT last_id FROM core_preference_candidate_cursor WHERE singleton=1",null).use{if(it.moveToFirst())it.getLong(0) else 0L}
        if(cursor>=0){
            val rows=db.rawQuery("SELECT image_id FROM images WHERE image_id>? AND active=1 ORDER BY image_id LIMIT 24",arrayOf(cursor.toString())).use{r->
                buildList{while(r.moveToNext())add(r.getInt(0))}
            }
            db.beginTransactionNonExclusive()
            try {
                for(image in rows)CorePreferenceEvidence.queueCandidate(db,image)
                db.execSQL("INSERT OR REPLACE INTO core_preference_candidate_cursor(singleton,last_id) VALUES(1,?)",arrayOf(rows.lastOrNull()?.toLong()?:-1L))
                db.setTransactionSuccessful();progress=true
            }finally{db.endTransaction()}
        }
        val candidateCursor=db.rawQuery("SELECT last_id FROM core_preference_recompute_cursor WHERE singleton=1",null).use{r->if(r.moveToFirst())r.getInt(0)else 0}
        fun candidatePage(after:Int)=db.rawQuery("SELECT image_id,token FROM core_preference_recompute WHERE retry_after<=? AND image_id>? ORDER BY image_id LIMIT 24",
            arrayOf(System.currentTimeMillis().toString(),after.toString())).use{r->buildList{while(r.moveToNext())add(r.getInt(0) to r.getLong(1))}}
        val tail=candidatePage(candidateCursor)
        val pending=if(tail.isNotEmpty()||candidateCursor==0)tail else candidatePage(0)
        for((image,token) in pending){
            if(stop())return progress
            // Advance a fair durable queue cursor even when this exact source
            // is currently changing or its producer needs to retry.
            db.execSQL("INSERT OR REPLACE INTO core_preference_recompute_cursor(singleton,last_id) VALUES(1,?)",arrayOf(image))
            val uri=db.rawQuery("SELECT uri FROM images WHERE image_id=? AND active=1",arrayOf(image.toString())).use{if(it.moveToFirst())it.getString(0) else null}
            val work=uri?.let{preferenceWork(db,image,it)}
            val projection=try{work?.let(port::projection)}catch(error:Exception){
                Log.w("CorePreferenceEvidence","Candidate projection retained for retry",error)
                db.execSQL("UPDATE core_preference_recompute SET retry_after=? WHERE image_id=? AND token=?",arrayOf(System.currentTimeMillis()+60000,image,token))
                continue
            }
            // The common qualified authority is the only operational
            // suggestion. An unqualified legacy learner cannot substitute.
            val candidateSource=work?.let{readNexusRatingSource(db,image)?.takeIf{pin->pin.uri==uri&&pin.sha256==work.sha}}
            val owner=work?.let{port.ownerJudgement(it.sha)}
            val authority=try{candidateSource?.let{coreCurrentOwnerAuthority(db,image,it,owner)}}catch(error:Exception){
                Log.w("CorePreferenceEvidence","Exact rating authority retained for retry",error)
                null
            }
            if(work!=null&&(candidateSource==null||authority==null)){
                db.execSQL("UPDATE core_preference_recompute SET retry_after=? WHERE image_id=? AND token=?",
                    arrayOf(System.currentTimeMillis()+60000,image,token));continue
            }
            db.beginTransactionNonExclusive()
            try {
                val again=uri?.let{preferenceWork(db,image,it)}
                val currentToken=db.rawQuery("SELECT token FROM core_preference_recompute WHERE image_id=?",arrayOf(image.toString())).use{r->
                    if(r.moveToFirst())r.getLong(0)else null}
                if(again!=work||currentToken!=token||projection!=null&&!port.projectionCurrent(projection)||
                    work!=null&&(port.ownerJudgement(work.sha)!=owner||readNexusRatingSource(db,image)!=candidateSource||
                        candidateSource!=null&&coreCurrentOwnerAuthority(db,image,candidateSource,owner)!=authority)){db.setTransactionSuccessful();continue}
                db.delete("core_preference_candidate_terms","image_id=?",arrayOf(image.toString()))
                if(work!=null&&projection!=null){
                    val p=projection.prediction?.takeIf{!it.provisional&&it.displayedConfidence in 0.5..1.0}
                    db.execSQL("INSERT OR REPLACE INTO core_preference_candidates(image_id,sha,domain,score,confidence,evidence_revision,owner_score) VALUES(?,?,?,?,?,?,?)",
                        arrayOf(image,work.sha,projection.domain,p?.score,p?.displayedConfidence?:0.0,p?.revision?:current,authority?.takeUnless{it.conflicted}?.decision?.score?.let(PersonalRating::value)))
                    for(term in projection.terms)db.execSQL("INSERT OR IGNORE INTO core_preference_candidate_terms(image_id,domain,term) VALUES(?,?,?)",
                        arrayOf(image,projection.domain,term))
                }else db.delete("core_preference_candidates","image_id=?",arrayOf(image.toString()))
                db.delete("core_preference_recompute","image_id=? AND token=?",arrayOf(image.toString(),token.toString()))
                db.setTransactionSuccessful();progress=true
            }finally{db.endTransaction()}
        }
        return progress
    }

    /** Durable bounded preference ingress; no classifier, original download
     * or personal approval is created by the historical pass. */
    fun runCorePreferenceEvidence(context:Context,stop:()->Boolean):Boolean {
        val port=CorePreferenceEvidence.port?:return false
        val db=libraryDatabase(context).writableDatabase
        if(stop())return false
        val events=db.rawQuery("SELECT id,sha,score,observed_at,dimension FROM core_preference_events WHERE retry_after<=? ORDER BY id LIMIT 32",arrayOf(System.currentTimeMillis().toString())).use{r->
            buildList{while(r.moveToNext())add(r.getLong(0) to CorePreferenceEvidence.OwnerEvent(
                CorePreferenceEvidence.Work(r.getString(1),emptyList()),r.getInt(2).takeIf{if(r.getString(4).isBlank())PersonalRating.isScore(it)else it in 0..100},r.getLong(3),
                r.getString(4).takeIf{it.isNotBlank()}))}
        }
        var progress=false
        for((id,event) in events){
            if(stop())return progress
            try {
                port.record(event)
                db.delete("core_preference_events","id=?",arrayOf(id.toString()))
                progress=true
            }catch(error:Exception){
                Log.w("CorePreferenceEvidence","Owner event retained for retry",error)
                db.execSQL("UPDATE core_preference_events SET retry_after=? WHERE id=?",arrayOf(System.currentTimeMillis()+60000,id))
            }
        }
        val pending=db.rawQuery("SELECT image_id,revision,observed_at FROM core_preference_dirty WHERE retry_after<=? ORDER BY revision LIMIT 48",arrayOf(System.currentTimeMillis().toString())).use{r->
            buildList{while(r.moveToNext())add(Triple(r.getInt(0),r.getLong(1),r.getLong(2)))}
        }
        for((image,revision,observedAt) in pending){
            if(stop())return progress
            try {
                fun profile()=db.rawQuery("""SELECT i.uri,p.rating,p.metadata_json FROM images i
                    JOIN fusion_image_profiles p ON p.image_id=i.image_id AND p.source_uri=i.uri
                    WHERE i.image_id=? AND i.active=1""",arrayOf(image.toString())).use{r->
                    if(r.moveToFirst())Triple(r.getString(0),r.getInt(1),r.getString(2)) else null}
                val source=readNexusRatingSource(db,image)
                val row=profile()
                val work=row?.let{preferenceWork(db,image,it.first)}
                // Pin profile, exact original and dirty revision together. A
                // subsequent source replacement can no longer bind this old
                // owner score to new bytes. Actual source/descriptor history
                // advances asynchronously with its previous observation time;
                // do not hold Fusion's write lock across app/authority IO.
                val current=db.rawQuery("SELECT 1 FROM core_preference_dirty WHERE image_id=? AND revision=?",
                    arrayOf(image.toString(),revision.toString())).use{it.moveToFirst()}
                if(!current||source!=readNexusRatingSource(db,image)||row!=profile()||
                    (work!=null&&source?.sha256!=work.sha))continue
                val json=row?.let{runCatching{JSONObject(it.third.orEmpty())}.getOrNull()}
                if(work!=null&&json!=null&&row!=null){
                    val stamp=json.optLong("precision_overall_updated_at_ms",0).coerceAtLeast(0)
                    val score=ArtworkAutomaticEvidence.currentOwnerScore(json,row.second)
                    if(score!=null||stamp>0&&json.optString("precision_overall_scale")==PersonalRating.SCHEMA&&
                        !json.optBoolean("precision_overall_set",false)&&!json.optBoolean(ArtworkAutomaticEvidence.REAPPROVAL,false))
                        port.record(CorePreferenceEvidence.OwnerEvent(work,score,stamp))
                    val dimensions=json.optJSONObject("preference_dimension_observations_v1")
                    if(source!=null&&dimensions!=null)for(key in dimensions.keys()){
                        val observation=dimensions.optJSONObject(key)?:continue
                        val exact=if(!observation.isNull("sha"))observation.optString("sha")==work.sha else
                            observation.optString("uri")==source.uri&&source.bytes!=null&&source.modified!=null&&
                                observation.optLong("bytes",-1)==source.bytes&&observation.optLong("modified",-1)==source.modified
                        val value=observation.optInt("score",-2);val time=observation.optLong("observedAt",0)
                        if(exact&&value in -1..100&&time>0)
                            port.record(CorePreferenceEvidence.OwnerEvent(work,value.takeIf{it>=0},time,key))
                    }
                    port.correct(work,revision,observedAt)
                }
                if(db.delete("core_preference_dirty","image_id=? AND revision=?",arrayOf(image.toString(),revision.toString()))==1)
                    progress=true
            }catch(error:Exception){
                Log.w("CorePreferenceEvidence","Descriptor correction retained for retry",error)
                db.execSQL("UPDATE core_preference_dirty SET retry_after=? WHERE image_id=? AND revision=?",
                    arrayOf(System.currentTimeMillis()+60000,image,revision))
            }
        }
        if(stop())return progress
        // Keyset bootstrap visits existing profile rows once. New owner
        // events/corrections use the queue; no repeated full-library sweep.
        val cursor=db.rawQuery("SELECT last_id FROM core_preference_cursor WHERE singleton=1",null).use{if(it.moveToFirst())it.getLong(0) else 0L}
        if(cursor<0)return advanceCorePreferenceCandidates(context,db,port,stop)||progress
        val rows=db.rawQuery("SELECT image_id,metadata_json FROM fusion_image_profiles WHERE image_id>? ORDER BY image_id LIMIT 128",
            arrayOf(cursor.toString())).use{r->buildList{while(r.moveToNext())add(r.getInt(0) to r.getString(1))}}
        db.beginTransactionNonExclusive()
        try {
            for((image,raw) in rows)if(raw?.contains("precision_overall_updated_at_ms")==true||raw?.contains("rating_dimensions_updated_at_ms")==true||runCatching{JSONObject(raw.orEmpty()).optBoolean("precision_overall_set",false)}.getOrDefault(false))
                CorePreferenceEvidence.dirty(db,image)
            db.execSQL("INSERT OR REPLACE INTO core_preference_cursor(singleton,last_id) VALUES(1,?)",arrayOf(rows.lastOrNull()?.first?.toLong()?:-1L))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        if(!stop())advanceCorePreferenceCandidates(context,db,port,stop)
        return true
    }

    /** Shared numeric suggestion for both the ordinary Rate sheet and discard
     * Review. Never parses captions, treats an abstention as zero, or fetches
     * pixels. The selected Analysis evidence is pinned to the exact original. */
    private fun currentPreferenceSuggestion(context:Context,db:SQLiteDatabase,imageId:Int,uri:String,
                                            owner:OwnerRatingRead,verifySelection:Boolean=true,allowProvisional:Boolean=false):FusionPreferenceReview.Suggested? {
        preferenceWork(db,imageId,uri)?.let{work->
            val forecast=CorePreferenceEvidence.port?.let{if(allowProvisional)it.predictionDisplay(work)else it.prediction(work)}
            forecast?.let{estimate->
                check(preferenceWork(db,imageId,uri)==work){"Exact personal preference evidence changed"}
                // The current model's calibrated uncertainty is authoritative
                // for advisory Review. A weak or provisional current estimate
                // cannot fall through to a conflicting older residual.
                if(estimate.provisional||estimate.displayedConfidence !in 0.5..1.0)return null
                val uncertainty=estimate.calibrationCohorts?.let{"calibrated confidence · $it independent prior outcomes"}?:"model confidence"
                return FusionPreferenceReview.Suggested(estimate.score,
                    "Suggested personal rating: ${estimate.score}/100 · ${estimate.examples} independent examples · ${(estimate.displayedConfidence*100).toInt()}% $uncertainty",
                    0,estimate.examples,0,estimate.displayedConfidence,"owner-preference:${estimate.revision}:${estimate.displayedConfidence}:${estimate.calibrationCohorts}")
            }
        }
        // Preserve the native learner for continued study, but not as a
        // second unqualified operational score when the authority abstains.
        // A selected technical Analysis is not by itself a personal estimate.
        return null
    }

    private data class PreferenceEstimate(val score:Int,val examples:Int,val visualConfidence:Double,
                                          val confirmedTags:Int,val revision:Long)
    private fun personalEstimate(context:Context,db:SQLiteDatabase,imageId:Int,uri:String):PreferenceEstimate?{
        val learner=personalLearner(context)
        if(learner.examples()==0)return null
        val revision=learner.revision()
        val input=personalInput(db,imageId,uri)?:return null
        val (tags,pixels)=learner.predictionEvidence(input.tags,input.pixels,maximumTagAdjustment=100.0)
        val tagReady=tags.establishedTags>0
        val visualReady=pixels.examples>=ArtworkVisualPreferenceModel.MIN_EXAMPLES&&pixels.confidence>0.15
        if(!tagReady&&!visualReady)return null
        // Model target is the owner's rating centered at neutral zero, NOT a made-up
        // technical score. Combine the two actually supported channels.
        val points=when{
            tagReady&&visualReady->(tags.points+pixels.points)/2
            tagReady->tags.points
            else->pixels.points
        }
        check(personalInput(db,imageId,uri)==input&&learner.revision()==revision){"Personal preference evidence changed"}
        return PreferenceEstimate(points.toInt().coerceIn(-100,100),learner.examples(),pixels.confidence,tags.establishedTags,revision)
    }

    /** High-precision quality score, never confused with RT classification. */
    fun artworkRating(imageId: Int): Map<String, Any> {
        ensureInitialized()
        val pinned=checkNotNull(nexusRatingSource(imageId)){"Rating source unavailable"}
        if (!ensureArtworkRatingProfile(imageId)) return mapOf(
            "rating_scale" to PersonalRating.SCHEMA, "manual_score" to PersonalRating.UNRATED,
            "automatic_score" to PersonalRating.UNRATED, "rating_source" to "source_unindexed",
            "dimension_scores" to emptyMap<String, Int>())
        data class Profile(val manual:Int,val metadata:String,val reviewedOriginal:Boolean)
        fun profile():Profile?=database.readableDatabase.rawQuery(
            """SELECT p.rating,p.metadata_json,${FusionArtworkOrder.reviewedOriginal}
                FROM images i JOIN fusion_image_profiles p ON p.image_id=i.image_id AND p.source_uri=i.uri
                LEFT JOIN fusion_automation_state s ON s.image_id=i.image_id
                LEFT JOIN fusion_image_fingerprints f ON f.image_id=i.image_id AND ${FusionArtworkOrder.currentFingerprint}
                WHERE i.image_id=? AND i.uri=? AND i.active=1 AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}""".trimIndent(),
            arrayOf(imageId.toString(),pinned.uri),
        ).use{row->if(row.moveToFirst())Profile(row.getInt(0),row.getString(1).orEmpty(),row.getInt(2)==1)else null}
        var snapshot=profile() ?: return mapOf("rating_scale" to PersonalRating.SCHEMA,"manual_score" to PersonalRating.UNRATED,
            "automatic_score" to PersonalRating.UNRATED,"dimension_scores" to emptyMap<String,Int>())
        val json=JSONObject(snapshot.metadata.ifBlank{"{}"})
        val ownerEvidence=retainedOwnerArtworkRating(database.readableDatabase,imageId,pinned.uri)
        val ownerRating=ownerEvidence.project()
        val ownerScore=ownerRating.score
        if(ownerRating.permitsLegacy&&!json.optDouble("aesthetic_score",Double.NaN).isFinite()){
            val record=repository.getImageRecordsByIds(listOf(imageId)).firstOrNull{it.uri==pinned.uri}
            val file=record?.let{ item ->
                repository.durableThumbnailUri(item.uri)?.let(::File)?.takeIf(File::isFile)
                    ?: Uri.parse(item.uri).takeIf { it.scheme == "file" }
                        ?.path?.let(::File)?.takeIf(File::isFile)
            }
            val preview=file?.let(ArtworkTechnicalScorer::analyzeFile)
            if(preview!=null)synchronized(ratingEditLock){
                check(profile()==snapshot){"Rating profile changed. Retry."}
                check(retainedOwnerArtworkRating(database.readableDatabase,imageId,pinned.uri)==ownerEvidence){
                    "The approved Analysis edition changed. Retry."
                }
                // Thumbnail-derived quality is only a display estimate. Do
                // not fill any missing original vector from preview pixels.
                json.put("aesthetic_score",(preview.score/10.0).coerceIn(0.0,10.0))
                json.put("aesthetic_model_source","verified_cached_technical_preview")
                check(updateRatingMetadata(imageId,pinned,snapshot.metadata,json,false)){
                    "Artwork changed while preparing suggestion. Retry."
                }
                snapshot=snapshot.copy(metadata=json.toString())
            }
        }
        val basis=ArtworkPrecisionRatingPolicy.retainedBasis(json,snapshot.reviewedOriginal)
            ?.takeIf{ownerRating.permitsLegacy&&!nexusArtworkCatalogStore().hasSourceConflict(imageId)}
        val selectedNative=(ownerEvidence.choice as? CoreOwnerArtworkAnalysis.Selection.Selected)?.takeIf{ownerScore!=null}
        val legacyReviewed=basis?.learnedInput==true
        val reviewed=legacyReviewed||selectedNative!=null
        val features=if(reviewed)resolutionStore.preferenceTagIds(imageId)else emptyList()
        val visualFeatures=if(legacyReviewed)artworkVisualFeatures(json)else emptyList()
        val learned=if(selectedNative!=null)nativeRatingLearner(appContext,selectedNative)
            else if(legacyReviewed)ArtworkPreferenceLearning(appContext.getSharedPreferences(
                "asterion_art_preference_signed_v1",Context.MODE_PRIVATE))else null
        val evidence=learned?.predictionEvidence(features,visualFeatures)
        val automaticBase=ownerScore ?: basis?.base
        val automatic=automaticBase?.let{base->
            evidence?.let{ArtworkPrecisionRatingPolicy.personalizedScore(base,it.first,it.second)}?:base
        }
        val manual=snapshot.manual.takeIf{json.optBoolean("precision_overall_set",false)&&json.optString("precision_overall_scale")==PersonalRating.SCHEMA&&PersonalRating.isScore(it)}
        val dims = json.optJSONObject("rating_dimensions_v2")
        val dimensions = ArtworkPrecisionRatingPolicy.dimensions.keys.mapNotNull { id ->
            dims?.optInt(id, -1)?.takeIf { it in 0..100 }?.let { id to it }
        }.toMap()
        check(nexusRatingSource(imageId)==pinned&&profile()==snapshot&&
            retainedOwnerArtworkRating(database.readableDatabase,imageId,pinned.uri)==ownerEvidence&&
            (!reviewed||resolutionStore.preferenceTagIds(imageId)==features)){
            "Rating evidence changed. Reopen the original."
        }
        val suggested=currentPreferenceSuggestion(appContext,database.readableDatabase,imageId,pinned.uri,ownerEvidence,allowProvisional=true)
        return mapOf(
            "rating_scale" to PersonalRating.SCHEMA,
            "manual_score" to (manual ?: PersonalRating.UNRATED),
            "automatic_score" to (suggested?.score ?: PersonalRating.UNRATED),
            "effective_score" to (ArtworkPrecisionRatingPolicy.displayedScore(manual,suggested?.score) ?: PersonalRating.UNRATED),
            "suggestion_label" to (suggested?.label ?: "Suggested personal rating unavailable"),
            "technical_score" to (ownerScore ?: basis?.base ?: -1),
            "dimension_scores" to dimensions,
            "dimension_labels" to ArtworkPrecisionRatingPolicy.dimensions,
            "rating_source" to (if (manual != null) "manual"
                else if (suggested != null) "automatic" else "unrated"),
            "automatic_model" to if (ownerScore != null) "Asterion Analysis" else basis?.origin.orEmpty(),
            "owner_analysis_status" to ownerRating.status.name,
            "automatic_base_score" to (automaticBase ?: -1),
            "automatic_reviewed_original" to reviewed,
            "preference_adjustment_points" to (evidence?.first?.points ?: 0.0),
            "visual_preference_points" to (evidence?.second?.points ?: 0.0),
            "visual_model_confidence" to (evidence?.second?.confidence ?: 0.0),
            "visual_training_examples" to (evidence?.second?.examples ?: 0),
            "visual_evidence_available" to visualFeatures.isNotEmpty(),
            "visual_feature_vector" to visualFeatures,
            "personal_model_kind" to if(reviewed)"local_supervised_ridge_v1" else "",
            "preference_matching_tags" to (evidence?.first?.matchingTags ?: 0),
            "preference_established_tags" to (evidence?.first?.establishedTags ?: 0),
            "preference_samples" to (learned?.examples() ?: 0),
        )
    }

    /**
     * A non-destructive, paged view of low-scoring, already analyzed images.
     * This view never deletes; the separate exact Core policy handles background deletion.
     * Require actual manual examples and repeated matching Fusion features,
     * rather than mistaking a technically dark illustration for unwanted art.
     */
    fun lowRatingDeletionSuggestions(
        threshold: Int = ArtworkDeletionSuggestionPolicy.DEFAULT_THRESHOLD,
        afterImageId: Int = 0,
        limit: Int = 12,
        kept: Boolean = false,
        signal: android.os.CancellationSignal? = null,
    ): Map<String, Any> = preferenceReview().page(threshold,afterImageId,limit,kept,signal)

    private fun preferenceReview():FusionPreferenceReview {
        ensureInitialized()
        val legacy=ArtworkPreferenceLearning(appContext.getSharedPreferences(
            "asterion_art_preference_signed_v1", Context.MODE_PRIVATE))
        return FusionPreferenceReview(database,legacy,
            retainedSuggestion={db,id,uri,edition->currentPreferenceSuggestion(appContext,db,id,uri,
                retainedOwnerArtworkRating(db,id,uri,edition,verifySelection=false),verifySelection=false)},
            retainedOwnerJudgement={db,id,uri->
                readNexusRatingSource(db,id)?.takeIf{it.uri==uri}?.sha256?.let{CorePreferenceEvidence.port?.ownerJudgement(it)}
            },
            retainedExactOwnerDecisions={db,id,uri->
                readNexusRatingSource(db,id)?.takeIf{it.uri==uri}?.let(::exactCloudRatingDecisions)
            },
            suggestionRevision={
                val selected=selectedArtworkRatingEdition() as? CoreOwnerArtworkAnalysis.Selection.Selected
                "${CorePreferenceEvidence.port?.revision()}:${CorePreferenceEvidence.port?.predictionGeneration()}:${CorePreferenceEvidence.port?.calibrationRevision("artworks")}:${CorePreferenceEvidence.port?.calibrationRevision("cosplays")}:${personalLearner(appContext).revision()}:${legacy.revision()}:${selected?.let{nativeRatingLearner(appContext,it).revision()}}"
            },selectedEdition=::selectedArtworkRatingEdition,useIndexedSuggestions=CorePreferenceEvidence.port!=null)
    }

    /** This is the owner-authorized automatic rating rule, not Junk. The
     * candidate index is only a search accelerator; final authority always
     * re-evaluates the actual original and latest independent owner evidence. */
    private data class AutomaticArtworkDiscard(val source:NexusRatingSource,val observedSource:NexusRatingSource,
        val retainedProof:NexusExactRatingProof?,val threshold:Int,
        val authority:ArtworkPolicyRatingAuthority.Result,
        val work:CorePreferenceEvidence.Work?,val prediction:CorePreferenceEvidence.Prediction?,
        val generation:String,val calibration:Long,val score:Int) {
        fun proof():String = JSONObject().put("schema","asterion.auto-rating-artwork/1")
            .put("sha256",source.sha256).put("score",score).put("threshold",threshold)
            .put("custody",if(retainedProof==null)"core-original-fingerprint" else "independent-full-cloud-readback")
            .put("readbackAt",retainedProof?.readbackAt?:JSONObject.NULL)
            .put("source",if(prediction==null)"owner" else "prediction")
            .put("ownerTime",authority.decision?.observedAt?:0L)
            .put("predictionRevision",prediction?.revision?:JSONObject.NULL)
            .put("confidence",prediction?.displayedConfidence?:JSONObject.NULL)
            .put("calibrationRevision",calibration).put("model",generation).toString()
    }

    private fun currentAutomaticArtworkDiscard(context:Context,image:Int,threshold:Int):AutomaticArtworkDiscard? {
        if(PersonalRating.AUTOMATIC_DELETE_BELOW!=threshold||!PersonalRating.isScore(threshold))return null
        val db=database.readableDatabase
        val port=CorePreferenceEvidence.port?:return null
        val observed=readNexusRatingSource(db,image)?:return null
        if(observed.account.isNullOrBlank()||observed.path.isNullOrBlank()||observed.remoteId==null||
            observed.remoteId<=0||observed.bytes==null||observed.bytes<=0||observed.modified==null||
            observed.modified<=0||observed.checksum?.matches(Regex("[0-9a-fA-F]{32}"))!=true)return null
        val retained=if(observed.sha256==null)nexusExactCloudRatingProof?.invoke(observed)?:return null else null
        val sha=(observed.sha256?:retained?.sha256)?.takeIf{it.matches(Regex("[0-9a-f]{64}"))}?:return null
        if(retained==null&&!nexusArtworkFingerprintMatches(image,observed.uri,sha))return null
        val source=observed.copy(sha256=sha)
        // An actual Keep is an owner exception to automation. Preserve old
        // dismissals conservatively rather than risking a deleted exception.
        if(db.rawQuery("SELECT 1 FROM fusion_low_rating_kept WHERE image_id=?",arrayOf(image.toString())).use{it.moveToFirst()})return null
        val owner=port.ownerJudgement(sha)
        val authority=coreCurrentOwnerAuthority(db,image,source,owner)?:return null
        if(authority.conflicted)return null
        val score=authority.decision?.score?.let(PersonalRating::value)
        // A full-byte receipt proves identity, not visual understanding or
        // a personalized learned estimate. Without actual Core fingerprint
        // only a current explicit signed personal rating can authorize.
        if(retained!=null&&score==null)return null
        val generation=port.predictionGeneration()
        val work=if(score==null)preferenceWork(db,image,source.uri)?.takeIf{it.sha==sha}?:return null else null
        val domain=if(work?.category=="cosplay")"cosplays" else "artworks"
        val calibration=if(work!=null)port.calibrationRevision(domain)else 0L
        val prediction=if(work!=null)port.prediction(work)?.takeIf{
            !it.provisional&&PersonalRating.isScore(it.score)&&it.examples>0&&it.confidence.isFinite()&&
                it.confidence in 0.5..1.0&&it.displayedConfidence.isFinite()&&it.displayedConfidence in 0.5..1.0
        }?:return null else null
        val effective=score?:prediction?.score?:return null
        if(effective>=threshold||readNexusRatingSource(db,image)!=observed||
            retained!=null&&nexusExactCloudRatingProof?.invoke(observed)!=retained||
            coreCurrentOwnerAuthority(db,image,source,port.ownerJudgement(sha))!=authority||
            port.ownerJudgement(sha)!=owner||port.predictionGeneration()!=generation||
            work!=null&&(preferenceWork(db,image,source.uri)!=work||port.calibrationRevision(domain)!=calibration)||
            db.rawQuery("SELECT 1 FROM fusion_low_rating_kept WHERE image_id=?",arrayOf(image.toString())).use{it.moveToFirst()})return null
        return AutomaticArtworkDiscard(source,observed,retained,threshold,authority,work,prediction,generation,calibration,effective)
    }

    /** Ordinary Core catalogue maintenance. Initial/changed policy coverage
     * is a bounded three-way keyset; projected evidence changes and Keep
     * changes enter a separate durable fair queue rather than rescanning
     * the whole Library whenever one observation changes. */
    fun runAutomaticArtworkRatingDeletion(context:Context,accounts:Set<String>,keepGoing:()->Boolean,
        delete:(NexusRatingSource,String,()->Boolean)->Boolean):LibraryDuplicateSlice {
        ensureInitialized()
        if(accounts.isEmpty()||!keepGoing())return LibraryDuplicateSlice(false)
        val db=database.writableDatabase
        db.execSQL("""CREATE TABLE IF NOT EXISTS core_auto_rating_pending(
            sequence INTEGER PRIMARY KEY AUTOINCREMENT,image_id INTEGER NOT NULL UNIQUE,retry_after INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS core_auto_rating_due ON core_auto_rating_pending(retry_after,sequence)")
        val threshold=PersonalRating.AUTOMATIC_DELETE_BELOW
        db.execSQL("CREATE TABLE IF NOT EXISTS core_auto_rating_policy(singleton INTEGER PRIMARY KEY CHECK(singleton=1),threshold INTEGER NOT NULL)")
        db.execSQL("INSERT OR REPLACE INTO core_auto_rating_policy VALUES(1,?)",arrayOf(threshold))
        for(table in listOf("core_preference_candidates","fusion_image_profiles","fusion_low_rating_kept","nexus_artwork_catalog_bindings")){
            for(op in listOf("INSERT","UPDATE","DELETE")){
                val row=if(op=="DELETE")"OLD" else "NEW"
                // Replace the sequence to fence a racing newer correction.
                // A profile update unrelated to rating must not wake a work.
                val changed=if(op=="UPDATE"&&table=="fusion_image_profiles")
                    "(OLD.rating IS NOT NEW.rating OR OLD.metadata_json IS NOT NEW.metadata_json) AND "
                    else ""
                val low="(SELECT threshold FROM core_auto_rating_policy WHERE singleton=1)"
                val relevant="""EXISTS(SELECT 1 FROM core_auto_rating_pending WHERE image_id=$row.image_id)
                    OR EXISTS(SELECT 1 FROM core_preference_candidates WHERE image_id=$row.image_id
                        AND (score BETWEEN -100 AND $low-1 OR owner_score BETWEEN -100 AND $low-1))
                    OR EXISTS(SELECT 1 FROM fusion_image_profiles WHERE image_id=$row.image_id AND rating BETWEEN -100 AND $low-1)"""
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS core_auto_rating_${table}_${op.lowercase()}
                    AFTER $op ON $table WHEN $changed ($relevant) BEGIN
                    DELETE FROM core_auto_rating_pending WHERE image_id=$row.image_id;
                    INSERT INTO core_auto_rating_pending(image_id,retry_after) VALUES($row.image_id,0);
                    END""")
            }
        }
        val state=context.applicationContext.getSharedPreferences("core_auto_rating_deletion_cursor_v2",Context.MODE_PRIVATE)
        val scopeKey=accounts.sorted().joinToString(",")
        val port=CorePreferenceEvidence.port?:return LibraryDuplicateSlice(false)
        val policy="$threshold:$scopeKey:"
        val currentBasis=policy+"${port.predictionGeneration()}:${port.calibrationRevision("artworks")}:${port.calibrationRevision("cosplays")}:fixed-owner/4"
        val savedBasis=state.getString("basis","").orEmpty()
        val savedAfter=state.getInt("after",0)
        // Model/calibration changes cannot rewind an unfinished sweep.
        // Every row uses current evidence, then the latest basis gets its
        // own full sweep if necessary; threshold or account changes reset.
        val basis=if(savedBasis.startsWith(policy)&&savedAfter>=0)savedBasis else currentBasis
        var after=if(savedBasis==basis)savedAfter else 0
        val deadline=SystemClock.elapsedRealtime()+30_000L
        fun live()=keepGoing()&&PersonalRating.AUTOMATIC_DELETE_BELOW==threshold&&SystemClock.elapsedRealtime()<deadline
        fun save(cursor:Int){check(state.edit().putString("basis",basis).putInt("after",cursor).commit())}
        fun candidate(image:Int):Boolean {
            var candidate=synchronized(ratingEditLock){currentAutomaticArtworkDiscard(context,image,threshold)}
            if(candidate==null){
                // A direct owner rating can arrive before Core has a current
                // fingerprint, or while its account/scope is temporarily
                // unavailable. Do not acknowledge that exact work as done.
                // Ordinary fingerprint preparation will supply the missing
                // original proof; meanwhile no generic bypass/deletion.
                val pin=readNexusRatingSource(db,image)
                if(pin==null){
                    val retained=db.rawQuery("""SELECT 1 FROM images i JOIN nexus_artwork_catalog_bindings b ON b.image_id=i.image_id
                        WHERE i.image_id=? AND i.active=1 AND b.remote_id>0""",arrayOf(image.toString())).use{it.moveToFirst()}
                    return !retained
                }
                if(pin.sha256==null&&pin.account!=null){
                    if(pin.account !in accounts||!live())return false
                    if(db.rawQuery("SELECT 1 FROM fusion_low_rating_kept WHERE image_id=?",arrayOf(image.toString())).use{it.moveToFirst()})return true
                    if(nexusConfirmedCloudRatingDeparture?.invoke(pin)==true||
                        nexusCloudRatingRestoreException?.invoke(pin)==true)return true
                    val authority=coreCurrentOwnerAuthority(db,image,pin,null)?:return false
                    val explicit=authority.decision?.score?.let(PersonalRating::value)
                    if(!authority.conflicted&&explicit!=null&&explicit<threshold){
                        val verify=nexusVerifyExactCloudRatingProof?:return false
                        // Do not repeatedly attempt image decoding or invent
                        // a fingerprint. A direct explicit low rating is
                        // sufficient reason to independently verify the
                        // exact original once, with no retained local bytes.
                        fun current():Boolean=synchronized(ratingEditLock){
                            keepGoing()&&PersonalRating.AUTOMATIC_DELETE_BELOW==threshold&&
                                readNexusRatingSource(db,image)==pin&&coreCurrentOwnerAuthority(db,image,pin,null)==authority&&
                                !db.rawQuery("SELECT 1 FROM fusion_low_rating_kept WHERE image_id=?",arrayOf(image.toString())).use{it.moveToFirst()}
                        }
                        if(!current())return false
                        // During full readback the provider has a shared
                        // active-use lease. The ordinary Registry resolver
                        // may legitimately join our direct rating to its SHA.
                        val verified=verify(pin,keepGoing,::current)?:return false
                        check(verified.sha256.matches(Regex("[0-9a-f]{64}")))
                        candidate=synchronized(ratingEditLock){currentAutomaticArtworkDiscard(context,image,threshold)}
                    }
                }
                if(candidate==null)return true
            }
            val admitted=checkNotNull(candidate)
            if(admitted.source.account?.let(accounts::contains)!=true||!live())return false
            return delete(admitted.source,admitted.proof()){
                keepGoing()&&synchronized(ratingEditLock){currentAutomaticArtworkDiscard(context,image,threshold)==admitted}
            }
        }
        fun attempt(image:Int):Boolean=try{candidate(image)}catch(failure:Exception){
            if(!keepGoing()||Thread.currentThread().isInterrupted||
                failure is java.util.concurrent.CancellationException)throw failure
            Log.w("CoreAutomaticRating","Exact rating deletion deferred; remote journal retained",failure)
            false
        }
        data class Pending(val sequence:Long,val image:Int)
        val pending=db.rawQuery("SELECT sequence,image_id FROM core_auto_rating_pending WHERE retry_after<=? ORDER BY retry_after,sequence LIMIT 8",
            arrayOf(System.currentTimeMillis().toString())).use{r->buildList{while(r.moveToNext())add(Pending(r.getLong(0),r.getInt(1)))}}
        for(work in pending){
            if(!live())return LibraryDuplicateSlice(keepGoing())
            if(attempt(work.image))db.delete("core_auto_rating_pending","sequence=?",arrayOf(work.sequence.toString()))
            else db.execSQL("UPDATE core_auto_rating_pending SET retry_after=? WHERE sequence=?",
                arrayOf(System.currentTimeMillis()+30L*60_000L,work.sequence))
        }
        if(after>=0&&live()){
            // The outer predicates must NOT filter away the limited branch
            // rows before advancing their keyset. Each listed key is either
            // acted on after exact verification or deliberately skipped.
            val rows=db.rawQuery("""SELECT image_id FROM (
                SELECT image_id FROM (SELECT image_id FROM core_preference_candidates WHERE score>=-100 AND score<? AND image_id>? ORDER BY image_id LIMIT 25)
                UNION SELECT image_id FROM (SELECT image_id FROM core_preference_candidates WHERE owner_score>=-100 AND owner_score<? AND image_id>? ORDER BY image_id LIMIT 25)
                UNION SELECT image_id FROM (SELECT image_id FROM fusion_image_profiles WHERE rating>=-100 AND rating<? AND image_id>? ORDER BY image_id LIMIT 25)
                ) ORDER BY image_id LIMIT 25""",
                arrayOf(threshold.toString(),after.toString(),threshold.toString(),after.toString(),threshold.toString(),after.toString()))
                .use{r->buildList{while(r.moveToNext())add(r.getInt(0))}}
            for(image in rows.take(24)){
                if(!live())return LibraryDuplicateSlice(keepGoing())
                val queued=db.rawQuery("SELECT sequence FROM core_auto_rating_pending WHERE image_id=?",arrayOf(image.toString()))
                    .use{r->if(r.moveToFirst())r.getLong(0)else null}
                if(queued==null&&!attempt(image))db.execSQL("""INSERT INTO core_auto_rating_pending(image_id,retry_after) VALUES(?,?)
                    ON CONFLICT(image_id) DO NOTHING""",arrayOf(image,System.currentTimeMillis()+30L*60_000L))
                after=image
                save(after)
            }
            if(rows.size<25){after=-1;save(after)}
            else return LibraryDuplicateSlice(true)
        }
        val due=db.rawQuery("SELECT MIN(retry_after) FROM core_auto_rating_pending",null).use{r->
            if(r.moveToFirst()&&!r.isNull(0))r.getLong(0)else null}
        val now=System.currentTimeMillis()
        return LibraryDuplicateSlice(after>=0&&!live()||basis!=currentBasis||due!=null&&due<=now,due?.takeIf{it>now}?:0)
    }

    /** Reuse the same verified cloud deletion as Junk Review without marking
     * a low personal rating as Junk, altering identity or training a classifier. */
    internal fun requestLowRatingDeletion(activity:android.app.Activity,item:Map<String,Any>,changed:()->Unit):Boolean{
        val review=preferenceReview()
        val image=runCatching{review.checkedDeletionImageId(item)}.getOrNull()?:return false
        val source=nexusRatingSource(image)?:return false
        if(source.account.isNullOrBlank()||source.path.isNullOrBlank()||source.remoteId==null||
            source.modified==null||source.bytes==null||source.checksum.isNullOrBlank())return false
        if(runCatching{review.checkedDeletionImageId(item)}.getOrNull()!=image)return false
        val delete=nativeJunkDelete?:return false
        delete(activity,source,{
            synchronized(ratingEditLock){
                runCatching{review.checkedDeletionImageId(item)==image&&nexusRatingSource(image)==source}.getOrDefault(false)
            }
        },{_,_-> /* The existing cloud journal owns receipt reconciliation. */ },changed)
        return true
    }

    internal fun reviewRatingPreview(item:Map<String,Any>):String? =
        preferenceReview().checkedPreview(repository,item)

    internal fun openRatingReview(item:Map<String,Any>):Map<String,Any> =
        preferenceReview().checkedImage(repository,item)

    internal fun keepLowRatedArtwork(item:Map<String,Any>):Boolean = synchronized(ratingEditLock) {
        preferenceReview().decide(item)
    }

    private val ratingEditLock = Any()

    private data class PreferenceEdit(val score:Int,val sourceReplaced:Boolean,val selected:NexusRatingSource?)

    private fun refreshArtworkPreference(imageId:Int,edit:PreferenceEdit?=null,expected:NexusRatingSource?=null,
                                         stillCurrent:()->Boolean={true}) = synchronized(ratingEditLock){
        try {
            // The committed manual score is independent of preference
            // learning. Keep the profile, fingerprint, tags and current
            // original in one readback epoch while updating the tiny model.
            database.writableDatabase.transaction(exclusive=false){
                if(rawQuery("SELECT 1 FROM fusion_image_profiles WHERE image_id=? AND (replace(metadata_json,' ','') LIKE '%\"precision_overall_set\":true%' OR metadata_json LIKE '%precision_overall_updated_at_ms%' OR metadata_json LIKE '%rating_dimensions_updated_at_ms%')",arrayOf(imageId.toString())).use{it.moveToFirst()}) CorePreferenceEvidence.dirty(this,imageId)
                val original=readNexusRatingSource(this,imageId)
                val revision=ReviewProcessing.revision(imageId,original)
                val personal=personalLearner(appContext)
                if(edit?.score==PersonalRating.UNRATED)personal.revise(imageId,PersonalRating.UNRATED,null,emptyList(),reusePriorVisual=false)
                else if(original!=null&&revision!=null&&stillCurrent()&&!Thread.currentThread().isInterrupted&&
                    (expected==null||expected==original)&&(edit==null||edit.selected==original)){
                    val sample=personalInput(this,imageId,original.uri)
                    if(sample?.manual!=null&&(edit==null||sample.manual==edit.score)&&sample.source==original&&
                        (sample.tags.isNotEmpty()||ArtworkVisualPreferenceModel.valid(sample.pixels))&&
                        personalInput(this,imageId,original.uri)==sample){
                        personal.revise(imageId,sample.manual,0,sample.tags,sample.pixels,
                            reusePriorVisual=false,sourceRevision=revision)
                    }else if(edit!=null)personal.retractSupersededEdit(imageId,edit.score,edit.sourceReplaced,revision)
                }else if(edit!=null)personal.retractSupersededEdit(imageId,edit.score,edit.sourceReplaced,revision)
                val selection=ownerArtworkAnalysisSelection(includeHeldPass=false)
                if(selection is CoreOwnerArtworkAnalysis.Selection.Selected){
                    val native=nativeRatingLearner(appContext,selection)
                    if(edit?.score==PersonalRating.UNRATED){native.revise(imageId,PersonalRating.UNRATED,null,emptyList(),reusePriorVisual=false);return@transaction}
                    if(!stillCurrent()||Thread.currentThread().isInterrupted||revision==null||original==null||
                        (expected!=null&&expected!=original)||(edit!=null&&edit.selected!=original)){
                        if(edit!=null)native.retractSupersededEdit(imageId,edit.score,edit.sourceReplaced,revision)
                        return@transaction
                    }
                    val observed=retainedOwnerArtworkRating(this,imageId,original.uri)
                    val base=observed.project().score
                    val manual=rawQuery("""SELECT rating,metadata_json FROM fusion_image_profiles
                        WHERE image_id=? AND source_uri=?""",arrayOf(imageId.toString(),original.uri)).use{row->
                        if(row.moveToFirst())ArtworkAutomaticEvidence.currentOwnerScore(JSONObject(row.getString(1).orEmpty().ifBlank{"{}"}),row.getInt(0))else null
                    }
                    val tags=resolutionStore.preferenceTagIds(imageId)
                    if(base!=null&&manual!=null&&(edit==null||edit.score==manual)&&observed.choice==selection&&
                        retainedOwnerArtworkRating(this,imageId,original.uri)==observed&&readNexusRatingSource(this,imageId)==original&&
                        stillCurrent()){
                        native.revise(imageId,manual,0,tags,emptyList(),reusePriorVisual=false,sourceRevision=revision)
                    }else if(edit!=null)native.retractSupersededEdit(imageId,edit.score,edit.sourceReplaced,revision)
                    return@transaction
                }
            }
            val personalRevision=personalLearner(appContext).revision()
            if(appContext.getSharedPreferences("asterion_personal_topics_signed_v1",Context.MODE_PRIVATE)
                    .getLong("revision",-1L)!=personalRevision)nexusLearnedRecommendationPreferences()
        } catch(failure:Exception) {
            // The original, manual score and new automation receipt are
            // already retained even if this optional model update is deferred.
            Log.w("AsterionFusionLearning","Personal artwork evidence could not be updated",failure)
        }
    }

    /** 0 is neutral, negative values are real ratings; only -101 clears the override. */
    fun setArtworkRating(imageId: Int, score: Int): Boolean =
        setArtworkRatingChecked(imageId,score,sourceCheck=null)

    fun selectedRatingSource(imageId:Int,uri:String,bytes:Long?,modified:Long?):NexusRatingSource =
        checkNotNull(nexusRatingSource(imageId)?.takeIf {
            it.uri==uri && (bytes==null||it.bytes==bytes) && (modified==null||it.modified==modified)
        }){"Rating source changed. Reopen the original."}

    fun setSelectedArtworkRating(imageId:Int,score:Int,expected:NexusRatingSource):Boolean =
        setArtworkRatingChecked(imageId,score){nexusRatingSource(imageId)==expected}

    /** Check the bound provider identity again inside the same SQLite write
     * transaction as the rating, so concurrent catalogue reconciliation
     * cannot attach an owner's score to a replaced or disconnected original. */
    fun setNexusBoundArtworkRating(imageId:Int,score:Int,uri:String,account:String,
        path:String,objectId:Long,bytes:Long,checksum:String):Boolean =
        setArtworkRatingChecked(imageId,score) {
            nexusArtworkCatalogStore().matchesVerifiedBoundOriginal(imageId,uri,account,path,objectId,bytes,checksum)
        }

    fun setNexusFingerprintArtworkRating(imageId:Int,score:Int,uri:String,sha256:String):Boolean =
        setArtworkRatingChecked(imageId,score) { nexusArtworkFingerprintMatches(imageId,uri,sha256) }

    /** Automatic migration may populate an empty preference, never override a
     * concurrently saved or explicitly cleared Core rating. */
    fun adoptNexusRatingIfUnset(imageId:Int,score:Int,observedAt:Long?=null,sourceCheck:()->Boolean):Boolean =
        setArtworkRatingChecked(imageId,score,observedAt) {
            val json=database.readableDatabase.rawQuery(
                "SELECT metadata_json FROM fusion_image_profiles WHERE image_id=?",
                arrayOf(imageId.toString())).use{row->
                if(!row.moveToFirst())null else JSONObject(row.getString(0).orEmpty().ifBlank{"{}"})
            }
            // Only a current signed decision (including explicit clear)
            // can prevent adoption. Historical unsigned imports are inert;
            // do not let an old clock hide a later exact Library rating.
            json!=null&&(!ArtworkAutomaticEvidence.hasCurrentOwnerScale(json)||
                !json.optBoolean("precision_overall_set",false)&&!json.has("precision_overall_updated_at_ms"))&&sourceCheck()
        }

    private fun setArtworkRatingChecked(imageId: Int, score: Int, observedAt:Long?=null, sourceCheck:(()->Boolean)?): Boolean {
        ensureInitialized()
        if (imageId <= 0 || !ArtworkPrecisionRatingPolicy.validManual(score) ||
            !ensureArtworkRatingProfile(imageId)) return false
        return synchronized(ratingEditLock) {
            val db = database.writableDatabase
            val previous = db.rawQuery(
                "SELECT metadata_json FROM fusion_image_profiles WHERE image_id=?",
                arrayOf(imageId.toString()),
            ).use { if (it.moveToFirst()) it.getString(0).orEmpty() else null }
                ?: return@synchronized false
            val json = runCatching { JSONObject(previous.ifBlank{"{}"}) }
                .getOrNull() ?: return@synchronized false
            val previousSource = json.optBoolean(ArtworkAutomaticEvidence.REAPPROVAL,false)
            json.remove(ArtworkAutomaticEvidence.REAPPROVAL)
            json.put("precision_overall_set", PersonalRating.isScore(score))
            json.put("precision_overall_scale",PersonalRating.SCHEMA)
            json.put("precision_overall_updated_at_ms", observedAt?:System.currentTimeMillis())
            if (PersonalRating.isScore(score)) json.put("precision_overall_score", score)
            else json.remove("precision_overall_score")
            val editedOriginal=try{readNexusRatingSource(db,imageId)}catch(_:Exception){null}
            db.beginTransaction()
            val ok = try {
                if(sourceCheck!=null&&!sourceCheck())return@synchronized false
                // A recognition/profile refresh can commit between the initial
                // snapshot and this transaction. Don't erase its metadata.
                if(!db.rawQuery("SELECT 1 FROM fusion_image_profiles WHERE image_id=? AND COALESCE(metadata_json,'')=?",
                    arrayOf(imageId.toString(),previous)).use{it.moveToFirst()})return@synchronized false
                val a = db.update("images", ContentValues().apply {
                    put("rating", score)
                }, "image_id=?", arrayOf(imageId.toString())) == 1
                val b = db.update("fusion_image_profiles", ContentValues().apply {
                    put("rating", score)
                    put("metadata_json", json.toString())
                    put("updated_at_ms", System.currentTimeMillis())
                }, "image_id=?", arrayOf(imageId.toString())) == 1
                if (a && b) {
                    CorePreferenceEvidence.capture(db,imageId,readNexusRatingSource(db,imageId)?.sha256,score,
                        json.getLong("precision_overall_updated_at_ms"))
                    db.setTransactionSuccessful()
                }
                a && b
            } finally { db.endTransaction() }
            if(ok){
                refreshArtworkPreference(imageId,edit=PreferenceEdit(score,previousSource,editedOriginal))
                runCatching{CorePreferenceEvidence.port?.nudge()}
            }
            ok
        }
    }

    /** Never write a computed preview or dimension over a concurrent profile
     * refresh. Check the original and perform the compare-and-set together. */
    private fun updateRatingMetadata(imageId:Int,expected:NexusRatingSource,previous:String,
                                     json:JSONObject,ownerEdit:Boolean,dimension:String?=null,dimensionScore:Int?=null):Boolean {
        val db=database.writableDatabase
        db.beginTransaction()
        try {
            if(nexusRatingSource(imageId)!=expected)return false
            val ok=db.update("fusion_image_profiles",ContentValues().apply {
                put("metadata_json",json.toString())
                if(ownerEdit)put("updated_at_ms",System.currentTimeMillis())
            }, "image_id=? AND COALESCE(metadata_json,'')=?",arrayOf(imageId.toString(),previous))==1
            if(ok){
                if(dimension!=null&&dimensionScore!=null)CorePreferenceEvidence.capture(db,imageId,expected.sha256,dimensionScore,
                    json.getLong("rating_dimensions_updated_at_ms"),dimension)
                db.setTransactionSuccessful()
            }
            return ok
        } finally { db.endTransaction() }
    }

    /** Artstyle and other optional quality dimensions; independent of overall. */
    fun setArtworkRatingDimension(imageId: Int, dimension: String, score: Int,
                                  expected:NexusRatingSource): Boolean {
        ensureInitialized()
        val key = dimension.trim().lowercase(java.util.Locale.ROOT)
        if (imageId <= 0 || !ArtworkPrecisionRatingPolicy.validDimension(key) ||
            !ArtworkPrecisionRatingPolicy.validQualityDimension(score) ||
            !ensureArtworkRatingProfile(imageId)) return false
        return synchronized(ratingEditLock) {
            val db = database.writableDatabase
            val previous = db.rawQuery(
                "SELECT metadata_json FROM fusion_image_profiles WHERE image_id=?",
                arrayOf(imageId.toString()),
            ).use { if (it.moveToFirst()) it.getString(0).orEmpty() else null }
                ?: return@synchronized false
            val json = runCatching { JSONObject(previous.ifBlank{"{}"}) }
                .getOrNull() ?: return@synchronized false
            val dimensions = if(json.has("rating_dimensions_v2"))
                json.optJSONObject("rating_dimensions_v2") ?: return@synchronized false else JSONObject()
            if (score < 0) dimensions.remove(key) else dimensions.put(key, score)
            json.put("rating_dimensions_v2", dimensions)
            json.put("rating_dimensions_updated_at_ms", System.currentTimeMillis())
            val observations=json.optJSONObject("preference_dimension_observations_v1")?:JSONObject()
            observations.put(key,JSONObject().put("score",score)
                .put("observedAt",json.getLong("rating_dimensions_updated_at_ms"))
                .put("uri",expected.uri).put("bytes",expected.bytes?:JSONObject.NULL)
                .put("modified",expected.modified?:JSONObject.NULL).put("sha",expected.sha256?:JSONObject.NULL))
            json.put("preference_dimension_observations_v1",observations)
            updateRatingMetadata(imageId,expected,previous,json,true,key,score).also{if(it)runCatching{CorePreferenceEvidence.port?.nudge()}}
        }
    }

    fun setImageTags(imageId: Int, tags: List<String>): Boolean {
        ensureInitialized()
        Log.d(RUNTIME_TRACE_TAG, "Runtime receives tags: imageId=$imageId nextTags=${tags.joinToString("|")}")
        val ok = repository.setTags(imageId, tags)
        Log.d(RUNTIME_TRACE_TAG, "Runtime entry after repository call (tags): imageId=$imageId ok=$ok")
        Log.d(RUNTIME_TRACE_TAG, "Runtime tags update result: imageId=$imageId ok=$ok")
        return ok
    }

    fun scanStatistics(limit: Int = 20): List<Map<String, Any>> {
        ensureInitialized()
        return repository.scanStatistics(limit)
    }

    fun rebuildSearchIndex(): Boolean {
        ensureInitialized()
        repository.rebuildSearchIndex()
        return true
    }

    fun optimizeDatabase(): Boolean {
        ensureInitialized()
        repository.optimizeDatabase()
        return true
    }

    /** Bounded permanent gallery preview generation, independent of opening a tile. */
    fun pendingArtworkPreviews(afterOrder: Long, afterImageId: Int, limit: Int = 24):
        List<LocalRepository.PendingArtworkPreview> {
        ensureInitialized()
        return repository.pendingArtworkPreviewBatch(afterOrder, afterImageId, limit)
    }

    fun markArtworkPreviewFailure(uri: String, code: String) {
        ensureInitialized()
        repository.markArtworkPreviewFailure(uri, code)
    }

    fun pendingArtworkPreviewCount(): Int {
        ensureInitialized()
        return repository.outstandingArtworkPreviewCount()
    }

    fun pruneObsoleteArtworkPreviewFiles(): Int {
        ensureInitialized()
        return repository.pruneOrphanArtworkPreviews(
            File(appContext.filesDir, "artwork_thumbnails"))
    }

    /**
     * Prefer the provider's small preview. Never fetch an entire cloud
     * original merely to populate an off-screen thumbnail. On local SAF,
     * sample-decode small images when no provider preview is implemented.
     */
    fun generateIndexedArtworkPreview(uri: String, reportedSize: Long?): String {
        ensureInitialized()
        if (uri.isBlank()) return "invalid_uri"
        if (repository.durableThumbnailUri(uri) != null) return "cached"
        if (!PersistentArtworkThumbnails.hasCapacity(appContext.filesDir)) return "storage_pressure"
        val expectedVersion = repository.thumbnailSourceVersion(uri)
        val parsed = Uri.parse(uri)
        if (parsed.scheme != "content") return "unsupported_scheme"
        if (!thumbnailProviderSlots.tryAcquire(3L, TimeUnit.SECONDS)) return "provider_busy"
        try {
            if (repository.durableThumbnailUri(uri) != null) return "cached"
            val timeoutSignal = android.os.CancellationSignal()
            val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
            val cancelCall = Runnable { timeoutSignal.cancel() }
            mainHandler.postDelayed(cancelCall, 8_000L)
            val providerBitmap = try {
                appContext.contentResolver.loadThumbnail(
                    parsed, repository.thumbnailPreferredSize(uri).let { (width, height) ->
                            android.util.Size(width, height)
                        }, timeoutSignal,
                )
            } catch (_: Exception) {
                null
            } finally {
                mainHandler.removeCallbacks(cancelCall)
                timeoutSignal.cancel()
            }

            // A remote SAF provider can reopen a multi-GB source for every
            // decode request; limit this fallback strictly to local providers
            // and reasonably sized source documents.
            val localAuthorities = setOf(
                "com.android.externalstorage.documents",
                "com.android.providers.downloads.documents",
                "com.android.providers.media.documents",
                "media",
            )
            val isRemote = TeraBoxUris.isTeraBox(uri) ||
                parsed.authority.orEmpty() !in localAuthorities
            // Providers that silently return 144px for a 720p request
            // need a source-stream decode, never silent quality degradation.
            val providerIsHd = providerBitmap != null &&
                minOf(providerBitmap.width, providerBitmap.height) >= 720
            val bitmap=if(providerIsHd)providerBitmap else if(!isRemote &&
                reportedSize!=null && reportedSize in 1L..(48L*1024L*1024L)){
                // Warmup may sample an already-local file. It must not
                // transfer remote originals in order to populate offscreen tiles.
                try{
                    val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                    storageProvider.openInputStream(uri)?.use{BitmapFactory.decodeStream(it,null,bounds)}
                    val sample=DurablePreviewSizing.decodingSampleSize(bounds.outWidth,bounds.outHeight)
                    if(sample==null)null else storageProvider.openInputStream(uri)?.use{
                        BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply{
                            inSampleSize=sample
                            inPreferredConfig=android.graphics.Bitmap.Config.ARGB_8888
                        })
                    }
                }catch(_:Exception){null}
            }else null
            if (providerBitmap !== bitmap && providerBitmap != null && !providerBitmap.isRecycled)
                providerBitmap.recycle()
            if (bitmap == null) return if (isRemote) "remote_provider_thumbnail_unavailable"
                else "source_thumbnail_unavailable"
            try {
                val drawable = android.graphics.drawable.BitmapDrawable(appContext.resources, bitmap)
                return if (PersistentArtworkThumbnails(appContext, repository).store(uri, drawable, expectedVersion))
                    "stored" else if (!PersistentArtworkThumbnails.hasCapacity(appContext.filesDir))
                    "storage_pressure" else "write_failed"
            } finally {
                bitmap.recycle()
            }
        } finally {
            thumbnailProviderSlots.release()
        }
    }

    fun scheduleArtworkPreviewWarmup(afterScan: Boolean = false) {
        ensureInitialized()
        // Schedule recovery even when the device is temporarily low on
        // storage. WorkManager waits for its existing storage constraint.
        val constraints = androidx.work.Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .build()
        val manager = WorkManager.getInstance(appContext)
        manager.enqueueUniquePeriodicWork(
            com.ailm.android.workers.ArtworkPreviewRecoveryWorker.UNIQUE_WORK_NAME,
            androidx.work.ExistingPeriodicWorkPolicy.KEEP,
            androidx.work.PeriodicWorkRequestBuilder<
                com.ailm.android.workers.ArtworkPreviewRecoveryWorker
            >(6L, TimeUnit.HOURS).setConstraints(constraints).build(),
        )
        if (repository.outstandingArtworkPreviewCount() <= 0) return
        manager.enqueueUniqueWork(
            com.ailm.android.workers.ArtworkThumbnailWarmupWorker.UNIQUE_WORK_NAME,
            if (afterScan) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<com.ailm.android.workers.ArtworkThumbnailWarmupWorker>()
                .setConstraints(constraints)
                .build(),
        )
    }

    fun resolveArtworkThumbnail(uri: String): String {
        ensureInitialized()
        if (uri.isBlank() || uri.startsWith(appContext.filesDir.absolutePath)) return uri
        return repository.durableThumbnailUri(uri) ?: uri
    }

    /**
     * Fast-path for cloud and Android SAF gallery tiles. DocumentsProviders
     * may expose a small thumbnail without transferring the original image.
     * Fall back unchanged if the provider does not implement thumbnails.
     * Three concurrent provider requests cap Binder/network pressure.
     */
    suspend fun resolveOrFetchArtworkThumbnail(uri: String): String {
        ensureInitialized()
        val existing = resolveArtworkThumbnail(uri)
        if (existing != uri || uri.isBlank()) return existing
        val parsed = Uri.parse(uri)
        if (parsed.scheme != "content" || android.os.Build.VERSION.SDK_INT < 29) return uri

        // Own the Binder request outside the tile's lifetime. A remote
        // DocumentsProvider can hang for many seconds; show a normal Coil
        // fallback after 900ms while a successful thumbnail keeps warming
        // the persistent app-owned preview cache in the background.
        val providerThumbnail = runtimeScope.async(Dispatchers.IO) {
            if (!thumbnailProviderSlots.tryAcquire()) return@async uri
            try {
                val secondCheck = resolveArtworkThumbnail(uri)
                if (secondCheck != uri) return@async secondCheck
                if (!PersistentArtworkThumbnails.hasCapacity(appContext.filesDir)) return@async uri
                val expectedVersion = repository.thumbnailSourceVersion(uri)
                val bitmap = runCatching {
                    appContext.contentResolver.loadThumbnail(
                        parsed, repository.thumbnailPreferredSize(uri).let { (width, height) ->
                            android.util.Size(width, height)
                        }, null,
                    )
                }.getOrNull() ?: return@async uri
                try {
                    val drawable = android.graphics.drawable.BitmapDrawable(appContext.resources, bitmap)
                    val saved = PersistentArtworkThumbnails(appContext, repository).store(uri, drawable, expectedVersion)
                    if (saved) resolveArtworkThumbnail(uri) else uri
                } finally {
                    bitmap.recycle()
                }
            } finally {
                thumbnailProviderSlots.release()
            }
        }
        return withTimeoutOrNull(900L) { providerThumbnail.await() } ?: uri
    }

    fun persistArtworkThumbnail(uri: String, drawable: android.graphics.drawable.Drawable): Boolean {
        ensureInitialized()
        if (uri.isBlank() || uri.startsWith(appContext.filesDir.absolutePath)) return false
        return PersistentArtworkThumbnails(appContext, repository).store(uri, drawable)
    }

    fun enqueueArtworkThumbnail(uri: String, drawable: android.graphics.drawable.Drawable) {
        ensureInitialized()
        if (uri.isBlank() || uri.startsWith(appContext.filesDir.absolutePath)) return
        if (!thumbnailWritesInFlight.add(uri)) return
        val expectedVersion = repository.thumbnailSourceVersion(uri)
        // Do not tie a successful preview's durable write to the lifecycle of
        // its LazyGrid tile: scrolling must not cancel thumbnail retention.
        runtimeScope.launch(Dispatchers.IO) {
            try {
                PersistentArtworkThumbnails(appContext, repository).store(uri, drawable, expectedVersion)
            } finally {
                thumbnailWritesInFlight.remove(uri)
            }
        }
    }

    fun artworkThumbnailStatistics(): Map<String, Any> {
        ensureInitialized()
        return repository.thumbnailStatistics()
    }

    fun thumbnailCacheUsageBytes():Long{ensureInitialized();return repository.thumbnailCacheUsageBytes()}
    fun manageThumbnailCache(maxBytes: Long = 8L * 1024L * 1024L * 1024L): Map<String, Any> {
        ensureInitialized()
        val cacheDir = File(appContext.filesDir, "artwork_thumbnails")
        cacheDir.mkdirs()
        return repository.pruneThumbnailCache(maxBytes, cacheDir)
    }

    fun updateSetting(key: String, value: String): Boolean {
        ensureInitialized()
        if (key.isBlank()) {
            return false
        }
        repository.setSetting(key.trim(), value)
        return true
    }

    fun getSetting(key: String, defaultValue: String = ""): String {
        ensureInitialized()
        return repository.getSetting(key.trim(), defaultValue)
    }

    fun exportFusionDatabase(format: String = "json", pretty: Boolean = true): String {
        ensureInitialized()
        val parsedFormat = parseFusionImportFormat(format)
        return repository.exportFusionDatabase(parsedFormat, pretty = pretty)
    }

    fun importKnowledgePackIntoFusion(payload: String, replaceExisting: Boolean = false): Map<String, Any> {
        ensureInitialized()
        val model = knowledgeRepository.buildCanonicalModel(payload)
        val canonicalPayload = knowledgeRepository.toJson(model)
        val rows = knowledgeRepository.buildFusionRows(model)
        val persisted = repository.persistFusionRows(rows, replaceExisting)
        if (persisted["ok"] != false) {
            fusionKnowledge.refreshCharacterAliasIndex()
            fusionTaxonomy.invalidateCache()
        }
        val result: MutableMap<String, Any> = linkedMapOf()
        result.putAll(persisted)
        result["canonical_payload"] = canonicalPayload.toString()
        result["canonical_signature"] = model.canonicalSignature
        result["row_count"] = rows.size
        return result.toMap()
    }

    fun rebuildFusionFromInstalledKnowledgePacks(): Map<String, Any> {
        ensureInitialized()
        val directory = knowledgePackDirectory()
        val stored = directory.listFiles().orEmpty()
            .filter { it.isFile && it.extension.equals("json", ignoreCase = true) &&
                !it.name.startsWith(".") }
        val referenceFiles = stored.filter { file ->
            runCatching {
                ReferenceKnowledgeParser.looksLikeReferenceDocument(
                    file.name, file.readText(Charsets.UTF_8))
            }.getOrDefault(false)
        }
        val discovery = knowledgeRepository.discoverInstalledPacks(directory)
        val validArtifacts = discovery.artifacts.filter { it.validation?.ok == true }
        if (validArtifacts.isEmpty() && referenceFiles.isEmpty()) {
            return mapOf("ok" to false,
                "message" to "No valid Knowledge source was found; existing Fusion retained.",
                "sources_on_disk" to stored.size)
        }
        // Neither a rebuild nor a new source is permission to delete the
        // original Fusion records, manual corrections or image assignments.
        FusionMigrationBackup(appContext, database).ensureBeforeReferenceReconcile()
        val restored = restoreInstalledReferenceKnowledge()
        val referenceAudit = FusionReferenceMigration(database, knowledgeDatabase).reconcile()
        check(referenceAudit["ok"] == true) {
            "Reference JSON migration incomplete: " +
                "tags=${referenceAudit["missing_tags"]}, " +
                "characters=${referenceAudit["missing_characters"]}"
        }
        val plan = knowledgeRepository.buildRebuildPlan(validArtifacts)
        val persisted = if (validArtifacts.isNotEmpty()) {
            val model = knowledgeRepository.buildCanonicalModelFromArtifacts(validArtifacts)
            importKnowledgePackIntoFusion(
                knowledgeRepository.toJson(model).toString(), replaceExisting = false)
        } else mapOf<String, Any>("ok" to true, "row_count" to 0)
        check(persisted["ok"] != false) { "Generic Knowledge source merge failed" }
        fusionKnowledge.refreshCharacterAliasIndex()
        fusionTaxonomy.invalidateCache()
        val invalidGeneric = discovery.artifacts.size - validArtifacts.size
        lastKnowledgeRebuildSignature = plan.rebuildSignature
        lastKnowledgeRebuildAtMs = System.currentTimeMillis()
        return mapOf(
            "ok" to (invalidGeneric == 0),
            "message" to if (invalidGeneric == 0)
                "All readable Knowledge sources reconciled additively."
            else "Some generic sources require review; existing Fusion retained.",
            "pack_count" to (validArtifacts.size + referenceFiles.size),
            "sources_on_disk" to stored.size,
            "reference_documents" to referenceFiles.size,
            "generic_knowledge_packs" to validArtifacts.size,
            "invalid_generic_packs" to invalidGeneric,
            "source_manifest_entries" to knowledgeDatabase.importedDocumentHashes().size,
            "sources_restored" to (restored["sources_restored"] ?: 0),
            "canonical_id_audit" to referenceAudit,
            "row_count" to (persisted["rows_imported"] ?: persisted["row_count"] ?: 0),
            "rebuild_signature" to (lastKnowledgeRebuildSignature ?: ""),
            "rebuild_plan" to mapOf(
                "artifact_count" to (validArtifacts.size + referenceFiles.size),
                "pack_ids" to plan.packIds,
            ),
            "persisted" to persisted,
        )
    }

    fun fusionManagementStatus(): Map<String, Any> {
        ensureInitialized()
        return repository.fusionManagementStatus()
    }

    fun rebuildFusionOptimizations(): Map<String, Any> {
        ensureInitialized()
        return repository.rebuildFusionOptimizations()
    }

    /**
     * Consistent on-device SQLite snapshot of the actual Fusion database.
     * JSON is no longer the user-facing export. VACUUM INTO reads a coherent
     * snapshot even when the source journal uses WAL; it never copies a live
     * SQLite file without its accompanying journal.
     */
    fun exportFusionDatabaseFile(): Map<String, Any> {
        ensureInitialized()
        val now = System.currentTimeMillis()
        val directory = File(appContext.filesDir, "exports/fusion")
        require(directory.isDirectory || directory.mkdirs()) { "Cannot create backup directory." }
        val output = File.createTempFile("snapshot-", ".pending", directory)
        try {
            val source = database.writableDatabase
            source.execSQL("VACUUM INTO ?", arrayOf(output.absolutePath))
            require(output.isFile && output.length() > 0L) {
                "Fusion backup is empty; nothing was exported."
            }
            val summary = linkedMapOf<String, Int>()
            val familyCounts = linkedMapOf<String, Int>()
            val readback = SQLiteDatabase.openDatabase(
                output.absolutePath, null, SQLiteDatabase.OPEN_READONLY,
            )
            try {
                val integrity = readback.rawQuery("PRAGMA integrity_check", emptyArray()).use {
                    if (it.moveToFirst()) it.getString(0).orEmpty() else ""
                }
                require(integrity.equals("ok", ignoreCase = true)) {
                    "Exported SQLite database failed integrity verification: " + integrity
                }
                val brokenReference = readback.rawQuery("PRAGMA foreign_key_check", emptyArray())
                    .use { it.moveToFirst() }
                require(!brokenReference) {
                    "Exported SQLite database has invalid foreign-key references."
                }

                // Enumerate actual Fusion tables in this verified snapshot instead
                // of claiming completeness after checking only four hardcoded tables.
                val tableNames = mutableListOf<String>()
                readback.rawQuery(
                    "SELECT name FROM sqlite_master WHERE type='table' " +
                        "AND name GLOB 'fusion_*' ORDER BY name",
                    emptyArray(),
                ).use { tables ->
                    while (tables.moveToNext()) tableNames += tables.getString(0).orEmpty()
                }
                require("fusion_tags" in tableNames && "fusion_characters" in tableNames) {
                    "Exported SQLite file is missing canonical Fusion tables."
                }
                for (table in (tableNames + "images").distinct()) {
                    // Identifiers come exclusively from sqlite_master in the exported
                    // database (or the static legacy images table), never user input.
                    val identifier = table.replace("\"", "\"\"")
                    val count = readback.rawQuery(
                        "SELECT COUNT(*) FROM \"" + identifier + "\"", emptyArray(),
                    ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
                    summary[table] = count
                }
                readback.rawQuery(
                    "SELECT substr(tag_id,1,2), COUNT(*) FROM fusion_tags " +
                        "GROUP BY substr(tag_id,1,2) ORDER BY 1",
                    emptyArray(),
                ).use { families ->
                    while (families.moveToNext()) {
                        familyCounts[families.getString(0).orEmpty()] = families.getInt(1)
                    }
                }
            } finally {
                readback.close()
            }
            val digest = MessageDigest.getInstance("SHA-256")
            output.inputStream().buffered().use { stream ->
                val buffer = ByteArray(131072)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    if (read > 0) digest.update(buffer, 0, read)
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            val published = File(directory, "asterion-fusion-$now-${output.nameWithoutExtension}.sqlite")
            check(output.renameTo(published)) { "Could not publish verified Fusion backup." }
            return mapOf(
                "ok" to true,
                "action" to "fusion_verified_sqlite_backup",
                "format" to "sqlite",
                "path" to published.absolutePath,
                "size_bytes" to published.length(),
                "sha256" to sha,
                "table_counts" to summary,
                "family_counts" to familyCounts,
                "validated_table_count" to summary.size,
                "foreign_key_check" to "ok",
                "integrity" to "ok",
                "exported_at_ms" to now,
            )
        } finally {
            output.delete()
        }
    }

    fun importFusionDatabase(
        payload: String,
        format: String = "json",
        replaceExisting: Boolean = false,
    ): Map<String, Any> {
        ensureInitialized()
        val parsedFormat = parseFusionImportFormat(format)
        val result = repository.importFusionDatabase(
            payload = payload,
            format = parsedFormat,
            replaceExisting = replaceExisting,
        )
        return result.toMap()
    }

    fun previewImport(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val request = payload.toExternalImportRequest()
        val preview = repository.previewImport(request)
        return mapOf(
            "ok" to true,
            "preview" to preview.toMap(),
        )
    }

    fun importDatabase(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val request = payload.toExternalImportRequest()
        val result = repository.importDatabase(request)
        return result.toMap()
    }

    fun cancelImport(importId: String): Boolean {
        ensureInitialized()
        return repository.cancelImport(importId.trim())
    }

    fun rollbackImport(importId: String? = null): Map<String, Any> {
        ensureInitialized()
        val result = repository.rollbackImport(importId?.trim()?.ifBlank { null })
        return result.toMap()
    }

    fun validateImport(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val request = payload.toExternalImportRequest()
        val report = repository.validateImport(request)
        return mapOf(
            "ok" to report.valid,
            "import_id" to request.importId,
            "validation" to report.toMap(),
        )
    }

    fun validateFusionDatabase(): Map<String, Any> {
        ensureInitialized()
        return repository.validateFusionDatabase(persistRun = true).toMap()
    }

    fun previewFileOperations(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        return buildFileOperationPreview(payload, includeConflictAnalysis = true)
    }

    fun executeFileOperations(payload: Map<String, Any>): Map<String, Any> {
        ensureInitialized()
        val planBuild = buildFileOperationPlans(payload)
        if (!planBuild.ok) {
            return mapOf("ok" to false, "message" to planBuild.message)
        }

        val plans = planBuild.plans
        val results = mutableListOf<Map<String, Any>>()
        val undo = mutableListOf<FileOperationPlan>()
        val touchedFolders = mutableSetOf<String>()
        val recordsById = repository.getImageRecordsByIds(
            plans.mapNotNull { it.imageId }.distinct(),
        ).associateBy { it.imageId }
        val total = plans.size.coerceAtLeast(1)
        var executed = 0

        for (plan in plans) {
            val result = executePlan(plan, recordsById)
            executed += 1
            results += result + mapOf("progress" to (executed.toDouble() / total.toDouble()))

            if (result["ok"] == true) {
                touchedFolders += plan.sourceFolderUri
                touchedFolders += plan.targetFolderUri
                inversePlan(plan, result)?.let { undo += it }
            }
        }

        lastUndoOperations = undo

        val failed = results.count { it["ok"] != true }
        val succeeded = results.size - failed
        val overallOk = failed == 0
        val firstError = results.firstOrNull { it["ok"] != true }?.get("message")?.toString().orEmpty()

        return mapOf(
            "ok" to overallOk,
            "message" to if (overallOk) {
                "Executed $succeeded operation(s)."
            } else {
                firstError.ifBlank { "One or more file operations failed." }
            },
            "results" to results,
            "executed" to executed,
            "total" to plans.size,
            "succeeded" to succeeded,
            "failed" to failed,
            "undo_available" to undo.isNotEmpty(),
            "touched_folders" to touchedFolders.filter { it.isNotBlank() },
        )
    }

    fun undoLastFileOperations(): Map<String, Any> {
        ensureInitialized()
        if (lastUndoOperations.isEmpty()) {
            return mapOf("ok" to false, "message" to "No undo operation available.")
        }
        val results = mutableListOf<Map<String, Any>>()
        val plans = lastUndoOperations.asReversed()
        val recordsById = repository.getImageRecordsByIds(
            plans.mapNotNull { it.imageId }.distinct(),
        ).associateBy { it.imageId }
        for (plan in plans) {
            results += executePlan(plan, recordsById)
        }
        lastUndoOperations = emptyList()

        val failed = results.count { it["ok"] != true }
        val succeeded = results.size - failed
        val overallOk = failed == 0
        val firstError = results.firstOrNull { it["ok"] != true }?.get("message")?.toString().orEmpty()

        return mapOf(
            "ok" to overallOk,
            "message" to if (overallOk) {
                "Undo executed ($succeeded operation(s))."
            } else {
                firstError.ifBlank { "Undo failed for one or more operations." }
            },
            "results" to results,
            "executed" to results.size,
            "succeeded" to succeeded,
            "failed" to failed,
        )
    }

    private data class PlanBuildResult(
        val ok: Boolean,
        val message: String = "",
        val plans: List<FileOperationPlan> = emptyList(),
    )

    private fun buildFileOperationPlans(payload: Map<String, Any>): PlanBuildResult {
        val action = payload["action"]?.toString()?.trim()?.lowercase().orEmpty()
        if (action.isBlank()) {
            return PlanBuildResult(ok = false, message = "action is required")
        }

        val imageIds = parseImageIds(payload["image_ids"])
        val records = repository.getImageRecordsByIds(imageIds)
        val recordsById = records.associateBy { it.imageId }
        val missingImageIds = imageIds.filterNot { recordsById.containsKey(it) }
        val targetFolderUri = payload["target_folder_uri"]?.toString()?.trim().orEmpty()
        val sourceFolderUri = payload["source_folder_uri"]?.toString()?.trim().orEmpty()
        val singleName = payload["name"]?.toString()?.trim().orEmpty()
        val pattern = payload["pattern"]?.toString()?.trim().orEmpty()
        val folderName = payload["folder_name"]?.toString()?.trim().orEmpty()
        val conflictMode = payload["conflict_mode"]?.toString()?.trim()?.lowercase().orEmpty().ifBlank { "rename" }

        val plans = mutableListOf<FileOperationPlan>()
        when (action) {
            "rename_image" -> {
                val id = imageIds.firstOrNull() ?: return PlanBuildResult(ok = false, message = "image_id is required")
                val record = recordsById[id] ?: return PlanBuildResult(ok = false, message = "image not found: $id")
                if (singleName.isBlank()) {
                    return PlanBuildResult(ok = false, message = "name is required")
                }
                plans += FileOperationPlan(
                    action = action,
                    imageId = id,
                    sourceUri = record.uri,
                    sourceName = record.filename,
                    sourceFolderUri = record.folderUri,
                    targetFolderUri = record.folderUri,
                    targetName = singleName,
                    conflictMode = conflictMode,
                )
            }
            "batch_rename_images" -> {
                if (imageIds.isEmpty()) {
                    return PlanBuildResult(ok = false, message = "image_ids are required")
                }
                if (pattern.isBlank()) {
                    return PlanBuildResult(ok = false, message = "pattern is required")
                }
                if (missingImageIds.isNotEmpty()) {
                    return PlanBuildResult(ok = false, message = "image not found: ${missingImageIds.joinToString(",")}")
                }
                imageIds.forEachIndexed { index, id ->
                    val record = recordsById[id] ?: return@forEachIndexed
                    plans += FileOperationPlan(
                        action = action,
                        imageId = id,
                        sourceUri = record.uri,
                        sourceName = record.filename,
                        sourceFolderUri = record.folderUri,
                        targetFolderUri = record.folderUri,
                        targetName = pattern.replace("{n}", (index + 1).toString()),
                        conflictMode = conflictMode,
                    )
                }
            }
            "rename_folder" -> {
                if (sourceFolderUri.isBlank() || folderName.isBlank()) {
                    return PlanBuildResult(ok = false, message = "source_folder_uri and folder_name are required")
                }
                plans += FileOperationPlan(
                    action = action,
                    sourceUri = sourceFolderUri,
                    sourceFolderUri = sourceFolderUri,
                    targetName = folderName,
                    canUndo = true,
                )
            }
            "create_folder" -> {
                if (targetFolderUri.isBlank() || folderName.isBlank()) {
                    return PlanBuildResult(ok = false, message = "target_folder_uri and folder_name are required")
                }
                plans += FileOperationPlan(
                    action = action,
                    sourceFolderUri = targetFolderUri,
                    targetFolderUri = targetFolderUri,
                    targetName = folderName,
                    canUndo = true,
                )
            }
            "delete_folder" -> {
                if (sourceFolderUri.isBlank()) {
                    return PlanBuildResult(ok = false, message = "source_folder_uri is required")
                }
                plans += FileOperationPlan(
                    action = action,
                    sourceUri = sourceFolderUri,
                    sourceFolderUri = sourceFolderUri,
                    canUndo = false,
                )
            }
            "delete_images", "batch_delete" -> {
                if (imageIds.isEmpty()) {
                    return PlanBuildResult(ok = false, message = "image_ids are required")
                }
                if (missingImageIds.isNotEmpty()) {
                    return PlanBuildResult(ok = false, message = "image not found: ${missingImageIds.joinToString(",")}")
                }
                imageIds.forEach { id ->
                    val record = recordsById[id] ?: return@forEach
                    plans += FileOperationPlan(
                        action = "delete_images",
                        imageId = id,
                        sourceUri = record.uri,
                        sourceName = record.filename,
                        sourceFolderUri = record.folderUri,
                        canUndo = false,
                    )
                }
            }
            "move_images", "batch_move" -> {
                if (imageIds.isEmpty() || targetFolderUri.isBlank()) {
                    return PlanBuildResult(ok = false, message = "image_ids and target_folder_uri are required")
                }
                if (missingImageIds.isNotEmpty()) {
                    return PlanBuildResult(ok = false, message = "image not found: ${missingImageIds.joinToString(",")}")
                }
                imageIds.forEach { id ->
                    val record = recordsById[id] ?: return@forEach
                    plans += FileOperationPlan(
                        action = "move_images",
                        imageId = id,
                        sourceUri = record.uri,
                        sourceName = record.filename,
                        sourceFolderUri = record.folderUri,
                        targetFolderUri = targetFolderUri,
                        targetName = record.filename,
                        conflictMode = conflictMode,
                    )
                }
            }
            "copy_images", "batch_copy" -> {
                if (imageIds.isEmpty() || targetFolderUri.isBlank()) {
                    return PlanBuildResult(ok = false, message = "image_ids and target_folder_uri are required")
                }
                if (missingImageIds.isNotEmpty()) {
                    return PlanBuildResult(ok = false, message = "image not found: ${missingImageIds.joinToString(",")}")
                }
                imageIds.forEach { id ->
                    val record = recordsById[id] ?: return@forEach
                    plans += FileOperationPlan(
                        action = "copy_images",
                        imageId = id,
                        sourceUri = record.uri,
                        sourceName = record.filename,
                        sourceFolderUri = record.folderUri,
                        targetFolderUri = targetFolderUri,
                        targetName = record.filename,
                        conflictMode = conflictMode,
                    )
                }
            }
            else -> return PlanBuildResult(ok = false, message = "unsupported action: $action")
        }

        if (plans.isEmpty()) {
            return PlanBuildResult(ok = false, message = "No executable file operation plan was generated.")
        }

        return PlanBuildResult(ok = true, plans = plans)
    }

    private fun buildFileOperationPreview(
        payload: Map<String, Any>,
        includeConflictAnalysis: Boolean,
    ): Map<String, Any> {
        val planBuild = buildFileOperationPlans(payload)
        if (!planBuild.ok) {
            return mapOf("ok" to false, "message" to planBuild.message)
        }

        val plans = planBuild.plans
        val previewRows = mutableListOf<Map<String, Any>>()

        val previewConflictResolver = if (includeConflictAnalysis) OperationConflictResolver(storageProvider) else null
        plans.forEachIndexed { index, plan ->
            val targetName = plan.targetName
            val conflict = if (includeConflictAnalysis) {
                val folder = if (plan.targetFolderUri.isBlank()) plan.sourceFolderUri else plan.targetFolderUri
                val resolver = previewConflictResolver ?: return@forEachIndexed
                val hasConflict = resolver.hasConflict(folder, targetName)
                if (!hasConflict && targetName.isNotBlank()) {
                    resolver.reserve(folder, targetName)
                }
                hasConflict
            } else {
                false
            }
            previewRows += mapOf(
                "index" to index,
                "action" to plan.action,
                "image_id" to (plan.imageId ?: 0),
                "source_uri" to plan.sourceUri,
                "target_folder_uri" to plan.targetFolderUri,
                "target_name" to plan.targetName,
                "conflict" to conflict,
                "conflict_mode" to plan.conflictMode,
                "can_undo" to plan.canUndo,
            )
        }

        return mapOf(
            "ok" to true,
            "operations" to previewRows,
            "total" to previewRows.size,
            "_plans" to plans,
        )
    }

    private fun executePlan(
        plan: FileOperationPlan,
        recordsById: Map<Int, LocalRepository.ImageRecord>,
    ): Map<String, Any> {
        return when (plan.action) {
            "rename_image", "batch_rename_images" -> executeRenameImage(plan, recordsById)
            "rename_folder" -> executeRenameFolder(plan)
            "create_folder" -> executeCreateFolder(plan)
            "delete_folder" -> executeDeleteFolder(plan)
            "delete_images" -> executeDeleteImage(plan, recordsById)
            "move_images" -> executeMoveImage(plan, recordsById)
            "copy_images" -> executeCopyImage(plan, recordsById)
            else -> mapOf("ok" to false, "action" to plan.action, "message" to "unsupported action")
        }
    }

    private fun executeRenameImage(plan: FileOperationPlan, recordsById: Map<Int, LocalRepository.ImageRecord>): Map<String, Any> {
        val imageId = plan.imageId ?: return mapOf("ok" to false, "action" to plan.action, "message" to "image id missing")
        val record = recordsById[imageId] ?: repository.getImageRecordsByIds(listOf(imageId)).firstOrNull()
            ?: return mapOf("ok" to false, "action" to plan.action, "message" to "image not found")
        val requestedName = plan.targetName.trim().ifBlank { return mapOf("ok" to false, "action" to plan.action, "image_id" to imageId, "message" to "name is required") }
        val targetName = preserveImageExtension(requestedName, record.filename)
        val renameOutcome = renameImageWithConflictHandling(
            sourceUri = record.uri,
            sourceFolderUri = record.folderUri,
            sourceParentUri = record.parentUri.ifBlank { record.folderUri },
            requestedName = targetName,
            mode = plan.conflictMode,
        )
        val finalName = renameOutcome.finalName
        val renamed = renameOutcome.result
        if (!renamed.ok || renamed.uri.isNullOrBlank()) {
            return mapOf("ok" to false, "action" to plan.action, "image_id" to imageId, "message" to renamed.message)
        }
        val dbOk = repository.updateImagePathAndClearThumbnails(
            imageId = imageId,
            newUri = renamed.uri,
            newFilename = finalName,
            newFolderUri = record.folderUri,
            newParentUri = record.parentUri,
            newFolderName = FolderUriUtils.displayName(record.folderUri),
            newRelativePath = "$record.parentUri/$finalName",
            newModifiedAtMs = System.currentTimeMillis(),
            oldUri = record.uri,
        )
        if (!dbOk) {
            return mapOf("ok" to false, "action" to plan.action, "image_id" to imageId, "message" to "database update failed")
        }
        return mapOf("ok" to true, "action" to plan.action, "image_id" to imageId, "new_uri" to renamed.uri, "new_name" to finalName)
    }

    private data class RenameAttemptOutcome(
        val result: StorageWriteResult,
        val finalName: String,
    )

    private fun renameImageWithConflictHandling(
        sourceUri: String,
        sourceFolderUri: String,
        sourceParentUri: String,
        requestedName: String,
        mode: String,
    ): RenameAttemptOutcome {
        val normalizedMode = mode.trim().lowercase().ifBlank { "rename" }
        val firstAttempt = storageProvider.rename(sourceUri, requestedName, sourceParentUri)
        if (normalizedMode != "rename") {
            return RenameAttemptOutcome(firstAttempt, requestedName)
        }
        if (firstAttempt.ok) {
            return RenameAttemptOutcome(firstAttempt, requestedName)
        }

        val firstMessage = firstAttempt.message.lowercase()
        if (!firstMessage.contains("conflict") || sourceFolderUri.isBlank()) {
            return RenameAttemptOutcome(firstAttempt, requestedName)
        }

        // Build one in-memory name set to avoid repeated expensive SAF rename retries.
        val existingNames = storageProvider.listChildren(sourceFolderUri)
            .map { it.name.lowercase() }
            .toMutableSet()
        var suffix = 1
        var candidate = withNumericSuffix(requestedName, suffix)
        while (existingNames.contains(candidate.lowercase())) {
            suffix += 1
            if (suffix > 1024) {
                return RenameAttemptOutcome(firstAttempt, requestedName)
            }
            candidate = withNumericSuffix(requestedName, suffix)
        }

        val secondAttempt = storageProvider.rename(sourceUri, candidate, sourceParentUri)
        return RenameAttemptOutcome(secondAttempt, candidate)
    }

    private fun withNumericSuffix(name: String, index: Int): String {
        val ext = name.substringAfterLast('.', "")
        val base = if (ext.isBlank()) name else name.removeSuffix(".$ext")
        return if (ext.isBlank()) "$base ($index)" else "$base ($index).$ext"
    }

    private fun preserveImageExtension(requestedName: String, sourceName: String): String {
        val sourceExtension = sourceName.substringAfterLast('.', "").lowercase()
        if (sourceExtension !in imageExtensions) {
            return requestedName
        }
        val requestedExtension = requestedName.substringAfterLast('.', "").lowercase()
        val baseName = if (requestedExtension in imageExtensions) {
            requestedName.dropLast(requestedExtension.length + 1).trimEnd('.')
        } else {
            requestedName.trimEnd('.')
        }
        return "$baseName.$sourceExtension"
    }

    private fun executeRenameFolder(plan: FileOperationPlan): Map<String, Any> {
        val renamed = storageProvider.rename(plan.sourceUri, plan.targetName)
        if (!renamed.ok || renamed.uri.isNullOrBlank()) {
            return mapOf("ok" to false, "action" to plan.action, "message" to renamed.message)
        }
        val dbOk = repository.renameFolderAndLibraryUri(plan.sourceFolderUri, renamed.uri)
        if (!dbOk) {
            return mapOf("ok" to false, "action" to plan.action, "message" to "database update failed")
        }
        return mapOf("ok" to true, "action" to plan.action, "old_uri" to plan.sourceFolderUri, "new_uri" to renamed.uri)
    }

    private fun executeCreateFolder(plan: FileOperationPlan): Map<String, Any> {
        val created = storageProvider.createFolder(plan.targetFolderUri, plan.targetName)
        if (!created.ok || created.uri.isNullOrBlank()) {
            return mapOf("ok" to false, "action" to plan.action, "message" to created.message)
        }
        repository.registerFolder(created.uri, enabled = true)
        return mapOf("ok" to true, "action" to plan.action, "folder_uri" to created.uri, "changed" to created.changed)
    }

    private fun executeDeleteFolder(plan: FileOperationPlan): Map<String, Any> {
        val deleted = storageProvider.delete(plan.sourceUri)
        if (!deleted.ok) {
            return mapOf("ok" to false, "action" to plan.action, "message" to deleted.message)
        }
        repository.removeFolder(plan.sourceFolderUri)
        return mapOf("ok" to true, "action" to plan.action, "folder_uri" to plan.sourceFolderUri)
    }

    private fun executeDeleteImage(plan: FileOperationPlan, recordsById: Map<Int, LocalRepository.ImageRecord>): Map<String, Any> {
        val imageId = plan.imageId ?: return mapOf("ok" to false, "action" to plan.action, "message" to "image id missing")
        val record = recordsById[imageId] ?: repository.getImageRecordsByIds(listOf(imageId)).firstOrNull()
            ?: return mapOf("ok" to false, "action" to plan.action, "message" to "image not found")
        val deleted = storageProvider.delete(record.uri)
        val missingOnDisk = !deleted.ok && deleted.message.contains("not found", ignoreCase = true)
        if (!deleted.ok && !missingOnDisk) {
            return mapOf("ok" to false, "action" to plan.action, "image_id" to imageId, "message" to deleted.message)
        }
        val dbOk = repository.deleteImageAndThumbnail(imageId, record.uri)
        if (!dbOk) {
            return mapOf("ok" to false, "action" to plan.action, "image_id" to imageId, "message" to "database update failed")
        }
        return mapOf(
            "ok" to true,
            "action" to plan.action,
            "image_id" to imageId,
            "storage_changed" to deleted.ok,
            "storage_status" to if (missingOnDisk) "already_missing" else "deleted",
        )
    }

    private fun executeMoveImage(
        plan: FileOperationPlan,
        recordsById: Map<Int, LocalRepository.ImageRecord>,
    ): Map<String, Any> {
        val imageId = plan.imageId ?: return mapOf("ok" to false, "action" to plan.action, "message" to "image id missing")
        val record = recordsById[imageId] ?: repository.getImageRecordsByIds(listOf(imageId)).firstOrNull()
            ?: return mapOf("ok" to false, "action" to plan.action, "message" to "image not found")
        val finalName = plan.targetName
        val moved = storageProvider.move(record.uri, plan.targetFolderUri, finalName)
        if (!moved.ok || moved.uri.isNullOrBlank()) {
            return mapOf("ok" to false, "action" to plan.action, "image_id" to imageId, "message" to moved.message)
        }
        val dbOk = repository.updateImagePathAndClearThumbnails(
            imageId = imageId,
            newUri = moved.uri,
            newFilename = finalName,
            newFolderUri = plan.targetFolderUri,
            newParentUri = plan.targetFolderUri,
            newFolderName = FolderUriUtils.displayName(plan.targetFolderUri),
            newRelativePath = "$plan.targetFolderUri/$finalName",
            newModifiedAtMs = System.currentTimeMillis(),
            oldUri = record.uri,
        )
        if (!dbOk) {
            return mapOf("ok" to false, "action" to plan.action, "image_id" to imageId, "message" to "database update failed")
        }
        return mapOf("ok" to true, "action" to plan.action, "image_id" to imageId, "new_uri" to moved.uri)
    }

    private fun executeCopyImage(
        plan: FileOperationPlan,
        recordsById: Map<Int, LocalRepository.ImageRecord>,
    ): Map<String, Any> {
        val imageId = plan.imageId ?: return mapOf("ok" to false, "action" to plan.action, "message" to "image id missing")
        val record = recordsById[imageId] ?: repository.getImageRecordsByIds(listOf(imageId)).firstOrNull()
            ?: return mapOf("ok" to false, "action" to plan.action, "message" to "image not found")
        val finalName = plan.targetName
        val copied = storageProvider.copy(record.uri, plan.targetFolderUri, finalName)
        if (!copied.ok || copied.uri.isNullOrBlank()) {
            return mapOf("ok" to false, "action" to plan.action, "image_id" to imageId, "message" to copied.message)
        }
        val scannedAt = System.currentTimeMillis()
        val importOrder = scannedAt * 1_000_000L + imageId
        val newId = repository.insertCopiedImageRecord(
            source = record,
            newUri = copied.uri,
            newFilename = finalName,
            newFolderUri = plan.targetFolderUri,
            newParentUri = plan.targetFolderUri,
            newFolderName = FolderUriUtils.displayName(plan.targetFolderUri),
            newRelativePath = "$plan.targetFolderUri/$finalName",
            scannedAtMs = scannedAt,
            importOrder = importOrder,
        )
        return mapOf("ok" to (newId != null), "action" to plan.action, "image_id" to imageId, "copied_image_id" to (newId ?: 0), "new_uri" to copied.uri)
    }

    private fun inversePlan(plan: FileOperationPlan, result: Map<String, Any>): FileOperationPlan? {
        if (!plan.canUndo) {
            return null
        }
        return when (plan.action) {
            "rename_image", "batch_rename_images" -> FileOperationPlan(
                action = "rename_image",
                imageId = plan.imageId,
                sourceUri = result["new_uri"]?.toString().orEmpty(),
                sourceName = plan.targetName,
                sourceFolderUri = plan.sourceFolderUri,
                targetFolderUri = plan.sourceFolderUri,
                targetName = plan.sourceName,
                conflictMode = "rename",
            )
            "move_images" -> FileOperationPlan(
                action = "move_images",
                imageId = plan.imageId,
                sourceUri = result["new_uri"]?.toString().orEmpty(),
                sourceName = plan.sourceName,
                sourceFolderUri = plan.targetFolderUri,
                targetFolderUri = plan.sourceFolderUri,
                targetName = plan.sourceName,
                conflictMode = "rename",
            )
            "copy_images" -> {
                val copiedId = (result["copied_image_id"] as? Number)?.toInt()
                if (copiedId == null || copiedId <= 0) {
                    null
                } else {
                    FileOperationPlan(
                        action = "delete_images",
                        imageId = copiedId,
                        sourceUri = result["new_uri"]?.toString().orEmpty(),
                        sourceFolderUri = plan.targetFolderUri,
                        canUndo = false,
                    )
                }
            }
            "create_folder" -> FileOperationPlan(
                action = "delete_folder",
                sourceUri = result["folder_uri"]?.toString().orEmpty(),
                sourceFolderUri = result["folder_uri"]?.toString().orEmpty(),
                canUndo = false,
            )
            "rename_folder" -> FileOperationPlan(
                action = "rename_folder",
                sourceUri = result["new_uri"]?.toString().orEmpty(),
                sourceFolderUri = result["new_uri"]?.toString().orEmpty(),
                targetName = FolderUriUtils.displayName(plan.sourceFolderUri),
            )
            else -> null
        }
    }

    private fun parseImageIds(raw: Any?): List<Int> {
        return when (raw) {
            is List<*> -> raw.mapNotNull {
                when (it) {
                    is Number -> it.toInt()
                    else -> it?.toString()?.trim()?.toIntOrNull()
                }
            }
            else -> raw?.toString()
                ?.split(',', '|', ' ')
                ?.mapNotNull { it.trim().toIntOrNull() }
                ?: emptyList()
        }.distinct()
    }

    private fun ensureInitialized() {
        check(initialized) { "StandaloneRuntime is not initialized" }
    }

    private suspend fun awaitRunningState(): Boolean {
        while (true) {
            val (paused, cancelled) = stateMutex.withLock {
                scanPaused to scanCancelled
            }
            if (cancelled) {
                return false
            }
            if (!paused) {
                return true
            }
            delay(50)
        }
    }

    private fun snapshotStatus(): Map<String, Any> {
        return mapOf(
            "status" to scanStatus,
            "root" to (scanRoot ?: ""),
            "discovered_images" to scanDiscovered,
            "skipped_entries" to scanSkipped,
            "current_file" to (scanCurrentFile ?: ""),
            "job_id" to "scan-library",
            "error" to (scanError ?: ""),
            "progress" to scanProgress,
        )
    }

    private fun String.isImageName(): Boolean {
        val idx = lastIndexOf('.')
        if (idx < 0 || idx == lastIndex) {
            return false
        }
        val ext = substring(idx + 1).lowercase()
        return ext in imageExtensions
    }

    private fun listLocalArtifacts(directory: File, kind: String): List<Map<String, Any>> {
        if (!directory.exists()) {
            return emptyList()
        }
        val files = directory.listFiles()?.sortedBy { it.name.lowercase() } ?: return emptyList()
        return files.map {
            mapOf(
                "type" to kind,
                "name" to it.name,
                "path" to it.absolutePath,
                "exists" to it.exists(),
                "size_bytes" to it.length(),
                "last_modified_ms" to it.lastModified(),
            )
        }
    }

    private fun importKnowledgePackDocument(uri: Uri): Map<String, Any> {
        val directory = knowledgePackDirectory()
        val filename = safeKnowledgePackFileName(uri)
        val destination = File(directory, filename)
        if (destination.exists()) {
            return mapOf("ok" to false, "message" to "Knowledge Pack already installed.", "filename" to filename)
        }
        val temporary = copyKnowledgePackToTemporaryFile(uri, directory)
            ?: return mapOf("ok" to false, "message" to "Unable to read selected Knowledge Pack.", "filename" to filename)
        try {
            val incomingHash = sha256Hex(temporary)
            val duplicate = directory.listFiles()
                ?.filter { it.isFile && !it.name.startsWith(".") }
                ?.firstOrNull { sha256Hex(it) == incomingHash }
            if (duplicate != null) {
                return mapOf("ok" to false, "message" to "Knowledge Pack already installed.", "filename" to filename)
            }
            if (!temporary.renameTo(destination)) {
                return mapOf("ok" to false, "message" to "Unable to install Knowledge Pack.", "filename" to filename)
            }
            return mapOf("ok" to true, "pack" to describeKnowledgePack(destination))
        } finally {
            if (temporary.exists()) {
                temporary.delete()
            }
        }
    }

    private fun knowledgePackDirectory(): File {
        return File(appContext.filesDir, "knowledge_packs").also { directory ->
            require(directory.exists() || directory.mkdirs()) { "Unable to prepare Knowledge Pack storage." }
        }
    }

    private fun findKnowledgePack(filename: String): File? {
        val cleanName = filename.trim()
        if (cleanName.isBlank() || cleanName != File(cleanName).name) {
            return null
        }
        return File(knowledgePackDirectory(), cleanName).takeIf { it.isFile }
    }

    /**
     * Replay durable JSON sources only when their recorded content hashes
     * differ. All sources are imported together so cross-pack parent/category
     * references can resolve regardless of original import order.
     */
    /** Admit the owner-supplied release once, on both fresh and upgraded databases.
     * Raw source artifacts are preserved; Fusion reconciliation never replaces user edits.
     * This is a taxonomy release, NOT character-recognition readiness.
     */
    private fun seedBundledReferenceKnowledge(): Set<String> {
        val root = "nexus_reference_knowledge/owner_taxonomy_20261128"
        val manifest = appContext.assets.open("$root/manifest.json").bufferedReader(Charsets.UTF_8).use {
            JSONObject(it.readText())
        }
        val expected = manifest.getJSONObject("files")
        val documents = linkedMapOf<String, String>()
        val installed = knowledgeDatabase.importedDocumentHashes()
        fun hash(raw: String) = MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        for (name in expected.keys().asSequence().sorted()) {
            require(name.matches(Regex("[A-Za-z0-9._-]+[.]json")))
            val raw = appContext.assets.open("$root/$name").bufferedReader(Charsets.UTF_8).use { it.readText() }
            require(hash(raw) == expected.getJSONObject(name).getString("sha256")) { "Bundled source checksum mismatch: $name" }
            val key = "owner-20261128-" + name
            documents[key] = raw
        }
        val parsed = ReferenceKnowledgeParser.parseDocuments(documents)
        require(documents.size == 16 && parsed.tags.size == 1278 && parsed.series.size == 1621 &&
            parsed.characters.isEmpty()) { "Incomplete owner taxonomy release" }
        // Separate release names avoid collisions with previous historical sources.
        // Old series IDs, installed characters, ratings and user Fusion edits survive.
        val pending = documents.filter { (name, raw) -> installed[name] != hash(raw) }
        if (pending.isNotEmpty()) {
            val report = ReferenceKnowledgeImporter(knowledgeDatabase)
                .importDocuments(documents, "owner-taxonomy-20261128")
            require(report["ok"] == true) { report["message"].toString() }
        } else {
            // Old document hashes can survive loss of individual Knowledge rows.
            // Merge ONLY absent definitions, not replacements for retained edits.
            val installedIds = knowledgeDatabase.readableDatabase.rawQuery(
                "SELECT tag_id FROM knowledge_tags", null,
            ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }
            val missing = parsed.tags.filterNot { it.id in installedIds }
            if (missing.isNotEmpty()) knowledgeDatabase.mergeReferenceKnowledge(
                ReferenceKnowledgeBundle(emptyList(), missing), "owner-taxonomy-20261128",
            )
        }
        for ((filename, raw) in documents) persistReferenceKnowledgeArtifact(filename, raw)
        return parsed.tags.map { it.id }.toSet()
    }

    private fun restoreInstalledReferenceKnowledge(): Map<String, Any> {
        val documents = linkedMapOf<String, String>()
        for (file in knowledgePackDirectory().listFiles().orEmpty()
            .filter { it.isFile && !it.name.startsWith(".") &&
                it.extension.equals("json", ignoreCase = true) }
            .sortedBy(File::getName)) {
            val raw = file.readText(Charsets.UTF_8)
            if (ReferenceKnowledgeParser.looksLikeReferenceDocument(file.name, raw)) {
                documents[file.name] = raw
            }
        }
        val existing = knowledgeDatabase.importedDocumentHashes()
        fun hash(raw: String): String =
            MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        val unrecorded = documents.filter { (filename, raw) ->
            existing[filename] != hash(raw)
        }
        if (unrecorded.isEmpty()) {
            return mapOf("ok" to true, "sources_available" to documents.size,
                "sources_restored" to 0)
        }
        val report = ReferenceKnowledgeImporter(knowledgeDatabase)
            .importDocuments(unrecorded, "stored-reference-knowledge-recovery")
        require(report["ok"] == true) {
            "Existing Knowledge JSON reconciliation stopped: " +
                report["message"].toString()
        }
        return mapOf("ok" to true, "sources_available" to documents.size,
            "sources_restored" to unrecorded.size,
            "character_conflicts_review" to (report["character_conflicts_review"] ?: 0))
    }

    private fun persistReferenceKnowledgeArtifact(filename: String, raw: String): File {
        val directory = knowledgePackDirectory()
        val safeName = filename
            .trim()
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "reference-knowledge.json" }
            .let { if (it.lowercase().endsWith(".json")) it else "$it.json" }
        val original = File(directory, safeName)
        val rawHash = MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        // Equal basename does NOT mean equal Knowledge source. Preserve both
        // without deleting the previous JSON or discarding historical IDs.
        var target = original
        if (original.isFile) {
            val oldHash = sha256Hex(original)
            if (oldHash == rawHash) return original
            target = File(directory, original.nameWithoutExtension + "-" +
                rawHash.take(16) + ".json")
            if (target.isFile) {
                require(sha256Hex(target) == rawHash) {
                    "Reference source hash collision: " + target.name
                }
                return target
            }
        }
        val temporary = File(directory, "." + target.name + ".tmp")
        try {
            temporary.writeText(raw, Charsets.UTF_8)
            require(temporary.renameTo(target)) {
                "Unable to persist Knowledge reference " + target.name
            }
            return target
        } finally {
            temporary.delete()
        }
    }

    private fun copyKnowledgePackToTemporaryFile(uri: Uri, directory: File): File? {
        val temporary = File.createTempFile(".pack-", ".tmp", directory)
        return runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                temporary.outputStream().use(input::copyTo)
            } ?: return null
            temporary
        }.getOrElse {
            temporary.delete()
            null
        }
    }

    private fun isJsonKnowledgeDocument(uri: Uri, filename: String): Boolean {
        if (filename.lowercase().endsWith(".json")) return true
        val mime = runCatching {
            appContext.contentResolver.getType(uri)?.trim()?.lowercase().orEmpty()
        }.getOrDefault("")
        return mime.contains("json") || mime.startsWith("text/")
    }

    private fun readKnowledgeDocumentText(uri: Uri): String? {
        return runCatching {
            appContext.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                reader.readText()
            }
        }.getOrNull()
    }

    private fun safeKnowledgePackFileName(uri: Uri): String {
        val resolver = appContext.contentResolver
        val displayName = runCatching {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else {
                    null
                }
            }
        }.getOrNull()?.trim().orEmpty()

        val fallback = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        val candidate = displayName.ifBlank { fallback }
        val sanitized = candidate.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return sanitized.ifBlank {
            if (isZipKnowledgeDocument(uri, "")) "knowledge-release.zip" else "knowledge-pack.json"
        }
    }

    private fun isZipKnowledgeDocument(uri: Uri, filename: String): Boolean {
        if (filename.trim().lowercase().endsWith(".zip")) {
            return true
        }

        val mime = runCatching {
            appContext.contentResolver.getType(uri)?.trim()?.lowercase().orEmpty()
        }.getOrDefault("")
        if (mime in setOf(
                "application/zip",
                "application/x-zip-compressed",
                "application/x-zip",
            )
        ) {
            return true
        }

        return runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                val signature = ByteArray(4)
                val count = input.read(signature)
                if (count < 4) {
                    false
                } else {
                    signature[0] == 0x50.toByte() &&
                        signature[1] == 0x4B.toByte() &&
                        (
                            (signature[2] == 0x03.toByte() && signature[3] == 0x04.toByte()) ||
                                (signature[2] == 0x05.toByte() && signature[3] == 0x06.toByte()) ||
                                (signature[2] == 0x07.toByte() && signature[3] == 0x08.toByte())
                            )
                }
            } ?: false
        }.getOrDefault(false)
    }

    private fun describeKnowledgePack(file: File): Map<String, Any> {
        val rawReference = runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
        if (
            rawReference != null &&
            ReferenceKnowledgeParser.looksLikeReferenceDocument(file.name, rawReference)
        ) {
            val parsed = runCatching {
                ReferenceKnowledgeParser.parseDocuments(mapOf(file.name to rawReference))
            }.getOrNull()
            if (parsed != null) {
                val entryCount = parsed.series.size + parsed.tags.size + parsed.characters.size
                return mapOf(
                    "type" to "knowledge_pack",
                    "name" to file.name,
                    "filename" to file.name,
                    "pack_name" to file.nameWithoutExtension,
                    "pack_id" to "reference:${sha256Hex(file).take(16)}",
                    "version" to "reference-json",
                    "status" to "Installed",
                    "path" to file.absolutePath,
                    "exists" to file.exists(),
                    "size_bytes" to file.length(),
                    "last_modified_ms" to file.lastModified(),
                    "metadata" to mapOf(
                        "knowledge_type" to "reference_json",
                        "entries" to entryCount,
                        "series_entries" to parsed.series.size,
                        "tag_entries" to parsed.tags.size,
                        "character_entries" to parsed.characters.size,
                        "sha256" to sha256Hex(file),
                    ),
                )
            }
        }

        val pack = describeKnowledgePackOrNull(file)
            ?: return mapOf(
                "type" to "knowledge_pack",
                "name" to file.name,
                "filename" to file.name,
                "status" to "Invalid",
                "size_bytes" to file.length(),
                "metadata" to mapOf("sha256" to sha256Hex(file)),
            )
        return mapOf(
            "type" to "knowledge_pack",
            "name" to file.name,
            "filename" to file.name,
            "pack_name" to pack.packName,
            "pack_id" to pack.packId,
            "version" to pack.version,
            "status" to "Installed",
            "path" to file.absolutePath,
            "exists" to file.exists(),
            "size_bytes" to file.length(),
            "last_modified_ms" to file.lastModified(),
            "metadata" to mapOf(
                "author" to pack.author,
                "creation_date" to pack.creationDate,
                "knowledge_type" to pack.knowledgeType,
                "entries" to pack.entries,
                "supported_categories" to pack.supportedCategories,
                "dependencies" to pack.dependencies,
                "description" to pack.description,
                "sha256" to pack.contentHash,
            ),
        )
    }

    private data class KnowledgePackDescriptor(
        val filename: String,
        val packId: String,
        val packName: String,
        val version: String,
        val author: String,
        val creationDate: String,
        val knowledgeType: String,
        val entries: Int,
        val supportedCategories: List<String>,
        val dependencies: List<String>,
        val description: String,
        val contentHash: String,
        val ok: Boolean = true,
        val error: String? = null,
    )

    private fun validateKnowledgePack(file: File, filename: String): KnowledgePackDescriptor {
        return runCatching {
            val parsed = knowledgeRepository.parseAndValidate(file.readText())
            KnowledgePackDescriptor(
                filename = filename,
                packId = parsed.packId,
                packName = parsed.packName.ifBlank { parsed.packId },
                version = parsed.version,
                author = parsed.author.ifBlank { "Unknown" },
                creationDate = parsed.creationDate.ifBlank { "Unknown" },
                knowledgeType = parsed.knowledgeType.ifBlank { "Unknown" },
                entries = parsed.entries.size,
                supportedCategories = parsed.supportedCategories.ifEmpty { parsed.entries.flatMap { it.categories }.distinct().sorted() },
                dependencies = parsed.dependencies,
                description = parsed.description,
                contentHash = sha256Hex(file),
            )
        }.getOrElse { error ->
            KnowledgePackDescriptor(
                filename = filename,
                packId = "",
                packName = "",
                version = "",
                author = "",
                creationDate = "",
                knowledgeType = "",
                entries = 0,
                supportedCategories = emptyList(),
                dependencies = emptyList(),
                description = "",
                contentHash = "",
                ok = false,
                error = error.message ?: "Knowledge Pack validation failed.",
            )
        }
    }

    private fun duplicateKnowledgePack(
        incoming: KnowledgePackDescriptor,
        installed: List<KnowledgePackDescriptor>,
    ): String? {
        installed.firstOrNull { it.ok && it.packId == incoming.packId }?.let { existing ->
            return if (existing.version == incoming.version) {
                "Knowledge Pack ID and version already installed."
            } else {
                "Knowledge Pack ID already installed."
            }
        }
        installed.firstOrNull { it.ok && it.contentHash == incoming.contentHash }?.let {
            return "Knowledge Pack content already installed."
        }
        return null
    }

    private fun availableKnowledgePackFile(directory: File, requestedName: String): File {
        val normalized = requestedName.ifBlank { "knowledge-pack.json" }
        val stem = normalized.substringBeforeLast('.', normalized)
        val extension = normalized.substringAfterLast('.', "json")
        var candidate = File(directory, normalized)
        var suffix = 2
        while (candidate.exists()) {
            candidate = File(directory, "$stem-$suffix.$extension")
            suffix += 1
        }
        return candidate
    }

    private fun refreshKnowledgePackReferences() {
        listKnowledgePacks()
    }

    private fun describeKnowledgePackOrNull(file: File): KnowledgePackDescriptor? {
        return validateKnowledgePack(file, file.name).takeIf { it.ok }
    }

    private fun JSONArray.toStringList(): List<String> = buildList {
        for (index in 0 until length()) {
            optString(index).trim().takeIf { it.isNotBlank() }?.let(::add)
        }
    }

    private fun JSONArray.categories(): List<String> = buildSet {
        for (index in 0 until length()) {
            optJSONObject(index)?.optJSONArray("categories")?.toStringList()?.let(::addAll)
        }
    }.sorted()

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    }

    private fun extractMetadata(node: StorageNode): ScanMetadata {
        val size = node.sizeBytes
        val modified = node.lastModifiedMs
        val extension = node.name.substringAfterLast('.', "").lowercase()
        val mimeType = mimeTypeFromExtension(extension)
        // A repeat scan must not reopen unchanged cloud files just to decode
        // dimensions already durably stored in SQLite.
        repository.previousScanMetadata(node)?.let { return it }
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        // Cataloguing a remote TeraBox library must never open every
        // original image. A 300K-image tree would otherwise cause 300K
        // network byte-range sessions before the catalog is usable.
        // Dimensions are enriched lazily when the user opens/processes a
        // specific image; only metadata from the provider is read here.
        val remoteMetadataOnly = runCatching {
            android.net.Uri.parse(node.uri).authority in setOf("com.openlocal.office.terabox.documents",
                "com.asterion.nexus.terabox.documents")
        }.getOrDefault(false)
        if (!remoteMetadataOnly &&
            !repository.isUnchangedImage(node.uri,node.sizeBytes,node.lastModifiedMs)) {
            storageProvider.openInputStream(node.uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, bounds)
            }
        }
        val width = bounds.outWidth.takeIf { it > 0 }
        val height = bounds.outHeight.takeIf { it > 0 }
        val resolution = if (width != null && height != null) "${width}x${height}" else null
        val aspectRatio = if (width != null && height != null && height != 0) width.toDouble() / height.toDouble() else null
        val orientation = if (width != null && height != null) {
            when {
                width > height -> "landscape"
                width < height -> "portrait"
                else -> "square"
            }
        } else {
            null
        }
        val folderName = FolderUriUtils.displayName(node.parentUri.orEmpty())
        val relativePath = node.parentUri?.let { parent ->
            val parentName = parent.substringAfterLast('/', "")
            if (parentName.isBlank()) {
                node.name
            } else {
                "$parentName/${node.name}"
            }
        } ?: node.name
        return ScanMetadata(
            width = width,
            height = height,
            createdAtMs = null, // A DocumentsProvider mtime is not a creation or capture date.
            modifiedAtMs = modified,
            sizeBytes = size,
            extension = extension,
            mimeType = mimeType,
            resolution = resolution,
            aspectRatio = aspectRatio,
            orientation = orientation,
            folderName = folderName,
            relativePath = relativePath,
            indexedAtMs = System.currentTimeMillis(),
        )
    }

    private fun buildMetadataText(node: StorageNode, metadata: ScanMetadata): String {
        val segments = mutableListOf<String>()
        segments += node.name
        segments += node.uri
        node.parentUri?.let { segments += it }
        metadata.width?.let { segments += "width:$it" }
        metadata.height?.let { segments += "height:$it" }
        metadata.resolution?.let { segments += "resolution:$it" }
        metadata.orientation?.let { segments += "orientation:$it" }
        if (metadata.extension.isNotBlank()) {
            segments += "extension:${metadata.extension}"
        }
        if (metadata.mimeType.isNotBlank()) {
            segments += "mime:${metadata.mimeType}"
        }
        metadata.sizeBytes?.let { segments += "size:$it" }
        metadata.modifiedAtMs?.let { segments += "modified:$it" }
        if (metadata.folderName.isNotBlank()) {
            segments += "folder:${metadata.folderName}"
        }
        if (metadata.relativePath.isNotBlank()) {
            segments += "relative:${metadata.relativePath}"
        }
        return segments.joinToString(" ")
    }

    private fun Map<String, Any>.toQueryOptions(): LibraryQueryOptions {
        val tags = (this["tags"] as? List<*>)
            ?.mapNotNull { it?.toString() }
            ?.filter { it.isNotBlank() }
            ?: emptyList()

        fun scopedTags(key:String):List<String>{
            val selected=this[key]?:return emptyList()
            require(selected is List<*> && selected.all{it is String}){"Invalid artwork tag group"}
            return selected.map{(it as String).trim()}.filter{it.isNotEmpty()}
        }

        val taxonomy = (this["taxonomy_filters"] as? Map<*, *>)
            ?.entries
            ?.mapNotNull { (k, v) ->
                val key = k?.toString()?.trim().orEmpty()
                val value = v?.toString()?.trim().orEmpty()
                if (key.isBlank() || value.isBlank()) null else key to value
            }
            ?.toMap()
            ?: emptyMap()

        return LibraryQueryOptions(
            query = this["query"]?.toString(),
            imageId = (this["image_id"] as? Number)?.toInt() ?: this["image_id"]?.toString()?.toIntOrNull(),
            fullText = this["full_text"]?.toString(),
            sortBy = this["sort_by"]?.toString()?.ifBlank { "import_order" } ?: "import_order",
            shuffleSeed=(this["shuffle_seed"] as? Number)?.toInt()?:0,
            sortDirection = this["sort_direction"]?.toString()?.ifBlank { "desc" } ?: "desc",
            page = (this["page"] as? Number)?.toInt() ?: this["page"]?.toString()?.toIntOrNull() ?: 1,
            pageSize = (this["page_size"] as? Number)?.toInt() ?: this["page_size"]?.toString()?.toIntOrNull() ?: 0,
            collection = this["collection"]?.toString(),
            tags = tags,
            minWidth = (this["min_width"] as? Number)?.toInt() ?: this["min_width"]?.toString()?.toIntOrNull(),
            minHeight = (this["min_height"] as? Number)?.toInt() ?: this["min_height"]?.toString()?.toIntOrNull(),
            fileFormat = this["file_format"]?.toString(),
            orientation = this["orientation"]?.toString(),
            folderQuery = this["folder_query"]?.toString(),
            includeHidden = when (val raw = this["include_hidden"]) {
                is Boolean -> raw
                is Number -> raw.toInt() != 0
                else -> raw?.toString()?.equals("true", ignoreCase = true) == true
            },
            missingOnly = when (val raw = this["missing_only"]) {
                is Boolean -> raw
                is Number -> raw.toInt() != 0
                else -> raw?.toString()?.equals("true", ignoreCase = true) == true
            },
            taxonomyFilters = taxonomy,
            sameSubject = this["same_subject"] == true,
            anyTags = scopedTags("any_tags"),
            excludedTags = scopedTags("excluded_tags"),
            organizationStatus = this["organization_status"]?.toString()
                ?.trim()?.lowercase()?.takeIf { it in setOf("organized", "not_organized") }
                ?: "all",
            includeInactive = when (val raw = this["include_inactive"]) {
                is Boolean -> raw
                is Number -> raw.toInt() != 0
                else -> raw?.toString()?.equals("true", ignoreCase = true) == true
            },
        )
    }

    private fun parseFusionImportFormat(raw: String): FusionImportFormat {
        val normalized = raw.trim().lowercase()
        return when (normalized) {
            "json" -> FusionImportFormat.JSON
            "workbook", "workbook_compat", "workbook-compatible", "workbook_compatible" -> FusionImportFormat.WORKBOOK_COMPAT
            else -> FusionImportFormat.JSON
        }
    }

    private fun parseExternalImportSourceType(raw: String): ExternalImportSourceType {
        val normalized = raw.trim().lowercase()
        return when (normalized) {
            "json", "fusion_json" -> ExternalImportSourceType.JSON
            "workbook", "workbook_compat", "workbook-compatible", "workbook_compatible", "workbook_compat_json" -> {
                ExternalImportSourceType.WORKBOOK_COMPAT_JSON
            }
            "csv" -> ExternalImportSourceType.CSV
            "sqlite", "sqlite3", "db" -> ExternalImportSourceType.SQLITE
            else -> ExternalImportSourceType.JSON
        }
    }

    private fun parseExternalConflictStrategy(raw: String): ExternalImportConflictStrategy {
        val normalized = raw.trim().lowercase()
        return when (normalized) {
            "skip" -> ExternalImportConflictStrategy.SKIP
            "overwrite" -> ExternalImportConflictStrategy.OVERWRITE
            "keep_both", "keep-both", "keepboth" -> ExternalImportConflictStrategy.KEEP_BOTH
            "rename_imported", "rename-imported", "renameimported" -> ExternalImportConflictStrategy.RENAME_IMPORTED
            "merge_metadata", "merge-metadata", "mergemetadata" -> ExternalImportConflictStrategy.MERGE_METADATA
            else -> ExternalImportConflictStrategy.MERGE_METADATA
        }
    }

    private fun parseAliasHints(raw: Any?): Map<String, Map<String, String>> {
        val source = raw as? Map<*, *> ?: return emptyMap()
        val result = mutableMapOf<String, Map<String, String>>()
        source.forEach { (categoryRaw, mappingRaw) ->
            val category = categoryRaw?.toString()?.trim().orEmpty()
            if (category.isBlank()) {
                return@forEach
            }
            val mapping = mappingRaw as? Map<*, *> ?: return@forEach
            val normalizedMapping = mutableMapOf<String, String>()
            mapping.forEach { (aliasRaw, idRaw) ->
                val alias = aliasRaw?.toString()?.trim().orEmpty()
                val id = idRaw?.toString()?.trim().orEmpty()
                if (alias.isNotBlank() && id.isNotBlank()) {
                    normalizedMapping[alias] = id
                }
            }
            result[category] = normalizedMapping
        }
        return result
    }

    private fun parseBooleanFlag(raw: Any?, defaultValue: Boolean): Boolean {
        return when (raw) {
            null -> defaultValue
            is Boolean -> raw
            is Number -> raw.toInt() != 0
            else -> raw.toString().trim().equals("true", ignoreCase = true)
        }
    }

    private fun Map<String, Any>.toExternalImportRequest(): ExternalImportRequest {
        val importId = this["import_id"]?.toString()?.trim()?.ifBlank { UUID.randomUUID().toString() }
            ?: UUID.randomUUID().toString()
        val rawSourceType = this["source_type"]?.toString()
            ?: this["sourceType"]?.toString()
            ?: this["format"]?.toString()
            ?: "json"
        val source = this["source"]?.toString()
            ?: this["payload"]?.toString()
            ?: ""
        require(source.isNotBlank()) { "Import source is required." }

        val conflictRaw = this["conflict_strategy"]?.toString()
            ?: this["conflictStrategy"]?.toString()
            ?: "merge_metadata"

        val replaceExisting = parseBooleanFlag(
            this["replace_existing"] ?: this["replaceExisting"],
            defaultValue = false,
        )
        val csvTableName = this["csv_table_name"]?.toString() ?: this["csvTableName"]?.toString()
        val sourceUri = this["source_uri"]?.toString()?.trim().orEmpty()
        val aliasHints = parseAliasHints(this["alias_hints"] ?: this["aliasHints"])

        return ExternalImportRequest(
            importId = importId,
            sourceType = parseExternalImportSourceType(rawSourceType),
            source = source,
            sourceUri = sourceUri,
            conflictStrategy = parseExternalConflictStrategy(conflictRaw),
            replaceExisting = replaceExisting,
            csvTableName = csvTableName,
            aliasHints = aliasHints,
            verifiedImageBindingsOnly = parseBooleanFlag(this["verified_image_bindings_only"], defaultValue = false),
        )
    }

    private fun imageSummary(image: Map<String, Any>?): String {
        if (image == null) {
            return "null"
        }
        val metadata = image["metadata"] as? Map<*, *>
        val tags = when (val nested = metadata?.get("tags")) {
            is List<*> -> nested.mapNotNull { it?.toString() }.joinToString("|")
            is String -> nested
            else -> ""
        }
        return "id=${image["image_id"]} tags=$tags"
    }

    private fun Map<String, Any>.toSemanticCandidatePayloadOrNull(): Map<String, Any>? {
        val imageId = this["image_id"].toIntOrNullValue() ?: return null
        val metadata = this["metadata"] as? Map<*, *>
        val tags = when (val nested = metadata?.get("tags")) {
            is List<*> -> nested.mapNotNull { it?.toString()?.trim() }.filter { it.isNotBlank() }
            is String -> nested.split(',', '|', ';').map { it.trim() }.filter { it.isNotBlank() }
            else -> ""
        }
        val tagsText = when (tags) {
            is List<*> -> tags.joinToString(" ")
            is String -> tags
            else -> ""
        }
        val taxonomyText = metadata?.get("taxonomy_text")?.toString().orEmpty()
        val metadataText = metadata?.get("metadata_text")?.toString().orEmpty()
        val folderName = metadata?.get("folder_name")?.toString().orEmpty()
        val relativePath = metadata?.get("relative_path")?.toString().orEmpty()

        val text = listOf(
            this["filename"]?.toString().orEmpty(),
            this["path"]?.toString().orEmpty(),
            folderName,
            relativePath,
            tagsText,
            taxonomyText,
            metadataText,
        ).filter { it.isNotBlank() }.joinToString(" ")

        return mapOf(
            "image_id" to imageId,
            "text" to text,
            "filename" to this["filename"]?.toString().orEmpty(),
            "path" to this["path"]?.toString().orEmpty(),
            "metadata" to (metadata?.toStringAnyMap() ?: emptyMap<String, Any>()),
            "tags" to (if (tags is List<*>) tags else emptyList<String>()),
        )
    }

    /**
     * Rounder exposes remote cloud objects through a SAF DocumentsProvider;
     * its URI authority does NOT contain "roundsync". Route by authority,
     * not package display name, and preserve the user's original URI.
     */
    private fun isRemoteAiSource(uri: String): Boolean {
        if (TeraBoxUris.isTeraBox(uri)) return true
        val parsed = Uri.parse(uri)
        return parsed.scheme == "content" &&
            parsed.authority in setOf("com.openlocal.office.terabox.documents","com.asterion.nexus.terabox.documents")
    }

    /** The native backends use file paths; original SAF grants are not file paths.
     * Keep only one bounded, verified app-owned copy for the duration of inference.
     * Never edit, delete, or move the source, including on provider failure.
     */
    private fun requiresAiStaging(uri: String): Boolean {
        val parsed = Uri.parse(uri)
        return isRemoteAiSource(uri) ||
            parsed.scheme.equals("content", ignoreCase = true) ||
            parsed.scheme.isNullOrBlank()
    }

    /** Persist a bounded preview from staged cloud bytes without reopening SAF. */
    private fun retainStagedReviewPreview(sourceUri: String, stageFile: File) {
        if (sourceUri.isBlank() || repository.durableThumbnailUri(sourceUri) != null) return
        runCatching {
            // ImageDecoder supplies the actual source geometry. A failed
            // BitmapFactory bounds probe must not prevent a valid Review preview.
            val preview = android.graphics.ImageDecoder.decodeBitmap(
                android.graphics.ImageDecoder.createSource(stageFile)
            ) { decoder,info,_ ->
                val (width,height) = DurablePreviewSizing.outputDimensions(info.size.width,info.size.height)
                    ?: throw java.io.IOException("Unsupported preview geometry")
                decoder.setTargetSize(width,height)
                decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setOnPartialImageListener { false }
            }
            try {
                PersistentArtworkThumbnails(appContext, repository).store(
                    sourceUri, android.graphics.drawable.BitmapDrawable(appContext.resources, preview),
                )
            } finally {
                preview.recycle()
            }
        }.onFailure { error ->
            Log.w("AsterionReviewPreview",
                "local_staged_preview_failed type=${error.javaClass.simpleName}")
        }
    }

    private data class AiSourceStage(
        val file: File? = null,
        val errorCode: String = "",
        val sha256: String = "",
        val retryAtMs: Long = 0L,
    )

    private fun stageAiImageSource(
        imageId: Int,
        sourceUri: String,
        filename: String,
        expectedBytes:Long=0L,
        exactReview:Boolean=false,
        maximumBytes:Long=Long.MAX_VALUE,
        cancellation:android.os.CancellationSignal?=null,
    ): AiSourceStage {
        val extension = filename.substringAfterLast('.', "").lowercase().take(10)
            .takeIf { it.matches(Regex("[a-z0-9]{1,10}")) }.orEmpty()
        val directory = File(appContext.cacheDir, if (exactReview) "owner_review_original" else "remote_ai").apply { mkdirs() }
        val target = File(directory, "image_${imageId}_${SystemClock.elapsedRealtimeNanos()}" +
            if (extension.isBlank()) "" else ".$extension")
        val provider = Uri.parse(sourceUri).authority.orEmpty().ifBlank { "local_file" }
        fun failed(code: String, cause: Throwable? = null, retryAtMs: Long = 0L): AiSourceStage {
            target.delete()
            // Never log source URIs, artwork paths, tokens or decoded content.
            Log.w("AsterionImageSource",
                "source_stage_failed provider=$provider code=$code cause=${cause?.javaClass?.simpleName.orEmpty()}")
            return AiSourceStage(errorCode = code, retryAtMs = retryAtMs)
        }
        return try {
            cancellation?.throwIfCanceled()
            val parsed = Uri.parse(sourceUri)
            // Bound the working set by available storage, never by a fixed
            // image size. Leave room for SQLite and control checkpoints.
            val reserve = 8L * 1024L * 1024L
            val available = directory.usableSpace
            if (available > 0 && expectedBytes > 0 && expectedBytes > available - reserve)
                return failed(AutomationSourcePolicy.STAGING_STORAGE)
            val original=if(AutomationSourcePolicy.isCloud(sourceUri))nexusRatingSource(imageId) else null
            fun copy(recovery:Boolean):AiSourceStage {
                val digest = MessageDigest.getInstance("SHA-256")
                val sourceStream = if(recovery){
                    nexusOriginalRecoveryReader?.invoke(imageId,parsed)
                        ?:throw ArtworkOriginalIntegrityException()
                }else if (parsed.scheme.isNullOrBlank()) {
                    File(sourceUri).inputStream()
                } else if (exactReview && AutomationSourcePolicy.isCloud(sourceUri)) {
                    nexusOriginalReader?.invoke(imageId, parsed)
                } else {
                    nexusOriginalReader?.invoke(imageId, parsed) ?: storageProvider.openInputStream(sourceUri)
                } ?: return failed("provider_returned_no_stream")
                sourceStream.use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var bytes = 0L
                        var nextSpaceCheck = 0L
                        while (true) {
                            cancellation?.throwIfCanceled()
                            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (n == 0) throw java.io.IOException("provider_zero_length_read")
                            bytes += n.toLong()
                            if (expectedBytes > 0 && bytes > expectedBytes) return failed("source_size_mismatch")
                            if (bytes > maximumBytes) return failed(OWNER_ANALYSIS_ORIGINAL_LIMIT)
                            if (bytes >= nextSpaceCheck) {
                                if (directory.usableSpace in 1..reserve) return failed(AutomationSourcePolicy.STAGING_STORAGE)
                                nextSpaceCheck = bytes + 1024L * 1024L
                            }
                            // Hash the same exact bytes already being copied to
                            // the staging file. The old separate SHA re-open
                            // could fail and lose the underlying error class.
                            digest.update(buffer, 0, n)
                            output.write(buffer, 0, n)
                        }
                    }
                }
                return if (!target.isFile || target.length() == 0L) failed("empty_source_stream")
                else if(expectedBytes>0L&&target.length()!=expectedBytes)failed("source_size_mismatch")
                else AiSourceStage(
                    file = target,
                    sha256 = digest.digest().joinToString("") { byte -> "%02x".format(byte) },
                )
            }
            try{copy(false)}catch(rejected:ArtworkOriginalIntegrityException){
                // The first body has been closed. Never append its bytes or
                // retry a different/revoked original. The app supplies only a
                // checksum-verified independent segmented recovery route.
                cancellation?.throwIfCanceled()
                if(original==null||!original.matchesRevision(nexusRatingSource(imageId))||
                    Thread.currentThread().isInterrupted||nexusOriginalRecoveryReader==null)throw rejected
                target.delete()
                copy(true)
            }
        } catch (error: android.os.OperationCanceledException) {
            target.delete();throw error
        } catch (error: InterruptedException) {
            target.delete()
            Thread.currentThread().interrupt()
            throw error
        } catch (error: SecurityException) {
            failed("permission_denied", error)
        } catch (error: java.io.FileNotFoundException) {
            failed("stale_or_missing_document", error)
        } catch (error: java.io.IOException) {
            val transport = AutomationSourcePolicy.transportProblem(sourceUri, error)
            failed(when {
                Thread.currentThread().isInterrupted -> "interrupted"
                error is ArtworkOriginalIntegrityException -> AutomationSourcePolicy.INTEGRITY
                error.message == "provider_zero_length_read" -> "provider_zero_length_read"
                else -> transport?.code ?: "provider_io_failure"
            }, error, transport?.retryAtMs ?: 0L)
        } catch (error: Exception) {
            val transport = AutomationSourcePolicy.transportProblem(sourceUri, error)
            failed(transport?.code ?: "provider_open_or_copy_failure", error, transport?.retryAtMs ?: 0L)
        }
    }

    private fun materializeRemoteImageForAi(
        imageId: Int,
        sourceUri: String,
        filename: String,
    ): File? = if (requiresAiStaging(sourceUri)) {
        stageAiImageSource(imageId, sourceUri, filename).file
    } else null

    private fun cleanupPreparedRemoteImage(payload: Map<String, Any>) {
        val staged = payload["_asterion_staged_remote_path"]?.toString()?.trim().orEmpty()
        if (staged.isBlank()) return
        runCatching {
            val file = File(staged)
            if (file.exists() && file.parentFile?.name == "remote_ai") {
                file.delete()
            }
        }
    }

    private data class VerifiedAutomationInput(val uri: String, val stage: File?, val bytes: Long?)

    private fun prepareAiPipelinePayload(payload: Map<String, Any>): Map<String, Any> =
        checkNotNull(prepareAiPipelinePayload(payload, null))

    private fun prepareAiPipelinePayload(
        payload: Map<String, Any>, exactInput: VerifiedAutomationInput?,
    ): Map<String, Any>? {
        val prepared = linkedMapOf<String, Any>()
        prepared.putAll(payload)

        val imageId = prepared["image_id"].toIntOrNullValue()
        if (exactInput != null && imageId == null) return null
        if (imageId != null) {
            val image = repository.searchByImageId(imageId)
            if (exactInput != null && image?.get("uri")?.toString() != exactInput.uri) return null
            if (image != null) {
                prepared.putIfAbsent("image_id", imageId)
                prepared.putIfAbsent("filename", image["filename"]?.toString().orEmpty())
                prepared.putIfAbsent("path", image["path"]?.toString().orEmpty())
                prepared.putIfAbsent("uri", image["uri"]?.toString().orEmpty())

                val originalUri = image["uri"]?.toString().orEmpty()
                if (exactInput != null) {
                    // This copy already passed the exact source proof. Do not
                    // reopen a path or substitute caller-provided native inputs.
                    val usable = if (requiresAiStaging(originalUri)) {
                        val stage = exactInput.stage?.takeIf { file ->
                            val length = file.length()
                            file.isFile && length > 0L &&
                                (exactInput.bytes == null || exactInput.bytes <= 0L || exactInput.bytes == length)
                        } ?: return null
                        prepared["original_uri"] = originalUri
                        prepared["remote_source_uri"] = originalUri
                        prepared["_asterion_staged_remote_path"] = stage.absolutePath
                        stage.absolutePath
                    } else {
                        prepared.remove("_asterion_staged_remote_path")
                        prepared.remove("remote_source_uri")
                        prepared["original_uri"] = originalUri
                        originalUri
                    }
                    for (key in listOf("image_uri", "uri", "path", "source_uri", "source_path", "image_path", "file_path"))
                        prepared[key] = usable
                } else if (requiresAiStaging(originalUri)) {
                    val previouslyStaged = prepared["_asterion_staged_remote_path"]
                        ?.toString()?.takeIf(String::isNotBlank)
                        ?.let { path -> File(path).takeIf { it.isFile && it.length() > 0L } }
                    val staged = previouslyStaged ?: materializeRemoteImageForAi(
                        imageId = imageId,
                        sourceUri = originalUri,
                        filename = image["filename"]?.toString().orEmpty(),
                    )
                    if (staged != null) {
                        prepared["original_uri"] = originalUri
                        prepared["remote_source_uri"] = originalUri
                        prepared["image_uri"] = staged.absolutePath
                        prepared["uri"] = staged.absolutePath
                        prepared["path"] = staged.absolutePath
                        prepared["source_path"] = staged.absolutePath
                        prepared["image_path"] = staged.absolutePath
                        prepared["file_path"] = staged.absolutePath
                        prepared["_asterion_staged_remote_path"] = staged.absolutePath
                    }
                }

                val metadata = (image["metadata"] as? Map<*, *>)?.toStringAnyMap() ?: emptyMap()
                if (metadata.isNotEmpty() && (prepared["metadata"] as? Map<*, *>) == null) {
                    prepared["metadata"] = metadata
                }
                if (prepared["tags"] !is List<*> && metadata["tags"] != null) {
                    prepared["tags"] = metadata["tags"].toStringList()
                }
            }
        }

        val normalizedTaskType = extractPipelineTaskType(prepared)
        if (normalizedTaskType in setOf("similarity_search", "duplicate_detection")) {
            val existingCandidates = (prepared["candidates"] as? List<*>)
                ?.mapNotNull { (it as? Map<*, *>)?.toStringAnyMap() }
                ?: emptyList()
            if (existingCandidates.isEmpty()) {
                val candidateLimit = prepared["candidate_limit"].toIntOrNullValue()?.coerceIn(1, 2_000)
                    ?: if (normalizedTaskType == "duplicate_detection") 800 else 600
                val candidateImageIds = (prepared["image_ids"] as? List<*>)
                    ?.mapNotNull { it.toIntOrNullValue() }
                    ?.distinct()
                    ?: emptyList()

                val candidateRows = if (candidateImageIds.isNotEmpty()) {
                    candidateImageIds.mapNotNull { id -> repository.searchByImageId(id) }
                } else {
                    val options = prepared.toQueryOptions().copy(
                        query = null,
                        fullText = null,
                        sortBy = "import_order",
                        sortDirection = "desc",
                        page = 1,
                        pageSize = 0,
                    )
                    repository.searchImages(options)
                }
                prepared["candidates"] = candidateRows.take(candidateLimit).mapNotNull { row -> row.toSemanticCandidatePayloadOrNull() }
            }
        }

        return prepared
    }

    /**
     * Generic model runners are inspection tools. Their raw predictions lack
     * verified image-region evidence and user consent; never turn them into
     * persisted canonical tags or replace manually corrected image metadata.
     * The dedicated automation workflow owns vetted writes and review state.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun applyPipelineSideEffects(requestPayload: Map<String, Any>, response: Map<String, Any>) = Unit

    private fun extractPipelineTaskType(payload: Map<String, Any>): String {
        val raw = payload["task_type"]?.toString()?.trim().orEmpty()
            .ifBlank { payload["pipeline_type"]?.toString()?.trim().orEmpty() }
        return raw
            .lowercase()
            .replace('-', '_')
            .replace(' ', '_')
            .replace(Regex("_+"), "_")
    }

    private fun extractSemanticMatches(result: Map<String, Any>): List<Map<String, Any>> {
        val direct = (result["matches"] as? List<*>)
            ?.mapNotNull { item ->
                val map = item as? Map<*, *> ?: return@mapNotNull null
                map.toStringAnyMap()
            }
            ?: emptyList()
        if (direct.isNotEmpty()) {
            return direct
        }

        val nested = (result["result"] as? Map<*, *>)?.toStringAnyMap() ?: return emptyList()
        return (nested["matches"] as? List<*>)
            ?.mapNotNull { item ->
                val map = item as? Map<*, *> ?: return@mapNotNull null
                map.toStringAnyMap()
            }
            ?: emptyList()
    }

    private fun Map<String, Any>.resultMap(): Map<String, Any> {
        return (this["result"] as? Map<*, *>)?.toStringAnyMap() ?: this
    }

    private fun Map<*, *>.toStringAnyMap(): Map<String, Any> {
        val result = linkedMapOf<String, Any>()
        this.forEach { (keyRaw, value) ->
            val key = keyRaw?.toString()?.trim().orEmpty()
            if (key.isBlank() || value == null) {
                return@forEach
            }
            result[key] = value
        }
        return result
    }

    private fun Any?.toIntOrNullValue(): Int? {
        return when (this) {
            is Number -> this.toInt()
            else -> this?.toString()?.toIntOrNull()
        }
    }

    private fun Any?.toDoubleOrNullValue(): Double? {
        return when (this) {
            is Number -> this.toDouble()
            else -> this?.toString()?.toDoubleOrNull()
        }
    }

    private fun Any?.toStringList(): List<String> {
        return when (this) {
            is List<*> -> this.mapNotNull { it?.toString()?.trim() }.filter { it.isNotBlank() }
            is String -> this.split(',', '|', ';').map { it.trim() }.filter { it.isNotBlank() }
            else -> emptyList()
        }
    }

    private fun mimeTypeFromExtension(extension: String): String {
        return when (extension.lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            "avif" -> "image/avif"
            "heif", "heic" -> "image/heic"
            "tif", "tiff" -> "image/tiff"
            else -> "application/octet-stream"
        }
    }

    private fun cleanupLegacySettings() {
        val prefs = appContext.getSharedPreferences("ailm_android", Context.MODE_PRIVATE)
        if (prefs.contains("backend_url")) {
            prefs.edit().remove("backend_url").apply()
        }
    }
}
