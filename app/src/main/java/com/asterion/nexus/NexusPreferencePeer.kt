package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

/** Receipts describe question presentation, not personal judgement. The
 * revision and exact scope prevent obsolete or fabricated questions from
 * contaminating the authority. Control chooses delivery timing; Nexus does
 * not initiate a dialogue or copy the owner's whole profile. */
internal object NexusPreferencePeer {
    private val p=NexusPreferencePeerContract
    private val model=NexusPersonalUnderstanding
    private class Notifications(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-preference-calibration-receipts.db",null,2){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE receipt(candidate TEXT NOT NULL, scope TEXT NOT NULL, disposition TEXT NOT NULL, observed INTEGER NOT NULL, PRIMARY KEY(candidate,scope)) WITHOUT ROWID")
            db.execSQL("CREATE TABLE offered(candidate TEXT NOT NULL, scope TEXT NOT NULL, revision INTEGER NOT NULL, PRIMARY KEY(candidate,scope,revision)) WITHOUT ROWID")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            require(oldVersion==1&&newVersion==2)
            db.execSQL("ALTER TABLE receipt RENAME TO prior_receipt")
            db.execSQL("CREATE TABLE receipt(candidate TEXT NOT NULL, scope TEXT NOT NULL, disposition TEXT NOT NULL, observed INTEGER NOT NULL, PRIMARY KEY(candidate,scope)) WITHOUT ROWID")
            db.execSQL("INSERT INTO receipt SELECT candidate,scope,disposition,observed FROM prior_receipt")
            db.execSQL("DROP TABLE prior_receipt")
        }
        fun prior(id:String,scope:String):String?=readableDatabase.rawQuery("SELECT disposition FROM receipt WHERE candidate=? AND scope=?",arrayOf(id,scope)).use{if(it.moveToFirst())it.getString(0)else null}
        fun offer(id:String,scope:String,revision:Long){
            writableDatabase.insertWithOnConflict("offered",null,ContentValues().apply{
                put("candidate",id);put("scope",scope);put("revision",revision)
            },SQLiteDatabase.CONFLICT_REPLACE)
        }
        fun offered(id:String,scope:String,revision:Long):Boolean=readableDatabase.rawQuery(
            "SELECT 1 FROM offered WHERE candidate=? AND scope=? AND revision=?",arrayOf(id,scope,revision.toString())
        ).use{it.moveToFirst()}
        fun save(id:String,scope:String,result:String):Boolean{
            val db=writableDatabase;db.beginTransaction()
            try{
                val previous=db.rawQuery("SELECT scope,disposition FROM receipt WHERE candidate=? AND scope=?",arrayOf(id,scope)).use{
                    if(it.moveToFirst())it.getString(0) to it.getString(1)else null}
                require(previous==null||previous.first==scope)
                // A dismissal after presentation is permissible. Never turn
                // a prior dismissal into another pending request.
                if(previous==null||previous.second=="presented"&&result!="presented")db.insertWithOnConflict("receipt",null,ContentValues().apply{
                    put("candidate",id);put("scope",scope);put("disposition",result);put("observed",System.currentTimeMillis())
                },SQLiteDatabase.CONFLICT_REPLACE)
                db.delete("offered","candidate=? AND scope=?",arrayOf(id,scope))
                db.setTransactionSuccessful();return true
            }finally{db.endTransaction()}
        }
    }
    /** The signed peer receives purpose-clarification proposals. A receipt
     * only proves presentation/disposition of a particular prepared offer;
     * genuine owner testimony must use the existing consumption mutation. */
    private class UsageReceipts(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-preference-usage-receipts.db",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE offered(authority TEXT NOT NULL,sha TEXT NOT NULL,revision INTEGER NOT NULL,
                observed INTEGER NOT NULL,PRIMARY KEY(authority,sha,revision,observed)) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE receipt(authority TEXT NOT NULL,sha TEXT NOT NULL,disposition TEXT NOT NULL,
                observed INTEGER NOT NULL,PRIMARY KEY(authority,sha)) WITHOUT ROWID""")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unsupported usage receipt migration")
        fun settled(authority:String,sha:String):Boolean = readableDatabase.rawQuery("SELECT 1 FROM receipt WHERE authority=? AND sha=?",arrayOf(authority,sha)).use{it.moveToFirst()}
        fun offer(authority:String,sha:String,revision:Long,observed:Long){
            writableDatabase.execSQL("INSERT OR IGNORE INTO offered VALUES(?,?,?,?)",arrayOf<Any>(authority,sha,revision,observed))
        }
        fun acknowledge(request:NexusPreferencePeerContract.UsageReceipt){
            val db=writableDatabase;db.beginTransactionNonExclusive()
            try{
                require(db.rawQuery("""SELECT 1 FROM offered WHERE authority=? AND sha=? AND revision=? AND observed=?""",
                    arrayOf(request.authority,request.sha,request.revision.toString(),request.observedAt.toString())).use{it.moveToFirst()})
                val previous=db.rawQuery("SELECT disposition FROM receipt WHERE authority=? AND sha=?",
                    arrayOf(request.authority,request.sha)).use{q->if(q.moveToFirst())q.getString(0)else null}
                if(previous==null||previous=="presented"&&request.disposition!="presented")
                    db.execSQL("INSERT OR REPLACE INTO receipt VALUES(?,?,?,?)",arrayOf<Any>(
                        request.authority,request.sha,request.disposition,System.currentTimeMillis()))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    private fun usageAgenda(c:Context,query:NexusPreferencePeerContract.UsageQuery):JSONObject{
        val state=model.authorityState(c)
        val authority=state.getString("knowledgeAuthority");val revision=state.getLong("revision")
        check(query.authority==null||query.authority==authority){"PREFERENCE_AUTHORITY_CONFLICT"}
        check(query.revision==null||query.revision==revision){"PREFERENCE_REVISION_CONFLICT"}
        val out=JSONArray()
        val next=UsageReceipts(c).use{db->
            val page=NexusUsageEvidence.pendingPage(c,query.limit,{Thread.currentThread().isInterrupted},query.after){sha->db.settled(authority,sha)}
            for(candidate in page.candidates){
                db.offer(authority,candidate.sourceSha,revision,candidate.lastObservedAt)
                out.put(JSONObject().put("sha256",candidate.sourceSha).put("domain",candidate.domain).put("context",JSONObject(candidate.context))
                    .put("observations",candidate.observations).put("distinctSessions",candidate.distinctSessions)
                    .put("observedAt",candidate.lastObservedAt).put("prompt",candidate.prompt)
                    .put("displayName",candidate.displayName?:JSONObject.NULL)
                    .put("optional",true).put("appreciationEstablished",false))
            }
            page.next
        }
        val latest=model.authorityState(c)
        check(latest.getString("knowledgeAuthority")==authority){"PREFERENCE_AUTHORITY_CONFLICT"}
        check(latest.getLong("revision")==revision){"PREFERENCE_REVISION_CONFLICT"}
        return state.put("schema","nexus.preference.usage-agenda/1").put("proposals",out).put("next",next?.wire()?:JSONObject.NULL)
    }
    private fun scopeKey(scope:NexusPreferencePeerContract.Scope,authority:String?=null):String{
        fun norm(s:String)=s.trim().lowercase(Locale.ROOT)
        val canonical=JSONArray().also{if(authority!=null)it.put(authority)}.put(norm(scope.domain)).put(JSONArray(scope.context.entries
            .associate{norm(it.key) to norm(it.value)}.toSortedMap().map{JSONArray().put(it.key).put(it.value)})).toString()
        return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray()).joinToString(""){"%02x".format(it.toInt()and 255)}
    }
    private fun current(c:Context,scope:NexusPreferencePeerContract.Scope,response:JSONObject):JSONObject {
        val state=model.authorityState(c)
        return p.validateCurrent(scope,response,state.getLong("revision"),state.getString("knowledgeAuthority"))
    }
    /** Old receipts lacked an authority binding. Keep them as delivery
     * suppression only, never let an old offer authorize a new receipt in a
     * replaced authority. The current prepared candidate is rechecked first. */
    private fun offerRows(c:Context,scope:NexusPreferencePeerContract.Scope,row:JSONObject):JSONObject {
        val authority=row.getString("knowledgeAuthority")
        val revision=row.getLong("revision")
        val candidates=row.getJSONArray("candidates")
        val active=JSONArray()
        val dismissed=NexusPreferenceCalibrationSession.dismissedMembers(c,authority,scope.domain,scope.context,
            List(candidates.length()){candidates.getJSONObject(it).getString("id")})
        val key=scopeKey(scope,authority)
        val oldKey=scopeKey(scope)
        Notifications(c).use{db->
            for(i in 0 until candidates.length()){
                val entry=candidates.getJSONObject(i);val id=entry.getString("id")
                if(id !in dismissed&&db.prior(id,key)==null&&db.prior(id,oldKey)==null){
                    db.offer(id,key,revision);active.put(entry)
                }
            }
        }
        current(c,scope,row.put("candidates",active))
        val session=NexusPreferenceCalibrationSession.offer(c,scope.domain,scope.context,row)
        return current(c,scope,row.put("session",session?:JSONObject.NULL))
    }
    private fun agenda(c:Context,query:NexusPreferencePeerContract.AgendaRequest):JSONObject{
        val state=model.authorityState(c)
        val authority=state.getString("knowledgeAuthority");val revision=state.getLong("revision")
        check(query.authority==null||query.authority==authority){"PREFERENCE_AUTHORITY_CONFLICT"}
        check(query.revision==null||query.revision==revision){"PREFERENCE_REVISION_CONFLICT"}
        val page=NexusPreferenceCalibrationAgenda.page(c,authority,query.after,query.limit)
        val grouped=linkedMapOf<Pair<String,String>,JSONArray>()
        fun scope(raw:String)=JSONObject(raw).let{row->row.keys().asSequence().associateWith{row.getString(it)}}
        for(prepared in page.rows){
            val key=prepared.key
            val candidate=model.calibrationAgendaCurrent(c,key.domain,key.term,authority,revision,scope(key.scope))?:continue
            if(candidate.getString("id")!=prepared.candidateId)continue
            grouped.getOrPut(key.domain to key.scope){JSONArray()}.put(candidate)
        }
        val proposals=JSONArray()
        for((key,candidates)in grouped){
            val (domain,rawScope)=key
            val context=scope(rawScope)
            val request=NexusPreferencePeerContract.Scope(domain,context,0,query.limit,authority,revision)
            val row=offerRows(c,request,JSONObject(state.toString()).put("candidates",candidates))
            if(row.getJSONArray("candidates").length()>0)proposals.put(row.put("domain",domain).put("context",JSONObject(context)))
        }
        val latest=model.authorityState(c)
        check(latest.getString("knowledgeAuthority")==authority){"PREFERENCE_AUTHORITY_CONFLICT"}
        check(latest.getLong("revision")==revision){"PREFERENCE_REVISION_CONFLICT"}
        return state.put("schema","nexus.preference.calibration-agenda/1").put("proposals",proposals)
            .put("next",page.next?.let{JSONObject().put("domain",it.domain).put("term",it.term).put("context",JSONObject(it.scope))}?:JSONObject.NULL)
    }
    /** Voluntary local Laboratory inspection uses the same prepared agenda
     * and presentation receipts, with no companion/app dependency. */
    internal fun localAgendaPage(c:Context,authority:String,revision:Long,
        after:NexusPreferencePeerContract.AgendaKey?,limit:Int):JSONObject =
        agenda(c,NexusPreferencePeerContract.AgendaRequest(authority,revision,after,limit))

    /** An explicit skip is delivery state only, not a zero or other
     * personal judgement. A confirmed answer is already committed to the
     * Knowledge authority before acknowledging the old offer. */
    internal fun localAgendaDisposition(c:Context,domain:String,context:Map<String,String>,
        authority:String,revision:Long,candidateId:String,disposition:String){
        require(disposition in setOf("skipped","answered"))
        check(model.authorityState(c).getString("knowledgeAuthority")==authority){"PREFERENCE_AUTHORITY_CONFLICT"}
        val scope=NexusPreferencePeerContract.Scope(domain,context,0,1,authority,revision)
        val key=scopeKey(scope,authority)
        Notifications(c).use{db->
            require(db.prior(candidateId,key)!=null||db.offered(candidateId,key,revision)){"Question offer changed"}
            db.save(candidateId,key,disposition)
        }
    }
    fun apply(c:Context,method:String,raw:String):JSONObject{
        val request=p.parse(raw)
        return when(method){
            p.OBJECTIVE_QUERY->NexusPersistentIntent.query(c,NexusIntentContract.query(request))
            p.OBJECTIVE_MUTATE->NexusPersistentIntent.mutate(c,NexusIntentContract.mutation(request))
            p.IMPROVEMENT_QUERY->p.improvement(request).let{NexusSpecialistImprovement.query(c,it.profile,it.offset,it.limit)}
            p.IMPROVEMENT_RECEIPT->p.improvementReceipt(request).let{
                if(it.result!=null)NexusSpecialistImprovement.retainControlResult(c,it.profile,it.reportId,it.result,checkNotNull(it.receiptSha))
                else NexusSpecialistImprovement.acknowledge(c,it.profile,it.reportId,it.disposition)
            }
            p.COMPARISON->{
                val command=p.comparison(request,System.currentTimeMillis())
                val revision=model.recordEvidenceComparison(c,command.scope.domain,command.scope.context,command.preferred,command.other,
                    "control:"+command.eventId,command.observedAt,command.expected,command.expectedAuthority,command.equal)
                JSONObject().put("revision",revision).put("eventId",command.eventId).put("equal",command.equal)
            }
            p.WORK_ASSESSMENT->p.workAssessment(request).let{query->
                current(c,query.scope,NexusPreferenceConsultation.assess(c,query))
            }
            p.WORK_COMPARISON->{
                val command=p.workComparison(request,System.currentTimeMillis())
                val revision=model.recordExactLibraryComparison(c,command.scope.domain,command.scope.context,
                    command.preferredSha,command.otherSha,"control:"+command.eventId,command.observedAt,command.expected,command.expectedAuthority,equal=command.equal){sha->
                    NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha,requireCurrent=true)
                }
                // Submitted ordinal choice is genuine owner evidence. Study
                // both existing sources, including when neither has a score.
                for(sha in listOf(command.preferredSha,command.otherSha))runCatching{
                    val w=NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha)
                    if(w!=null&&model.hasActiveExactComparison(c,w))NexusPreferenceEvidence.markLibraryChanged(c,sha)
                }
                JSONObject().put("revision",revision).put("eventId",command.eventId).put("kind",if(command.equal)"ordinal-work-equality" else "ordinal-work-comparison").put("equal",command.equal)
            }
            p.WORK_FEATURE_RATING->{
                val command=p.workFeatureRating(request,System.currentTimeMillis())
                val revision=model.recordExactLibraryFeatureRating(c,command.scope.domain,command.scope.context,command.sha,
                    NexusPersonalUnderstanding.Facet(command.role,command.key,command.value),command.featureSource,command.score,
                    "control:"+command.eventId,command.observedAt,command.expected,command.expectedAuthority){sha->
                    NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha,requireCurrent=true)
                }
                // Owner feature feedback updates factual dependencies and
                // suggested-rating projection, never the overall owner score.
                NexusPreferenceEvidence.markLibraryChanged(c,command.sha)
                JSONObject().put("revision",revision).put("knowledgeAuthority",command.expectedAuthority)
                    .put("eventId",command.eventId).put("kind","exact-work-feature-rating").put("score",command.score?:JSONObject.NULL)
            }
            p.UNKNOWN_SUBJECT_QUERY->NexusUnknownSubjectDiscovery.candidates(c,p.unknownSubjects(request))
            p.MAINTENANCE_QUERY->NexusIntentContract.maintenance(request).let{(series,character)->
                JSONObject().put("origin","maintenance").put("mode","maintenance")
                    .put("observed",NexusKnowledgeAutonomy.characterStatus(c,series,character))
            }
            p.SNAPSHOT->p.read(request).let{current(c,it,model.snapshot(c,it.domain,it.context,it.offset,it.limit))}
            p.EVIDENCE->p.evidence(request).let{query->
                val scope=query.scope
                current(c,scope,query.ids?.let{ids->model.evidenceByIds(c,scope.domain,scope.context,ids)}
                    ?:model.evidence(c,scope.domain,scope.context,scope.offset,scope.limit))
            }
            p.STATEMENT->{
                val command=p.statement(request,System.currentTimeMillis())
                val revision=model.recordStatement(c,command.scope.domain,NexusPersonalUnderstanding.Facet(command.role,command.key,command.value),command.score,
                    command.scope.context,"control:"+command.eventId,command.observedAt,command.expected,command.expectedAuthority)
                JSONObject().put("revision",revision).put("eventId",command.eventId)
            }
            p.CREATIVE_AMBITION->{
                val command=p.creativeAmbition(request,System.currentTimeMillis())
                val revision=model.recordCreativeAmbition(c,command.spec,command.occasion,command.affirmed,"control:"+command.eventId,
                    command.observedAt,command.expected,command.authority)
                // The ordinary creative worker independently studies current
                // confirmed evidence; the receipt itself launches no work.
                runCatching{NexusInitiativeWorker.nudge(c,"creative")}
                JSONObject().put("revision",revision).put("knowledgeAuthority",command.authority).put("eventId",command.eventId)
                    .put("kind","creative-ambition-confirmation").put("ambition",command.spec.id()).put("affirmed",command.affirmed)
            }
            p.CONSUMPTION->{
                val command=p.consumption(request,System.currentTimeMillis())
                val revision=model.recordExactConsumption(c,command.scope.domain,command.scope.context,command.sha,command.action,command.purpose,command.reason,
                    "control:"+command.eventId,command.observedAt,command.expected,command.authority){sha->
                    NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha,requireCurrent=true)
                }
                NexusPreferenceEvidence.markLibraryChanged(c,command.sha)
                JSONObject().put("revision",revision).put("knowledgeAuthority",command.authority).put("eventId",command.eventId)
                    .put("kind","consumption-purpose").put("purpose",command.purpose).put("score",JSONObject.NULL)
                    .put("corroboration","owner-testimony-only")
            }
            p.PROPOSITION->{
                val command=p.proposition(request,System.currentTimeMillis())
                val revision=model.recordProposition(c,command.scope.domain,NexusPersonalUnderstanding.Facet(command.role,command.key,command.value),command.affirmed,
                    command.scope.context,"control:"+command.eventId,command.observedAt,command.expected,command.expectedAuthority)
                JSONObject().put("revision",revision).put("eventId",command.eventId).put("knowledgeAuthority",command.expectedAuthority)
                    .put("kind","proposition").put("affirmed",command.affirmed)
            }
            p.RETRACT->{
                val command=p.retract(request)
                val revision=model.retract(c,"control:"+command.eventId,command.expected,command.expectedAuthority)
                JSONObject().put("revision",revision).put("eventId",command.eventId)
            }
            p.CALIBRATION->{
                val query=p.calibration(request);val scope=query.scope
                val row=current(c,scope,model.calibrationCandidates(c,scope.domain,scope.context,scope.offset,scope.limit,includeAddressed=query.voluntary))
                // Explicit owner-requested reopening is consultation only:
                // never erase dismissal, issue an unsolicited offer or create
                // another receipt. Genuine comparisons use their own protocol.
                if(query.voluntary)return current(c,scope,row.put("session",JSONObject.NULL).put("voluntary",true))
                offerRows(c,scope,row)

            }
            p.CALIBRATION_AGENDA->agenda(c,p.agenda(request))
            p.USAGE_AGENDA->usageAgenda(c,p.usageQuery(request))
            p.USAGE_RECEIPT->{
                val receipt=p.usageReceipt(request)
                check(model.authorityState(c).getString("knowledgeAuthority")==receipt.authority){"PREFERENCE_AUTHORITY_CONFLICT"}
                UsageReceipts(c).use{it.acknowledge(receipt)}
                model.authorityState(c).also{check(it.getString("knowledgeAuthority")==receipt.authority){"PREFERENCE_AUTHORITY_CONFLICT"}}
                    .put("sha256",receipt.sha).put("kind","usage-presentation-receipt")
            }
            p.CALIBRATION_RECEIPT->{
                val command=p.receipt(request)
                val authority=model.authorityState(c).getString("knowledgeAuthority")
                check(command.scope.expectedAuthority==null||command.scope.expectedAuthority==authority){"PREFERENCE_AUTHORITY_CONFLICT"}
                if(command.candidateId.startsWith("session:")){
                    require(NexusPreferenceCalibrationSession.acknowledge(c,command.scope.domain,command.scope.context,
                        command.candidateId,command.revision,command.disposition))
                    return model.authorityState(c).put("candidateId",command.candidateId).put("kind","calibration-session-receipt")
                }
                val key=scopeKey(command.scope,authority)
                val db=Notifications(c)
                try{
                    if(db.prior(command.candidateId,key)==null){
                        // This acknowledges an actual previous presentation,
                        // not permission to ask a now-stale question. The peer
                        // must recheck the current candidate before presenting
                        // it. Unrelated later ratings must not erase the fact
                        // of delivery or trigger the same interruption twice.
                        require(db.offered(command.candidateId,key,command.revision))
                    }
                    db.save(command.candidateId,key,command.disposition)
                }finally{db.close()}
                model.authorityState(c).also{check(it.getString("knowledgeAuthority")==authority){"PREFERENCE_AUTHORITY_CONFLICT"}}.put("candidateId",command.candidateId)
            }
            else->throw IllegalArgumentException("Unsupported preference method")
        }
    }
}
