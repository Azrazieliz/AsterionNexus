package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Durable meaning of a goal, separate from the producer's execution journal.
 * Explicit directions, inferred interests, and ongoing maintenance remain
 * distinguishable; no arbitrary commands, account grants, or Download
 * dispatcher. Exact worker IDs and generation fences join native outcomes. */
internal object NexusPersistentIntent {
    private val contract=NexusIntentContract
    private class Store(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-persistent-objectives.db",null,6){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE objective(id TEXT PRIMARY KEY,kind TEXT NOT NULL,origin TEXT NOT NULL,mode TEXT NOT NULL,revision INTEGER NOT NULL,generation INTEGER NOT NULL,desired TEXT NOT NULL,phase TEXT NOT NULL,due INTEGER NOT NULL,updated INTEGER NOT NULL,body TEXT NOT NULL)")
            db.execSQL("CREATE INDEX objective_due ON objective(kind,desired,due,origin,updated)")
            db.execSQL("CREATE TABLE event(id TEXT PRIMARY KEY,objective TEXT NOT NULL,body TEXT NOT NULL,revision INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE retired(work TEXT PRIMARY KEY,objective TEXT NOT NULL,generation INTEGER NOT NULL,updated INTEGER NOT NULL,nextAt INTEGER NOT NULL DEFAULT 0,producerKind TEXT NOT NULL DEFAULT 'creative',profile TEXT)")
            db.execSQL("CREATE TABLE outcome(objective TEXT NOT NULL,generation INTEGER NOT NULL,receipt TEXT NOT NULL,PRIMARY KEY(objective,generation)) WITHOUT ROWID")
            db.execSQL("CREATE TABLE rejected_attempt(objective TEXT NOT NULL,definition TEXT NOT NULL,producer TEXT NOT NULL,ideation TEXT NOT NULL,PRIMARY KEY(objective,definition,producer,ideation)) WITHOUT ROWID")
            db.execSQL("CREATE TABLE interest_scan(profile TEXT PRIMARY KEY,revision INTEGER NOT NULL,offset INTEGER NOT NULL,checked INTEGER NOT NULL,complete INTEGER NOT NULL)")
            holdReviews(db);authority(db);interestContexts(db)
        }
        private fun authority(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE objective_authority(id INTEGER PRIMARY KEY CHECK(id=1),identity TEXT NOT NULL,state_revision INTEGER NOT NULL)")
            db.execSQL("INSERT INTO objective_authority VALUES(1,?,0)",arrayOf(UUID.randomUUID().toString()))
            // Every committed objective and outcome change participates in
            // pagination fences, including autonomous native phase updates.
            for(table in listOf("objective","outcome"))for(action in listOf("INSERT","UPDATE","DELETE")){
                db.execSQL("CREATE TRIGGER objective_state_${table}_${action.lowercase()} AFTER $action ON $table BEGIN UPDATE objective_authority SET state_revision=state_revision+1 WHERE id=1; END")
            }
        }
        private fun holdReviews(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE inference_hold_review(objective TEXT PRIMARY KEY,authority TEXT NOT NULL,revision INTEGER NOT NULL) WITHOUT ROWID")
        }
        private fun interestContexts(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE interest_context_source(authority TEXT NOT NULL,profile TEXT NOT NULL,
                after_revision INTEGER NOT NULL,after_event TEXT,dependency INTEGER NOT NULL DEFAULT 0,checked INTEGER NOT NULL,
                PRIMARY KEY(authority,profile)) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE interest_context(authority TEXT NOT NULL,profile TEXT NOT NULL,scope TEXT NOT NULL,
                dirty INTEGER NOT NULL,scan_revision INTEGER NOT NULL,offset INTEGER NOT NULL,checked INTEGER NOT NULL,
                complete INTEGER NOT NULL,PRIMARY KEY(authority,profile,scope)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX interest_context_due ON interest_context(authority,complete,checked,profile,scope)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            require(oldVersion in 1..5&&newVersion==6)
            if(oldVersion==1)holdReviews(db)
            if(oldVersion<3)authority(db)
            if(oldVersion<4)interestContexts(db)else if(oldVersion==4){
                db.execSQL("ALTER TABLE interest_context_source ADD COLUMN after_event TEXT")
                db.execSQL("ALTER TABLE interest_context_source ADD COLUMN dependency INTEGER NOT NULL DEFAULT 0")
            }
            db.execSQL("ALTER TABLE retired ADD COLUMN producerKind TEXT NOT NULL DEFAULT 'creative'")
            db.execSQL("ALTER TABLE retired ADD COLUMN profile TEXT")
        }
    }
    private inline fun <T> read(c:Context,block:(SQLiteDatabase)->T):T{
        val helper=Store(c);try{return block(helper.readableDatabase)}finally{helper.close()}
    }
    private inline fun <T> write(c:Context,block:(SQLiteDatabase)->T):T{
        val helper=Store(c);try{
            val db=helper.writableDatabase;db.beginTransactionNonExclusive()
            try{val result=block(db);db.setTransactionSuccessful();return result}finally{db.endTransaction()}
        }finally{helper.close()}
    }
    private data class Authority(val identity:String,val stateRevision:Long){
        fun bind(row:JSONObject)=row.put("objectiveAuthority",identity).put("objectiveStateRevision",stateRevision)
        fun requireExpected(expected:String?,revision:Long?=null){
            check(expected==null||expected==identity){"OBJECTIVE_AUTHORITY_CONFLICT"}
            check(revision==null||revision==stateRevision){"OBJECTIVE_REVISION_CONFLICT"}
        }
    }
    private fun authority(db:SQLiteDatabase):Authority=db.rawQuery("SELECT identity,state_revision FROM objective_authority WHERE id=1",null).use{
        check(it.moveToFirst());Authority(it.getString(0),it.getLong(1)).also{row->require(UUID.fromString(row.identity).toString()==row.identity&&row.stateRevision>=0)}
    }
    private fun load(db:SQLiteDatabase,id:String):JSONObject?=db.rawQuery("SELECT body FROM objective WHERE id=?",arrayOf(id)).use{
        if(it.moveToFirst())JSONObject(it.getString(0))else null
    }
    private fun save(db:SQLiteDatabase,row:JSONObject){
        row.put("updated",System.currentTimeMillis())
        val values=ContentValues().apply{
            for(k in listOf("id","kind","origin","mode","desired","phase"))put(k,row.getString(k))
            for(k in listOf("revision","generation","due","updated"))put(k,row.getLong(k))
            put("body",row.toString())
        }
        check(db.insertWithOnConflict("objective",null,values,SQLiteDatabase.CONFLICT_REPLACE)>=0)
        if(row.optString("desired")!="inferred-hold"||row.optString("phase")=="pause-pending")
            db.delete("inference_hold_review","objective=?",arrayOf(row.getString("id")))
    }
    private fun deterministicWork(row:JSONObject):String=UUID.nameUUIDFromBytes(NexusCorpusProtocol.utf8(NexusCorpusProtocol.canonical(
        JSONObject().put("objective",row.getString("id")).put("revision",row.getLong("generation").toString())))).toString()
    private fun localRequest(row:JSONObject):Boolean=row.optString("kind")=="learning"&&
        row.optJSONObject("definition")?.optJSONObject("scope")?.optString("source")=="local-request"
    private fun retire(db:SQLiteDatabase,row:JSONObject){
        val local=localRequest(row)
        if(row.optString("kind")!="creative"&&!local)return
        val work=row.optString("workId").takeIf{it.isNotBlank()}?:deterministicWork(row)
        if(row.optString("phase")=="verified")return
        db.insertWithOnConflict("retired",null,ContentValues().apply{
            put("work",work);put("objective",row.getString("id"));put("generation",row.getLong("generation"));put("updated",System.currentTimeMillis())
            if(local){put("producerKind","local-learning");put("profile",row.getJSONObject("definition").getJSONObject("scope").getString("profile"))}
        },SQLiteDatabase.CONFLICT_IGNORE)
    }
    fun learningEnrollmentAllowed(c:Context,id:String,generation:Long,profile:String,root:String):Boolean=read(c){db->
        val row=load(db,id)?:return@read false
        localRequest(row)&&row.getLong("generation")==generation&&row.optString("desired")=="active"&&root==deterministicWork(row)&&
            row.getJSONObject("definition").getJSONObject("scope").getString("profile")==profile&&
            row.optString("workId").let{it.isEmpty()||it==root}
    }
    fun learningMayExecute(c:Context,id:String,generation:Long,profile:String,root:String):Boolean=read(c){db->
        val row=load(db,id)?:return@read false
        localRequest(row)&&row.getLong("generation")==generation&&row.optString("desired")=="active"&&
            row.optString("workId")==root&&root==deterministicWork(row)&&
            row.getJSONObject("definition").getJSONObject("scope").getString("profile")==profile
    }
    private fun definition(row:JSONObject,d:NexusIntentContract.Definition){
        row.put("kind",d.kind).put("mode",d.mode).put("definition",d.wire())
    }
    /** Exactly one owner mutation event; an old offline replay must never
     * resurrect a canceled generation. Producer phase updates do not alter
     * the owner's revision. */
    fun mutate(c:Context,request:NexusIntentContract.Mutation):JSONObject{
        // Admission is a catalogue point lookup, not an acquisition. Keep it
        // outside the objective write transaction because the Download store
        // also rechecks objective authorization while holding its own claim.
        // Exact idempotent mutation replay still works if a source changed.
        request.definition?.scope?.optJSONObject("requiredOriginal")?.let{q->
            val replay=read(c){db->authority(db).requireExpected(request.expectedAuthority);db.rawQuery("SELECT 1 FROM event WHERE id=?",arrayOf(request.event)).use{it.moveToFirst()}}
            if(!replay)requireCataloguedOriginal(c,contract.requiredOriginal(q))
        }
        request.definition?.takeIf{it.kind in NexusObjectiveProducer.kinds&&it.scope.optString("source")!="local-request"}?.let{definition->
            val replay=read(c){db->authority(db).requireExpected(request.expectedAuthority);db.rawQuery("SELECT 1 FROM event WHERE id=?",arrayOf(request.event)).use{it.moveToFirst()}}
            if(!replay)require(NexusObjectiveProducer.inspect(c,definition.kind,definition.scope).phase !in
                setOf("source-unavailable","producer-scope-changed","control-unavailable")){"EXACT_PRODUCER_SCOPE_UNAVAILABLE"}
        }
        val result=write(c){db->
            authority(db).requireExpected(request.expectedAuthority)
            val command=JSONObject().put("id",request.id).put("expectedRevision",request.expectedRevision).put("action",request.action)
                .apply{request.definition?.let{put("definition",it.wire())}}
            val oldEvent=db.rawQuery("SELECT objective,body,revision FROM event WHERE id=?",arrayOf(request.event)).use{
                if(it.moveToFirst())Triple(it.getString(0),it.getString(1),it.getLong(2))else null
            }
            if(oldEvent!=null){
                require(oldEvent.first==request.id&&NexusCorpusProtocol.same(JSONObject(oldEvent.second),command))
                return@write authority(db).bind(JSONObject().put("objectiveId",request.id).put("revision",oldEvent.third).put("duplicate",true))
            }
            val old=load(db,request.id)
            request.definition?.takeIf{it.kind in NexusObjectiveProducer.kinds&&it.scope.optString("source")!="local-request"}?.let{definition->
                // Two adopter objectives cannot emit competing pause/resume
                // requests for the same independently owned operation.
                val duplicate=db.rawQuery("""SELECT 1 FROM objective WHERE kind=? AND id<>? AND desired NOT IN ('cancelled','complete')
                    AND json_extract(body,'$.definition.scope.target')=? LIMIT 1""",
                    arrayOf(definition.kind,request.id,definition.scope.getString("target"))).use{it.moveToFirst()}
                require(!duplicate){"EXACT_PRODUCER_ALREADY_ADOPTED"}
            }
            check((old?.getLong("revision")?:0L)==request.expectedRevision){"OBJECTIVE_REVISION_CONFLICT"}
            val row=if(request.action=="create"){
                require(old==null)
                JSONObject().put("id",request.id).put("origin","explicit").put("revision",1L).put("generation",1L)
                    .put("desired","active").put("phase","pending").put("due",0L).apply{definition(this,checkNotNull(request.definition))}
            }else{
                val r=checkNotNull(old)
                val desired=r.getString("desired")
                val terminal=desired in setOf("cancelled","complete")
                when(request.action){
                    "correct"->{
                        require(desired!="cancelled")
                        val next=checkNotNull(request.definition)
                        if(r.getString("origin")!="explicit"||!NexusCorpusProtocol.same(r.getJSONObject("definition"),next.wire())||r.optString("phase") in setOf("producer-incomplete","awaiting-replacement")){
                            retire(db,r);r.remove("workId");r.remove("producerScope");r.remove("controlObserved");r.remove("receipt");r.remove("evidence");r.remove("observed");r.remove("ownerAdoptedInference");r.remove("expectedReplacement");r.remove("automaticRetry");r.remove("avoidRejected");r.remove("blockedReason");r.remove("restoredInference");r.remove("waitingSince")
                            r.put("origin","explicit").put("generation",Math.addExact(r.getLong("generation"),1L))
                                .put("desired",if(desired=="paused")"paused" else "active").put("phase","pending").put("due",0L)
                            definition(r,next)
                        }
                    }
                    "pause"->{require(!terminal);r.put("desired","paused").put("due",0L)
                        if(desired=="waiting-evidence"&&r.getString("mode")==NexusAmbitionInterests.MODE)r.put("phase","waiting-evidence-paused")
                        else if(r.getString("kind")=="creative"||r.getString("kind") in NexusObjectiveProducer.kinds)r.put("phase","pause-pending")}
                    "resume"->{require(desired in setOf("paused","inferred-hold"));r.put("due",0L)
                        if(r.optString("phase")=="waiting-evidence-paused"&&r.getString("mode")==NexusAmbitionInterests.MODE){
                            // Resuming a dormant interest does not rerun its
                            // already completed generation or invent evidence.
                            r.put("desired","waiting-evidence").put("phase","verified")
                        }else{
                            r.put("desired","active")
                            if(r.getString("origin")=="inferred")r.put("origin","explicit").put("ownerAdoptedInference",true)
                            if(r.getString("kind")=="creative")r.put("phase","paused")
                            else if(r.getString("kind") in NexusObjectiveProducer.kinds)r.put("phase","resume-pending")
                        }}

                    "cancel"->{require(!terminal);retire(db,r);r.put("desired","cancelled").put("due",0L)
                        if(r.getString("kind") in NexusObjectiveProducer.kinds)r.put("phase","cancel-pending")}
                    else->error("Unknown mutation")
                }
                r.put("revision",Math.addExact(r.getLong("revision"),1L));r
            }
            save(db,row)
            // A deliberate owner pause/resume/correction changes eligibility
            // even without another preference observation. Revisit only the
            // ambition frontier; its exact state/denial checks still govern.
            db.delete("interest_scan","profile LIKE ?",arrayOf("%:ambitions:%"))
            db.insertOrThrow("event",null,ContentValues().apply{
                put("id",request.event);put("objective",request.id);put("body",command.toString());put("revision",row.getLong("revision"))
            })
            authority(db).bind(JSONObject().put("objectiveId",request.id).put("revision",row.getLong("revision")).put("duplicate",false))
        }
        // Producer transitions occur via their own worker, not the Binder
        // response. A correction cannot launch a remote action directly.
        if(!result.optBoolean("duplicate")){
            runCatching{NexusObjectiveControlWorker.wake(c)}
            runCatching{NexusInitiativeWorker.nudge(c,"creative")};runCatching{NexusInitiativeWorker.nudge(c,"knowledge")}
            runCatching{NexusInitiativeWorker.nudge(c,"improvement")}
        }
        return result
    }
    private data class Consultation(val authority:Authority,val response:JSONObject,val historical:JSONObject?,val objective:JSONObject?)
    fun query(c:Context,q:NexusIntentContract.Query):JSONObject{
        val snapshot=read(c){db->
            val start=authority(db);start.requireExpected(q.expectedAuthority,q.expectedStateRevision)
            val rows=if(q.id!=null)listOfNotNull(load(db,q.id)?.takeIf{it.getString("kind")==q.kind}) else db.rawQuery(
                "SELECT body FROM objective WHERE kind=? ORDER BY updated DESC,id LIMIT ? OFFSET ?",
                arrayOf(q.kind,(q.limit+1).toString(),q.offset.toString())
            ).use{r->buildList{while(r.moveToNext())add(JSONObject(r.getString(0)))}}
            val response=start.bind(JSONObject().put("schema","nexus.semantic-objectives/1").put("objectives",JSONArray(rows.take(q.limit)))
                .put("nextOffset",if(rows.size>q.limit)q.offset+q.limit else JSONObject.NULL).put("receiptSemantics","historical-observation"))
            val objective=rows.singleOrNull().takeIf{q.id!=null};var historical:JSONObject?=null
            if(q.id!=null&&objective!=null){
                val outcomes=db.rawQuery("SELECT generation,receipt FROM outcome WHERE objective=? ORDER BY generation DESC LIMIT ? OFFSET ?",
                    arrayOf(q.id,(q.limit+1).toString(),q.offset.toString())).use{r->buildList{while(r.moveToNext())add(JSONObject().put("generation",r.getLong(0)).put("receipt",JSONObject(r.getString(1))))}}
                response.put("outcomes",JSONArray(outcomes.take(q.limit))).put("outcomeNextOffset",if(outcomes.size>q.limit)q.offset+q.limit else JSONObject.NULL)
                q.consultGeneration?.let{generation->historical=db.rawQuery("SELECT receipt FROM outcome WHERE objective=? AND generation=?",
                    arrayOf(q.id,generation.toString())).use{if(it.moveToFirst())JSONObject(it.getString(0))else null}}
            }
            check(authority(db)==start){"OBJECTIVE_REVISION_CONFLICT"}
            Consultation(start,response,historical,objective)
        }
        if(q.consultGeneration!=null){
            val result=if(snapshot.objective==null||snapshot.historical==null)JSONObject().put("state","no-such-retained-outcome")
                else consult(c,q,snapshot.historical)
            result.put("generation",q.consultGeneration).put("assessmentAt",System.currentTimeMillis())
                .put("mediaGrant",false).put("executionStarted",false)
            // The read-only current result probe must not splice a live
            // observation into an objective snapshot whose generation or
            // authority changed while independently consulting custody.
            read(c){db->check(authority(db)==snapshot.authority){"OBJECTIVE_REVISION_CONFLICT"}}
            snapshot.response.put("currentResult",result)
        }
        return snapshot.response
    }
    private fun consult(c:Context,q:NexusIntentContract.Query,receipt:JSONObject):JSONObject{
        if(q.kind=="creative"){
            val delivery=receipt.optJSONObject("delivery")?:return JSONObject().put("state","no-verified-delivery")
            if(!receipt.optBoolean("verifiedRetained")||!receipt.optBoolean("verifiedCloud")||receipt.optString("objective")!=q.id||
                receipt.optString("objectiveRevision")!=q.consultGeneration.toString()||receipt.optString("phase")!="finished")return JSONObject().put("state","historical-incomplete")
            val sha=delivery.getString("sha");val bytes=delivery.getLong("bytes");val location=delivery.getLong("location")
            require(NexusCorpusProtocol.sha.matches(sha)&&bytes>0&&location>0)
            val output=JSONObject().put("sha256",sha).put("bytes",bytes).put("location",location)
                .put("producerRevision",receipt.optString("producerRevision")).put("producerSha",receipt.optString("producerSha"))
            val owner=com.openlocal.office.core.FgPermanentStorage.current(c)?.takeUnless{it.paused||it.expired}
                ?:return output.put("state","current-account-unavailable")
            val registry=NexusRegistry(c);val item=registry.findLocation(location,sha)?.takeIf{it.length==bytes}
                ?:return output.put("state","selected-location-unavailable")
            val remote=registry.verifiedCloudLocations(sha).filter{it.account==owner.browser&&it.length==bytes}
            val proven=remote.any{registry.hasVerifiedCloudLocation(it.account,it.fsId,it.path,it.length,it.md5,it.sha256)}
            val retained=proven&&runCatching{registry.retainedOutput(item)}.getOrDefault(false)
            val current=com.openlocal.office.core.FgPermanentStorage.current(c)
            if(current==null||current.browser!=owner.browser||current.generation!=owner.generation||current.paused||current.expired)
                return output.put("state","current-account-changed")
            return output.put("state",if(retained)"exact-selected-location-and-current-verified-cloud-custody" else "current-custody-unconfirmed")
                .put("physicalRemoteReadPerformed",false)
        }
        if(q.kind in NexusObjectiveProducer.kinds){
            val retained=receipt.optJSONObject("producerScope")?:return JSONObject().put("state","historical-incomplete")
            val state=NexusObjectiveProducer.inspect(c,q.kind,retained)
            return JSONObject().put("state",state.phase).put("observed",state.observation)
                .put("operationCompletionObserved",state.completed).put("professionalQualityVerified",false)
        }
        if(!receipt.optBoolean("independentAdmission")||receipt.optInt("independentDownstreamWitnesses")<=0)return JSONObject().put("state","historical-incomplete")
        val namespace=receipt.getString("namespace");val sha=receipt.getString("sha256");val revision=receipt.getString("revision")
        require(NexusCorpusProtocol.uuid.matches(namespace)&&NexusCorpusProtocol.sha.matches(sha)&&NexusCorpusProtocol.sha.matches(revision))
        val result=JSONObject().put("namespace",namespace).put("sha256",sha).put("revision",revision)
        val head=NexusKnowledgeFiles.current(c,namespace)?:return result.put("state","current-head-unavailable")
        if(head.getString("sha256")!=sha||head.getString("revision")!=revision)return result.put("state","historical-edition-not-current")
        // The outcome recorded its original subject. A later correction
        // to the current objective must not retarget this historical read.
        val series=receipt.getString("series");val character=receipt.getString("character")
        require(series.matches(Regex("SE[0-9]+(?:-[0-9]+)?"))&&character.matches(Regex("CH[0-9]+(?:-[0-9]+)?")))
        val actual=NexusKnowledgeAutonomy.characterStatus(c,series,character)
        val stillExact=actual.optString("namespace")==namespace&&actual.optString("sha256")==sha&&actual.optString("revision")==revision&&
            actual.optBoolean("usable")&&!actual.optBoolean("contradicted")&&actual.optBoolean("independentAdmission")&&actual.optInt("independentDownstreamWitnesses")>0
        val latest=NexusKnowledgeFiles.current(c,namespace)
        return result.put("state",if(stillExact&&latest!=null&&latest.optString("sha256")==sha&&latest.optString("revision")==revision)
            "current-independently-admitted-character-edition" else "current-knowledge-unconfirmed")
    }
    private fun requireCataloguedOriginal(c:Context,exact:NexusIntentContract.RequiredOriginal){
        require(NexusDownloadV11Store(c).use{store->listOfNotNull(exact,exact.compositionSupport).all{store.referenceCatalogueMatches(it.work,it.member,it.sha256,it.bytes)}}){
            "REQUIRED_ORIGINAL_NOT_CATALOGUED_OR_UNSUPPORTED"
        }
    }
    /** Bound each ordinary tick by independent explicit/inferred queues. A
     * blocked explicit objective may defer without starving unrelated genuine
     * interests; an inferred objective never displaces the explicit first turn. */
    private fun next(c:Context,kind:String,origin:String?=null):JSONObject?=read(c){db->
        val where=if(origin==null)""else " AND origin=?"
        val args=listOf(kind,System.currentTimeMillis().toString())+listOfNotNull(origin)
        db.rawQuery("""SELECT body FROM objective WHERE kind=? AND due<=?
            AND desired='active'$where ORDER BY CASE origin WHEN 'explicit' THEN 0 ELSE 1 END,due,updated,id LIMIT 1""",
            args.toTypedArray()).use{if(it.moveToFirst())JSONObject(it.getString(0))else null}}

    /** The producer's deterministic enqueue is safe before the second
     * journal commits, but actual execution is not. A crash during enrollment
     * can leave a producer row visible before the owner objective binds it or
     * verifies the exact replacement pair. Do not start that orphan; rejoin
     * the same deterministic enrollment first. */
    private fun executionBound(row:JSONObject,revision:String):Boolean=
        row.getLong("generation").toString()==revision&&row.getString("desired")=="active"&&
            !row.has("expectedReplacement")&&row.optString("workId")==deterministicWork(row)
    /** This is the exact current signed owner intent, not the producer's
     * claim that an unspecific reference might help. Never authorize a
     * reference until the exact generation's deterministic work is bound. */
    fun requiredOriginal(c:Context,id:String,revision:String):JSONObject?=read(c){db->
        val row=load(db,id)?:return@read null
        if(!executionBound(row,revision)||row.optString("origin")!="explicit"||row.optBoolean("ownerAdoptedInference")||
            row.optString("kind")!="creative"||row.optString("mode")!="once")return@read null
        val scope=row.getJSONObject("definition").getJSONObject("scope")
        if(scope.optString("profile") !in setOf("E01","E02","E03","E04"))return@read null
        scope.optJSONObject("requiredOriginal")?.let{contract.requiredOriginal(it).wire()}
    }
    fun mayExecute(c:Context,id:String,revision:String):Boolean{
        val row=read(c){db->load(db,id)}?:return false
        if(!executionBound(row,revision))return false
        if(row.optString("origin")=="inferred")when(stillSupported(c,row)){
            Support.CHANGED->{
                update(c,row){it.put("desired","inferred-hold").put("phase","pause-pending").put("due",0L)}
                runCatching{NexusObjectiveControlWorker.wake(c)}
                return false
            }
            Support.RETRY->return false
            Support.CURRENT->Unit
        }
        return read(c){db->load(db,id)?.let{executionBound(it,revision)&&explicitAmbitionConflict(db,it)==null}==true}
    }
    /** A visual producer can be replaced between objective enrollment and
     * its ordinary job's own admission. Revalidate the actual admitted pair
     * before execution; do not silently repeat a rejected automatic trial.
     * An explicit owner correction can deliberately retry the same edition. */
    fun mayUseProducer(c:Context,id:String,revision:String,producerSha:String,ideationSha:String):Boolean{
        require(NexusCorpusProtocol.sha.matches(producerSha)&&(ideationSha.isEmpty()||NexusCorpusProtocol.sha.matches(ideationSha)))
        val row=read(c){db->load(db,id)}?:return false
        if(!executionBound(row,revision))return false
        if(!row.optBoolean("automaticRetry")&&!avoidsRecurringRejected(row))return true
        if(!rejectedPair(c,row,producerSha,ideationSha))return true
        if(avoidsRecurringRejected(row)&&!row.optBoolean("automaticRetry")){
            // This recurring occurrence has not actually failed. Keep its
            // goal active and withdraw only this now-ineligible enrollment.
            // A later acquired pair can resume without the owner supervising it.
            waitForRecurringProducer(c,row,row.getString("workId"),producerSha,ideationSha)
            return false
        }
        update(c,row){it.put("desired","paused").put("phase","pause-pending").put("due",0L)
            .put("blockedReason","previously tested producer selected again")
            .put("observed",JSONObject().put("producerSha",producerSha).put("ideationProducerSha",ideationSha).put("outcome","automatic-retry-refused"))}
        runCatching{NexusObjectiveControlWorker.wake(c)}
        return false
    }
    /** Existing recurring rows may already have completed a generation
     * before this implementation. A real verified prior output is sufficient
     * to recognize such a continuation without manufacturing a new event. */
    internal fun avoidsRecurringRejected(row:JSONObject):Boolean=row.optString("kind")=="creative"&&row.optString("mode") in setOf("recurring",NexusAmbitionInterests.MODE)&&
        (row.optBoolean("avoidRejected")||row.optJSONObject("receipt")?.let{
            it.optString("phase")=="finished"&&it.optBoolean("verifiedRetained")&&it.optBoolean("verifiedCloud")
        }==true)
    private fun rejectedPair(db:SQLiteDatabase,row:JSONObject,producer:String,ideation:String):Boolean=
        db.rawQuery("SELECT 1 FROM rejected_attempt WHERE objective=? AND definition=? AND producer=? AND ideation=?",
            arrayOf(row.getString("id"),NexusCorpusProtocol.digest(row.getJSONObject("definition")),producer,ideation)).use{it.moveToFirst()}
    private fun rejectedPair(c:Context,row:JSONObject,producer:String,ideation:String):Boolean=
        read(c){rejectedPair(it,row,producer,ideation)}

    /** Probe the same actual acquired edition selected by ordinary enqueue.
     * This is only an admission check and never substitutes another producer.
     * The exact enrolled pair is rechecked separately after a selection race. */
    private fun recurringPairs(c:Context,row:JSONObject,signal:CancellationSignal):List<NexusInferredCreativeRoutes.Pairing>{
        val profile=row.getJSONObject("definition").getJSONObject("scope").getString("profile")
        val informed=row.has("evidence")&&(row.optString("origin")=="inferred"||row.optBoolean("ownerAdoptedInference"))
        if(informed)return NexusOriginalInitiative.availableInferredPairs(c,profile,signal)
        signal.throwIfCanceled()
        val pin=if(profile in setOf("E01","E02","E03","E04"))NexusOrdinaryVisualEdition.open(c,profile,signal)
            else NexusControlAssetWork.general(c,profile)
        require(pin.kind=="integrated"&&pin.profile==profile)
        NexusIntegratedExecutables.retained(c,pin)
        return listOf(NexusInferredCreativeRoutes.Pairing(pin.sha,""))
    }
    private fun deferRecurringProducer(c:Context,row:JSONObject,producer:String,ideation:String):Boolean=
        update(c,row){it.put("phase","awaiting-replacement").put("due",System.currentTimeMillis()+900_000L)
            .put("observed",JSONObject().put("outcome","known-pair-not-repeated").put("producerSha",producer)
                .put("ideationProducerSha",ideation).put("actualAttempt",false))}
    /** A selector rollback between the cheap admission check and the ordinary
     * producer's binding cannot run a previously failed pair. Retire that
     * unexecuted deterministic work, never count it as another failure.
     * The next occurrence retains the same definition and existing verified
     * history. Wait before probing again to avoid spinning on the same pair. */
    private fun waitForRecurringProducer(c:Context,row:JSONObject,work:String,producer:String,ideation:String):Boolean{
        val changed=write(c){db->
            val live=current(db,row)
            fun retireUnexecuted(){
                db.insertWithOnConflict("retired",null,ContentValues().apply{
                    put("work",work);put("objective",row.getString("id"));put("generation",row.getLong("generation"));put("updated",System.currentTimeMillis())
                },SQLiteDatabase.CONFLICT_IGNORE)
            }
            if(live==null){
                val newer=load(db,row.getString("id"))
                // Preserve an owner pause of this same generation. A
                // correction/cancellation that displaced the old enrollment
                // cannot leave behind an unbound producer row.
                if(deterministicWork(row)==work&&(newer==null||newer.getLong("generation")!=row.getLong("generation")||
                        newer.optString("desired")=="cancelled")){retireUnexecuted();return@write true}
                return@write false
            }
            if(!avoidsRecurringRejected(live)||live.optBoolean("automaticRetry")||
                deterministicWork(live)!=work||!rejectedPair(db,live,producer,ideation))return@write false
            retireUnexecuted()
            live.put("generation",Math.addExact(live.getLong("generation"),1L)).put("phase","awaiting-replacement")
                .put("due",System.currentTimeMillis()+900_000L).put("observed",JSONObject().put("outcome","known-pair-not-repeated")
                    .put("producerSha",producer).put("ideationProducerSha",ideation).put("actualAttempt",false))
            live.remove("workId");save(db,live);true
        }
        if(changed)runCatching{NexusObjectiveControlWorker.wake(c)}
        return changed
    }
    private fun current(db:SQLiteDatabase,row:JSONObject):JSONObject?=load(db,row.getString("id"))?.takeIf{
        it.getLong("generation")==row.getLong("generation")&&it.getLong("revision")==row.getLong("revision")&&it.getString("desired")==row.getString("desired")
    }
    private fun update(c:Context,old:JSONObject,block:(JSONObject)->Unit):Boolean=write(c){db->
        val live=current(db,old)?:return@write false;block(live);save(db,live);true
    }
    private fun deferred(c:Context,row:JSONObject,phase:String,minutes:Long){
        update(c,row){it.put("phase",phase).put("due",System.currentTimeMillis()+minutes*60_000L)}
    }
    private fun receipt(c:Context,row:JSONObject,result:JSONObject):Boolean=write(c){db->
        val live=current(db,row)?:return@write false
        require(live.getString("desired")=="active")
        val generation=live.getLong("generation")
        val prior=live.optJSONObject("receipt")
        // A maintenance check of the exact same revision is not another
        // achievement. Record the next verified revision once, never a polling
        // loop of duplicate receipts.
        if(live.getString("mode")=="maintenance"&&prior?.optString("sha256")==result.optString("sha256")&&prior?.optString("revision")==result.optString("revision")){
            live.put("due",System.currentTimeMillis()+900_000L);save(db,live);return@write false
        }
        // Preserve the actual outcome of this retry as a scoped observation
        // for Elysium: the same objective was completed by a different native
        // producer pair. This is not a matched independent capability test,
        // causal diagnosis, owner acceptance or permission to train.
        val verified=JSONObject(result.toString())
        if(live.optBoolean("automaticRetry")&&live.getString("kind")=="creative"){
            val previous=db.rawQuery("SELECT generation,receipt FROM outcome WHERE objective=? AND generation=?",
                arrayOf(live.getString("id"),(generation-1L).toString())).use{
                if(it.moveToFirst())it.getLong(0) to JSONObject(it.getString(1))else null
            }
            previous?.let{(earlier,failed)->
                val definition=NexusCorpusProtocol.digest(live.getJSONObject("definition"))
                val producer=failed.optString("producerSha");val idea=failed.optString("ideationProducerSha")
                val rejected=db.rawQuery("SELECT 1 FROM rejected_attempt WHERE objective=? AND definition=? AND producer=? AND ideation=?",
                    arrayOf(live.getString("id"),definition,producer,idea)).use{it.moveToFirst()}
                if(rejected)recoveryWitness(earlier,failed,generation,verified,definition)?.let{verified.put("recovery",it)}
            }
        }
        db.insertWithOnConflict("outcome",null,ContentValues().apply{
            put("objective",live.getString("id"));put("generation",generation);put("receipt",verified.toString())
        },SQLiteDatabase.CONFLICT_IGNORE)
        live.put("receipt",verified).put("phase","verified");live.remove("observed");live.remove("expectedReplacement");live.remove("automaticRetry")
        when(live.getString("mode")){
            "once"->live.put("desired","complete").put("due",0L)
            NexusAmbitionInterests.MODE->{
                // No scheduled interval or production count is inferred.
                // Even a verified native original supplies no new taste or
                // ambition evidence. Another generation needs genuinely new
                // applicable confirmation after this actual completion.
                if(live.getString("origin")=="inferred")live.put("desired","waiting-evidence").put("waitingSince",System.currentTimeMillis()).put("due",0L)
                else live.put("desired","complete").put("due",0L)
            }
            "recurring"->{
                val interval=live.getJSONObject("definition").getLong("intervalMs")
                live.put("generation",Math.addExact(generation,1L)).put("phase","pending")
                    .put("due",Math.addExact(System.currentTimeMillis(),interval)).put("avoidRejected",true).remove("workId")
            }
            else->live.put("generation",Math.addExact(generation,1L)).put("due",System.currentTimeMillis()+900_000L)
        }
        save(db,live)
        db.delete("interest_scan","profile LIKE ?",arrayOf("%:ambitions:%"))
        true
    }
    /** A changed acquired pair may complete the exact task it previously
     * failed. This observed downstream consequence is distinct from a new
     * edition's numerical qualification and from actual owner appreciation. */
    internal fun recoveryWitness(priorGeneration:Long,prior:JSONObject,generation:Long,next:JSONObject,definition:String):JSONObject?{
        val before=prior.optString("producerSha");val after=next.optString("producerSha")
        val earlyIdea=prior.optString("ideationProducerSha");val lateIdea=next.optString("ideationProducerSha")
        val outcome=next.optJSONObject("result")?:return null
        val delivery=next.optJSONObject("delivery")?:return null
        val original=delivery.optString("sha")
        if(priorGeneration<1||generation<=priorGeneration||generation-priorGeneration!=1L||
            !NexusCorpusProtocol.sha.matches(definition)||prior.optString("outcome")!="incomplete"||
            prior.optString("phase")!="unfinished"||next.optString("phase")!="finished"||
            !next.optBoolean("verifiedRetained")||!next.optBoolean("verifiedCloud")||
            !NexusCorpusProtocol.sha.matches(before)||!NexusCorpusProtocol.sha.matches(after)||
            !NexusCorpusProtocol.sha.matches(original)||delivery.optLong("bytes")<=0||
            (earlyIdea.isNotEmpty()&&!NexusCorpusProtocol.sha.matches(earlyIdea))||
            (lateIdea.isNotEmpty()&&!NexusCorpusProtocol.sha.matches(lateIdea))||
            before==after&&earlyIdea==lateIdea||
            !NexusCorpusProtocol.uuid.matches(prior.optString("id"))||
            !NexusCorpusProtocol.uuid.matches(next.optString("id"))||prior.optString("id")==next.optString("id")||
            !NexusCorpusProtocol.uuid.matches(prior.optString("objective"))||prior.optString("objective")!=next.optString("objective")||
            prior.optString("objectiveRevision")!=priorGeneration.toString()||
            next.optString("objectiveRevision")!=generation.toString())return null
        return JSONObject().put("schema","nexus.objective-recovery/1").put("definitionDigest",definition)
            .put("priorGeneration",priorGeneration).put("generation",generation)
            .put("priorWork",prior.optString("id")).put("work",next.optString("id"))
            .put("priorProducer",before).put("producer",after)
            .put("priorIdeation",earlyIdea).put("ideation",lateIdea)
            .put("failedOutcomeDigest",NexusCorpusProtocol.digest(prior))
            .put("nativeResultDigest",NexusCorpusProtocol.digest(outcome)).put("verifiedOriginal",original)
            .put("outcome","same-objective-completed").put("independentQualification",false)
            .put("causalClaim",false).put("ownerAccepted",false)
    }
    /** Exact point consultation of two already recorded generations. An
     * ordinary failure can be reported as operationally recovered only if
     * the same-definition successor witness was actually committed, rather
     * than because another specialist edition happens to exist. */
    fun retainedRecovery(c:Context,objective:String,priorGeneration:Long,work:String,producer:String,ideation:Boolean):JSONObject?{
        if(!NexusCorpusProtocol.uuid.matches(objective)||!NexusCorpusProtocol.uuid.matches(work)||
            !NexusCorpusProtocol.sha.matches(producer)||priorGeneration !in 1 until Long.MAX_VALUE)return null
        return read(c){db->
            val rows=db.rawQuery("SELECT generation,receipt FROM outcome WHERE objective=? AND generation IN (?,?) ORDER BY generation",
                arrayOf(objective,priorGeneration.toString(),(priorGeneration+1).toString())).use{r->buildList{
                    while(r.moveToNext())add(r.getLong(0) to JSONObject(r.getString(1)))}}
            if(rows.size!=2)return@read null
            val (oldGeneration,old)=rows[0];val (newGeneration,next)=rows[1]
            checkedRetainedRecovery(oldGeneration,old,newGeneration,next,work,producer,ideation)
        }
    }
    internal fun checkedRetainedRecovery(oldGeneration:Long,old:JSONObject,newGeneration:Long,next:JSONObject,
                                        work:String,producer:String,ideation:Boolean):JSONObject?{
        val recorded=next.optJSONObject("recovery")?:return null
        if(old.optString("id")!=work||!NexusCorpusProtocol.sha.matches(producer)||
            old.optString(if(ideation)"ideationProducerSha" else "producerSha")!=producer)return null
        val independentlyRebuilt=recoveryWitness(oldGeneration,old,newGeneration,next,recorded.optString("definitionDigest"))?:return null
        return recorded.takeIf{NexusCorpusProtocol.same(it,independentlyRebuilt)}
    }
    /** A terminal failure is a real observation, not a successfully
     * completed objective. Revisit only when a genuinely different acquired
     * producer combination becomes available; rollback to a failed pair does
     * not repeat the same numerical/creative attempt. */
    private fun rejected(c:Context,row:JSONObject,status:JSONObject):Boolean=write(c){db->
        val live=current(db,row)?:return@write false
        val id=live.getString("id");val generation=live.getLong("generation")
        val digest=NexusCorpusProtocol.digest(live.getJSONObject("definition"))
        val producer=status.optString("producerSha")
        val ideation=status.optString("ideationProducerSha")
        require(NexusCorpusProtocol.sha.matches(producer))
        db.insertWithOnConflict("rejected_attempt",null,ContentValues().apply{
            put("objective",id);put("definition",digest);put("producer",producer);put("ideation",ideation)
        },SQLiteDatabase.CONFLICT_IGNORE)
        val failed=JSONObject(status.toString()).put("outcome","incomplete")
        db.insertWithOnConflict("outcome",null,ContentValues().apply{
            put("objective",id);put("generation",generation);put("receipt",failed.toString())
        },SQLiteDatabase.CONFLICT_IGNORE)
        val fallback=NexusInferredCreativeRoutes.Pairing(
            if(status.optBoolean("replacementProducerAvailable"))status.optString("replacementProducerSha")else producer,
            if(status.optBoolean("replacementIdeationAvailable"))status.optString("replacementIdeationProducerSha")else ideation)
        val listed=status.optJSONArray("alternativeProducerRoutes")
        // Inferred objective recovery uses the actually acquired route
        // opportunities, which can include a different independent route
        // on the same producer. An explicitly commanded job keeps the
        // previous exact replacement-edition policy.
        val available=if(listed!=null)(0 until listed.length()).mapNotNull{index->
            val route=listed.optJSONObject(index)?:return@mapNotNull null
            if(route.optBoolean("independentlyQualified",true))null
            else NexusInferredCreativeRoutes.Pairing(route.optString("producer"),route.optString("ideation"))
        }else if(status.optBoolean("replacementIdeationAvailable")&&fallback.ideation.isEmpty())emptyList()else listOf(fallback)
        val selected=available.firstOrNull{route->
            (route.producer!=producer||route.ideation!=ideation)&&NexusCorpusProtocol.sha.matches(route.producer)&&
                (route.ideation.isEmpty()||NexusCorpusProtocol.sha.matches(route.ideation))&&
                !db.rawQuery("SELECT 1 FROM rejected_attempt WHERE objective=? AND definition=? AND producer=? AND ideation=?",
                    arrayOf(id,digest,route.producer,route.ideation)).use{it.moveToFirst()}
        }
        val nextProducer=selected?.producer.orEmpty();val nextIdeation=selected?.ideation.orEmpty()
        val eligible=selected!=null
        live.put("observed",failed)
        if(eligible){
            live.put("generation",Math.addExact(generation,1L)).put("phase","pending").put("due",0L).put("automaticRetry",true)
                .put("expectedReplacement",JSONObject().put("producer",nextProducer).put("ideation",nextIdeation));live.remove("workId")
        }else live.put("phase","producer-incomplete").put("due",System.currentTimeMillis()+900_000L)
        save(db,live);eligible
    }
    private data class Retired(val work:String,val objective:String,val generation:Long,val kind:String,val profile:String?)
    private fun retired(c:Context):Retired?=read(c){db->db.rawQuery("SELECT work,objective,generation,producerKind,profile FROM retired WHERE nextAt<=? ORDER BY updated LIMIT 1",
        arrayOf(System.currentTimeMillis().toString())).use{if(it.moveToFirst())Retired(it.getString(0),it.getString(1),it.getLong(2),it.getString(3),if(it.isNull(4))null else it.getString(4))else null}}
    /** Small independent control reconciliation, also allowed when the
     * device is foreground or master power is OFF. This never begins work. */
    fun advanceControl(c:Context):Boolean{
        retired(c)?.let{retired->
            try{
                if(retired.kind=="local-learning")NexusSelfTraining.pauseOwnedObjective(c,checkNotNull(retired.profile),retired.work,retired.objective,retired.generation)
                else NexusOriginalInitiative.withdrawObjective(c,retired.work)
                write(c){it.delete("retired","work=?",arrayOf(retired.work))}
            }catch(_:Exception){write(c){db->db.execSQL("UPDATE retired SET nextAt=? WHERE work=?",arrayOf<Any>(System.currentTimeMillis()+30_000L,retired.work))}}
            return true
        }
        val paused=read(c){db->db.rawQuery("SELECT body FROM objective WHERE kind='creative' AND desired IN ('paused','inferred-hold') AND phase='pause-pending' AND due<=? ORDER BY updated LIMIT 1",arrayOf(System.currentTimeMillis().toString())).use{
            if(it.moveToFirst())JSONObject(it.getString(0))else null}}
        if(paused!=null){
            return try{
                NexusOriginalInitiative.pauseObjective(c,paused.optString("workId").takeIf{it.isNotBlank()}?:deterministicWork(paused))
                update(c,paused){it.put("phase",if(it.getString("desired")=="inferred-hold")"evidence-withdrawn" else if(it.has("blockedReason"))"producer-incomplete" else "paused")}
            }catch(_:Exception){update(c,paused){it.put("due",System.currentTimeMillis()+30_000L)}}
        }
        // These are controls on adopted already-authorized producer
        // operations, not a second acquisition or learning dispatcher.
        val auxiliary=read(c){db->db.rawQuery("""SELECT body FROM objective WHERE kind IN ('learning','research','acquisition')
            AND phase IN ('pause-pending','cancel-pending') AND due<=? ORDER BY due,updated,id LIMIT 1""",
            arrayOf(System.currentTimeMillis().toString())).use{if(it.moveToFirst())JSONObject(it.getString(0))else null}}
        if(auxiliary!=null){
            try{
                val action=if(auxiliary.optString("desired")=="cancelled")"cancel" else "pause"
                val scope=auxiliary.optJSONObject("producerScope")?:auxiliary.getJSONObject("definition").getJSONObject("scope")
                val observed=if(localRequest(auxiliary)&&scope.optString("source")=="local-request"){
                    // Cancellation before the producer binding must also
                    // fence a concurrently enrolled deterministic root.
                    NexusSelfTraining.pauseOwnedObjective(c,scope.getString("profile"),deterministicWork(auxiliary),
                        auxiliary.getString("id"),auxiliary.getLong("generation"))
                    NexusObjectiveProducer.Status("producer-paused",JSONObject().put("boundCourse",false))
                }else NexusObjectiveProducer.inspect(c,auxiliary.getString("kind"),scope,action){
                    read(c){db->current(db,auxiliary)?.optString("phase")==auxiliary.optString("phase")}
                }
                val settled=when(action){
                    "pause"->observed.phase in setOf("producer-paused","producer-boundary","producer-cancelled","completed-study")
                    // Local cancellation deliberately retains and pauses
                    // the numerical checkpoint; native research cancel
                    // waits for the actual native cancellation state.
                    else->observed.phase in setOf("producer-cancelled","completed-study")||observed.phase=="producer-paused"&&
                        auxiliary.getString("kind") in setOf("acquisition","learning")
                }
                update(c,auxiliary){live->
                    live.put("observed",observed.observation).put("controlObserved",observed.phase)
                    if(settled)live.put("phase",if(action=="cancel")"cancelled-retained"else "paused").put("due",0L)
                    else if(observed.phase in setOf("producer-scope-changed","control-unavailable"))
                        live.put("phase","control-conflict").put("due",0L)
                    else live.put("due",System.currentTimeMillis()+30_000L)
                }
            }catch(_:Exception){update(c,auxiliary){it.put("due",System.currentTimeMillis()+30_000L)}}
            return true
        }
        return false
    }
    fun pendingControl(c:Context):Boolean=read(c){db->db.rawQuery("""SELECT 1 FROM retired UNION ALL SELECT 1 FROM objective
        WHERE (kind='creative' AND desired IN ('paused','inferred-hold') AND phase='pause-pending') OR
        (kind IN ('learning','research','acquisition') AND phase IN ('pause-pending','cancel-pending')) LIMIT 1""",null).use{it.moveToFirst()}}
    fun advanceAuxiliary(c:Context,signal:CancellationSignal):Boolean{
        var progressed=false
        for(kind in NexusObjectiveProducer.kinds){
            signal.throwIfCanceled()
            val row=next(c,kind)?:continue
            var scope=row.optJSONObject("producerScope")?:row.getJSONObject("definition").getJSONObject("scope")
            if(localRequest(row)&&scope.optString("source")=="local-request"){
                val profile=scope.getString("profile");val root=deterministicWork(row)
                val enrolled=try{NexusSelfTraining.beginRequested(c,profile,root,row.getString("id"),row.getLong("generation"))}
                    catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){deferred(c,row,"producer-unavailable",15);continue}
                if(enrolled==null){deferred(c,row,"awaiting-independent-lab",15);continue}
                require(enrolled==root)
                val actual=NexusSelfTraining.courseStatus(c,profile,root)
                if(actual==null){deferred(c,row,"producer-unavailable",15);continue}
                scope=JSONObject().put("profile",profile).put("source","local").put("target",root)
                    .put("pin",NexusObjectiveProducer.localPin(actual))
                val resumePending=row.optString("phase")=="resume-pending"
                val bound=update(c,row){it.put("workId",root).put("producerScope",scope)
                    .put("phase",if(resumePending)"resume-pending"else "working")
                    .put("due",if(resumePending)0L else System.currentTimeMillis()+60_000L)}
                if(!bound)NexusSelfTraining.pauseOwnedObjective(c,profile,root,row.getString("id"),row.getLong("generation"))
                progressed=bound||progressed;continue
            }
            val resume=row.optString("phase")=="resume-pending"
            val observed=try{NexusObjectiveProducer.inspect(c,kind,scope,if(resume)"resume"else null){
                    read(c){db->current(db,row)?.optString("phase")==row.optString("phase")}
                }}
                catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){
                    deferred(c,row,if(resume)"resume-pending"else "producer-unavailable",15);continue
                }
            if(observed.completed){
                val result=JSONObject(observed.observation.toString()).put("producerScope",scope)
                    .put("operationCompletionObserved",true).put("professionalQualityVerified",false)
                progressed=receipt(c,row,result)||progressed
            }else{
                progressed=update(c,row){live->
                    val phase=if(resume&&observed.phase in setOf("control-unavailable","producer-scope-changed"))"control-conflict"
                        else if(resume&&observed.phase=="source-unavailable")"resume-pending"else observed.phase
                    val wait=if(phase in setOf("source-unavailable","producer-scope-changed","producer-blocked","control-conflict","resume-pending"))900_000L else 60_000L
                    live.put("phase",phase).put("observed",observed.observation)
                        .put("due",System.currentTimeMillis()+wait)
                }||progressed
            }
        }
        return progressed||NexusObjectiveProducer.kinds.any{next(c,it)!=null}
    }
    /** The creative agent owns its own exact native objective. A retry of
     * enqueueObjective uses the same generation ID, never a new project.
     * A stale generation cannot commit a receipt after correction. */
    fun advanceCreative(c:Context,signal:CancellationSignal,allowInferred:Boolean=true):Boolean{
        var changed=false
        // Each stream has a turn even while the other has work pending. This
        // does not change producer selection, owner scope or execution grants.
        for(origin in if(allowInferred)listOf("explicit","inferred")else listOf("explicit")){
            signal.throwIfCanceled()
            val row=next(c,"creative",origin)?:continue
            val progressed=try{advanceCreativeObjective(c,row,signal)}
            catch(cancel:OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();deferred(c,row,"producer-unavailable",15);false}
            changed=progressed||changed
        }
        signal.throwIfCanceled()
        if(!allowInferred)return changed||next(c,"creative","explicit")!=null
        // An inference placed on hold by withdrawn evidence is not an owner
        // pause. Reconsider held work only after pause reconciliation, and
        // only if the exact scoped support has returned. Do this before new
        // opportunity discovery so a temporarily invalidated project does
        // not lose its retained generation to a new inferred task.
        changed=try{reconsiderHeldInference(c,signal)||changed}
        catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();changed}
        signal.throwIfCanceled()
        // Opportunity discovery is independent of the current native
        // worker. Projects are independently journaled; producer capacity
        // admission, not a fixed per-profile objective quota, governs work.
        changed=try{discoverAmbitions(c,signal)||changed}
        catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();changed}
        val found=try{discoverInferred(c,signal)}
        catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();false}
        return changed||found||next(c,"creative")!=null
    }
    private fun advanceCreativeObjective(c:Context,row:JSONObject,signal:CancellationSignal):Boolean{
        signal.throwIfCanceled()
        val id=row.getString("id");val generation=row.getLong("generation").toString()
        val scope=row.getJSONObject("definition").getJSONObject("scope")
        val work=row.optString("workId").takeIf{it.isNotBlank()}
        if(row.optString("origin")=="inferred")when(stillSupported(c,row)){
            Support.CHANGED->{
                // Commit intent withdrawal before the producer transition.
                // A concurrent owner correction cannot be paused by an old read.
                val changed=update(c,row){it.put("desired","inferred-hold").put("phase","pause-pending").put("due",0L)}
                if(changed)runCatching{NexusObjectiveControlWorker.wake(c)}
                return changed
            }
            Support.RETRY->{deferred(c,row,"checking-evidence",1);return false}
            Support.CURRENT->Unit
        }
        if(work==null){
            if(avoidsRecurringRejected(row)&&!row.optBoolean("automaticRetry")){
                val deterministic=deterministicWork(row)
                // Interruption can have committed an actual earlier producer
                // enrollment before the objective journal binds it. Rejoin it
                // rather than blocking its good frozen pair because the current
                // selector has since rolled back.
                val enrolled=NexusOriginalInitiative.objectiveStatus(c,deterministic)
                val pairs=try{
                    if(enrolled!=null){
                        require(enrolled.optString("objective")==id&&enrolled.optString("objectiveRevision")==generation)
                        val p=enrolled.optString("producerSha");val i=enrolled.optString("ideationProducerSha")
                        require(NexusCorpusProtocol.sha.matches(p)&&(i.isEmpty()||NexusCorpusProtocol.sha.matches(i)))
                        listOf(NexusInferredCreativeRoutes.Pairing(p,i))
                    }else recurringPairs(c,row,signal)
                }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){deferred(c,row,"producer-unavailable",15);return false}
                val first=pairs.firstOrNull()?:run{deferred(c,row,"producer-unavailable",15);return false}
                if(NexusInferredCreativeRoutes.admissible(pairs,{route->rejectedPair(c,row,route.producer,route.ideation)}).isEmpty()){
                    if(enrolled!=null)return waitForRecurringProducer(c,row,deterministic,first.producer,first.ideation)
                    deferRecurringProducer(c,row,first.producer,first.ideation);return false
                }
            }
            val expected=row.optJSONObject("expectedReplacement")?.let{NexusInferredCreativeRoutes.Pairing(it.getString("producer"),it.getString("ideation"))}
            val started=try{if(row.has("evidence")&&(row.optString("origin")=="inferred"||row.optBoolean("ownerAdoptedInference")))
                NexusOriginalInitiative.enqueueInferredObjective(c,id,generation,scope.getString("profile"),scope.getString("brief"),signal,
                    row.getJSONObject("evidence").toString(),scope.optString("project").takeIf{it.isNotBlank()}){route->
                    (expected==null||expected==route)&&(!(avoidsRecurringRejected(row)||row.optBoolean("automaticRetry"))||!rejectedPair(c,row,route.producer,route.ideation))
                }
                else NexusOriginalInitiative.enqueueObjective(c,id,generation,scope.getString("profile"),scope.getString("brief"),scope.optString("project").takeIf{it.isNotEmpty()},signal,scope.optString("writingKind").takeIf{it.isNotEmpty()},scope.optJSONObject("requiredOriginal"))
            }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){deferred(c,row,"producer-unavailable",15);return false}
            require(started==deterministicWork(row))
            if(avoidsRecurringRejected(row)&&!row.optBoolean("automaticRetry")){
                val actual=NexusOriginalInitiative.objectiveStatus(c,started)
                if(actual==null){deferred(c,row,"producer-unavailable",15);return false}
                val producer=actual.optString("producerSha");val idea=actual.optString("ideationProducerSha")
                require(NexusCorpusProtocol.sha.matches(producer)&&(idea.isEmpty()||NexusCorpusProtocol.sha.matches(idea)))
                if(rejectedPair(c,row,producer,idea))return waitForRecurringProducer(c,row,started,producer,idea)
            }
            val replacement=row.optJSONObject("expectedReplacement")
            if(replacement!=null){
                val actual=NexusOriginalInitiative.objectiveStatus(c,started)
                val pairMatches=actual?.let{it.optString("producerSha")==replacement.optString("producer")&&
                    it.optString("ideationProducerSha")==replacement.optString("ideation")}==true
                if(!pairMatches){
                    // The selectable route changed between observation and
                    // producer enrollment. Do not repeat a known failed pair
                    // or substitute an unverified edition silently.
                    val stopped=write(c){db->
                        val live=current(db,row)
                        if(live!=null){live.put("workId",started).put("desired","paused").put("phase","producer-incomplete")
                            .put("observed",JSONObject().put("reason","Replacement producer changed before enrollment"));save(db,live)}
                        db.insertWithOnConflict("retired",null,ContentValues().apply{put("work",started);put("objective",id);put("generation",generation.toLong());put("updated",System.currentTimeMillis())},SQLiteDatabase.CONFLICT_IGNORE)
                        live!=null
                    }
                    runCatching{NexusObjectiveControlWorker.wake(c)}
                    return stopped
                }
            }
            write(c){db->
                val live=load(db,id)
                if(live!=null&&live.getLong("generation")==generation.toLong()&&live.getString("desired") !in setOf("cancelled","complete")){
                    // A simultaneous pause preserves this exact producer and
                    // resumes its checkpoint; only replaced generations retire.
                    live.put("workId",started);live.remove("expectedReplacement")
                    if(live.getString("desired")=="active")live.put("phase","working").put("due",System.currentTimeMillis()+60_000L)
                    else live.put("phase","pause-pending")
                    save(db,live)
                }else db.insertWithOnConflict("retired",null,ContentValues().apply{put("work",started);put("objective",id);put("generation",generation.toLong());put("updated",System.currentTimeMillis())},SQLiteDatabase.CONFLICT_IGNORE)
            }
            runCatching{NexusObjectiveControlWorker.wake(c)}
            return true
        }
        var status=try{NexusOriginalInitiative.objectiveStatus(c,work)}catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){null}
            ?:run{deferred(c,row,"producer-unavailable",15);return false}
        require(status.optString("objective")==id&&status.optString("objectiveRevision")==generation)
        if(status.optString("phase")=="paused"&&row.optString("phase")!="evidence-withdrawn"){
            NexusOriginalInitiative.resumeObjective(c,work)
            status=NexusOriginalInitiative.objectiveStatus(c,work)?:return false
        }
        if(status.optString("phase")=="finished"&&status.has("result")){
            // Native product, exact retained/readable result and permanent
            // verified cloud receipt are separately observed. Never complete
            // a persistent objective on a queued publication or mere plan.
            if(status.optBoolean("verifiedRetained")&&status.optBoolean("verifiedCloud"))return receipt(c,row,status)
            return update(c,row){it.put("observed",status).put("phase","awaiting-publication").put("due",System.currentTimeMillis()+900_000L)}
        }
        if(status.optString("phase")=="unfinished"){
            if(!NexusCorpusProtocol.sha.matches(status.optString("producerSha"))){deferred(c,row,"producer-incomplete",15);return false}
            return rejected(c,row,status)
        }
        if(status.optString("phase")=="withdrawn"){
            // Deliberate producer cancellation is not a transient failure.
            // The owner can create a new generation by correcting the brief.
            return update(c,row){it.put("desired","paused").put("phase","producer-incomplete").put("observed",status).put("due",0L)}
        }
        deferred(c,row,"working",1);return false
    }
    private val creativeDomains=NexusInitiativeOpportunity.domains
    private fun scope(row:JSONObject):Map<String,String> = row.optJSONObject("context")?.let{q->q.keys().asSequence().associateWith{q.getString(it)}}.orEmpty()
    private fun facet(row:JSONObject)=NexusPersonalUnderstanding.Facet(row.getString("role"),row.getString("key"),row.getString("value"))
    private fun proof(c:Context,domain:String,conclusion:JSONObject):JSONObject?{
        val exact=NexusInitiativeOpportunity.references(conclusion)?:return null
        // The evidence API has a bounded lookup window, not a total
        // evidence limit. Every supporting reference must still be active.
        val rows=JSONArray()
        var revision:Long?=null
        var authority:String?=null
        for(batch in exact.chunked(50)){
            val evidence=NexusPersonalUnderstanding.evidenceByIds(c,domain,scope(conclusion),batch)
            val actualRevision=evidence.getLong("revision");val actualAuthority=evidence.getString("knowledgeAuthority")
            if(revision!=null&&(revision!=actualRevision||authority!=actualAuthority))return null
            revision=actualRevision;authority=actualAuthority
            val observed=evidence.getJSONArray("evidence")
            for(i in 0 until observed.length())rows.put(observed.getJSONObject(i))
        }
        if(!NexusInitiativeOpportunity.evidenceMatches(conclusion,rows))return null
        return JSONObject().put("domain",domain).put("conclusion",conclusion).put("revision",revision)
            .put("knowledgeAuthority",authority).put("references",JSONArray(exact))
    }
    private enum class Support { CURRENT, CHANGED, RETRY }
    private fun explicitAmbitionConflict(db:SQLiteDatabase,row:JSONObject):Support? {
        val evidence=row.optJSONObject("evidence")?:return null
        if(row.optString("origin")!="inferred"||evidence.optString("kind")!="ongoing-ambition")return null
        val spec=NexusAmbitionInterests.parse(evidence.getJSONObject("definition"))
        return db.rawQuery("SELECT body FROM objective WHERE kind='creative' AND origin='explicit' AND id<>?",arrayOf(row.getString("id"))).use{q->
            var active=false
            while(q.moveToNext()){
                val other=JSONObject(q.getString(0));if(!NexusAmbitionInterests.blocks(spec,other))continue
                if(other.getJSONObject("definition").getJSONObject("scope").optString("brief").trim()==spec.direction.trim())return@use Support.CHANGED
                active=true
            }
            if(active)Support.RETRY else null
        }
    }
    private fun stillSupported(c:Context,row:JSONObject,forceRecheck:Boolean=false):Support{
        val old=row.getJSONObject("evidence");val conclusion=old.getJSONObject("conclusion")
        read(c){db->explicitAmbitionConflict(db,row)}?.let{return it}
        val state=NexusPersonalUnderstanding.authorityState(c)
        val authority=state.getString("knowledgeAuthority");val revision=state.getLong("revision")
        val originalAuthority=old.optString("knowledgeAuthority").ifBlank{row.optString("checkedEvidenceAuthority")}
        if(originalAuthority.isNotBlank()&&originalAuthority!=authority)return Support.CHANGED
        if(!forceRecheck&&row.optString("checkedEvidenceAuthority",originalAuthority)==authority&&
            row.optLong("checkedEvidenceRevision",old.getLong("revision"))==revision)return Support.CURRENT
        val verified=if(old.optString("kind")=="ongoing-ambition")NexusPersonalUnderstanding.creativeAmbitionProof(c,NexusAmbitionInterests.parse(old.getJSONObject("definition")))
            else NexusPersonalUnderstanding.conclusion(c,old.getString("domain"),scope(conclusion),facet(conclusion))?.let{proof(c,old.getString("domain"),it)}
        val revised=verified?.optJSONObject("conclusion")
        // If a concurrent unrelated judgement moved the revision during this
        // comparison, retry rather than withdraw on an inconsistent read.
        val current=NexusPersonalUnderstanding.authorityState(c)
        if(current.getLong("revision")!=revision||current.getString("knowledgeAuthority")!=authority)return Support.RETRY
        if(revised==null||verified==null||verified.getLong("revision")!=revision||verified.getString("knowledgeAuthority")!=authority)return Support.CHANGED
        // The original evidence is retained as the exact producer input.
        // New confirmation is separate, not silently rewriting the brief.
        if(!NexusInferredIntentLifecycle.sameScope(conclusion,revised))return Support.CHANGED
        return if(update(c,row){it.put("checkedEvidenceRevision",revision).put("checkedEvidenceAuthority",authority).put("latestConfirmation",verified)})Support.CURRENT else Support.RETRY
    }
    /** Rejoin an exact, previously enrolled inference whose evidence was no
     * longer sound. Owner pauses, cancellations, completed work and changed
     * preference authorities are never reactivated by this scan. The pause
     * acknowledgment ensures the earlier pause was applied before resumption;
     * the ordinary producer still checks the current generation on execution. */
    private fun reconsiderHeldInference(c:Context,signal:CancellationSignal):Boolean{
        signal.throwIfCanceled()
        val authorityState=NexusPersonalUnderstanding.authorityState(c)
        val authority=authorityState.getString("knowledgeAuthority");val revision=authorityState.getLong("revision")
        val row=read(c){db->db.rawQuery("""SELECT body FROM objective WHERE kind='creative' AND origin='inferred'
            AND desired='inferred-hold' AND phase='evidence-withdrawn' AND due<=?
            AND NOT EXISTS(SELECT 1 FROM inference_hold_review h WHERE h.objective=objective.id AND h.authority=? AND h.revision=?)
            ORDER BY due,updated,id LIMIT 1""",arrayOf(System.currentTimeMillis().toString(),authority,revision.toString())).use{
                if(it.moveToFirst())JSONObject(it.getString(0))else null}}
            ?:return false
        val eligible=NexusInferredIntentLifecycle.mayReconsider(row,authority)
        val observed=if(eligible)try{stillSupported(c,row,forceRecheck=true)}
            catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();Support.RETRY}
            else Support.CHANGED
        signal.throwIfCanceled()
        val after=NexusPersonalUnderstanding.authorityState(c)
        val support=if(after.getString("knowledgeAuthority")==authority&&after.getLong("revision")==revision)observed else Support.RETRY
        return write(c){db->
            val live=current(db,row)?:return@write false
            if(live.optString("phase")!="evidence-withdrawn")return@write false
            if(support==Support.CHANGED){
                // The exact negative support check is current. Do not spend
                // another idle slice on it until the owner's evidence changes.
                db.insertWithOnConflict("inference_hold_review",null,ContentValues().apply{
                    put("objective",live.getString("id"));put("authority",authority);put("revision",revision)
                },SQLiteDatabase.CONFLICT_REPLACE)
                live.put("due",0L);save(db,live);return@write true
            }
            // Revalidate the actual persisted proof from stillSupported,
            // never solely the previous cached inference. A newer owner
            // judgment is checked before the resumed producer executes.
            val currentScope=live.getJSONObject("definition").getJSONObject("scope")
            val busy=db.rawQuery("SELECT body FROM objective WHERE kind='creative' AND desired='active' AND id<>?",arrayOf(live.getString("id"))).use{r->
                var active=false
                while(!active&&r.moveToNext())active=NexusInitiativeOpportunity.sameActiveProject(currentScope,
                    JSONObject(r.getString(0)).getJSONObject("definition").getJSONObject("scope"))
                active
            }
            if(support==Support.CURRENT&&NexusInferredIntentLifecycle.restore(live,authority,revision,busy)){
                // The exact enrolled work id and generation are retained.
                // Ordinary advanceCreativeObjective owns its native resume.
            }else live.put("due",System.currentTimeMillis()+if(support==Support.RETRY)60_000L else 900_000L)
            save(db,live);true
        }
    }
    /** Independent owner-confirmed ambition occasions, not inferred dates
     * or the completion of a previous task. Select only within the exact
     * declared creative/project scope. The native producer still decides
     * how to develop an original and checks current support before execution. */
    private fun discoverAmbitions(c:Context,signal:CancellationSignal):Boolean {
        signal.throwIfCanceled()
        val state=NexusPersonalUnderstanding.authorityState(c)
        val authority=state.getString("knowledgeAuthority");val revision=state.getLong("revision")
        if(revision<=0)return false
        // Keep the evidence frontier stable when unrelated projects move.
        // Completion/control transitions invalidate this exact scan when
        // their concrete project can cease blocking an ambition.
        val key=authority+":ambitions:current"
        val cursor=read(c){db->db.rawQuery("SELECT revision,offset,complete FROM interest_scan WHERE profile=?",arrayOf(key)).use{q->
            if(q.moveToFirst())longArrayOf(q.getLong(0),q.getLong(1),q.getLong(2))else longArrayOf(-1L,0L,0L)}}
        if(cursor[0]==revision&&cursor[2]==1L)return false
        val proceeding=cursor[0]>=0&&cursor[2]==0L
        val start=if(proceeding)cursor[0]else revision
        val offset=if(proceeding)cursor[1].toInt()else 0
        val page=NexusPersonalUnderstanding.creativeAmbitions(c,authority,revision,offset,8)
        val proofs=page.getJSONArray("ambitions")
        val proposed=(0 until proofs.length()).map(proofs::getJSONObject).firstOrNull{evidence->
            signal.throwIfCanceled()
            val spec=NexusAmbitionInterests.parse(evidence.getJSONObject("definition"))
            val id=UUID.nameUUIDFromBytes(NexusCorpusProtocol.utf8("creative-ambition:$authority:${spec.id()}" )).toString()
            read(c){db->
                val old=load(db,id)
                val eligible=old==null||NexusAmbitionInterests.mayContinue(old,evidence)
                eligible&&!db.rawQuery("SELECT body FROM objective WHERE kind='creative' AND (origin='explicit' OR desired='active') AND id<>?",arrayOf(id)).use{q->
                    var duplicate=false;while(!duplicate&&q.moveToNext()){
                        val other=JSONObject(q.getString(0));duplicate=NexusAmbitionInterests.blocks(spec,other)
                    };duplicate}
            }
        }
        signal.throwIfCanceled()
        val after=NexusPersonalUnderstanding.authorityState(c)
        if(after.getString("knowledgeAuthority")!=authority||after.getLong("revision")!=revision)return false
        var created=false
        write(c){db->
            proposed?.let{evidence->
                val spec=NexusAmbitionInterests.parse(evidence.getJSONObject("definition"))
                val id=UUID.nameUUIDFromBytes(NexusCorpusProtocol.utf8("creative-ambition:$authority:${spec.id()}" )).toString()
                // Recheck local intent conflicts within the same transaction;
                // explicit owner pause/cancel and concurrent work win.
                val blocked=db.rawQuery("SELECT body FROM objective WHERE kind='creative' AND (origin='explicit' OR desired='active') AND id<>?",arrayOf(id)).use{q->
                    var found=false;while(!found&&q.moveToNext()){
                        val other=JSONObject(q.getString(0));found=NexusAmbitionInterests.blocks(spec,other)
                    };found}
                if(!blocked){
                    val old=load(db,id)
                    val row=if(old==null){
                        val scope=JSONObject().put("profile",spec.profile).put("brief",spec.direction).apply{spec.project?.let{put("project",it)}}
                        JSONObject().put("id",id).put("origin","inferred").put("revision",1L).put("generation",1L)
                            .put("desired","active").put("phase","pending").put("due",0L).apply{definition(this,NexusIntentContract.Definition("creative",NexusAmbitionInterests.MODE,scope,null))}
                    }else if(NexusAmbitionInterests.mayContinue(old,evidence)){
                        old.put("generation",Math.addExact(old.getLong("generation"),1L)).put("desired","active").put("phase","pending").put("due",0L).put("avoidRejected",true)
                        listOf("workId","receipt","observed","latestConfirmation","restoredInference","waitingSince","automaticRetry","expectedReplacement","blockedReason").forEach{old.remove(it)}
                        old
                    }else null
                    if(row!=null){row.put("evidence",evidence).put("checkedEvidenceRevision",revision).put("checkedEvidenceAuthority",authority);save(db,row);created=true}
                }
            }
            val finished=proposed==null&&page.isNull("nextOffset")
            db.insertWithOnConflict("interest_scan",null,ContentValues().apply{
                put("profile",key);put("revision",if(finished)revision else start);put("offset",if(proposed!=null)offset else if(finished)0 else page.getInt("nextOffset"))
                put("checked",System.currentTimeMillis());put("complete",if(finished&&start==revision)1 else 0)
            },SQLiteDatabase.CONFLICT_REPLACE)
        }
        return created||proposed==null&&!page.isNull("nextOffset")
    }
    private data class InterestSource(val profile:String,val domain:String,val after:Long,val afterEvent:String?,val dependency:Long)
    private data class InterestScope(val profile:String,val context:String,val dirty:Long,val scanRevision:Long,val offset:Int)
    /** A general observation applies to compatible narrower scopes only,
     * never the reverse. Preserve any observed purpose verbatim rather
     * than replacing its condition with "creation". */
    private fun registerInterestContext(db:SQLiteDatabase,authority:String,profile:String,raw:JSONObject,revision:Long){
        if(!NexusInitiativeOpportunity.contextPermits(raw))return
        val context=NexusCorpusProtocol.canonical(JSONObject(raw.toString()).apply{
            if(!has("purpose"))put("purpose","creation")
        })
        db.execSQL("""INSERT OR IGNORE INTO interest_context
            (authority,profile,scope,dirty,scan_revision,offset,checked,complete)
            VALUES(?,?,?,?,-1,0,0,0)""",arrayOf<Any>(authority,profile,context,revision))
        // Invalidate only compatible observed scopes in this domain. An
        // empty general scope can affect all narrower contexts; conflicting
        // values remain independent. This evaluates only small retained
        // context records, not original Library material.
        db.execSQL("""UPDATE interest_context SET dirty=MAX(dirty,?),
            complete=0,offset=CASE WHEN complete=1 THEN 0 ELSE offset END,
            scan_revision=CASE WHEN complete=1 THEN -1 ELSE scan_revision END
            WHERE authority=? AND profile=? AND dirty<? AND NOT EXISTS (
                SELECT 1 FROM json_each(?) incoming WHERE NOT EXISTS (
                    SELECT 1 FROM json_each(interest_context.scope) known
                    WHERE known.key=incoming.key AND known.value=incoming.value))""",
            arrayOf<Any>(revision,authority,profile,revision,NexusCorpusProtocol.canonical(raw)))
    }
    private fun seedContextSources(c:Context,authority:String,revision:Long){
        val enrolled=read(c){db->db.rawQuery("SELECT COUNT(*) FROM interest_context_source WHERE authority=?",arrayOf(authority)).use{
            q->q.moveToFirst();q.getInt(0)==creativeDomains.size}}
        if(enrolled)return
        write(c){db->
            for(profile in creativeDomains.keys){
                val inserted=db.insertWithOnConflict("interest_context_source",null,ContentValues().apply{
                    put("authority",authority);put("profile",profile);put("after_revision",0L);put("checked",0L)
                },SQLiteDatabase.CONFLICT_IGNORE)
                if(inserted>=0)registerInterestContext(db,authority,profile,JSONObject().put("purpose","creation"),revision)
            }
        }
    }
    private fun advanceInterestContexts(c:Context,authority:String,revision:Long,signal:CancellationSignal):Boolean{
        val selected=read(c){db->db.rawQuery("""SELECT profile,after_revision,after_event,dependency FROM interest_context_source
            WHERE authority=? AND (after_revision<? OR after_event IS NOT NULL) ORDER BY checked,profile LIMIT 1""",arrayOf(authority,revision.toString())).use{q->
            if(!q.moveToFirst())null else q.getString(0).let{profile->InterestSource(profile,checkNotNull(creativeDomains[profile]),q.getLong(1),
                if(q.isNull(2))null else q.getString(2),q.getLong(3))}
        }}?:return false
        signal.throwIfCanceled()
        val page=NexusPersonalUnderstanding.activeEvidenceContexts(c,selected.domain,selected.after,32,authority,revision,selected.afterEvent)
        if(page.getString("knowledgeAuthority")!=authority||page.getLong("revision")!=revision)return false
        val next=if(page.isNull("nextAfterRevision"))revision else page.getLong("nextAfterRevision")
        val nextEvent=if(page.isNull("nextAfterEventId"))null else page.getString("nextAfterEventId")
        require(next>=selected.after&&next<=revision&&(!page.isNull("nextAfterRevision")||nextEvent==null))
        if(next==selected.after&&nextEvent!=null)require(selected.afterEvent!=null&&nextEvent>selected.afterEvent)
        val dependency=NexusPersonalUnderstanding.creativeContextDependency(c,selected.domain,authority,revision)
        require(dependency>=selected.dependency)
        val rows=page.getJSONArray("contexts")
        signal.throwIfCanceled()
        return write(c){db->
            val actual=db.rawQuery("SELECT after_revision,after_event,dependency FROM interest_context_source WHERE authority=? AND profile=?",
                arrayOf(authority,selected.profile)).use{q->if(q.moveToFirst())Triple(q.getLong(0),if(q.isNull(1))null else q.getString(1),q.getLong(2))else null}
            if(actual!=Triple(selected.after,selected.afterEvent,selected.dependency))return@write false
            // Retractions or corrected attributions can change a scoped
            // conclusion without submitting another positive event. Only
            // this domain's actual Knowledge dependency dirties its contexts.
            if(dependency>selected.dependency)db.execSQL("""UPDATE interest_context SET dirty=?,
                complete=0,offset=CASE WHEN complete=1 THEN 0 ELSE offset END,
                scan_revision=CASE WHEN complete=1 THEN -1 ELSE scan_revision END
                WHERE authority=? AND profile=? AND dirty<?""",arrayOf<Any>(revision,authority,selected.profile,revision))
            for(i in 0 until rows.length()){
                signal.throwIfCanceled()
                registerInterestContext(db,authority,selected.profile,rows.getJSONObject(i),revision)
            }
            db.execSQL("UPDATE interest_context_source SET after_revision=?,after_event=?,dependency=?,checked=? WHERE authority=? AND profile=?",
                arrayOf<Any?>(next,nextEvent,dependency,System.currentTimeMillis(),authority,selected.profile))
            true
        }
    }
    /** Incremental actual evidence contexts and their independent conclusion
     * cursors survive interruption and never broaden a specific exception.
     * Each proposed original is an opportunity, not an acquisition grant. */
    private fun discoverInferred(c:Context,signal:CancellationSignal):Boolean{
        signal.throwIfCanceled()
        val initial=NexusPersonalUnderstanding.authorityState(c)
        val revision=initial.getLong("revision");val expectedAuthority=initial.getString("knowledgeAuthority")
        if(revision<=0)return false
        seedContextSources(c,expectedAuthority,revision)
        val contextProgress=advanceInterestContexts(c,expectedAuthority,revision,signal)
        val selected=read(c){db->db.rawQuery("""SELECT profile,scope,dirty,scan_revision,offset FROM interest_context
            WHERE authority=? AND complete=0 ORDER BY checked,profile,scope LIMIT 1""",arrayOf(expectedAuthority)).use{q->
            if(q.moveToFirst())InterestScope(q.getString(0),q.getString(1),q.getLong(2),q.getLong(3),q.getInt(4))else null
        }}?:return contextProgress
        val profile=selected.profile;val domain=checkNotNull(creativeDomains[profile])
        val offset=selected.offset
        val startRevision=if(selected.scanRevision<0)revision else selected.scanRevision
        val context=JSONObject(selected.context)
        if(!NexusInitiativeOpportunity.contextPermits(context)){
            write(c){it.execSQL("UPDATE interest_context SET complete=1,checked=? WHERE authority=? AND profile=? AND scope=?",
                arrayOf<Any>(System.currentTimeMillis(),expectedAuthority,profile,selected.context))}
            return true
        }
        val snapshot=NexusPersonalUnderstanding.snapshot(c,domain,context.keys().asSequence().associateWith{context.getString(it)},offset,8)
        val actual=snapshot.getLong("revision");val authority=snapshot.getString("knowledgeAuthority")
        if(actual!=revision||authority!=expectedAuthority)return false
        val rows=snapshot.getJSONArray("conclusions")
        var proposal:JSONObject?=null
        for(i in 0 until rows.length()){
            signal.throwIfCanceled()
            val conclusion=rows.getJSONObject(i)
            if(NexusInitiativeOpportunity.references(conclusion)==null)continue
            val identity=NexusInitiativeOpportunity.scopeIdentity(profile,domain,conclusion)
            val id=UUID.nameUUIDFromBytes(NexusCorpusProtocol.utf8(NexusCorpusProtocol.canonical(identity))).toString()
            // The older key omitted relationships. Respect any exact
            // existing prior objective (including cancellation), but do not
            // lose newly discovered conditional combinations forever.
            val legacy=UUID.nameUUIDFromBytes(NexusCorpusProtocol.utf8(NexusCorpusProtocol.canonical(
                JSONObject(identity.toString()).apply{remove("relationships")}))).toString()
            if(read(c){db->load(db,id)!=null||load(db,legacy)?.optJSONObject("evidence")?.optJSONObject("conclusion")?.let{
                    NexusInferredIntentLifecycle.sameScope(it,conclusion)
                }==true})continue
            val exact=proof(c,domain,conclusion)?:continue
            if(exact.getLong("revision")!=actual||exact.getString("knowledgeAuthority")!=authority)continue
            val direction=NexusInitiativeOpportunity.direction(conclusion)
            val d=NexusIntentContract.Definition("creative","once",JSONObject().put("profile",profile).put("brief",direction),null)
            proposal=JSONObject().put("id",id).put("origin","inferred").put("revision",1L).put("generation",1L)
                .put("desired","active").put("phase","pending").put("due",0L).put("evidence",exact)
            definition(proposal,d);break
        }
        signal.throwIfCanceled()
        val current=NexusPersonalUnderstanding.authorityState(c)
        if(current.getLong("revision")!=actual||current.getString("knowledgeAuthority")!=authority)return false
        var created=false
        write(c){db->
            proposal?.let{row->if(load(db,row.getString("id"))==null){save(db,row);created=true}}
            val finished=proposal==null&&snapshot.isNull("nextOffset")
            val dirty=db.rawQuery("SELECT dirty FROM interest_context WHERE authority=? AND profile=? AND scope=?",
                arrayOf(authority,profile,selected.context)).use{q->check(q.moveToFirst());q.getLong(0)}
            val complete=finished&&startRevision>=dirty
            // A relevant source change receives a later whole scoped pass.
            // Never restart the current page because an unrelated judgement
            // was submitted elsewhere, or lose the unexamined page tail.
            db.execSQL("""UPDATE interest_context SET scan_revision=?,offset=?,checked=?,complete=?
                WHERE authority=? AND profile=? AND scope=?""",arrayOf<Any>(
                if(finished&&!complete)-1L else startRevision,
                if(proposal!=null)offset else if(finished)0 else snapshot.getInt("nextOffset"),
                System.currentTimeMillis(),if(complete)1 else 0,authority,profile,selected.context))
        }
        // Advancing the actual bounded preference frontier is progress even
        // without a proposal. Drain eligible pages during the idle slice.
        return contextProgress||created||proposal==null
    }
    /** Character requests enroll only exact current local observations in
     * ordinary Knowledge maintenance. Completion requires an actual matching
     * retained revision and independently observed downstream use. */
    fun advanceKnowledge(c:Context,signal:CancellationSignal):Boolean{
        val row=next(c,"character")?:return false
        signal.throwIfCanceled()
        val progressed=try{advanceCharacterObjective(c,row,signal)}
        catch(cancel:OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled();deferred(c,row,"source-unavailable",15);false}
        return progressed||next(c,"character")!=null
    }
    private fun advanceCharacterObjective(c:Context,row:JSONObject,signal:CancellationSignal):Boolean{
        val scope=row.getJSONObject("definition").getJSONObject("scope")
        val series=scope.getString("series");val character=scope.getString("character")
        signal.throwIfCanceled()
        if(row.optString("phase") in setOf("pending","source-unavailable")){
            val ids=scope.getJSONArray("imageIds")
            val observed=try{NexusKnowledgeAutonomy.requestCharacter(c,series,character,(0 until ids.length()).map(ids::getInt),signal)}
                catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){deferred(c,row,"source-unavailable",15);return false}
            return update(c,row){it.put("phase","working").put("observed",observed).put("due",System.currentTimeMillis()+60_000L)}
        }
        val status=try{NexusKnowledgeAutonomy.characterStatus(c,series,character)}catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){deferred(c,row,"awaiting-evidence",15);return false}
        if(status.optBoolean("independentAdmission")&&status.optInt("independentDownstreamWitnesses",0)>0&&
            NexusCorpusProtocol.sha.matches(status.optString("sha256"))&&status.optString("revision").isNotBlank())return receipt(c,row,status)
        return update(c,row){it.put("phase",if(status.optInt("independentDownstreamWitnesses",0)>0)"awaiting-independent-admission" else "awaiting-evidence").put("observed",status).put("due",System.currentTimeMillis()+900_000L)}
    }
}
