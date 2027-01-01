package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.json.JSONArray
import org.json.JSONObject

/** Failure-directed improvement observes existing genuine receipts. It is not
 * a new training campaign, an evaluator, or a new Control execution grant.
 * Distinct tested candidates and actual work failures stay evidence, not
 * proof of a shared cause or professional quality. */
internal object NexusSpecialistImprovement {
    private val p=NexusCorpusProtocol
    private val store=NexusIntegratedExecutables
    private class Ledger(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-specialist-improvement.db",null,5){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE observations(profile TEXT NOT NULL,signature TEXT NOT NULL,source TEXT NOT NULL,event TEXT NOT NULL,producer TEXT NOT NULL,receipt TEXT NOT NULL,seen INTEGER NOT NULL,body TEXT NOT NULL,PRIMARY KEY(profile,signature,source,event)) WITHOUT ROWID")
            db.execSQL("CREATE INDEX issue_profile ON observations(profile,signature,producer,seen)")
            db.execSQL("CREATE TABLE frontier(profile TEXT PRIMARY KEY,position INTEGER NOT NULL,checked INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE creative_frontier(slot INTEGER PRIMARY KEY CHECK(slot=1),updated INTEGER NOT NULL,id TEXT NOT NULL)")
            db.execSQL("INSERT INTO creative_frontier VALUES(1,0,'')")
            db.execSQL("CREATE TABLE unreadable(profile TEXT NOT NULL,trial TEXT NOT NULL,attempts INTEGER NOT NULL DEFAULT 0,next_retry INTEGER NOT NULL DEFAULT 0,state TEXT NOT NULL DEFAULT 'unreadable',PRIMARY KEY(profile,trial)) WITHOUT ROWID")
            createRetryIndex(db)
            db.execSQL("CREATE TABLE interventions(profile TEXT NOT NULL,trial TEXT NOT NULL,diagnosis TEXT NOT NULL,action TEXT NOT NULL,observed INTEGER NOT NULL,PRIMARY KEY(profile,trial,diagnosis)) WITHOUT ROWID")
            createReports(db);createLocalStudies(db)
        }
        private fun createLocalStudies(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE local_study(profile TEXT NOT NULL,signature TEXT NOT NULL,producer TEXT NOT NULL,
                basis TEXT NOT NULL,receipt TEXT NOT NULL,lab TEXT NOT NULL,state TEXT NOT NULL,result TEXT,updated INTEGER NOT NULL,
                PRIMARY KEY(profile,signature,producer)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX local_study_due ON local_study(profile,state,updated)")
        }
        private fun createReports(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE control_report(profile TEXT NOT NULL,id TEXT NOT NULL,offered INTEGER NOT NULL,disposition TEXT,acknowledged INTEGER,PRIMARY KEY(profile,id)) WITHOUT ROWID")
        }
        private fun createRetryIndex(db:SQLiteDatabase){db.execSQL("CREATE INDEX unreadable_due ON unreadable(profile,next_retry,trial)")}
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            require(oldVersion in 1..4&&newVersion==5)
            if(oldVersion==4){createLocalStudies(db);return}
            if(oldVersion==1)createReports(db)
            // Old in-progress journals attributed incomplete native E07
            // concept receipts to the downstream producer. Preserve those
            // rows as historical evidence, not current specialist diagnoses.
            // Replay only the bounded retained failure journal (never the
            // Library), which can recover a frozen ideation binding where
            // the actual work still exists. Unrecoverable rows stay held.
            if(oldVersion<3){
                val legacy=p.digest(JSONObject().put("failureCode","native-idea-incomplete").put("failureKind","native-output"))
                db.execSQL("UPDATE observations SET source='legacy-production' WHERE source='production' AND signature=?",arrayOf(legacy))
                db.execSQL("UPDATE creative_frontier SET updated=0,id='' WHERE slot=1")
            }
            db.execSQL("ALTER TABLE unreadable ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE unreadable ADD COLUMN next_retry INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE unreadable ADD COLUMN state TEXT NOT NULL DEFAULT 'unreadable'")
            createRetryIndex(db);createLocalStudies(db)
        }
    }
    private inline fun <T> read(c:Context,block:(SQLiteDatabase)->T):T{
        val helper=Ledger(c);try{return block(helper.readableDatabase)}finally{helper.close()}
    }
    private inline fun <T> write(c:Context,block:(SQLiteDatabase)->T):T{
        val helper=Ledger(c);try{val db=helper.writableDatabase;db.beginTransactionNonExclusive()
            try{val result=block(db);db.setTransactionSuccessful();return result}finally{db.endTransaction()}
        }finally{helper.close()}
    }
    private fun text(q:JSONObject,k:String):String=q.optString(k).takeIf{it.length<=256&&it.none{ch->ch.code<32}}.orEmpty()
    private fun observation(db:SQLiteDatabase,profile:String,signature:String,source:String,event:String,producer:String,receipt:String,body:JSONObject):Boolean{
        require(profile in store.profiles&&p.sha.matches(producer)&&p.sha.matches(signature)&&event.isNotBlank())
        return db.insertWithOnConflict("observations",null,ContentValues().apply{
            put("profile",profile);put("signature",signature);put("source",source);put("event",event);put("producer",producer)
            put("receipt",receipt);put("seen",System.currentTimeMillis());put("body",p.canonical(body))
        },SQLiteDatabase.CONFLICT_IGNORE)>=0
    }
    /** Actual native independent diagnosis only: unknown, unmeasured,
     * resource-limited and uncertain comparisons are not modeled as confirmed
     * capability defects. Exact failures and measured regressions each keep
     * their protected capability/condition/metric scope. */
    fun observeDiagnosis(c:Context,verified:JSONObject):Boolean{
        require(verified.optString("schema")=="asterion.verified-learning-diagnosis/1"&&verified.optBoolean("qualificationRequired")&&!verified.optBoolean("published"))
        val profile=verified.getString("profile");val candidate=verified.getString("candidateSha256");val baseline=verified.getString("baselineSha256")
        val digest=verified.getString("diagnosisDigest");val review=verified.getString("reviewDigest");val contract=verified.getString("contractDigest")
        require(listOf(candidate,baseline,digest,review,contract).all(p.sha::matches))
        val findings=verified.getJSONArray("findings")
        val actions=NexusLearningDiagnosis.actions(verified).map{a->
            JSONObject().put("id",a.getString("id")).put("kind",a.getString("kind"))
                .put("basis",a.optJSONObject("basis")?.optString("kind").orEmpty())
                .put("supportedRoute",NexusLearningDiagnosis.executable(profile,a))
                .put("components",a.optJSONArray("components")?:JSONArray())
        }
        var inserted=false
        write(c){db->
            for(i in 0 until findings.length()){
                val finding=findings.getJSONObject(i)
                if(finding.optString("kind")!="capability-comparison"||finding.optString("status") !in setOf("measured-regression","not-qualified"))continue
                val capability=text(finding,"capability");if(capability.isEmpty())continue
                val failures=finding.optJSONArray("failures")?:continue
                for(j in 0 until failures.length()){
                    val failure=failures.getJSONObject(j)
                    val reason=text(failure,"reason");val metric=text(failure,"metric");val exact=text(failure,"exact");val condition=text(failure,"stratum")
                    if(!NexusImprovementEvidencePolicy.diagnostic(reason,metric,exact))continue
                    // Exact failure words are protocol fields, not private
                    // source text. Preserve scope while refusing a guessed
                    // cause, or repeated views of one comparison.
                    val key=JSONObject().put("capability",capability).put("condition",condition).put("metric",metric).put("exact",exact).put("reason",reason)
                    val body=p.copy(key).put("source","retained-independent-review").put("candidate",candidate).put("baseline",baseline)
                        .put("diagnosis",digest).put("review",review).put("contract",contract).put("causeIdentified",false)
                        .put("actions",JSONArray(actions)).put("findingStatus",finding.getString("status"))
                    for(bound in listOf("lowerBound","upperBound"))failure.optDouble(bound,Double.NaN).takeIf(Double::isFinite)?.let{body.put(bound,it)}
                    inserted=observation(db,profile,p.digest(key),"diagnosis",candidate,baseline,digest,body)||inserted
                }
            }
        }
        if(inserted)runCatching{NexusInitiativeWorker.nudge(c,"improvement")}
        return inserted
    }
    private fun recordProduction(c:Context,row:JSONObject):Boolean{
        val profile=row.optString("profile");val producer=row.optString("producerSha");val work=row.optString("workId")
        val code=text(row,"failureCode")
        if(profile !in store.profiles||!p.sha.matches(producer)||!p.uuid.matches(work)||code.isEmpty())return false
        // A scheduler/network/resource failure is a separate operational
        // observation, not an actual output deficiency.
        val kind=NexusImprovementEvidencePolicy.production(code,text(row,"operation"))?:return false
        val receipt=row.optString("receiptSha").takeIf(p.sha::matches)?:return false
        val key=JSONObject().put("failureCode",code).put("failureKind",kind)
        if(NexusImprovementEvidencePolicy.ideation(code)){
            // Only the actual acquired E07 ideator can be attributed this
            // native concept outcome. The intended output discipline is a
            // separate context; do not aggregate it with E07 novel failures.
            val downstream=text(row,"workProfile");val target=text(row,"workProducerSha")
            if(!NexusImprovementEvidencePolicy.attributedIdeation(profile,text(row,"executionRole"),text(row,"operation"),downstream,target))return false
            key.put("operation","nativeWritingSection").put("executionRole","ideation").put("workProfile",downstream)
        }
        if(kind=="software-capability"){
            val operation=text(row,"operation");if(operation.isEmpty())return false
            key.put("operation",operation)
        }
        val body=p.copy(key).put("source","ordinary-production").put("work",work).put("producer",producer)
            .put("producerRevision",text(row,"producerRevision")).put("causeIdentified",false)
        row.optString("objective").takeIf(p.uuid::matches)?.let{id->
            body.put("objective",id)
            row.optLong("objectiveGeneration",0L).takeIf{it>0}?.let{body.put("objectiveGeneration",it)}
        }
        if(NexusImprovementEvidencePolicy.ideation(code))body.put("workProducer",row.getString("workProducerSha"))
        if(p.sha.matches(receipt))body.put("receipt",receipt)
        return write(c){observation(it,profile,p.digest(key),"production",work,producer,receipt,body)}
    }
    private fun creative(c:Context):Boolean{
        val frontier=read(c){db->db.rawQuery("SELECT updated,id FROM creative_frontier WHERE slot=1",null).use{it.moveToFirst();it.getLong(0) to it.getString(1)}}
        val rows=NexusOriginalInitiative.failureObservations(c,frontier.first,16,frontier.second)
        var progress=false
        for(row in rows){
            progress=recordProduction(c,row)||progress
            val stamp=row.getLong("updated");val id=row.getString("eventId")
            write(c){it.execSQL("UPDATE creative_frontier SET updated=?,id=? WHERE slot=1 AND (updated<? OR (updated=? AND id<?))",arrayOf<Any>(stamp,id,stamp,stamp,id))}
        }
        return progress||rows.size==16
    }
    /** Existing owner-authorized charging campaign is the only autonomous
     * intervention path here. Delivery independently replays the diagnosis,
     * selects only a unique controlled benefit, preserves its predecessor,
     * and waits for fresh teaching/review authority. No new campaign starts. */
    private fun joinCampaign(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):Boolean{
        if(!NexusInitiativePower.intensiveReady(c))return false
        val id=NexusImprovementCampaign.backgroundId(c,pin.profile)?:return false
        val before=NexusImprovementCampaign.status(c,pin.profile)?:return false
        if(before.phase !in setOf("learning","review","selecting","comparing","monitoring"))return false
        val retained=store.diagnosis(c,pin)?.getJSONObject("verification")?:return false
        signal.throwIfCanceled()
        NexusImprovementCampaign.delivered(c,pin,signal,id)?:return false
        val after=NexusImprovementCampaign.status(c,pin.profile)?:return false
        val basis=store.interventionSelection(c,pin.profile)
        if(basis?.optString("trial")==pin.sha&&basis.optString("diagnosisDigest")==retained.getString("diagnosisDigest")){
            write(c){db->db.insertWithOnConflict("interventions",null,ContentValues().apply{
                put("profile",pin.profile);put("trial",pin.sha);put("diagnosis",retained.getString("diagnosisDigest"))
                put("action",basis.getString("action"));put("observed",System.currentTimeMillis())
            },SQLiteDatabase.CONFLICT_IGNORE)}
        }
        return before.phase!=after.phase||before.id!=after.id
    }
    private data class PendingRetry(val trial:String,val attempts:Int,val nextRetry:Long)
    /** Process only exact due rows, after fresh inventory. Unavailable older
     * receipts cannot starve the ordinary cursor or another specialist. */
    private fun retryRetired(c:Context,profile:String,signal:CancellationSignal):Boolean{
        val now=System.currentTimeMillis()
        val rows=read(c){db->db.rawQuery("SELECT trial,attempts,next_retry FROM unreadable WHERE profile=? AND next_retry<=? ORDER BY next_retry,trial LIMIT ?",
            arrayOf(profile,now.toString(),NexusRetiredDiagnosisRetry.LIMIT.toString())).use{r->buildList{
                while(r.moveToNext())add(PendingRetry(r.getString(0),r.getInt(1),r.getLong(2)))
            }}}
        var changed=false
        for(row in rows){
            signal.throwIfCanceled()
            val result=try{store.retryRetiredDiagnosis(c,profile,row.trial)}catch(cancel:OperationCanceledException){throw cancel}
                catch(_:Exception){NexusRetiredDiagnosisRetry.Result.Held(NexusRetiredDiagnosisRetry.State.UNREADABLE)}
            signal.throwIfCanceled()
            val held=when(result){
                is NexusRetiredDiagnosisRetry.Result.Verified->try{
                    // Normal observer retains the historical measurement and
                    // deduplicates by exact candidate/signature. Crash before
                    // deletion only causes harmless replay, not another vote.
                    changed=observeDiagnosis(c,result.receipt)||changed
                    changed=write(c){db->db.delete("unreadable","profile=? AND trial=? AND attempts=? AND next_retry=?",
                        arrayOf(profile,row.trial,row.attempts.toString(),row.nextRetry.toString()))>0}||changed
                    null
                }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){NexusRetiredDiagnosisRetry.State.UNREADABLE}
                is NexusRetiredDiagnosisRetry.Result.Held->result.state
            }
            if(held!=null){
                val deferred=NexusRetiredDiagnosisRetry.defer(System.currentTimeMillis(),row.attempts)
                write(c){db->db.update("unreadable",ContentValues().apply{
                    put("state",held.wire);put("attempts",deferred.attempts);put("next_retry",deferred.nextRetry)
                },"profile=? AND trial=? AND attempts=? AND next_retry=?",arrayOf(profile,row.trial,row.attempts.toString(),row.nextRetry.toString()))}
            }
        }
        return changed
    }
    private data class LocalStudy(val profile:String,val signature:String,val producer:String,val basis:String,val receipt:String,val lab:String,val state:String)
    /** A local diagnostic is keyed to the exact observed deficit and actual
     * producer edition. Repeated failure receipts of the same scope don't
     * provoke repeated numerical courses on an unchanged producer. */
    private fun advanceLocalStudy(c:Context,profile:String,signal:CancellationSignal,allowIntervention:Boolean):Boolean{
        val codes=NexusImprovementEvidencePolicy.localDiagnosticCodes(profile)
        if(codes.isEmpty())return false
        var progressed=false
        val pending=read(c){db->db.rawQuery("""SELECT signature,producer,basis,receipt,lab,state FROM local_study
            WHERE profile=? AND state IN ('pending','started','paused','blocked')
            ORDER BY updated LIMIT 1""",arrayOf(profile)).use{r->
                if(r.moveToFirst())LocalStudy(profile,r.getString(0),r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5))else null
            }}
        if(pending!=null){
            signal.throwIfCanceled()
            val actual=NexusSelfTraining.retainedDeficitStudy(c,profile,pending.lab,pending.basis)
            if(actual!=null){
                val phase=actual.getString("phase")
                val state=when(phase){
                    "complete"->if(actual.optJSONObject("localMeasured")!=null)"local-measured-gain"else "no-new-local-gain"
                    "paused"->"paused"
                    "blocked"->"blocked"
                    else->"started"
                }
                // Compare exact signed observation; a polling repeat does
                // not create a fresh success or another training request.
                progressed=write(c){db->
                    val old=db.rawQuery("SELECT result FROM local_study WHERE profile=? AND signature=? AND producer=?",
                        arrayOf(profile,pending.signature,pending.producer)).use{r->if(r.moveToFirst()&&!r.isNull(0))r.getString(0)else null}
                    if(state==pending.state&&old==p.canonical(actual))false else{
                        db.execSQL("""UPDATE local_study SET state=?,result=?,updated=?
                            WHERE profile=? AND signature=? AND producer=?""",
                            arrayOf<Any>(state,p.canonical(actual),System.currentTimeMillis(),profile,pending.signature,pending.producer))
                        true
                    }
                }
                if(phase!="complete")return progressed
            }else if(pending.state=="pending"&&allowIntervention&&NexusInitiativePower.intensiveReady(c)){
                // Crash recovery between exact agenda commit and actual
                // course enrollment; an identical deterministic root rejoins.
                val current=store.current(c,profile,signal)?.binding?.sha
                if(current!=pending.producer){
                    write(c){it.execSQL("UPDATE local_study SET state='producer-changed',updated=? WHERE profile=? AND signature=? AND producer=?",
                        arrayOf<Any>(System.currentTimeMillis(),profile,pending.signature,pending.producer))}
                    return true
                }
                if(NexusSelfTraining.beginFromDeficit(c,profile,pending.basis,pending.receipt)==pending.lab)return true
                return progressed
            }
        }
        if(!allowIntervention||!NexusInitiativePower.intensiveReady(c)||!NexusSelfTraining.localStudyAvailable(c,profile))return progressed
        val placeholders=codes.joinToString(","){"?"}
        // Avoid opening a native producer when no observed compatible
        // failure needs an actual laboratory.
        val exists=read(c){db->db.rawQuery("""SELECT 1 FROM observations o WHERE o.profile=? AND o.source='production'
            AND json_extract(o.body,'$.failureKind')='native-output' AND json_extract(o.body,'$.failureCode') IN ($placeholders)
            AND NOT EXISTS(SELECT 1 FROM local_study l WHERE l.profile=o.profile AND l.signature=o.signature AND l.producer=o.producer)
            LIMIT 1""",(listOf(profile)+codes).toTypedArray()).use{it.moveToFirst()}}
        if(!exists)return progressed
        val producer=store.current(c,profile,signal)?.binding?.sha?:return progressed
        val next=read(c){db->db.rawQuery("""SELECT o.signature,o.receipt FROM observations o WHERE o.profile=? AND o.producer=?
            AND o.source='production' AND json_extract(o.body,'$.failureKind')='native-output'
            AND json_extract(o.body,'$.failureCode') IN ($placeholders)
            AND NOT EXISTS(SELECT 1 FROM local_study l WHERE l.profile=o.profile AND l.signature=o.signature AND l.producer=o.producer)
            ORDER BY o.seen,o.event LIMIT 1""",(listOf(profile,producer)+codes).toTypedArray()).use{r->
                if(r.moveToFirst())r.getString(0) to r.getString(1)else null}}?:return progressed
        signal.throwIfCanceled()
        val basis=p.digest(JSONObject().put("profile",profile).put("signature",next.first).put("producer",producer))
        val lab=java.util.UUID.nameUUIDFromBytes(p.utf8("local-deficit-study:"+profile+":"+basis)).toString()
        val admitted=write(c){db->db.insertWithOnConflict("local_study",null,ContentValues().apply{
            put("profile",profile);put("signature",next.first);put("producer",producer);put("basis",basis);put("receipt",next.second)
            put("lab",lab);put("state","pending");put("updated",System.currentTimeMillis())
        },SQLiteDatabase.CONFLICT_IGNORE)>=0}
        if(!admitted)return progressed
        // Preserve the actual retained work before asynchronous enrollment.
        // No success claim until its genuine independent local comparison.
        if(NexusInitiativePower.intensiveReady(c)&&store.current(c,profile,signal)?.binding?.sha==producer)
            NexusSelfTraining.beginFromDeficit(c,profile,basis,next.second)
        return true
    }
    fun advance(c:Context,signal:CancellationSignal,allowIntervention:Boolean=NexusInitiativePower.intensiveReady(c)):Boolean{
        signal.throwIfCanceled();var changed=try{creative(c)}catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){false}
        val pending=store.profiles.toMutableSet()
        // Independent profiles proceed even when one retained review is
        // unavailable. One paged inventory per profile per activation.
        while(pending.isNotEmpty()){
            signal.throwIfCanceled()
            val profile=read(c){db->pending.minByOrNull{p->db.rawQuery("SELECT checked FROM frontier WHERE profile=?",arrayOf(p)).use{if(it.moveToFirst())it.getLong(0)else 0L}}}?:break
            pending.remove(profile)
            val position=read(c){db->db.rawQuery("SELECT position FROM frontier WHERE profile=?",arrayOf(profile)).use{if(it.moveToFirst())it.getInt(0)else 0}}
            var next=position
            try{
                val page=store.diagnosisPage(c,profile,position,8)
                for(receipt in page.observations){
                    signal.throwIfCanceled()
                    if(receipt.optString("schema")=="nexus.unreadable-diagnosis-receipt/1"){
                        write(c){db->db.insertWithOnConflict("unreadable",null,ContentValues().apply{
                            put("profile",profile);put("trial",receipt.getString("candidateSha256"))
                            put("next_retry",NexusRetiredDiagnosisRetry.defer(System.currentTimeMillis(),0).nextRetry)
                        },SQLiteDatabase.CONFLICT_IGNORE)}
                    }else{
                        changed=observeDiagnosis(c,receipt)||changed
                        write(c){db->db.delete("unreadable","profile=? AND trial=?",arrayOf(profile,receipt.getString("candidateSha256")))}
                    }
                }
                next=page.nextRetired
                write(c){db->db.insertWithOnConflict("frontier",null,ContentValues().apply{
                    put("profile",profile);put("position",next);put("checked",System.currentTimeMillis())
                },SQLiteDatabase.CONFLICT_REPLACE)}
                for(pin in page.live){
                    signal.throwIfCanceled()
                    if(!allowIntervention||!NexusInitiativePower.intensiveReady(c))break
                    try{val advanced=joinCampaign(c,pin,signal);changed=advanced||changed}
                    catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){/* Existing signed campaign owns retry/stop. */}
                }
            }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){/* Retain this profile frontier for exact recovery. */}
            write(c){db->db.insertWithOnConflict("frontier",null,ContentValues().apply{
                put("profile",profile);put("position",next);put("checked",System.currentTimeMillis())
            },SQLiteDatabase.CONFLICT_REPLACE)}
            // Historical recovery has no path to joinCampaign and never
            // resets or advances the normal append-only retired frontier.
            changed=try{retryRetired(c,profile,signal)||changed}catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){changed}
            changed=next>position||changed
            changed=try{advanceLocalStudy(c,profile,signal,allowIntervention)||changed}
                catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();changed}
        }
        return changed
    }
    /** Scoped evidence for Control/Elysium. Repeated distinct receipts justify
     * investigating a capability, never an unsolicited code change. No raw
     * media, observations from owner chats, training originals or credentials. */
    fun query(c:Context,profile:String,offset:Int,limit:Int):JSONObject{
        require(profile in store.profiles&&offset>=0&&limit in 1..50)
        val current=runCatching{store.editions(c,profile).firstOrNull()?.sha}.getOrNull()
        return write(c){db->
        val rows=db.rawQuery("""SELECT signature,source,COUNT(DISTINCT event),COUNT(DISTINCT producer),MAX(seen) FROM observations WHERE profile=? AND source IN ('diagnosis','production')
            GROUP BY signature,source HAVING COUNT(DISTINCT event)>=2 ORDER BY MAX(seen) DESC,signature,source LIMIT ? OFFSET ?""",
            arrayOf(profile,(limit+1).toString(),offset.toString())).use{r->buildList{while(r.moveToNext()){
                add(JSONObject().put("signature",r.getString(0)).put("source",r.getString(1))
                    .put("distinctOutcomes",r.getLong(2)).put("distinctProducers",r.getLong(3)).put("observed",r.getLong(4)))
            }}}
        val output=rows.take(limit).map{row->
            val key=row.getString("signature");val source=row.getString("source")
            val evidence=db.rawQuery("SELECT body FROM observations WHERE profile=? AND signature=? AND source=? ORDER BY seen DESC,event LIMIT 8",
                arrayOf(profile,key,source)).use{r->buildList{while(r.moveToNext())add(JSONObject(r.getString(0)))}}
            val actual=evidence.first()
            val selected=if(source=="diagnosis")db.rawQuery("SELECT action FROM interventions WHERE profile=? AND trial=? AND diagnosis=?",
                arrayOf(profile,actual.getString("candidate"),actual.getString("diagnosis"))).use{if(it.moveToFirst())it.getString(0)else ""}else ""
            val producer=if(source=="diagnosis")actual.optString("baseline")else actual.optString("producer")
            val actions=actual.optJSONArray("actions")?:JSONArray()
            val unsupported=(0 until actions.length()).map(actions::getJSONObject).filter{
                it.optString("basis")=="prospectively-controlled-intervention-benefit"&&
                    it.optString("kind") in setOf("selective-refinement","component-expansion")&&!it.optBoolean("supportedRoute")
            }
            // This establishes a concrete route gap, not the cause of the
            // measured deficit. A signed independent controlled intervention
            // exists but the ordinary application cannot execute that action.
            val recoveries=if(source=="production")evidence.mapNotNull{historical->
                // Keep the correct actor (ideation vs downstream generation)
                // and exact historical work/producer binding. Successful
                // output in some other project cannot resolve this receipt.
                runCatching{NexusPersistentIntent.retainedRecovery(c,historical.optString("objective"),historical.optLong("objectiveGeneration",0),
                    historical.optString("work"),historical.optString("producer"),historical.optString("executionRole")=="ideation")}.getOrNull()
            }else emptyList()
            val allObservedRecovered=recoveries.isNotEmpty()&&recoveries.size==evidence.size&&row.getLong("distinctOutcomes")==evidence.size.toLong()
            val kind=if(allObservedRecovered)"recorded-scope-recovery-observed" else
                NexusImprovementEvidencePolicy.route(source,actual.optString("failureKind"),actual.optString("reason"),selected,unsupported.isNotEmpty())
            if(recoveries.isNotEmpty())row.put("recordedOperationalRecoveries",JSONArray(recoveries))
                .put("allRecordedOutcomesHaveScopeRecovery",allObservedRecovered).put("recoveryIsGlobalQualification",false)
            if(unsupported.isNotEmpty())row.put("unsupportedQualifiedActions",JSONArray(unsupported))
            if(source=="production")db.rawQuery("SELECT basis,receipt,lab,state,result FROM local_study WHERE profile=? AND signature=? AND producer=?",
                arrayOf(profile,key,producer)).use{study->if(study.moveToFirst())row.put("localDiagnostic",JSONObject()
                    .put("basis",study.getString(0)).put("receipt",study.getString(1)).put("lab",study.getString(2)).put("state",study.getString(3))
                    .put("actualObservation",if(study.isNull(4))JSONObject.NULL else JSONObject(study.getString(4)))
                    .put("productionQualityVerified",false).put("softwareChangeAuthorized",false))}
            row.put("latestProducer",producer)
            row.put("evidence",JSONArray(evidence)).put("route",kind).put("causeIdentified",false).put("softwareChangeAuthorized",false)
                .put("ownerApprovalRequiredForNewTraining",true).put("currentBehaviorReverified",false)
                .put("distinctOutcomesAreIndependentGroups",false).put("identicalCausalScopeEstablished",false)
                .put("currentEvaluatorAuthorityReverified",false)
                .put("recordedWholeBaselineStillCurrent",source=="diagnosis"&&current==producer)
                .apply{if(selected.isNotBlank())put("selectedAction",selected)}
            // Exact scoped report version: new evidence, changed selected
            // route or drift of the recorded baseline creates a new report.
            // Mere polling and acknowledgment never create another issue.
            val id=p.digest(JSONObject().put("profile",profile).put("report",row))
            db.insertWithOnConflict("control_report",null,ContentValues().apply{
                put("profile",profile);put("id",id);put("offered",System.currentTimeMillis())
            },SQLiteDatabase.CONFLICT_IGNORE)
            val acknowledgment=db.rawQuery("SELECT disposition FROM control_report WHERE profile=? AND id=?",arrayOf(profile,id)).use{
                if(it.moveToFirst()&&!it.isNull(0))it.getString(0)else null
            }
            row.put("reportId",id).put("communicationReceipt",acknowledgment?:JSONObject.NULL)
            if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='control_work_result'",null).use{it.moveToFirst()}){
                val result=db.rawQuery("SELECT body FROM control_work_result WHERE profile=? AND report=? ORDER BY received DESC LIMIT 1",arrayOf(profile,id)).use{if(it.moveToFirst())JSONObject(it.getString(0))else null}
                if(result!=null)row.put("controlInvestigationResult",result)
            }
            val controlJob=row.optJSONObject("controlInvestigationResult")?.optString("jobId")
            if(!controlJob.isNullOrBlank()&&db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='control_repair_progress'",null).use{it.moveToFirst()}){
                val result=db.rawQuery("SELECT body FROM control_repair_progress WHERE profile=? AND report=? AND job=? ORDER BY sequence DESC LIMIT 1",arrayOf(profile,id,controlJob)).use{if(it.moveToFirst())JSONObject(it.getString(0))else null}
                if(result!=null)row.put("controlInvestigationResult",result).put("currentPhoneBehaviorReverified",false)
            }
            row
        }
        val unavailable=db.rawQuery("SELECT state,COUNT(*) FROM unreadable WHERE profile=? GROUP BY state",arrayOf(profile)).use{r->buildMap{while(r.moveToNext())put(r.getString(0),r.getLong(1))}}
        val unreadable=listOf("unreadable","missing","live").sumOf{unavailable[it]?:0L}
        JSONObject().put("schema","nexus.specialist-improvement/1").put("profile",profile).put("issues",JSONArray(output))
            .put("unreadableRetainedReceipts",unreadable)
            .put("missingRetainedReceipts",unavailable["missing"]?:0L)
            .put("authorityHeldRetainedReceipts",unavailable["authority-held"]?:0L)
            .put("noLongerRetainedReceipts",unavailable["not-retained"]?:0L)
            .put("nextOffset",if(rows.size>limit)offset+limit else JSONObject.NULL)
        }
    }
    /** Authenticated Control delivery of its exact retained isolated source
     * investigation. This is partner-reported candidate provenance, not
     * proof that the phone runtime changed or that an improvement succeeded. */
    fun retainControlResult(c:Context,profile:String,id:String,result:JSONObject,digest:String):JSONObject=write(c){db->
        require(profile in store.profiles&&p.sha.matches(id)&&p.digest(result)==digest)
        require(db.rawQuery("SELECT 1 FROM control_report WHERE profile=? AND id=?",arrayOf(profile,id)).use{it.moveToFirst()}){"Unknown offered report"}
        db.execSQL("""CREATE TABLE IF NOT EXISTS control_work_result(profile TEXT NOT NULL,report TEXT NOT NULL,job TEXT NOT NULL,
            digest TEXT NOT NULL,body TEXT NOT NULL,received INTEGER NOT NULL,PRIMARY KEY(profile,report,job)) WITHOUT ROWID""")
        val job=result.getString("jobId")
        val prior=db.rawQuery("SELECT digest,body FROM control_work_result WHERE profile=? AND report=? AND job=?",arrayOf(profile,id,job)).use{if(it.moveToFirst())it.getString(0) to JSONObject(it.getString(1))else null}
        if(result.getString("schema")=="asterion.control.nexus-improvement-result/2"){
            // A new host result cannot replace the original native Work
            // provenance. Require the exact retained isolated candidate;
            // subsequent local source findings have independent phase receipts.
            val initial=requireNotNull(prior?.second){"Original isolated candidate receipt is missing"}
            require(initial.getString("outcome")=="isolated-candidate-verified")
            for(key in listOf("profile","reportId","project","repositoryId","repositoryRevision","sourceSnapshotDigest","indexTaskId",
                "authorizationId","jobId","resultDigest","resultState","candidateDigest"))
                require(initial.getString(key)==result.getString(key)){"Changed original source candidate"}
            val observed=JSONObject(result.getString("hostObservationJson"));val sequence=observed.getInt("sequence")
            db.execSQL("""CREATE TABLE IF NOT EXISTS control_repair_progress(profile TEXT NOT NULL,report TEXT NOT NULL,job TEXT NOT NULL,
                sequence INTEGER NOT NULL,digest TEXT NOT NULL,body TEXT NOT NULL,PRIMARY KEY(profile,report,job,sequence)) WITHOUT ROWID""")
            val previous=db.rawQuery("SELECT sequence,digest,body FROM control_repair_progress WHERE profile=? AND report=? AND job=? ORDER BY sequence DESC LIMIT 1",arrayOf(profile,id,job)).use{
                if(it.moveToFirst())Triple(it.getInt(0),it.getString(1),JSONObject(it.getString(2)))else null
            }
            if(previous!=null&&sequence<previous.first){
                val historic=db.rawQuery("SELECT digest FROM control_repair_progress WHERE profile=? AND report=? AND job=? AND sequence=?",arrayOf(profile,id,job,sequence.toString())).use{if(it.moveToFirst())it.getString(0)else null}
                require(historic==digest){"Stale or changed worker repair phase"}
                return@write JSONObject().put("profile",profile).put("reportId",id).put("jobId",job).put("resultDigest",result.getString("resultDigest"))
                    .put("qualificationReceiptDigest",result.getString("qualificationReceiptDigest")).put("receiptSha256",digest)
                    .put("authenticatedControlResultRetained",true).put("softwareChangeAuthorized",false).put("behaviorQualified",result.getBoolean("behaviorQualified"))
                    .put("currentPhoneBehaviorReverified",false)
            }
            if(previous!=null){
                require(sequence>=previous.first){"Stale worker repair phase"}
                if(sequence==previous.first)require(digest==previous.second){"Conflicting exact repair receipt"}
                val older=JSONObject(previous.third.getString("hostObservationJson"))
                require(older.getString("schema")==observed.getString("schema")){"Conflicting worker qualification type"}
                val keys=if(observed.getString("phase")=="qualification-failed")listOf("approvalDigest","packageDigest","baselineCommit","branch","failedStage","failedTest")
                    else listOf("approvalDigest","packageDigest","baselineCommit","candidateCommit","candidateTree","branch","targetBaseline","regressionBaseline","targetCandidate","regressionCandidate")
                for(key in keys)
                    require(p.canonical(JSONObject().put("value",older.get(key)))==p.canonical(JSONObject().put("value",observed.get(key)))){"Changed worker qualification scope"}
            }
            if(previous==null||sequence>previous.first)db.insertOrThrow("control_repair_progress",null,ContentValues().apply{
                put("profile",profile);put("report",id);put("job",job);put("sequence",sequence);put("digest",digest);put("body",p.canonical(result))
            })
            return@write JSONObject().put("profile",profile).put("reportId",id).put("jobId",job).put("resultDigest",result.getString("resultDigest"))
                .put("qualificationReceiptDigest",result.getString("qualificationReceiptDigest")).put("receiptSha256",digest)
                .put("authenticatedControlResultRetained",true).put("softwareChangeAuthorized",false).put("behaviorQualified",result.getBoolean("behaviorQualified"))
                .put("currentPhoneBehaviorReverified",false)
        }
        if(prior!=null&&prior.first!=digest){
            val historic=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='control_work_result_history'",null).use{it.moveToFirst()}&&
                db.rawQuery("SELECT 1 FROM control_work_result_history WHERE profile=? AND report=? AND job=? AND digest=?",arrayOf(profile,id,job,digest)).use{it.moveToFirst()}
            if(historic)return@write JSONObject().put("profile",profile).put("reportId",id).put("jobId",job).put("resultDigest",result.getString("resultDigest"))
                .put("receiptSha256",digest).put("authenticatedControlResultRetained",true).put("softwareChangeAuthorized",false).put("behaviorQualified",false)
            // Older Control editions could not validate the native objective
            // envelope and delivered "unresolved". Permit genuine improved
            // validation of exactly that same Work, never a changed candidate
            // or different source/result. Retain the former receipt as history.
            val original=prior.second
            require(original.getString("outcome")=="investigation-unresolved"&&result.getString("outcome")=="isolated-candidate-verified")
            for(key in listOf("schema","profile","reportId","project","repositoryId","repositoryRevision","sourceSnapshotDigest","indexTaskId",
                "authorizationId","jobId","resultDigest","resultState","ownerConfirmed","sourceModified","publicationAuthorized","behaviorQualified"))
                require(original.get(key)==result.get(key)){"Conflicting exact Control Work result"}
            db.execSQL("""CREATE TABLE IF NOT EXISTS control_work_result_history(profile TEXT NOT NULL,report TEXT NOT NULL,job TEXT NOT NULL,
                digest TEXT NOT NULL,body TEXT NOT NULL,received INTEGER NOT NULL,PRIMARY KEY(profile,report,job,digest)) WITHOUT ROWID""")
            db.execSQL("INSERT OR IGNORE INTO control_work_result_history SELECT profile,report,job,digest,body,received FROM control_work_result WHERE profile=? AND report=? AND job=?",arrayOf(profile,id,job))
            db.execSQL("UPDATE control_work_result SET digest=?,body=?,received=? WHERE profile=? AND report=? AND job=?",arrayOf<Any>(digest,p.canonical(result),System.currentTimeMillis(),profile,id,job))
        }
        if(prior==null)db.insertOrThrow("control_work_result",null,ContentValues().apply{
            put("profile",profile);put("report",id);put("job",job);put("digest",digest);put("body",p.canonical(result));put("received",System.currentTimeMillis())
        })
        JSONObject().put("profile",profile).put("reportId",id).put("jobId",job).put("resultDigest",result.getString("resultDigest"))
            .put("receiptSha256",digest).put("authenticatedControlResultRetained",true).put("softwareChangeAuthorized",false).put("behaviorQualified",false)
    }
    /** A communication receipt is not a diagnosis acceptance, completed
     * change or authorization to perform new work. Acknowledge only a report
     * actually offered to the signed Control peer, including an old delivery
     * after fresh evidence appeared. New versions keep independent receipts. */
    fun acknowledge(c:Context,profile:String,id:String,disposition:String):JSONObject=write(c){db->
        require(profile in store.profiles&&p.sha.matches(id)&&disposition in setOf("presented","dismissed"))
        val previous=db.rawQuery("SELECT disposition FROM control_report WHERE profile=? AND id=?",arrayOf(profile,id)).use{
            require(it.moveToFirst());if(it.isNull(0))null else it.getString(0)
        }
        val result=if(previous=="dismissed")previous else disposition
        if(result!=previous)db.update("control_report",ContentValues().apply{
            put("disposition",result);put("acknowledged",System.currentTimeMillis())
        },"profile=? AND id=?",arrayOf(profile,id))
        JSONObject().put("profile",profile).put("reportId",id).put("communicationReceipt",result)
            .put("softwareChangeAuthorized",false).put("ownerApprovalRecorded",false)
    }
}
