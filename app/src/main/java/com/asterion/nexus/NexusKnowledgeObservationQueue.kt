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
        NexusMethodologyObservationAuthority.exact(source.optString("profile"),production).forEach{walk(it,0)}
        // Some direct native products retain their actual Knowledge closure
        // within the verified studio receipt instead of the top-level record.
        for(key in listOf("geometryStudio","animationStudio","soundStudio","voiceStudio","writingStudio","signedTask")){
            val studio=production.optJSONObject(key)?:continue
            for(field in listOf("knowledge","knowledgeEvidence","knowledgePins"))walk(studio.opt(field),0)
        }
        return refs.toList()
    }
    /** Exact downstream observations are enrolled before an output becomes
     * visible. No output receipt is independent acceptance of its own work. */
    fun prepare(c:Context,id:String,bytes:ByteArray){
        require(p.uuid.matches(id))
        val row=JSONObject(bytes.toString(Charsets.UTF_8));require(row.getString("id")==id)
        val references=references(row).map{it.namespace}.distinct()
        val sha=p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
        Ledger(c).use{ledger->
            ledger.add(id,sha,references)
            if(runCatching{NexusObservedKnowledgeDiscovery.enroll(c,row,sha)}.isSuccess)ledger.domainEnrolled(id,sha)
        }
    }
    fun enqueue(c:Context,id:String,bytes:ByteArray){
        prepare(c,id,bytes)
        val sha=p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
        Ledger(c).use{ledger->
            ledger.published(id,sha)
            if(ledger.due(id,sha))dispatch(c,ledger,id,sha)
        }
    }
    private fun dispatch(c:Context,ledger:Ledger,id:String,sha:String){
        val work=OneTimeWorkRequestBuilder<NexusKnowledgeObservationWorker>().setInputData(workDataOf("id" to id,"sha" to sha))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-knowledge-observation:$id:$sha",ExistingWorkPolicy.KEEP,work)
        ledger.defer(id,sha,"dispatched",System.currentTimeMillis()+15L*60*1000)
    }
    fun signerAvailable(c:Context,namespace:String)=Ledger(c).use{it.wake(namespace)}
    fun pairedVoiceAvailable(c:Context,id:String,sha:String)=Ledger(c).use{it.wakePair(id,sha)}
    fun advance(c:Context,signal:CancellationSignal):Boolean=Ledger(c).use{ledger->
        var progressed=false
        val filter=NexusResultIndex.Filter(mediaOnly=true)
        val frontier=ledger.frontier()
        if(!frontier.second){
            val cursor=frontier.first?.let{NexusResultIndex.Cursor.decode(filter.scope(),it)}
            val page=NexusResultIndex.page(c,filter,cursor,16)
            for(id in page.items.map{it.ref.id}.distinct()){
                signal.throwIfCanceled()
                if(ledger.known(id))continue
                val raw=NexusIntegratedResults.observationReceipt(c,id)?:continue
                prepare(c,id,raw);progressed=true
            }
            if(page.next!=null||!page.incomplete){
                ledger.frontier(page.next?.encode(filter.scope()),page.next==null);progressed=true
            }
        }
        for((id,sha) in ledger.pendingDomain(8)){
            signal.throwIfCanceled()
            val raw=NexusIntegratedResults.observationReceipt(c,id)
            if(raw==null||p.hex(MessageDigest.getInstance("SHA-256").digest(raw))!=sha){ledger.deferDomain(id,sha);continue}
            if(runCatching{NexusObservedKnowledgeDiscovery.enroll(c,JSONObject(raw.toString(Charsets.UTF_8)),sha)}.isSuccess){
                ledger.domainEnrolled(id,sha);progressed=true
            }else ledger.deferDomain(id,sha)
        }
        for((id,sha) in ledger.pending(8)){
            signal.throwIfCanceled()
            val raw=NexusIntegratedResults.observationReceipt(c,id)
            val actual=raw?.let{p.hex(MessageDigest.getInstance("SHA-256").digest(it))}
            if(actual!=sha){
                ledger.defer(id,sha,if(actual==null)"waiting-publication" else "conflicting-receipt",System.currentTimeMillis()+60L*60*1000)
                continue
            }
            ledger.published(id,sha)
            dispatch(c,ledger,id,sha)
            progressed=true
        }
        progressed
    }
    internal class Ledger(c:Context):SQLiteOpenHelper(c,"nexus-knowledge-observation-ledger.db",null,4){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE observed(namespace TEXT NOT NULL, law TEXT NOT NULL, evidence TEXT NOT NULL, PRIMARY KEY(namespace,law,evidence))")
            addOutbox(db)
        }
        private fun addOutbox(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE outbox(id TEXT NOT NULL,sha TEXT NOT NULL,state TEXT NOT NULL,not_before INTEGER NOT NULL,
                domain_pending INTEGER NOT NULL DEFAULT 1,domain_after INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(id,sha))""")
            db.execSQL("CREATE INDEX observation_due ON outbox(not_before,state)")
            db.execSQL("CREATE INDEX observation_domain_pending ON outbox(domain_pending,domain_after,id)")
            db.execSQL("""CREATE TABLE observation_dependencies(id TEXT NOT NULL,sha TEXT NOT NULL,namespace TEXT NOT NULL,
                PRIMARY KEY(id,sha,namespace))""")
            db.execSQL("CREATE INDEX observation_dependency_lookup ON observation_dependencies(namespace,id,sha)")
            db.execSQL("CREATE TABLE scan_frontier(slot INTEGER PRIMARY KEY CHECK(slot=1),cursor TEXT,complete INTEGER NOT NULL)")
            db.execSQL("INSERT INTO scan_frontier VALUES(1,NULL,0)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            require(oldVersion in 1..3&&newVersion==4)
            if(oldVersion==1)addOutbox(db)else{
                if(oldVersion==2)db.execSQL("ALTER TABLE outbox ADD COLUMN domain_pending INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE outbox ADD COLUMN domain_after INTEGER NOT NULL DEFAULT 0")
                db.execSQL("DROP INDEX IF EXISTS observation_domain_pending")
                db.execSQL("CREATE INDEX observation_domain_pending ON outbox(domain_pending,domain_after,id)")
            }
        }
        fun pendingDomain(limit:Int)=readableDatabase.rawQuery("SELECT id,sha FROM outbox WHERE domain_pending=1 AND domain_after<=? ORDER BY domain_after,id LIMIT ?",
            arrayOf(System.currentTimeMillis().toString(),limit.toString())).use{r->buildList{while(r.moveToNext())add(r.getString(0) to r.getString(1))}}
        fun deferDomain(id:String,sha:String){writableDatabase.execSQL("UPDATE outbox SET domain_after=? WHERE id=? AND sha=?",
            arrayOf<Any>(System.currentTimeMillis()+30L*60*1000,id,sha))}
        fun domainEnrolled(id:String,sha:String){writableDatabase.execSQL("UPDATE outbox SET domain_pending=0 WHERE id=? AND sha=?",arrayOf(id,sha))}
        fun add(id:String,sha:String,namespaces:List<String>){
            val db=writableDatabase;db.beginTransactionNonExclusive()
            try{
                db.execSQL("INSERT OR IGNORE INTO outbox(id,sha,state,not_before) VALUES(?,?,?,0)",arrayOf(id,sha,if(namespaces.isEmpty())"not-applicable" else "prepared"))
                for(ns in namespaces)db.execSQL("INSERT OR IGNORE INTO observation_dependencies VALUES(?,?,?)",arrayOf(id,sha,ns))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun published(id:String,sha:String){
            val db=writableDatabase;db.beginTransactionNonExclusive()
            try{
                val changes=db.update("outbox",ContentValues().apply{put("state","published");put("not_before",0L)},
                    "id=? AND sha=? AND state IN ('prepared','waiting-publication')",arrayOf(id,sha))
                if(changes>0)db.rawQuery("SELECT namespace FROM observation_dependencies WHERE id=? AND sha=?",arrayOf(id,sha)).use{r->
                    while(r.moveToNext())wake(r.getString(0),id)
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun wake(ns:String,except:String=""){
            writableDatabase.execSQL("""UPDATE outbox SET not_before=0 WHERE state='awaiting-witness' AND id!=?
                AND EXISTS(SELECT 1 FROM observation_dependencies d WHERE d.id=outbox.id AND d.sha=outbox.sha AND d.namespace=?)""",arrayOf(except,ns))
        }
        fun wakePair(id:String,sha:String){
            writableDatabase.execSQL("UPDATE outbox SET not_before=0 WHERE id=? AND sha=? AND state IN ('awaiting-pair','awaiting-witness')",arrayOf(id,sha))
        }
        fun known(id:String)=readableDatabase.rawQuery("SELECT 1 FROM outbox WHERE id=? LIMIT 1",arrayOf(id)).use{it.moveToFirst()}
        fun frontier()=readableDatabase.rawQuery("SELECT cursor,complete FROM scan_frontier WHERE slot=1",null).use{
            check(it.moveToFirst());it.getString(0) to (it.getInt(1)!=0)
        }
        fun frontier(cursor:String?,complete:Boolean){
            writableDatabase.execSQL("UPDATE scan_frontier SET cursor=?,complete=? WHERE slot=1",arrayOf<Any?>(cursor,if(complete)1 else 0))
        }
        fun pending(limit:Int)=readableDatabase.rawQuery("""SELECT id,sha FROM outbox
            WHERE state NOT IN ('complete','not-applicable') AND not_before<=? ORDER BY not_before,id LIMIT ?""",
            arrayOf(System.currentTimeMillis().toString(),limit.toString())).use{r->buildList{
            while(r.moveToNext())add(r.getString(0) to r.getString(1))
        }}
        fun due(id:String,sha:String)=readableDatabase.rawQuery("""SELECT 1 FROM outbox WHERE id=? AND sha=?
            AND state NOT IN ('complete','not-applicable') AND not_before<=?""",arrayOf(id,sha,System.currentTimeMillis().toString())).use{it.moveToFirst()}
        fun defer(id:String,sha:String,state:String,time:Long){
            writableDatabase.execSQL("UPDATE outbox SET state=?,not_before=? WHERE id=? AND sha=? AND state NOT IN ('complete','not-applicable')",
                arrayOf<Any>(state,time,id,sha))
        }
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
        val power=com.azrael.pixivdumpsync.AppPower.ticket(c)
        if(!com.azrael.pixivdumpsync.AppPower.current(c,power))return Result.retry()
        val watcher=Thread{
            try{while(!Thread.currentThread().isInterrupted&&!signal.isCanceled){
                if(!com.azrael.pixivdumpsync.AppPower.current(c,power)){signal.cancel();return@Thread}
                Thread.sleep(150)
            }}catch(_:InterruptedException){}
        }.apply{isDaemon=true;start()}

        try{
            val receipt=NexusIntegratedResults.evolutionReceipt(c,id,sha,signal)
            val producer=receipt.getString("profile")
            var retry=false
            var unresolved=false
            val pairedPending=ArrayList<NexusKnowledgeObservationQueue.Ref>()
            NexusKnowledgeObservationQueue.Ledger(c).use{ledger->
                val refs=NexusKnowledgeObservationQueue.references(receipt)
                ledger.add(id,sha,refs.map{it.namespace}.distinct());ledger.published(id,sha)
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
                        when(NexusCreatorDownstreamFeedback.originalVoicePairState(c,ref,receipt)){
                            NexusCreatorDownstreamFeedback.OriginalVoicePairState.PENDING->{pairedPending.add(ref);continue}
                            NexusCreatorDownstreamFeedback.OriginalVoicePairState.UNSELECTED->continue
                            else->Unit
                        }
                        if(NexusKnowledgeFiles.current(c,ref.namespace)?.let{NexusKnowledgeFiles.canEvolveLocally(c,it)}!=true){
                            unresolved=true;continue
                        }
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
                            // Measured batches always require exact current Knowledge
                            // at the native boundary. A pending field in a successor
                            // must be triggered by a fresh exact-revision receipt,
                            // never by replaying the predecessor's production.
                            if(current.getString("revision")!=ref.revision&&
                                (law=="measured-domain"||!declaration.optBoolean("acceptsHistoricalEvidence")))continue
                            val observation=JSONObject().put("schema","nexus.knowledge-production-observation/1")
                                .put("sourceProfile",producer).put("knowledgeNamespace",ref.namespace).put("knowledgeRevision",ref.revision).put("knowledgeSha256",ref.sha)
                                .put("receiptSha256",sha).put("receipt",receipt).put("qualityAccepted",false)
                            if(law=="measured-domain"){
                                if(ref.profile=="K02"&&NexusKnowledgeFiles.binding(current)==usedPin){
                                    val nonvisual=NexusNonvisualMethodologyTrials.collect(c,current,descriptor,receipt,sha,signal)
                                    if(nonvisual!=null){
                                        if(!nonvisual.complete){unresolved=true;continue}
                                        nonvisual.evidence?.let{packet->NexusKnowledgeEvolution.apply(c,current,JSONObject()
                                            .put("operation","learn").put("law",law).put("observations",packet).put("evidence",packet.getJSONArray("evidence")),signal)}
                                        ledger.remember(ref.namespace,law,sha);continue
                                    }
                                    val trials=NexusMethodologyOutcomeTrials.collect(c,current,descriptor,receipt,sha,signal)
                                    if(trials!=null){
                                        if(!trials.complete){unresolved=true;continue}
                                        trials.evidence?.let{packet->NexusKnowledgeEvolution.apply(c,current,JSONObject()
                                            .put("operation","learn").put("law",law).put("observations",packet).put("evidence",packet.getJSONArray("evidence")),signal)}
                                        ledger.remember(ref.namespace,law,sha);continue
                                    }
                                }
                                if(ref.profile=="K03"&&NexusKnowledgeFiles.binding(current)==usedPin){
                                    val calibration=NexusThemeLightCalibration.collect(c,current,descriptor,receipt,sha,signal)
                                    if(calibration!=null){
                                        if(!calibration.complete){unresolved=true;continue}
                                        calibration.evidence?.let{packet->NexusKnowledgeEvolution.apply(c,current,JSONObject()
                                            .put("operation","learn").put("law",law).put("observations",packet).put("evidence",packet.getJSONArray("evidence")),signal)}
                                        ledger.remember(ref.namespace,law,sha);continue
                                    }
                                }
                                val witnesses=NexusProductionKnowledgeWitness.collect(c,current,descriptor,receipt,sha,signal)
                                if(witnesses!=null){
                                    // No independently available control is
                                    // an unresolved observation, not a
                                    // completed or accepted study.
                                    if(witnesses.length()==0){unresolved=true;continue}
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
                when{
                    retry->ledger.defer(id,sha,"retryable",System.currentTimeMillis()+60L*60*1000)
                    unresolved->ledger.defer(id,sha,"awaiting-witness",Long.MAX_VALUE)
                    pairedPending.isNotEmpty()->ledger.defer(id,sha,"awaiting-pair",Long.MAX_VALUE)
                    else->ledger.defer(id,sha,"complete",0)
                }
                // A pair could have completed while this worker still held
                // its previous state. Recheck after the durable deferral;
                // subsequent arrivals use the exact receipt wake.
                if(!retry&&pairedPending.any{NexusCreatorDownstreamFeedback.originalVoicePairState(c,it,receipt)!=
                        NexusCreatorDownstreamFeedback.OriginalVoicePairState.PENDING})ledger.wakePair(id,sha)
            }
            return Result.success()
        }catch(e:android.os.OperationCanceledException){return Result.retry()}
        catch(e:Exception){
            NexusKnowledgeObservationQueue.Ledger(c).use{it.defer(id,sha,"retryable",System.currentTimeMillis()+60L*60*1000)}
            return Result.retry()
        }finally{watcher.interrupt();signal.cancel()}
    }
}
