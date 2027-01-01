package com.asterion.nexus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.ServiceInfo
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.work.*
import com.asterion.art.creation.DurableWorkspace
import com.azrael.pixivdumpsync.AppPower
import java.io.Closeable
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Original authored work, not preference evidence. The journal binds every
 * plan, edition, project and delivery. Ordinary native jobs remain responsible
 * for production; independent work is not blocked behind a pending job. */
internal object NexusOriginalInitiative {
    private val p=NexusCorpusProtocol
    private val profiles=listOf("E07","E01","E05","E03","E02","E04","E06")
    private val terminal=setOf("finished","unfinished","withdrawn")
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus-original-initiative.db",null,7){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE work(id TEXT PRIMARY KEY,profile TEXT NOT NULL,project TEXT,phase TEXT NOT NULL,due INTEGER NOT NULL,updated INTEGER NOT NULL,body TEXT NOT NULL,owner_explicit INTEGER)")
            db.execSQL("CREATE INDEX work_due ON work(phase,due,updated)")
            db.execSQL("CREATE INDEX work_project ON work(project,profile,updated)")
            db.execSQL("CREATE INDEX work_profile ON work(profile,updated)")
            failures(db);designOffers(db);visualSources(db);specialistDirections(db);scheduler(db)
        }
        private fun failures(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE IF NOT EXISTS failure_events(id TEXT PRIMARY KEY,work TEXT NOT NULL,updated INTEGER NOT NULL,body TEXT NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS failure_event_cursor ON failure_events(updated,id)")
        }
        private fun designOffers(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE IF NOT EXISTS design_offers(work TEXT PRIMARY KEY,offered INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS design_variant_pending(identity TEXT PRIMARY KEY,project TEXT NOT NULL,body TEXT NOT NULL)")
        }
        private fun visualSources(db:SQLiteDatabase){
            // Every autonomous adaptation reserves one exact prior work per
            // destination specialist in the same transaction as work admission.
            db.execSQL("CREATE TABLE IF NOT EXISTS visual_reference_uses(source TEXT NOT NULL,profile TEXT NOT NULL,initiative TEXT NOT NULL UNIQUE,PRIMARY KEY(source,profile))")
            db.execSQL("CREATE INDEX IF NOT EXISTS work_visual_frontier ON work(phase,updated DESC,id DESC)")
        }
        private fun specialistDirections(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE IF NOT EXISTS specialist_directions(work TEXT PRIMARY KEY,profile TEXT NOT NULL,direction TEXT NOT NULL,sources TEXT NOT NULL,phase TEXT NOT NULL,output_sha TEXT)")
            db.execSQL("CREATE INDEX IF NOT EXISTS specialist_direction_profile ON specialist_directions(profile,direction)")
            db.execSQL("CREATE INDEX IF NOT EXISTS specialist_direction_output ON specialist_directions(profile,output_sha)")
            val indexed=db.rawQuery("PRAGMA table_info(specialist_directions)",null).use{r->
                var found=false;while(r.moveToNext())if(r.getString(1)=="source_indexed")found=true;found
            }
            if(!indexed)db.execSQL("ALTER TABLE specialist_directions ADD COLUMN source_indexed INTEGER NOT NULL DEFAULT 0")
            db.execSQL("CREATE INDEX IF NOT EXISTS specialist_direction_pending ON specialist_directions(profile,source_indexed,work)")
            db.execSQL("CREATE TABLE IF NOT EXISTS specialist_source_uses(work TEXT NOT NULL,profile TEXT NOT NULL,source TEXT NOT NULL,PRIMARY KEY(work,source))")
            db.execSQL("CREATE INDEX IF NOT EXISTS specialist_source_counts ON specialist_source_uses(profile,source)")
            db.execSQL("CREATE TABLE IF NOT EXISTS specialist_source_summary(profile TEXT NOT NULL,source TEXT NOT NULL,uses INTEGER NOT NULL CHECK(uses>=0),PRIMARY KEY(profile,source))")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS specialist_source_add AFTER INSERT ON specialist_source_uses BEGIN
                INSERT OR IGNORE INTO specialist_source_summary(profile,source,uses) VALUES(NEW.profile,NEW.source,0);
                UPDATE specialist_source_summary SET uses=uses+1 WHERE profile=NEW.profile AND source=NEW.source;
                END""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS specialist_source_remove AFTER DELETE ON specialist_source_uses BEGIN
                UPDATE specialist_source_summary SET uses=uses-1 WHERE profile=OLD.profile AND source=OLD.source;
                DELETE FROM specialist_source_summary WHERE profile=OLD.profile AND source=OLD.source AND uses=0;
                END""")
        }
        private fun scheduler(db:SQLiteDatabase){
            val hasExplicit=db.rawQuery("PRAGMA table_info(work)",null).use{r->
                var found=false;while(r.moveToNext())if(r.getString(1)=="owner_explicit")found=true;found
            }
            if(!hasExplicit)db.execSQL("ALTER TABLE work ADD COLUMN owner_explicit INTEGER")
            db.execSQL("CREATE INDEX IF NOT EXISTS work_priority_backfill ON work(owner_explicit,id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS work_priority_cursor ON work(owner_explicit,updated,id) WHERE phase NOT IN ('finished','unfinished','withdrawn','native-worker','paused')")
            db.execSQL("CREATE INDEX IF NOT EXISTS work_worker_cursor ON work(phase,id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS work_profile_cursor ON work(profile,id) WHERE phase NOT IN ('finished','unfinished','withdrawn','paused')")
            db.execSQL("CREATE TABLE IF NOT EXISTS initiative_scheduler_cursor(key TEXT PRIMARY KEY,value TEXT NOT NULL)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){require(oldVersion in 1..6&&newVersion==7);failures(db);designOffers(db);visualSources(db);specialistDirections(db);scheduler(db)}
    }
    private fun <T> read(c:Context,block:(SQLiteDatabase)->T):T{
        val store=Store(c.applicationContext)
        return try{block(store.readableDatabase)}finally{store.close()}
    }
    private fun rows(db:SQLiteDatabase,where:String,args:Array<String>,order:String="updated",limit:String?=null):List<JSONObject>{
        db.query("work",arrayOf("body"),where,args,null,null,order,limit).use{cursor->
            return buildList{while(cursor.moveToNext())add(JSONObject(cursor.getString(0)))}
        }
    }
    private fun load(c:Context,id:String)=read(c){rows(it,"id=?",arrayOf(id),limit="1").singleOrNull()}
    /** Lazy transactional introduction also recovers original Animation
     * projects finished before the cycle discovery path was installed. */
    private fun motionOffers(db:SQLiteDatabase){
        val existed=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='finished_motion_offers'",null).use{it.moveToFirst()}
        if(!existed){
            db.execSQL("CREATE TABLE IF NOT EXISTS finished_motion_offers(work TEXT PRIMARY KEY,offered INTEGER NOT NULL DEFAULT 0,not_before INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("INSERT OR IGNORE INTO finished_motion_offers(work) SELECT id FROM work WHERE profile='E04' AND phase='finished'")
        }
        val rigExists=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='finished_rig_observations'",null).use{it.moveToFirst()}
        if(!rigExists){
            db.execSQL("CREATE TABLE IF NOT EXISTS finished_rig_observations(work TEXT PRIMARY KEY,done INTEGER NOT NULL DEFAULT 0,not_before INTEGER NOT NULL DEFAULT 0,receipt TEXT)")
            db.execSQL("CREATE INDEX IF NOT EXISTS finished_rig_observations_due ON finished_rig_observations(done,not_before)")
            db.execSQL("INSERT OR IGNORE INTO finished_rig_observations(work) SELECT id FROM work WHERE profile='E04' AND phase='finished'")
        }
        val issueExists=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='finished_rig_cycle_issuance'",null).use{it.moveToFirst()}
        if(!issueExists){
            db.execSQL("CREATE TABLE IF NOT EXISTS finished_rig_cycle_issuance(work TEXT PRIMARY KEY,done INTEGER NOT NULL DEFAULT 0,not_before INTEGER NOT NULL DEFAULT 0,knowledge TEXT,detail TEXT)")
            db.execSQL("CREATE INDEX IF NOT EXISTS finished_rig_cycle_due ON finished_rig_cycle_issuance(done,not_before)")
            db.execSQL("INSERT OR IGNORE INTO finished_rig_cycle_issuance(work) SELECT work FROM finished_rig_observations WHERE done=1 AND receipt IS NOT NULL")
        }
        // Preserve earlier negative observations, but reevaluate exact retained
        // actions once now that finite local motion and STEP are supported.
        val finiteMigration=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='finished_rig_finite_reassessment'",null).use{it.moveToFirst()}
        if(!finiteMigration){
            db.execSQL("CREATE TABLE IF NOT EXISTS finished_rig_finite_reassessment(work TEXT PRIMARY KEY,receipt TEXT NOT NULL)")
            db.execSQL("""INSERT OR IGNORE INTO finished_rig_finite_reassessment(work,receipt)
                SELECT work,receipt FROM finished_rig_observations WHERE done=1 AND receipt IS NOT NULL AND
                (json_extract(receipt,'$.nativeObservation.state')='no-measured-full-repeated-nonstationary-cycle' OR
                 (json_extract(receipt,'$.nativeObservation.state')='unsupported-source-curve' AND
                  json_extract(receipt,'$.nativeObservation.reason')='nonlinear-or-step-source-interpolation'))""")
            db.execSQL("UPDATE finished_rig_observations SET done=0,not_before=0 WHERE work IN (SELECT work FROM finished_rig_finite_reassessment)")
        }
    }
    private fun indexSpecialistSources(db:SQLiteDatabase,work:String,profile:String,raw:String){
        val sources=JSONArray(raw);db.delete("specialist_source_uses","work=?",arrayOf(work))
        for(i in 0 until sources.length()){
            val source=sources.getString(i)
            if(p.uuid.matches(source)||source.startsWith("control:"))db.execSQL(
                "INSERT OR IGNORE INTO specialist_source_uses(work,profile,source) VALUES(?,?,?)", arrayOf(work,profile,source))
        }
        db.execSQL("UPDATE specialist_directions SET source_indexed=1 WHERE work=? AND profile=? AND sources=?",arrayOf(work,profile,raw))
    }
    private fun saveRow(db:SQLiteDatabase,work:JSONObject){
        work.put("updated",System.currentTimeMillis())
        val values=ContentValues().apply{
            put("id",work.getString("id"));put("profile",work.getString("profile"))
            if(work.has("project"))put("project",work.getString("project"))else putNull("project")
            put("phase",work.getString("phase"));put("due",work.optLong("due"));put("owner_explicit",if(work.has("explicitBrief"))1 else 0)
            put("updated",work.getLong("updated"));put("body",p.canonical(work))
        }
        work.optJSONObject("projectVisualSource")?.let{source->
            NexusProjectVisualReference.validate(source)
            val profile=work.getString("profile");val id=work.getString("id");require(profile in setOf("E03","E04"))
            val prior=source.getString("work")
            db.execSQL("INSERT OR IGNORE INTO visual_reference_uses(source,profile,initiative) VALUES(?,?,?)",arrayOf(prior,profile,id))
            require(db.rawQuery("SELECT initiative FROM visual_reference_uses WHERE source=? AND profile=?",arrayOf(prior,profile)).use{
                it.moveToFirst()&&it.getString(0)==id}){"This project source already has a retained adaptation in the specialist"}
        }
        work.optJSONObject("projectRigSource")?.let{source->
            NexusProjectRigReference.validate(source)
            val id=work.getString("id");require(work.getString("profile")=="E04"&&!work.has("projectVisualSource")&&!work.has("requiredOriginal"))
            val prior=source.getString("work")
            if(work.getString("phase")=="unfinished"&&work.optBoolean("rigDonorFailed")){
                val failed=work.getJSONObject("projectRigDonor")
                NexusProjectRigDonor.validate(failed,source)
                db.execSQL("CREATE TABLE IF NOT EXISTS project_rig_donor_failures(proof TEXT PRIMARY KEY,initiative TEXT NOT NULL)")
                db.execSQL("INSERT OR IGNORE INTO project_rig_donor_failures(proof,initiative) VALUES(?,?)",arrayOf(p.digest(failed),id))
                // The failed cross-body experiment stays retained, but
                // independent creation on this target can proceed instead.
                db.execSQL("DELETE FROM visual_reference_uses WHERE source=? AND profile='E04' AND initiative=?",arrayOf(prior,id))
            }else{
                db.execSQL("INSERT OR IGNORE INTO visual_reference_uses(source,profile,initiative) VALUES(?,'E04',?)",arrayOf(prior,id))
                require(db.rawQuery("SELECT initiative FROM visual_reference_uses WHERE source=? AND profile='E04'",arrayOf(prior)).use{
                    it.moveToFirst()&&it.getString(0)==id}){"This retained original rig already has an Animation adaptation"}
            }
        }
        work.optJSONObject("projectDuetSeed")?.let{source->
            val id=work.getString("id");require(work.getString("profile")=="E05"&&p.sha.matches(source.getString("key")))
            db.execSQL("INSERT OR IGNORE INTO visual_reference_uses(source,profile,initiative) VALUES(?,'E05',?)",arrayOf(source.getString("key"),id))
            require(db.rawQuery("SELECT initiative FROM visual_reference_uses WHERE source=? AND profile='E05'",arrayOf(source.getString("key"))).use{it.moveToFirst()&&it.getString(0)==id})
        }
        work.optJSONObject("projectSceneDialogue")?.let{scene->
            NexusOriginalSceneDialogue.validate(scene)
            val id=work.getString("id");require(work.getString("profile")=="E06"&&!work.has("source")&&!work.has("explicitBrief")&&!work.has("projectNarrativeSpeaker"))
            val key=scene.getString("key")
            scene.optJSONObject("correctiveReattempt")?.let{proof->
                val priorId=proof.getString("priorWork")
                val owner=db.rawQuery("SELECT initiative FROM visual_reference_uses WHERE source=? AND profile='E06'",arrayOf(key)).use{if(it.moveToFirst())it.getString(0)else null}
                if(owner!=id){
                    require(owner==priorId)
                    val prior=checkNotNull(rows(db,"id=?",arrayOf(priorId),limit="1").singleOrNull())
                    require(sceneFailed(db,prior)&&NexusSceneVoiceReattempt.valid(prior,scene,proof))
                    db.execSQL("UPDATE visual_reference_uses SET initiative=? WHERE source=? AND profile='E06' AND initiative=?",arrayOf(id,key,priorId))
                }
            }
            db.execSQL("INSERT OR IGNORE INTO visual_reference_uses(source,profile,initiative) VALUES(?,'E06',?)",arrayOf(key,id))
            require(db.rawQuery("SELECT initiative FROM visual_reference_uses WHERE source=? AND profile='E06'",arrayOf(key)).use{it.moveToFirst()&&it.getString(0)==id})
        }
        work.optJSONObject("projectNarrativeSpeaker")?.let{source->
            NexusOriginalNarrativeSpeaker.validate(source)
            val id=work.getString("id");require(work.getString("profile")=="E06"&&!work.has("source")&&!work.has("explicitBrief"))
            val key=source.getString("utteranceKey")
            db.execSQL("INSERT OR IGNORE INTO visual_reference_uses(source,profile,initiative) VALUES(?,'E06',?)",arrayOf(key,id))
            require(db.rawQuery("SELECT initiative FROM visual_reference_uses WHERE source=? AND profile='E06'",arrayOf(key)).use{
                it.moveToFirst()&&it.getString(0)==id}){"This native attributed original utterance already has a retained Voice adaptation"}
        }
        work.optJSONObject("projectDialogueSource")?.let{source->
            NexusOriginalAnimationDialogue.validate(source)
            val id=work.getString("id");require(work.getString("profile")=="E04"&&!work.has("projectRigSource")&&!work.has("requiredOriginal"))
            work.optJSONObject("projectVisualSource")?.let{visual->require(visual.getString("project")==source.getString("project"))}
            val prior=source.getString("work")
            db.execSQL("INSERT OR IGNORE INTO visual_reference_uses(source,profile,initiative) VALUES(?,'E04',?)",arrayOf(prior,id))
            require(db.rawQuery("SELECT initiative FROM visual_reference_uses WHERE source=? AND profile='E04'",arrayOf(prior)).use{
                it.moveToFirst()&&it.getString(0)==id}){"This authored original dialogue already has an Animation adaptation"}
        }
        work.optJSONObject("projectCompositionSource")?.let{source->
            NexusProjectCompositionReference.validate(source)
            val profile=work.getString("profile");val id=work.getString("id")
            require(profile in setOf("E01","E02")&&!work.has("requiredOriginal"))
            val key=NexusProjectCompositionReference.key(source)
            db.execSQL("INSERT OR IGNORE INTO visual_reference_uses(source,profile,initiative) VALUES(?,?,?)",arrayOf(key,profile,id))
            require(db.rawQuery("SELECT initiative FROM visual_reference_uses WHERE source=? AND profile=?",arrayOf(key,profile)).use{it.moveToFirst()&&it.getString(0)==id})
        }
        work.optJSONObject("specialistProposal")?.let{proposal->
            work.optJSONObject("characterDesign")?.let{design->
                require(design.getString("designRole")=="source-conditioned-variant"&&work.getString("profile") in setOf("E01","E02")&&
                    design.getString("project")==proposal.getString("requestedProject"))
                val key=p.digest(JSONObject().put("kind","specialist-original-character-variant").put("identity",design.getString("identityKey"))
                    .put("knowledge",design.getJSONObject("workingKnowledge")).put("producer",work.getString("producer")))
                val profile=work.getString("profile");val id=work.getString("id")
                db.execSQL("INSERT OR IGNORE INTO visual_reference_uses(source,profile,initiative) VALUES(?,?,?)",arrayOf(key,profile,id))
                require(db.rawQuery("SELECT initiative FROM visual_reference_uses WHERE source=? AND profile=?",arrayOf(key,profile)).use{
                    it.moveToFirst()&&it.getString(0)==id}){"This exact original Character, Knowledge and producer already have a retained independent continuation"}
            }
            require(!work.has("ideation")&&!work.has("explicitBrief")&&!work.has("derivedBrief")&&proposal.getString("profile")==work.getString("profile")&&
                proposal.getString("seed")==work.getString("id")&&p.sha.matches(proposal.getString("directionKey")))
            val sources=proposal.getJSONArray("sources")
            val terms=proposal.optJSONObject("composition")?.getJSONArray("terms")?:JSONArray()
            val id=work.getString("id");val profile=work.getString("profile")
            val raw=JSONArray((0 until sources.length()).map{sources.getJSONObject(it).getString("namespace")}+
                (0 until terms.length()).map{"control:"+terms.getString(it)}).toString()
            val indexed=db.rawQuery("SELECT 1 FROM specialist_directions WHERE work=? AND profile=? AND sources=? AND source_indexed=1",
                arrayOf(id,profile,raw)).use{it.moveToFirst()}
            db.execSQL("INSERT OR REPLACE INTO specialist_directions(work,profile,direction,sources,phase,output_sha,source_indexed) VALUES(?,?,?,?,?,?,?)",
                arrayOf(id,profile,proposal.getString("directionKey"),raw,work.getString("phase"),
                    work.optJSONObject("result")?.optString("sha")?.takeIf(p.sha::matches),if(indexed)1 else 0))
            if(!indexed)indexSpecialistSources(db,id,profile,raw)
        }
        require(db.insertWithOnConflict("work",null,values,SQLiteDatabase.CONFLICT_REPLACE)>=0)
        if(work.getString("phase")=="finished"&&work.has("characterDesign"))
            db.execSQL("INSERT OR IGNORE INTO design_offers(work,offered) VALUES(?,0)",arrayOf(work.getString("id")))
        if(work.getString("phase")=="finished"&&work.getString("profile")=="E04"&&!work.has("explicitBrief")){
            motionOffers(db)
            db.execSQL("INSERT OR IGNORE INTO finished_motion_offers(work) VALUES(?)",arrayOf(work.getString("id")))
            if(work.has("projectRigSource")&&!work.has("projectRigDonor")&&!work.has("projectRigCycle"))
                db.execSQL("INSERT OR IGNORE INTO finished_rig_observations(work) VALUES(?)",arrayOf(work.getString("id")))
        }
    }
    private fun put(c:Context,work:JSONObject){
        val store=Store(c.applicationContext)
        try{
            val db=store.writableDatabase;db.beginTransaction()
            try{
                val current=rows(db,"id=?",arrayOf(work.getString("id")),limit="1").singleOrNull()
                if(current!=null&&current.optLong("controlRevision")!=work.optLong("controlRevision"))throw OperationCanceledException()
                saveRow(db,work);db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }finally{store.close()}
    }
    /** A stable exact observed failure witness for cross-domain autonomous
     * improvement. No personal rating, private prose, or manufactured
     * failure result is exposed. */
    private fun failure(c:Context,w:JSONObject,code:String,witness:JSONObject){
        val downstream=binding(c,w,"producer")
        val ideation=NexusImprovementEvidencePolicy.ideation(code)
        val pin=if(ideation)binding(c,w,"ideation")else downstream
        require(!ideation||pin.profile=="E07")
        val receiptSha=p.digest(witness)
        val id=p.digest(JSONObject().put("work",w.getString("id")).put("producer",pin.sha).put("code",code).put("receipt",receiptSha))
        val now=System.currentTimeMillis()
        val body=JSONObject().put("eventId",id).put("workId",w.getString("id")).put("profile",pin.profile)
            .put("producerSha",pin.sha).put("producerRevision",pin.revision).put("updated",now).put("failureCode",code)
            .put("receiptSha",receiptSha).put("executionRole",if(ideation)"ideation" else "production")
            .put("workProfile",w.getString("profile")).put("workProducerSha",downstream.sha)
        if(ideation)body.put("operation","nativeWritingSection")
        w.optString("objective").takeIf(p.uuid::matches)?.let{id->
            body.put("objective",id)
            w.optString("objectiveRevision").toLongOrNull()?.takeIf{it>0}?.let{body.put("objectiveGeneration",it)}
        }
        val store=Store(c.applicationContext)
        try{
            store.writableDatabase.insertWithOnConflict("failure_events",null,ContentValues().apply{
                put("id",id);put("work",w.getString("id"));put("updated",now);put("body",p.canonical(body))
            },SQLiteDatabase.CONFLICT_IGNORE)
        }finally{store.close()}
    }
    fun failureObservations(c:Context,after:Long,limit:Int,afterId:String=""):List<JSONObject>{
        require(after>=0&&limit>0)
        val rows=read(c){db->db.rawQuery("SELECT body FROM failure_events WHERE updated>? OR (updated=? AND id>?) ORDER BY updated,id LIMIT ?",
            arrayOf(after.toString(),after.toString(),afterId,limit.toString())).use{cursor->buildList{while(cursor.moveToNext())add(JSONObject(cursor.getString(0)))}}}
        return rows.map{row->
            if(!NexusImprovementEvidencePolicy.ideation(row.optString("failureCode"))||row.has("executionRole"))row
            else {
                // The old journal attributed this outcome to the intended
                // output specialist. Rebind only from its exact retained
                // original work and immutable ideation binding. If either
                // is no longer available, leave the original receipt intact;
                // the improvement ledger must not infer the actor.
                runCatching{
                    val w=checkNotNull(load(c,row.getString("workId")))
                    val downstream=binding(c,w,"producer");val idea=binding(c,w,"ideation")
                    require(w.getString("profile")==row.getString("profile")&&downstream.sha==row.getString("producerSha")&&idea.profile=="E07")
                    p.copy(row).put("profile",idea.profile).put("producerSha",idea.sha).put("producerRevision",idea.revision)
                        .put("executionRole","ideation").put("workProfile",downstream.profile).put("workProducerSha",downstream.sha)
                        .put("operation","nativeWritingSection").apply{
                            if(row.optString("objective")==w.optString("objective")&&p.uuid.matches(row.optString("objective")))
                                w.optString("objectiveRevision").toLongOrNull()?.takeIf{it>0}?.let{put("objectiveGeneration",it)}
                        }
                }.getOrDefault(row)
            }
        }
    }
    private fun phase(c:Context,w:JSONObject,next:String,note:String){
        w.put("phase",next).put("note",note).put("due",0L).put("failures",0);put(c,w)
    }
    private fun delay(c:Context,w:JSONObject,note:String,minutes:Long){
        w.put("due",System.currentTimeMillis()+TimeUnit.MINUTES.toMillis(minutes)).put("note",note);put(c,w)
    }
    private fun binding(c:Context,w:JSONObject,key:String)=NexusPrivateReviewSource.parse(c,Uri.parse(w.getString(key)))
    private fun producer(c:Context,profile:String,signal:CancellationSignal):NexusPrivateReviewSource.Binding{
        val exact=if(profile in setOf("E01","E02","E03","E04"))NexusOrdinaryVisualEdition.open(c,profile,signal)
            else NexusControlAssetWork.general(c,profile)
        require(exact.kind=="integrated"&&exact.profile==profile);NexusIntegratedExecutables.retained(c,exact);return exact
    }
    private fun chosen(w:JSONObject)=w.getJSONArray("ideas").getJSONObject(w.getInt("selected"))
    private fun authoredBrief(w:JSONObject):String{
        w.optJSONObject("projectDuetSeed")?.let{source->return if(source.optBoolean("parallel"))"Develop one independently composed original simultaneous a-cappella vocal work for this established project cast, preserving both fictional performers' distinct voices." else "Develop one independently composed original alternating vocal work for this established project cast, preserving each fictional performer's own voice."}
        w.optJSONObject("nativeExpression")?.let{return it.getString("line")}
        val idea=w.optString("explicitBrief").takeIf{it.isNotBlank()}?:w.optString("derivedBrief").takeIf{it.isNotBlank()}?:
            w.optJSONObject("specialistProposal")?.getString("goal")?:chosen(w).getString("text")
        val design=w.optJSONObject("characterDesign")?:return idea
        return design.getString("designInstruction")+"\n"+idea
    }
    private fun validateDesignSource(c:Context,design:JSONObject,signal:CancellationSignal){
        signal.throwIfCanceled()
        val project=design.getString("project")
        if(design.has("originKind")){
            val origin=checkNotNull(load(c,design.getString("originWork")))
            val intent=origin.getJSONObject("authoredCharacter")
            require(origin.getString("profile") in setOf("E01","E02")&&origin.getString("project")==project&&
                intent.getString("name")==design.getString("identity")&&intent.getString("scope")==design.getString("scope")&&
                intent.getString("kind")==design.getString("originKind")&&p.digest(intent)==design.getString("originIntentSha"))
            when(intent.getString("kind")){
                "explicit-character-creation"->require(origin.has("explicitBrief")&&
                    p.digest(origin.getString("explicitBrief"))==intent.getString("briefSha"))
                "native-character-creation"->{
                    require(!origin.has("explicitBrief")&&origin.has("selected")&&origin.has("ideation"))
                    val idea=chosen(origin)
                    val receipt=origin.getJSONObject("characterIntentReceipt")
                    val pin=binding(c,origin,"ideation")
                    require(pin.profile=="E07"&&listOf(idea,receipt).all{row->
                        row.optString("schema")=="asterion.writing-section/1"&&row.optString("revision")==pin.revision&&row.optString("namespace")==pin.namespace&&
                            !row.optBoolean("qualityAccepted",true)&&!row.optBoolean("canonicalWrite",true)
                    })
                    require(idea.optBoolean("complete")&&p.digest(idea.getString("text"))==idea.getString("literalSha256")&&
                        intent.getString("briefSha")==idea.getString("literalSha256")&&intent.getString("receiptSha")==p.digest(receipt)&&
                        authoredName(idea,receipt)==intent.getString("name"))
                }
                else->error("Unsupported original character authorship")
            }
            require(design.getString("identityKey")==p.digest(JSONObject().put("project",project)
                .put("identity",design.getString("identity")).put("scope",design.getString("scope"))))
            return
        }
        val story=checkNotNull(load(c,design.getString("storyWork")))
        require(story.getString("profile")=="E07"&&story.getString("phase")=="finished"&&story.getString("project")==project)
        val source=story.getJSONObject("result")
        require(source.getString("sha")==design.getString("storySha"))
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content").appendPath("E07")
            .appendPath(source.getString("id")).appendPath(source.getString("file")).build()
        val (saved,file)=NexusIntegratedResults.resolve(c,uri)
        require(saved.sha==design.getString("storySha")&&saved.project==project)
        NexusIntegratedResults.verify(file,saved,signal)
        val witness=NexusOriginalStoryState.witnesses(c,project,saved.sha,design.getString("identity"),design.getString("scope"),design.getString("parser"),0,1,design.getInt("storySection")).single()
        require(witness.getString("sourceSha256")==saved.sha&&p.digest(witness)==design.getString("claimWitnessSha"))
        require(design.getString("identityKey")==p.digest(JSONObject().put("project",project)
            .put("identity",design.getString("identity")).put("scope",design.getString("scope"))))
    }
    /** Exact source-time intended design, then exact ordinary native output.
     * This is working author-defined continuity, never resemblance acceptance. */
    fun characterDesignReceipt(c:Context,workId:String,signal:CancellationSignal):JSONObject?{
        val work=load(c,workId)?:return null
        val design=work.optJSONObject("characterDesign")?:return null
        if(work.optString("phase")!="finished"||work.optString("profile") !in setOf("E01","E02"))return null
        require(work.getString("project")==design.getString("project")&&
            (!work.has("explicitBrief")||design.optString("originKind")=="explicit-character-creation"))
        validateDesignSource(c,design,signal)
        val jobId=work.getString("job")
        val job=checkNotNull(NexusArtworkJobs.read(c,jobId));val request=job.getJSONObject("request")
        require(job.getString("state")=="complete"&&request.getString("originalInitiative")==workId&&
            request.getString("project")==work.getString("project")&&request.getString("producer")==work.getString("producer")&&
            request.getString("originalBrief").startsWith(design.getString("designInstruction")+"\n"))
        require(p.digest(request)==jobId)
        val result=checkNotNull(NexusArtworkJobs.result(c,job))
        val selected=work.getJSONObject("result")
        require(selected.getString("sha")==result.sha&&selected.getString("id")==result.id&&selected.getString("job")==jobId&&result.project==work.getString("project"))
        val (saved,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,result))
        require(saved==result);NexusIntegratedResults.verify(file,result,signal)
        val native=NexusArtworkLibrary.review(c,result,signal).native
        val variant=design.optString("designRole")=="source-conditioned-variant"
        val actualCondition=observedCharacterCondition(c,design,request,native,signal)
        if(variant&&actualCondition==null)return null
        work.optJSONObject("characterProductionCondition")?.let{prior->require(actualCondition!=null&&p.same(prior,actualCondition))}
        require(native.getString("originalInitiative")==workId&&native.getString("encodedSha256")==result.sha&&native.getString("executable")==result.producer)
        val receiptFile=File(file.parentFile,"receipt.json")
        val receiptSha=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(receiptFile.readBytes()))
        val receipt=NexusIntegratedResults.evolutionReceipt(c,result.id,receiptSha,signal)
        require(receipt.getJSONObject("nativeResult").getString("encodedSha256")==result.sha)
        return p.copy(design).put("schema","nexus.original-character-design/1").put("work",workId)
            .put("producer",result.producer).put("producerRevision",result.revision).put("profile",result.profile)
            .put("outputId",result.id).put("outputFile",result.file).put("outputSha",result.sha).put("outputBytes",result.bytes)
            .put("outputMime",result.mime).put("job",jobId).put("jobRequestDigest",jobId).put("nativeReceiptSha",receiptSha)
            .put("designIntentSha",p.digest(design)).put("designBriefSha",p.digest(request.getString("originalBrief")))
            .put("ownerAccepted",false).put("independentIdentityAccepted",false)
            .also{receipt->actualCondition?.let{receipt.put("actualCondition",it)}}
    }
    /** A confirmed request alone does not establish visual conditioning.
     * Use the same actual native source/appearance observation both before
     * publication and when the finished design is recovered for Knowledge. */
    private fun observedCharacterCondition(c:Context,design:JSONObject,request:JSONObject,native:JSONObject,signal:CancellationSignal):JSONObject?{
        signal.throwIfCanceled()
        val pins=request.getJSONArray("knowledge")
        val characterPins=(0 until pins.length()).map(pins::getJSONObject).filter{
            NexusPrivateReviewSource.parse(c,Uri.parse(it.getString("uri"))).profile=="K01"
        }
        val variant=design.optString("designRole")=="source-conditioned-variant"
        var actualCondition:JSONObject?=null
        if(variant){
            val exact=design.getJSONObject("workingKnowledge")
            require(characterPins.size==1&&p.same(characterPins.single(),exact))
            val binding=NexusPrivateReviewSource.parse(c,Uri.parse(exact.getString("uri")))
            fun exactPin(pin:JSONObject)=pin.getString("sha256")==binding.sha&&pin.getString("revision")==binding.revision&&
                pin.getString("manifestChunk")==exact.getString("manifest")
            val prepared=native.optJSONArray("artworkKnowledgeEvidence")?:return null
            if((0 until prepared.length()).map(prepared::getJSONObject).none(::exactPin))return null
            val direct=native.optJSONArray("artworkIdentityReferenceSources")?:JSONArray()
            val primarySha=design.getString("primaryOriginalSha")
            val used=(0 until direct.length()).map(direct::getJSONObject).firstOrNull{row->
                exactPin(row.getJSONObject("knowledgePin"))&&row.getJSONArray("views").let{views->
                    views.length()>=2&&(0 until views.length()).map(views::getJSONObject).any{it.getString("originalSha256")==primarySha}
                }
            }
            if(used!=null)actualCondition=JSONObject().put("kind","direct-multi-view-reference").put("source",p.digest(used))
            else if(design.optString("workingCondition")=="typed-single-source-appearance"){
                val subjects=native.optJSONObject("artworkConstruction")?.optJSONArray("characters")?:return null
                val subject=(0 until subjects.length()).map(subjects::getJSONObject).singleOrNull{it.getString("id")=="original-project:"+design.getString("identityKey")}?:return null
                val appearance=subject.optJSONObject("appearance")?.takeIf{it.length()>0}?:return null
                // Verify the exact selected signed file still carries the
                // author-defined canonical source and its actual observed roster.
                val row=NexusKnowledgeFiles.metadata(c,binding)
                require(row.getString("manifestChunk")==exact.getString("manifest")&&row.getJSONObject("originalProjectIdentity").getString("outputSha")==primarySha)
                val originals=NexusArtworkKnowledge.localizerOriginals(c,row,signal)?.second?:return null
                require(primarySha in originals)
                actualCondition=JSONObject().put("kind","typed-single-source-appearance").put("appearanceSha",p.digest(appearance))
                    .put("primaryObservedSha",primarySha).put("directPixelReference",false)
            }else return null
        }else require(characterPins.isEmpty())
        return actualCondition
    }
    private fun objectiveCurrent(c:Context,w:JSONObject):Boolean=
        !w.has("objective")||runCatching{
            val id=w.getString("objective");val revision=w.getString("objectiveRevision")
            val actual=binding(c,w,"producer")
            val ideation=if(w.has("ideation"))binding(c,w,"ideation").sha else ""
            NexusPersistentIntent.mayExecute(c,id,revision)&&NexusPersistentIntent.mayUseProducer(c,id,revision,actual.sha,ideation)
        }.getOrDefault(false)
    internal fun checkInitiative(c:Context,id:String,signal:CancellationSignal){
        signal.throwIfCanceled()
        val row=load(c,id)?:throw OperationCanceledException()
        if(row.optString("phase") in setOf("paused","withdrawn")||!objectiveCurrent(c,row)||
            !row.has("explicitBrief")&&!NexusInitiativePower.intensiveReady(c)){
            signal.cancel();throw OperationCanceledException()
        }
    }
    /** Explicit persistent intent from the existing owner-authorized bridge.
     * Its brief is the immutable production input and does not become an
     * independent preference observation or generated concept. */
    fun enqueueObjective(c:Context,objectiveId:String,revision:String,profile:String,brief:String,project:String?,
                         signal:CancellationSignal,writingKind:String?=null,requiredOriginal:JSONObject?=null):String{
        require(objectiveId.isNotBlank()&&revision.isNotBlank()&&profile in profiles&&brief.isNotBlank())
        if(writingKind!=null)require(profile=="E07"&&NexusWritingCreative.Kind.read(writingKind).wire==writingKind)
        if(requiredOriginal!=null){require(profile in setOf("E01","E02","E03","E04"));requireReferenceShape(requiredOriginal)}
        val id=UUID.nameUUIDFromBytes(p.utf8(p.canonical(JSONObject().put("objective",objectiveId).put("revision",revision)))).toString()
        load(c,id)?.let{work->
            require(work.getString("objective")==objectiveId&&work.getString("objectiveRevision")==revision&&work.getString("profile")==profile&&
                work.getString("explicitBrief")==brief&&work.optString("requestedProject")==project.orEmpty()&&work.optString("writingKind")==writingKind.orEmpty()&&sameReference(work.optJSONObject("requiredOriginal"),requiredOriginal))
            return id
        }
        signal.throwIfCanceled()
        val native=producer(c,profile,signal)
        if(project!=null)require(DurableWorkspace(File(c.filesDir,"art-reconstruction-v1")).projects().any{it.id==project})
        val title=brief.lineSequence().first{it.isNotBlank()}.trim().take(80)
        val w=JSONObject().put("id",id).put("profile",profile).put("objective",objectiveId).put("objectiveRevision",revision)
            .put("explicitBrief",brief).put("requestedProject",project.orEmpty()).put("writingKind",writingKind.orEmpty())
            .put("title",title).put("workspaceName",title+" · "+id.take(8)).put("phase","workspace").put("due",0L)
            .put("producer",NexusPrivateReviewSource.uri(c,native).toString())
            .put("preference",JSONObject().put("features",JSONArray())).put("ideas",JSONArray()).put("ownerAccepted",false)
        requiredOriginal?.let{w.put("requiredOriginal",p.copy(it))}
        put(c,w);return id
    }
    @Synchronized fun enqueueAuthoredCharacter(c:Context,name:String,brief:String,project:String?,signal:CancellationSignal,
                                 requestId:String?=null):String{
        val requestedName=name.trim()
        require(requestId==null||p.uuid.matches(requestId))
        val exactRequest=requestId?.let{UUID.nameUUIDFromBytes(p.utf8("authored-original-character-request/"+it)).toString()}
        val suppliedDefinition=brief.trim().ifBlank{requestedName}.ifBlank{
            "Independently invent an original character whose identity, personality and appearance are coherent. The name is not yet assigned."
        }
        exactRequest?.let{id->load(c,id)?.let{existing->
            require(existing.optString("requestedAstraProject")==project.orEmpty()&&
                existing.getJSONObject("authoredCharacter").getString("briefSha")==p.digest(suppliedDefinition))
            NexusInitiativeWorker.nudge(c,"creative");return id
        }}
        val unnamed=requestedName.isBlank()
        // A private locator is not a canonical name; independent unnamed designs
        // must never collide simply because they share a project.
        val identity=if(unnamed)"Unnamed original "+(requestId?:UUID.randomUUID().toString()) else requestedName
        val definition=suppliedDefinition
        val displayTitle=if(unnamed)"Unnamed original" else identity
        val space=DurableWorkspace(File(c.filesDir,"art-reconstruction-v1"))
        var admitted:NexusPrivateReviewSource.Binding?=null
        val selectedProject=project?.takeIf{it.isNotBlank()}?.let{chosen->
            require(space.projects().any{it.id==chosen});chosen
        }?:run{
            signal.throwIfCanceled();admitted=producer(c,"E01",signal)
            val title=displayTitle+" · Original"+(requestId?.let{" · "+it}.orEmpty())
            if(requestId!=null)space.projects().singleOrNull{it.name==title}?.id?:space.createProject(title).id
            else space.createProject(title).id
        }
        val scope="authored-original-character"
        val key=p.digest(JSONObject().put("project",selectedProject).put("identity",identity).put("scope",scope))
        val id=exactRequest?:UUID.nameUUIDFromBytes(p.utf8("authored-original-character/"+key)).toString()
        load(c,id)?.let{existing->
            require(existing.getJSONObject("authoredCharacter").getString("name")==identity&&existing.getString("project")==selectedProject)
            NexusInitiativeWorker.nudge(c,"creative");return id
        }
        signal.throwIfCanceled()
        val native=admitted?:producer(c,"E01",signal)
        val intent=JSONObject().put("kind","explicit-character-creation").put("name",identity).put("scope",scope)
            .put("briefSha",p.digest(definition)).put("unnamedOriginal",unnamed)
        val w=JSONObject().put("id",id).put("profile","E01").put("project",selectedProject).put("requestedProject",selectedProject)
            .apply{if(requestId!=null)put("requestedAstraProject",project.orEmpty())}
            .put("explicitBrief",definition).put("authoredCharacter",intent).put("title",displayTitle)
            .put("workspaceName",if(unnamed)displayTitle+" · "+id.take(8) else identity).put("phase","workspace").put("due",0L)
            .put("producer",NexusPrivateReviewSource.uri(c,native).toString())
            .put("preference",JSONObject().put("features",JSONArray())).put("ideas",JSONArray()).put("ownerAccepted",false)
        w.put("characterDesign",authoredDesign(w,selectedProject))
        put(c,w);NexusInitiativeWorker.nudge(c,"creative");return id
    }

    /** Owner-created original's exact runtime state, never infer success
     * from the existence of a scheduled work row. */
    internal fun authoredCharacterStatus(c:Context,id:String):JSONObject?=load(c,id)?.takeIf{it.has("authoredCharacter")}?.let{row->
        JSONObject().put("phase",row.optString("phase")).put("project",row.optString("project"))
            .put("identityKey",row.optJSONObject("characterDesign")?.optString("identityKey"))
            .put("detail",row.optString("note").ifBlank{row.optString("detail").ifBlank{row.optString("status")}})
    }

    private fun authoredDesign(work:JSONObject,project:String):JSONObject{
        val intent=work.getJSONObject("authoredCharacter")
        val name=intent.getString("name");val scope=intent.getString("scope")
        val identity=p.digest(JSONObject().put("project",project).put("identity",name).put("scope",scope))
        return JSONObject().put("project",project).put("identity",name).put("scope",scope).put("identityKey",identity)
            .put("originKind",intent.getString("kind")).put("originWork",work.getString("id"))
            .put("originIntentSha",p.digest(intent)).put("designRole","primary")
            .put("unnamedOriginal",intent.optBoolean("unnamedOriginal"))
            .put("designInstruction",if(intent.optBoolean("unnamedOriginal"))"Create an independently authored, currently unnamed original character from this specific intended design. A private locator is not a character name. Preserve its distinct identity." else "Create the authored original character "+name+" from this specific intended design. Preserve its distinct identity; this is an authored definition, not recognition of another character.")
    }

    /** The native ideator must actually have authored the character name in
     * the admitted concept BEFORE visual production. The compact second
     * response is an authorship selection, never a face/name inference. */
    internal fun authoredName(idea:JSONObject,receipt:JSONObject):String?{
        if(!idea.optBoolean("complete")||!receipt.optBoolean("complete"))return null
        val concept=idea.optString("text");val literal=receipt.optString("text")
        if(p.digest(concept)!=idea.optString("literalSha256")||p.digest(literal)!=receipt.optString("literalSha256"))return null
        val name=literal.trim()
        if(name.isBlank()||name=="0"||name.any{it=='\n'||it=='\r'}||!concept.contains(name))return null
        return name
    }

    private data class InferredProducers(val native:NexusPrivateReviewSource.Binding,val writer:NexusPrivateReviewSource.Binding?){
        fun routes(profile:String)=NexusInferredCreativeRoutes.ordered(profile,native.sha,writer?.sha,NexusSpecialistInitiative.supports(profile))
    }
    private fun inferredProducers(c:Context,profile:String,signal:CancellationSignal):InferredProducers{
        val native=producer(c,profile,signal)
        val writer=if(profile=="E07")native else try{producer(c,"E07",signal)}
        catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();null}
        return InferredProducers(native,writer)
    }
    /** The scheduler and ordinary enrollment consult exactly the same
     * acquired producer policy. A listed independent route is only an
     * opportunity; actual specialist planning still must succeed. */
    internal fun availableInferredPairs(c:Context,profile:String,signal:CancellationSignal):List<NexusInferredCreativeRoutes.Pairing> =
        inferredProducers(c,profile,signal).routes(profile)

    /** An inferred objective is not an owner brief. The exact evidence and
     * proposed direction remain attached, while native ideation can choose a
     * different coherent original. */
    fun enqueueInferredObjective(c:Context,objectiveId:String,revision:String,profile:String,direction:String,
                                 signal:CancellationSignal,evidenceReceipt:String,project:String?=null,
                                 admitted:(NexusInferredCreativeRoutes.Pairing)->Boolean={true}):String{
        require(objectiveId.isNotBlank()&&revision.isNotBlank()&&profile in profiles&&direction.isNotBlank()&&evidenceReceipt.isNotBlank())
        val id=UUID.nameUUIDFromBytes(p.utf8(p.canonical(JSONObject().put("objective",objectiveId).put("revision",revision)))).toString()
        load(c,id)?.let{work->
            require(!work.has("explicitBrief")&&work.getString("objective")==objectiveId&&work.getString("objectiveRevision")==revision&&
                work.getString("profile")==profile&&work.getString("inferredDirection")==direction&&work.getString("objectiveEvidence")==evidenceReceipt&&work.optString("requestedProject")==project.orEmpty())
            return id
        }
        signal.throwIfCanceled()
        val producers=inferredProducers(c,profile,signal);val native=producers.native
        if(project!=null)require(DurableWorkspace(File(c.filesDir,"art-reconstruction-v1")).projects().any{it.id==project})
        val work=JSONObject().put("id",id).put("profile",profile).put("objective",objectiveId).put("objectiveRevision",revision).put("requestedProject",project.orEmpty())
            .put("inferredDirection",direction).put("objectiveEvidence",evidenceReceipt).put("phase","idea").put("due",0L)
            .put("producer",NexusPrivateReviewSource.uri(c,native).toString())
            .put("preference",preference(c,profile)).put("ideas",JSONArray()).put("explore",true).put("ownerAccepted",false)
        for(route in NexusInferredCreativeRoutes.admissible(producers.routes(profile),{route->!admitted(route)})){
            signal.throwIfCanceled()
            if(route.ideation.isEmpty()){
                if(!prepareSpecialist(c,work,native,signal,direction))continue
            }else{
                val writer=checkNotNull(producers.writer);require(writer.sha==route.ideation)
                work.put("ideation",NexusPrivateReviewSource.uri(c,writer).toString())
                // Let actual E07 concept intent determine song vs instrumental
                // only when the E06 performance capability is also available.
                // The absence of that voice route never invents lyrics or vocals.
                if(profile=="E05")work.put("song",try{producer(c,"E06",signal);true}
                    catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();false})
            }
            put(c,work);return id
        }
        throw IllegalStateException("No compatible, independently admissible creative producer route is currently available")
    }
    fun objectiveStatus(c:Context,workId:String):JSONObject?{
        val work=load(c,workId)?:return null
        val status=JSONObject().put("id",workId).put("phase",work.getString("phase")).put("objective",work.optString("objective"))
            .put("objectiveRevision",work.optString("objectiveRevision")).put("note",work.optString("note")).put("ownerAccepted",false)
        val selected=binding(c,work,"producer")
        status.put("producerSha",selected.sha).put("producerRevision",selected.revision)
        val priorIdea=if(work.has("ideation"))binding(c,work,"ideation")else null
        priorIdea?.let{status.put("ideationProducerSha",it.sha).put("ideationProducerRevision",it.revision)}
        if(work.getString("phase")=="unfinished"){
            val current=runCatching{producer(c,selected.profile,CancellationSignal())}.getOrNull()
            val replacement=current!=null&&current.kind=="integrated"&&current.profile==selected.profile&&current.sha!=selected.sha
            status.put("replacementProducerAvailable",replacement)
            if(replacement)status.put("replacementProducerSha",checkNotNull(current).sha).put("replacementProducerRevision",current.revision)
            if(work.has("inferredDirection")){
                // A failed writing-assisted route need not indefinitely block
                // a compatible independent specialist. Conversely, do not
                // silently offer an instrumental replacement for a decided
                // vocal original. Available pairs are untested possibilities.
                val alternatives=try{availableInferredPairs(c,selected.profile,CancellationSignal())}
                    catch(_:Exception){emptyList()}
                status.put("alternativeProducerRoutes",JSONArray(alternatives.filterNot{selected.profile=="E05"&&work.optBoolean("song")&&it.ideation.isEmpty()}.map{
                    JSONObject().put("producer",it.producer).put("ideation",it.ideation).put("independentlyQualified",false)
                }))
            }
            if(work.has("ideation")){
                val previousIdea=binding(c,work,"ideation")
                val nextIdea=runCatching{producer(c,"E07",CancellationSignal())}.getOrNull()
                val alternate=nextIdea!=null&&nextIdea.kind=="integrated"&&nextIdea.profile=="E07"&&nextIdea.sha!=previousIdea.sha
                status.put("replacementIdeationAvailable",alternate)
                if(alternate)status.put("replacementIdeationProducerSha",checkNotNull(nextIdea).sha).put("replacementIdeationProducerRevision",nextIdea.revision)
            }
        }
        work.optJSONObject("result")?.let{status.put("result",it)}
        work.optJSONObject("delivery")?.let{d->
            status.put("delivery",d)
            val registry=NexusRegistry(c);val item=registry.findLocation(d.getLong("location"),d.getString("sha"))
            val cloud=if(item!=null&&item.sha256==d.getString("sha")&&item.length==d.getLong("bytes"))NexusCloudPublication.status(c,item)else "Unavailable"
            // Existing publication status only emits this exact prefix after
            // publicationProven has checked the original SHA and length.
            // Legacy multiple scoped destinations must all be verified.
            val assigned=Regex("^TeraBox: (\\d+) of (\\d+) assigned accounts verified · ").find(cloud)
            val allAssigned=assigned?.let{it.groupValues[1].toIntOrNull()?.let{count->count>0&&count==it.groupValues[2].toIntOrNull()}}==true
            val cloudProven=cloud.startsWith("TeraBox verified · ")||allAssigned
            // The producer verified the retained output at finish. Recheck
            // full bytes only when cloud is proven and objective can settle.
            val retained=if(cloudProven&&item!=null)runCatching{registry.retainedOutput(item)}.getOrDefault(false)else false
            status.put("retainedAtFinish",work.getString("phase")=="finished").put("verifiedRetained",retained).put("cloud",cloud)
                .put("verifiedCloud",retained&&cloudProven)
        }
        return status
    }
    private fun control(c:Context,id:String,action:String):JSONObject?{
        val helper=Store(c.applicationContext)
        var changed:JSONObject?=null
        try{
            val db=helper.writableDatabase;db.beginTransaction()
            try{
                val row=rows(db,"id=?",arrayOf(id),limit="1").singleOrNull()?:return null
                val old=row.getString("phase")
                if(old in terminal||action=="paused"&&old=="paused"||action=="resume"&&old!="paused")return row
                when(action){
                    "paused"->row.put("resumePhase",old).put("phase","paused")
                    "resume"->{val resume=row.getString("resumePhase");row.put("phase",resume);row.remove("resumePhase");row.put("due",0L)}
                    "withdrawn"->row.put("phase","withdrawn")
                    else->error("Unsupported objective control")
                }
                row.put("controlRevision",Math.addExact(row.optLong("controlRevision"),1L))
                saveRow(db,row);db.setTransactionSuccessful();changed=row
            }finally{db.endTransaction()}
        }finally{helper.close()}
        return changed
    }
    fun pauseObjective(c:Context,workId:String){
        val work=control(c,workId,"paused")?:return
        if(work.optString("phase")!="paused")return
        val job=work.optString("job")
        if(job.isNotBlank())when(work.getString("profile")){
            "E01","E02"->NexusArtworkJobs.pause(c,job);"E03"->NexusGeometryJobs.pause(c,job);"E04"->NexusAnimationStudioJobs.pause(c,job)
        }
        WorkManager.getInstance(c).cancelUniqueWork("nexus-original-"+workId)
    }
    fun resumeObjective(c:Context,workId:String){
        val work=control(c,workId,"resume")?:return
        val job=work.optString("job")
        if(work.optString("phase")=="await-output"&&job.isNotBlank())when(work.getString("profile")){
            "E01","E02"->if(NexusArtworkJobs.read(c,job)?.optString("state")=="paused")NexusArtworkJobs.resume(c,job)else Unit
            "E03"->if(NexusGeometryJobs.read(c,job)?.optString("state")=="paused")NexusGeometryJobs.resume(c,job)else Unit
            "E04"->if(NexusAnimationStudioJobs.read(c,job)?.optString("state")=="paused")NexusAnimationStudioJobs.resume(c,job)else Unit
        }
        if(work.optString("phase")=="native-worker")schedule(c,workId)
    }
    fun withdrawObjective(c:Context,workId:String){
        pauseObjective(c,workId);control(c,workId,"withdrawn")
    }
    /** A scheduled visual worker cannot begin while its exact native job
     * is not durably bound. The ordinary WorkManager retry handles the
     * enqueue/initiative commit race without adopting a different edition. */
    internal fun abandonedVisualJob(c:Context,initiative:String):Boolean=
        load(c,initiative)?.optString("phase") in setOf("withdrawn","unfinished","finished")
    internal fun checkVisualJob(c:Context,initiative:String,jobId:String,producerUri:String,signal:CancellationSignal){
        checkInitiative(c,initiative,signal)
        val work=load(c,initiative)
        if(work==null||work.optString("phase")=="await-reference"||work.optString("job")!=jobId||work.getString("producer")!=producerUri){
            signal.cancel();throw OperationCanceledException()
        }
        if(work.has("derivedBrief"))validateDerivedSource(c,work,signal)
        work.optJSONObject("geometryReferenceRefit")?.let{proof->
            require(work.getString("profile")=="E03"&&work.optString("geometryRepairOf").isNotBlank())
            val job=checkNotNull(NexusGeometryJobs.read(c,jobId));val request=job.getJSONObject("request")
            require(request.getString("originalRepairOf")==work.getString("geometryRepairOf")&&p.same(request.getJSONObject("referenceRefit"),proof))
        }
        work.optJSONObject("projectRigSource")?.let{proof->
            val job=checkNotNull(NexusAnimationStudioJobs.read(c,jobId));requireRigJob(c,job,proof)
            work.optJSONObject("projectRigDonor")?.let{donor->require(p.same(job.getJSONObject("request").getJSONObject("authoredRigDonor"),donor))}
            work.optJSONObject("projectRigCycle")?.let{cycle->requireRigCycleJob(job.getJSONObject("request"),cycle)}
        }
        work.optJSONObject("projectScreenMotion")?.let{proof->
            val job=checkNotNull(NexusAnimationStudioJobs.read(c,jobId))
            require(p.same(job.getJSONObject("request").getJSONObject("authoredScreenSource"),proof))
            retainedScreenMotion(c,proof,signal)
        }
        work.optJSONObject("projectDialogueSource")?.let{proof->
            val job=checkNotNull(NexusAnimationStudioJobs.read(c,jobId))
            require(p.same(job.getJSONObject("request").getJSONObject("authoredDialogueClock"),proof))
        }
        if(work.has("projectVisualSource")){
            val source=checkNotNull(work.optJSONObject("referenceOriginal"))
            val exact=E04Original.read(source);val proof=work.getJSONObject("projectVisualSource")
            require(exact.sha==proof.getJSONObject("output").getString("sha")&&exact.bytes==proof.getJSONObject("output").getLong("bytes"))
            val job=checkNotNull(if(work.getString("profile")=="E03")NexusGeometryJobs.read(c,jobId)else NexusAnimationStudioJobs.read(c,jobId))
            require(job.getJSONObject("request").getString("authoredReferenceSource")==p.digest(proof))
            requireReferenceJob(c,work.getString("profile"),binding(c,work,"producer"),job,exact)
        }
    }
    fun conceptReceipt(c:Context,project:String,conceptId:String,title:String,description:String,signal:CancellationSignal):JSONObject{
        signal.throwIfCanceled()
        val work=checkNotNull(load(c,conceptId));val selected=chosen(work)
        require(work.getString("project")==project&&work.getString("title")==title&&selected.getString("text")==description&&
            selected.getBoolean("complete")&&p.digest(description)==selected.getString("literalSha256"))
        val pin=binding(c,work,"ideation")
        return JSONObject().put("schema","nexus.original-concept/1").put("concept",conceptId).put("project",project)
            .put("producer",pin.sha).put("namespace",pin.namespace).put("revision",pin.revision)
            .put("literalSha256",p.digest(description)).put("operationDigest",selected.getString("operationDigest"))
            .put("capturedSha256",selected.getString("capturedSha256")).put("ownerAuthored",false).put("independentAcceptance",false)
    }
    private fun manuscripts(c:Context,saved:NexusIntegratedResults.Saved,native:JSONObject):JSONObject?{
        val project=saved.project?:return null
        val request=native.optJSONObject("creative")?:return null
        return read(c){db->rows(db,"project=? AND profile=?",arrayOf(project,"E07")).firstOrNull{row->
            val authored=row.optJSONObject("writingRequest")?:return@firstOrNull false
            val edition=binding(c,row,"producer")
            edition.sha==saved.producer&&edition.revision==saved.revision&&edition.namespace==saved.namespace&&p.same(authored,request)
        }}
    }
    fun ownsManuscript(c:Context,saved:NexusIntegratedResults.Saved,native:JSONObject)=manuscripts(c,saved,native)!=null
    fun bookTitle(c:Context,saved:NexusIntegratedResults.Saved,native:JSONObject)=checkNotNull(manuscripts(c,saved,native)).getString("title")
    fun manuscriptWork(c:Context,saved:NexusIntegratedResults.Saved,native:JSONObject)=manuscripts(c,saved,native)?.getString("id")
    fun manuscriptWithdrawn(c:Context,workId:String)=load(c,workId)?.optString("phase")=="withdrawn"
    fun manuscriptSelected(c:Context,workId:String,sha:String)=load(c,workId)?.optString("publicationCandidate")==sha
    fun audioSelected(c:Context,workId:String,sha:String)=load(c,workId)?.optString("audioCandidate")==sha
    private fun requireReferenceShape(r:JSONObject){require(p.same(NexusIntentContract.requiredOriginal(r).wire(),r))}
    private fun sameReference(a:JSONObject?,b:JSONObject?)=if(a==null||b==null)a==null&&b==null else p.same(a,b)
    private fun referenceCurrent(c:Context,w:JSONObject):Boolean{
        val exact=w.optJSONObject("requiredOriginal")?:return false
        if(w.optString("profile") !in setOf("E01","E02","E03","E04")||!w.has("explicitBrief")||!w.has("objective")||!objectiveCurrent(c,w))return false
        return runCatching{
            requireReferenceShape(exact)
            sameReference(exact,NexusPersistentIntent.requiredOriginal(c,w.getString("objective"),w.getString("objectiveRevision")))
        }.getOrDefault(false)
    }
    /** An acquisition necessity is the still-current, exact owner-authorized
     * source requirement of a native job waiting for that original. */
    fun exactReferenceNeed(c:Context,project:String,revision:String,workId:String):JSONObject?{
        val active=read(c){db->rows(db,"project=? AND profile IN ('E01','E02','E03','E04') AND phase='await-reference'",arrayOf(project))}
        val w=active.singleOrNull{row->row.optString("objectiveRevision")==revision&&
            row.optJSONObject("requiredOriginal")?.optString("work")==workId&&referenceCurrent(c,row)}?:return null
        val required=w.getJSONObject("requiredOriginal")
        val verified=w.optJSONObject("referenceAdmission")?:return null
        val selected=binding(c,w,"producer")
        val profile=w.getString("profile")
        if(verified.optString("producer")!=selected.sha||verified.optString("revision")!=selected.revision||
            verified.optInt("views")<=0||!runCatching{NexusControlAssetWork.general(c,profile)==selected}.getOrDefault(false))return null
        if(profile in setOf("E01","E02")&&!NexusExactCompositionReference.stillCurrent(c,required,verified,CancellationSignal()))
            error("Exact independent owned composition support or Creator edition unavailable")
        when(NexusRasterSurvey.originalStatus(c,required.getString("sha256"),required.getLong("bytes"),CancellationSignal())){
            NexusRasterSurvey.OriginalStatus.EXACT->return null
            // A pending reference must survive uncertainty. The existing
            // Download recheck distinguishes exceptions from resolved needs.
            NexusRasterSurvey.OriginalStatus.UNCERTAIN->error("Exact private original availability unresolved")
            NexusRasterSurvey.OriginalStatus.ABSENT,NexusRasterSurvey.OriginalStatus.DAMAGED->Unit
        }
        // Hashing a large damaged original may outlast an owner change.
        if(!referenceCurrent(c,w)||!runCatching{NexusControlAssetWork.general(c,profile)==selected}.getOrDefault(false))return null
        if(profile in setOf("E01","E02")&&!NexusExactCompositionReference.stillCurrent(c,required,verified,CancellationSignal()))
            error("Exact composition admission changed")
        if(!referenceCurrent(c,w))return null
        return p.copy(required)
    }
    fun isExactReferenceNeed(c:Context,project:String,revision:String,workId:String):Boolean=exactReferenceNeed(c,project,revision,workId)!=null
    private fun retainedReference(c:Context,w:JSONObject,signal:CancellationSignal):E04Original?{
        val source=w.optJSONObject("requiredOriginal")?:return null
        val sha=source.getString("sha256");val bytes=source.getLong("bytes")
        return try{E04Original.reopenExact(c,sha,bytes,signal)}catch(e:OperationCanceledException){throw e}
        catch(_:Exception){signal.throwIfCanceled();null}
    }
    private fun acquireReference(c:Context,w:JSONObject,signal:CancellationSignal):Boolean{
        val id=w.getString("id")
        checkInitiative(c,id,signal)
        if(!referenceCurrent(c,w))throw OperationCanceledException()
        val r=w.getJSONObject("requiredOriginal")
        val sha=r.getString("sha256");val bytes=r.getLong("bytes")
        // An acquired ordinary reference-consuming native edition must
        // exist BEFORE a discretionary external source request is justified.
        val selected=binding(c,w,"producer")
        val profile=w.getString("profile")
        if(producer(c,profile,signal)!=selected){
            phase(c,w,"unfinished","Selected visual edition changed before source acquisition");return true
        }
        val composition=profile in setOf("E01","E02")
        fun recheck(){signal.throwIfCanceled();checkInitiative(c,id,signal);require(referenceCurrent(c,w)&&NexusControlAssetWork.general(c,profile)==selected)}
        val admission=try{if(composition){
            val exact=checkNotNull(NexusExactCompositionReference.support(r))
            val support=NexusExactCompositionReference.owned(c,exact,exactKnowledge(c,w,signal),signal,::recheck)
                ?:run{delay(c,w,"The separate corroborating composition original must already be owned",30);return false}
            val prior=w.optJSONObject("referenceAdmission")?.optString("creator")?.takeIf{it.isNotBlank()}?.let{
                NexusPrivateReviewSource.parse(c,Uri.parse(it))
            }
            NexusExactCompositionReference.admit(c,profile,selected,support,prior,bytes,signal)
        }else NexusVisualKnowledge.read(c,selected,signal){native->
            val result=JSONObject().put("producer",selected.sha).put("revision",selected.revision)
            if(profile=="E03"){
                val edition=NexusGeometryProduction.edition(native,selected,1,true)
                val shape=checkNotNull(edition.referenceShape)
                result.put("operation",edition.operation).put("views",shape.views).put("width",shape.width).put("height",shape.height)
            }else{
                require(profile=="E04")
                val info=JSONObject(native.request(JSONObject().put("method","nativeAnimationSequence").put("mode","inspect")
                    .put("studioControls",true).put("expected",selected.revision).toString()))
                require(info.getString("schema")=="asterion.e04-window/1"&&info.getString("revision")==selected.revision&&
                    info.getString("namespace")==selected.namespace&&!info.getBoolean("qualityAccepted")&&
                    info.getInt("frames")>=4&&info.getInt("contextCapacity")>2&&info.getInt("width")>0&&info.getInt("height")>0)
                // The ordinary learned Animation route samples exact original keys
                // into its native opening window. Admission pins that actual
                // acquired layout, not a purported result or quality guarantee.
                result.put("operation","nativeAnimationSequence").put("views",1).put("width",info.getInt("width"))
                    .put("height",info.getInt("height")).put("frames",info.getInt("frames"))
            }
        }}catch(e:OperationCanceledException){throw e}
        catch(_:Exception){signal.throwIfCanceled();delay(c,w,"Current visual edition cannot prove an acquired reference input",30);return false}
        if(!sameReference(w.optJSONObject("referenceAdmission"),admission)){
            w.put("referenceAdmission",admission);put(c,w)
        }
        var captured=retainedReference(c,w,signal)
        if(captured==null){
            val upload=com.azrael.pixivdumpsync.NduSettings.currentAccountScope(c)
            val browser=com.azrael.pixivdumpsync.NduSettings.browserForReceipt(c,upload).orEmpty()
            val registry=NexusRegistry(c)
            val owned=registry.voiceStudySources(sha,browser).filter{it.length==bytes&&it.mime.startsWith("image/")}
            // Local and same-account exact byte-identical originals are always
            // attempted first. A failed read is not proof of missing ownership.
            val usable=owned.filter{row->
                if(row.sourceKind=="cloud-verified")browser.isNotBlank()&&registry.exactVerifiedCloudLocation(row)!=null
                else registry.localPresent(row)
            }
            for(row in usable){
                signal.throwIfCanceled();checkInitiative(c,id,signal)
                try{captured=E04Original.captureExact(c,NexusLibraryProvider.uriForItem(c,row),sha,bytes,signal);break}
                catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled()}
            }
            if(captured==null){
                // An embedded exact signed project reference is also an
                // adequate owned alternative. Do not fetch a duplicate.
                for(row in exactKnowledge(c,w,signal).filter{if(composition)(it.optString("profile") in setOf("K03","K04")||it.optString("profile")=="K01"&&it.optBoolean("visual")) else it.optString("profile")=="K01"&&it.optBoolean("visual")}){
                    signal.throwIfCanceled();checkInitiative(c,id,signal)
                    captured=NexusGeometryReferenceViews.recoverExactEmbedded(c,row,sha,bytes,signal)
                    if(captured!=null)break
                }
            }
            if(captured==null){
                if(browser.isBlank()){
                    delay(c,w,"Exact source account is temporarily unavailable",15);return false
                }
                NexusDownloadV11Store(c).use{store->
                    val published=store.projectReferenceReceipt(r.getString("work"),r.getString("member"),sha,bytes)
                    if(published!=null){
                        require(published.account==browser&&published.sha256==sha&&published.bytes==bytes)
                        checkInitiative(c,id,signal)
                        val temporary=File(c.cacheDir.canonicalFile,"geometry-required-"+UUID.randomUUID()+".source")
                        try{
                            require(NexusPhoneBudget.spendable(c.cacheDir)>=bytes)
                            NexusDownloadV11Publication.restore(c,published,temporary){
                                signal.isCanceled||!runCatching{referenceCurrent(c,checkNotNull(load(c,id)))&&load(c,id)?.optString("phase")=="await-reference"}.getOrDefault(false)
                            }
                            captured=E04Original.captureExact(c,Uri.fromFile(temporary),sha,bytes,signal)
                        }catch(e:OperationCanceledException){throw e}
                        catch(_:Exception){signal.throwIfCanceled();delay(c,w,"Verified owned source temporarily unavailable; no duplicate acquisition",15);return false}
                        finally{temporary.delete()}
                    }else{
                        if(owned.isNotEmpty()){
                            delay(c,w,"Exact owned source is temporarily unavailable; no duplicate acquisition",15);return false
                        }
                        if(!store.referenceCatalogueMatches(r.getString("work"),r.getString("member"),sha,bytes)){
                            delay(c,w,"Exact required catalogue source is not confirmed",30);return false
                        }
                        checkInitiative(c,id,signal);require(referenceCurrent(c,w))
                        when(NexusRasterSurvey.originalStatus(c,sha,bytes,signal)){
                            NexusRasterSurvey.OriginalStatus.EXACT,NexusRasterSurvey.OriginalStatus.UNCERTAIN->{
                                delay(c,w,"Exact private original availability unresolved; no duplicate acquisition",15)
                                return false
                            }
                            NexusRasterSurvey.OriginalStatus.ABSENT,NexusRasterSurvey.OriginalStatus.DAMAGED->Unit
                        }
                        val requested=store.requestProjectReference(r.getString("work"),w.getString("project"),w.getString("objectiveRevision"),
                            "Exact current "+profile+" owner-selected appearance source "+sha)
                        if(requested)NexusDownloadV11Runtime.kick(c)
                        delay(c,w,if(requested)"Exact required original requested; awaiting verified Library publication"else "Exact reference acquisition not established",15)
                        return false
                    }
                }
            }
        }
        signal.throwIfCanceled();checkInitiative(c,id,signal);require(referenceCurrent(c,w))
        val acquired=checkNotNull(captured)
        w.put("referenceOriginal",acquired.json())
        if(composition){
            require(NexusExactCompositionReference.stillCurrent(c,r,admission,signal))
            val kept=w.optJSONObject("compositionTheme")
            if(kept==null){
                val result=NexusExactCompositionReference.construct(c,r,admission,acquired,w.getString("project"),
                    w.getString("title")+" — exact composition",authoredBrief(w),signal,::recheck)
                if(result==null){phase(c,w,"unfinished","Creator could not establish an independently supported source composition law");return true}
                val (row,proof)=result
                w.put("compositionTheme",proof.put("uri",NexusPrivateReviewSource.uri(c,NexusKnowledgeFiles.binding(row)).toString()))
                put(c,w)
            }
        }
        val job=w.optString("job")
        if(job.isNotBlank()){
            val admitted=checkNotNull(when(profile){"E01","E02"->NexusArtworkJobs.read(c,job);"E03"->NexusGeometryJobs.read(c,job);else->NexusAnimationStudioJobs.read(c,job)})
            if(!composition)requireReferenceJob(c,profile,selected,admitted,acquired)
            else {
                val theme=w.getJSONObject("compositionTheme")
                val request=admitted.getJSONObject("request")
                require(request.getJSONObject("plan").getString("themeVersion")==theme.getString("version")&&
                    request.getJSONArray("knowledge").let{refs->(0 until refs.length()).map(refs::getJSONObject).any{it.getString("uri")==theme.getString("uri")&&
                        it.getString("manifest")==theme.getJSONObject("theme").getString("manifestChunk")}})
            }
            phase(c,w,"await-output","Exact reference recovered; continuing the same native request")
            if(admitted.getString("state") in setOf("paused","blocked")){
                when(profile){"E01","E02"->NexusArtworkJobs.resume(c,job);"E03"->NexusGeometryJobs.resume(c,job);else->NexusAnimationStudioJobs.resume(c,job)}
            }
        }else phase(c,w,"dispatch","Exact required original verified and retained for native visual production")
        return true
    }
    fun completed(c:Context,after:Long,limit:Int):List<JSONObject>{
        require(limit>0)
        return read(c){rows(it,"phase='finished' AND updated>?",arrayOf(after.toString()),limit=limit.toString())}
    }

    private fun <T> withSpecialistHistory(c:Context,profile:String,signal:CancellationSignal,block:(NexusSpecialistInitiative.HistoryLookup)->T):T?{
        val store=Store(c.applicationContext)
        try{
            val db=store.writableDatabase;db.beginTransactionNonExclusive()
            try{
                // One durable normalization quantum for historical works. The
                // pending index means no repeated full history scan, and
                // subsequent activations eventually reach the entire history.
                val page=db.rawQuery("SELECT work,sources FROM specialist_directions WHERE profile=? AND source_indexed=0 ORDER BY work LIMIT 128",
                    arrayOf(profile)).use{r->buildList{while(r.moveToNext())add(r.getString(0) to r.getString(1))}}
                for((work,raw) in page){signal.throwIfCanceled();indexSpecialistSources(db,work,profile,raw)}
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            if(db.rawQuery("SELECT 1 FROM specialist_directions WHERE profile=? AND source_indexed=0 LIMIT 1",arrayOf(profile)).use{it.moveToFirst()})return null
            val lookup=object:NexusSpecialistInitiative.HistoryLookup{
                override fun direction(key:String):Pair<Long,Long>{
                    signal.throwIfCanceled()
                    return db.rawQuery("SELECT count(*),COALESCE(sum(CASE WHEN phase='unfinished' THEN 1 ELSE 0 END),0) FROM specialist_directions WHERE profile=? AND direction=?",
                        arrayOf(profile,key)).use{r->check(r.moveToFirst());r.getLong(0) to r.getLong(1)}
                }
                override fun source(namespace:String):Long{
                    signal.throwIfCanceled()
                    return db.rawQuery("SELECT uses FROM specialist_source_summary WHERE profile=? AND source=?",arrayOf(profile,namespace)).use{r->if(r.moveToFirst())r.getLong(0)else 0L}
                }
                override fun control(term:String)=source("control:"+term)
            }
            return block(lookup)
        }finally{store.close()}
    }
    private fun prepareSpecialist(c:Context,w:JSONObject,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal,direction:String?=null,continuity:JSONObject?=null,
                                  character:JSONObject?=null):Boolean{
        val profile=w.getString("profile")
        if(!NexusSpecialistInitiative.supports(profile))return false
        // An exploration does not get taste steering. A non-exploratory
        // new work may take ONE genuinely supported non-identity direction;
        // never flatten conditional combinations into independent likes.
        val guidance=direction?:if(w.optBoolean("explore")||continuity!=null)null else
            NexusSpecialistInitiative.preferenceDirection(profile,w.getJSONObject("preference"))
        val proposal=try{
            withSpecialistHistory(c,profile,signal){history->
                NexusSpecialistInitiative.plan(c,profile,pin,w.optString("requestedProject").takeIf{it.isNotBlank()},
                    w.getString("id"),guidance,history,signal,continuity,character)
            }
        }catch(e:OperationCanceledException){throw e}catch(e:Exception){signal.throwIfCanceled();null}?:return false
        // This is a new domain task, never an E07 literal or an invented
        // completed scene. Its actual content will come from the producer.
        w.remove("ideation");w.remove("source")
        w.put("specialistProposal",proposal).put("song",false).put("phase","workspace")
        val title=when(profile){"E01"->"Original illustration";"E02"->"Original realistic work";"E03"->"Original geometry";
            "E04"->"Original animation";"E05"->"Original acoustic work";else->error("Unsupported specialist")}
        val name=title+" · "+w.getString("id").take(8)
        w.put("title",name).put("workspaceName",name)
        return true
    }

    /** Independently originate new nonverbal expressive performances from
     * acquired Voice event material. First explore each observed event,
     * then develop new transitions using only genuinely completed earlier
     * performances. No E07 text model or fabricated speech is required. */
    private fun prepareIndependentExpression(c:Context,w:JSONObject,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):Boolean{
        if(pin.profile!="E06"||w.has("source")||w.has("explicitBrief")||w.has("inferredDirection"))return false
        val history=mutableListOf<NexusIndependentVoiceExpression.History>()
        var after=""
        while(true){
            signal.throwIfCanceled()
            val page=read(c){rows(it,"profile='E06' AND phase<>'withdrawn' AND id>?",arrayOf(after),"id","32")}
            if(page.isEmpty())break
            for(prior in page){
                signal.throwIfCanceled()
                val event=prior.optJSONObject("nativeExpression")?:continue
                if(event.optString("producer")==pin.sha&&event.optString("revision")==pin.revision){
                    val phones=NexusIndependentVoiceExpression.phones(event)
                    history.add(NexusIndependentVoiceExpression.History(phones,prior.getString("phase")=="finished"&&
                        prior.optJSONObject("nativeExpressionUse")?.optString("waveSha256")?.let(p.sha::matches)==true))
                }
            }
            after=page.last().getString("id")
        }
        val proposal=try{
            NexusVisualKnowledge.read(c,pin,signal){native->
                val info=JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("mode","inspect")
                    .put("expected",pin.revision).toString()))
                val inventory=NexusVoiceInventory.read(info,pin.revision)
                val phones=NexusIndependentVoiceExpression.select(inventory,history,w.getString("id"),signal::throwIfCanceled)?:return@read null
                val line=NexusIndependentVoiceExpression.script(inventory,phones)
                val label=if(phones.size==1)checkNotNull(inventory.phones.single{it.id==phones.single()}.event).label
                    else "Acquired expressive sequence"
                JSONObject().put("schema",if(phones.size==1)"nexus.original-acquired-expression/1"else NexusIndependentVoiceExpression.SCHEMA)
                    .apply{if(phones.size==1)put("phone",phones.single())else put("phones",JSONArray(phones))}
                    .put("label",label).put("line",line).put("lineSha256",p.digest(line))
                    .put("producer",pin.sha).put("revision",pin.revision)
            }
        }catch(e:OperationCanceledException){throw e}catch(e:Exception){signal.throwIfCanceled();null}?:return false
        w.remove("ideation")
        val title=proposal.getString("label")
        w.put("nativeExpression",proposal).put("title",title).put("workspaceName",title+" · "+w.getString("id").take(8)).put("phase","workspace")
        return true
    }

    private fun preference(c:Context,profile:String):JSONObject{
        val domain=when(profile){"E07"->"Books";"E05","E06"->"Audio";"E02"->"Cosplays";"E03"->"3D Assets";else->"Artworks"}
        val snapshot=try{NexusPersonalUnderstanding.snapshot(c,domain,mapOf("purpose" to "creation"))}
        catch(e:OperationCanceledException){throw e}
        catch(e:InterruptedException){throw e}
        catch(e:java.util.concurrent.CancellationException){throw e}
        catch(_:Exception){return JSONObject().put("revision",JSONObject.NULL).put("domain",domain)
            .put("state","unavailable").put("features",JSONArray())}
        val source=snapshot.optJSONArray("conclusions")?:JSONArray()
        val allowed=setOf("genre","tone","mood","pacing","composition","material","arrangement","instrument","theme","narrative","narrative-observed","setting","feature")
        val features=JSONArray()
        for(i in 0 until source.length()){
            val f=source.getJSONObject(i)
            val role=f.optString("role").lowercase();val key=f.optString("key").lowercase()
            if((role in allowed||key in allowed||role=="narrative")&&
                f.optInt("support")+f.optInt("contradiction")>0&&f.optDouble("confidence",0.0)>0){
                features.put(p.copy(f))
            }
        }
        return JSONObject().put("revision",snapshot.optString("revision")).put("domain",domain).put("state","available").put("features",features)
    }
    private fun optionalDirection(c:Context,w:JSONObject):String{
        val evidence=w.getJSONObject("preference").getJSONArray("features")
        val budget=NexusIntegratedExecutables.writingWindow(c).first/3
        val rows=(0 until evidence.length()).map(evidence::getJSONObject).sortedByDescending{it.optDouble("confidence",0.0)}
        val selected=JSONArray()
        for(row in rows){
            val compact=JSONObject().put("key",row.optString("key")).put("value",row.optString("value"))
                .put("direction",row.optDouble("strength")).put("kind",row.optString("kind"))
            val relationships=row.optJSONArray("relationships")?:JSONArray()
            if(row.optString("kind")=="matched-context-contrast"){
                if(relationships.length()==0)continue
                val safe=(0 until relationships.length()).all{i->
                    val f=relationships.getJSONObject(i)
                    f.optString("role").lowercase()!="subject"&&f.optString("key").lowercase() in
                        setOf("genre","tone","mood","pacing","composition","material","arrangement","instrument","theme","setting","attribute","narrativeperspective")
                }
                // A context-specific preference cannot be generalized to an
                // unrelated original, or transfer an existing creator/character.
                if(!safe)continue
                compact.put("appliesOnlyWith",relationships)
            }
            // Give independently acquired model room for the actual creative
            // instruction. All selected supporting evidence remains journaled.
            if(p.utf8(selected.toString()).size+p.utf8(compact.toString()).size+4>budget)continue
            selected.put(compact)
        }
        return selected.toString()
    }
    private fun literaryDirection(c:Context,w:JSONObject,signal:CancellationSignal):JSONObject?{
        if(w.getString("profile")!="E07"||w.has("explicitBrief")||w.has("derivedBrief")||w.has("source"))return null
        return try{
            val state=NexusPersonalUnderstanding.authorityState(c)
            NexusPersonalUnderstanding.literaryDirection(c,mapOf("purpose" to "creation"),state.getString("knowledgeAuthority"),state.getLong("revision"),signal::throwIfCanceled)
        }catch(e:OperationCanceledException){throw e}catch(e:InterruptedException){throw e}catch(e:java.util.concurrent.CancellationException){throw e}
        catch(_:Exception){null}
    }
    private fun currentLiteraryDirection(c:Context,row:JSONObject,signal:CancellationSignal):Boolean=try{
        NexusPersonalUnderstanding.literaryDirectionCurrent(c,row,signal::throwIfCanceled)
    }catch(e:OperationCanceledException){throw e}catch(e:InterruptedException){throw e}catch(e:java.util.concurrent.CancellationException){throw e}
    catch(_:Exception){false}
    private fun nativeDirection(profile:String)=when(profile){
        "E07"->"Develop an entirely original novel premise, characters, stakes, rules of the setting, consequential choices and an intriguing resolution. Let the language, names, style and scope arise from the particular work."
        "E01"->"Invent an original illustrated scene with subject, pose, visual hierarchy, physical interactions, materials, environment and light."
        "E02"->"Invent an original realistic scene or costume design with coherent camera, wardrobe, environment, material and lighting."
        "E03"->"Invent an editable original three-dimensional creature, prop or environment. Describe volumes, links, shapes, materials and functions."
        "E04"->"Invent an original short animation with concrete action, movement, transitions, camera and conclusion."
        "E05"->"Invent an entirely original musical work. Choose its form, expressive character, instruments or voices and development as appropriate to the work."
        "E06"->"Write the actual words of an original expressive narration or monologue in the language and form appropriate to that work. Do not copy any existing script or performer."
        else->error("Unsupported original work")
    }
    private fun nativeIdea(c:Context,pin:NexusPrivateReviewSource.Binding,brief:String,signal:CancellationSignal):JSONObject=
        NexusPhoneBudget.exclusive(c,signal){
            NexusVisualKnowledge.read(c,pin,signal){native->
                val route=NexusTextSpecialistRouting.plan(native,pin)
                val request=JSONObject().put("method","nativeWritingSection").put("expected",pin.revision)
                    .put("mode","open").put("brief",brief).put("knowledge",JSONArray()).put("retainNarrativeSemantic",true)
                route?.let{request.put("textSpecialistRoute",it)}
                JSONObject(native.request(request.toString())).also{
                    require(it.getString("schema")=="asterion.writing-section/1"&&it.getString("revision")==pin.revision&&
                        it.getString("namespace")==pin.namespace&&!it.getBoolean("canonicalWrite")&&!it.getBoolean("qualityAccepted"))
                    NexusTextSpecialistRouting.writingReceipt(route,it)
                    require(it.getString("text").isNotBlank()&&p.digest(it.getString("text"))==it.getString("literalSha256")&&
                        p.sha.matches(it.getString("operationDigest"))&&p.sha.matches(it.getString("capturedSha256")))
                }
            }
        }
    /** Compare autonomous concepts against previously retained exact native
     * concepts in the same discipline. Owner instructions and external
     * reference text are not used as originality history. */
    private fun reusedConcept(c:Context,w:JSONObject,idea:JSONObject,signal:CancellationSignal):String?{
        val literal=idea.getString("text");val digest=idea.getString("literalSha256")
        val sample=NexusOriginalNovelty.signature(literal)
        var after=""
        while(true){
            signal.throwIfCanceled()
            val page=read(c){rows(it,"profile=? AND phase='finished' AND id>?",arrayOf(w.getString("profile"),after),"id","24")}
            if(page.isEmpty())return null
            for(prior in page){
                signal.throwIfCanceled()
                if(prior.has("explicitBrief")||prior.has("derivedBrief")||!prior.has("selected")||!prior.has("ideation"))continue
                val old=runCatching{chosen(prior)}.getOrNull()?:continue
                val text=old.optString("text");val oldDigest=old.optString("literalSha256")
                if(!old.optBoolean("complete")||text.isBlank()||p.digest(text)!=oldDigest)continue
                if(digest==oldDigest||NexusOriginalNovelty.substantiallyRepeated(sample,NexusOriginalNovelty.signature(text)))
                    return prior.getString("id")
            }
            after=page.last().getString("id")
        }
    }
    private fun priorDirection(c:Context,w:JSONObject):String? {
        // Only recent authored proposals are supplied as a contrast to the
        // actual native ideator; exact/full history is checked separately.
        val prior=read(c){rows(it,"profile=? AND id<>? AND phase IN ('finished','unfinished')",
            arrayOf(w.getString("profile"),w.getString("id")),"updated DESC","8")}
            .firstOrNull{!it.has("explicitBrief")&&!it.has("derivedBrief")&&it.has("ideation")&&
                (it.optJSONArray("ideas")?.length()?:0)>0}?:return null
        val idea=if(prior.has("selected"))chosen(prior)else prior.optJSONArray("ideas")?.optJSONObject(0)?:return null
        val literal=idea.optString("text")
        if(literal.isBlank()||p.digest(literal)!=idea.optString("literalSha256"))return null
        return literal
    }
    private fun ideate(c:Context,w:JSONObject,signal:CancellationSignal):Boolean{
        val ideas=w.getJSONArray("ideas")
        if(ideas.length()<2){
            val independent=ideas.length()==1
            // Learn a genuine optional direction only for the first new
            // autonomous novel. The separate alternative remains free.
            val learnedLiterary=if(independent)null else literaryDirection(c,w,signal)
            var appliedLiterary:JSONObject?=null
            val brief=buildString{
                append(nativeDirection(w.getString("profile")))
                val continuity=w.optJSONObject("source")
                if(continuity!=null){
                    if(w.getString("profile")=="E05"){
                        if(continuity.has("originalVoiceIdentity")&&!continuity.has("musicalPlan")){
                            append("\nCreate a new independently composed original song for this existing fictional project voice, preserving its local expressive identity but never copying the earlier monologue, song or recording. ")
                        }else append("\nContinue an existing original musical project with a distinct newly composed work, without reproducing the earlier score or recording. ")
                        continuity.optJSONObject("originalMusicalIdentity")?.getJSONObject("definition")?.let{definition->
                            append("The working project identity remains ").append(definition.getString("name")).append("; broad character: ").append(definition.getString("character")).append(". Create new form and arrangement. ")
                        }
                        append("Prior original direction: ")
                    }
                    else if(w.getString("profile")=="E06"){
                        append("\nDevelop a distinct new original monologue for the same private fictional project voice, not a replay or external performer imitation. ")
                        continuity.optJSONObject("originalVoiceIdentity")?.let{definition->
                            append("The private working voice is ").append(definition.getString("name")).append(". ")
                        }
                        append("Use the earlier authored passage only as continuity, with new literal speech and a distinct situation: ")
                    }else append("\nContinue an existing original universe from the verified authored passage, not a copied external work. Respect the established events. ")
                    if(w.getString("profile")=="E07"&&continuity.has("series")){
                        val projection=validateSeries(c,w,signal).orEmpty()
                        append(NexusOriginalSeriesText.tail(continuity.getString("excerpt"),NexusIntegratedExecutables.writingWindow(c).first/5))
                        if(projection.isNotBlank())append("\nWorking prior-volume chronology, not accepted canon. Respect changes and contradictions in their source order:\n").append(projection)
                        append("\nDevelop a distinct next volume with new conflict and consequences, not a recap or rewrite.")
                    }else append(continuity.getString("excerpt"))
                    val identity=continuity.optJSONObject("workingIdentity")
                    if(identity!=null){
                        append("\nPreviously observed original character candidate: ").append(identity.getString("identity"))
                        append(". Preserve working continuity only where supported by the exact prior passage.")
                    }
                    w.optJSONObject("characterDesign")?.let{design->
                        append("\n").append(design.getString("designInstruction"))
                    }
                    if(independent)append("\nTry an alternative genuinely different development.")
                }else if(independent){
                    append("\nConsider a materially different approach from this first candidate, not dictated by personal tastes: ")
                    append(ideas.getJSONObject(0).getString("text"))
                }else{
                    w.optString("inferredDirection").takeIf{it.isNotBlank()}?.let{
                        append("\nAn evidence-supported possible direction, not an instruction or fixed preference: ").append(it)
                    }
                    val learned=optionalDirection(c,w)
                    if(learned!="[]")append("\nOptional supported preference directions. Conditional combinations apply only together; do not treat them as unrelated global preferences: ").append(learned)
                    if(learnedLiterary!=null&&currentLiteraryDirection(c,learnedLiterary,signal)){
                        val note="\n"+NexusWritingPreferenceDirections.brief(learnedLiterary)
                        if(p.utf8(toString()+note).size<=NexusIntegratedExecutables.writingWindow(c).first/2){append(note);appliedLiterary=learnedLiterary}
                    }
                }
                append("\nCoherence and originality come first. Give the actual concept or literal monologue. Its creative language is an independent choice; this interface does not prescribe it.")
                if(continuity==null){
                    val old=priorDirection(c,w)
                    val hint="\nDo not repeat or merely rename this earlier original concept; originate a materially different premise, structure and effect: "
                    if(old!=null&&p.utf8(toString()+hint+old).size<=NexusIntegratedExecutables.writingWindow(c).first/2)
                        append(hint).append(old)
                }
            }
            val receipt=nativeIdea(c,binding(c,w,"ideation"),brief,signal)
            ideas.put(receipt);w.put("ideas",ideas)
            appliedLiterary?.let{w.put("literaryDirectionApplied",JSONObject().put("idea",receipt.getString("literalSha256")).put("direction",it))}
            put(c,w);return true
        }
        val complete=(0 until ideas.length()).filter{ideas.getJSONObject(it).getBoolean("complete")}
            .distinctBy{ideas.getJSONObject(it).getString("literalSha256")}
        val reused=complete.mapNotNull{i->reusedConcept(c,w,ideas.getJSONObject(i),signal)?.let{i to it}}.toMap()
        val candidates=complete.filter{it !in reused}
        if(reused.isNotEmpty())w.put("reusedConcepts",JSONArray(reused.map{(index,prior)->
            JSONObject().put("index",index).put("priorWork",prior).put("test","exact-or-substantial-lexical-repetition")
        }))
        if(candidates.isEmpty()){
            failure(c,w,if(reused.isEmpty())"native-idea-incomplete" else "native-idea-repetition",
                JSONObject().put("ideas",ideas).put("reused",w.optJSONArray("reusedConcepts")))
            phase(c,w,"unfinished",if(reused.isEmpty())"Both native concept proposals incomplete; no completion asserted"
                else "No complete distinct native concept established; repetitive proposals retained");return true
        }
        // Independently observed structural suitability, not rating or
        // artistic acceptance. Native semantic evidence only participates
        // when tied to the exact candidate literal; repetition is measured
        // directly, never mistaken for a professional quality assessment.
        fun quality(candidate:JSONObject):Triple<Int,Int,Double>{
            val literal=candidate.getString("text")
            val words=Regex("[\\p{L}\\p{N}]+").findAll(literal.lowercase()).map{it.value}.toList()
            val passages=literal.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
            val observer=candidate.optJSONObject("narrativeObservation")
            val claims=if(observer?.optString("literalSha256")==candidate.getString("literalSha256")&&observer.optBoolean("canonicalWrite")==false)
                observer.optJSONArray("claims")?.length()?:0 else 0
            return Triple(passages.size-passages.distinct().size,claims,if(words.isEmpty())0.0 else words.distinct().size.toDouble()/words.size)
        }
        val ordered=candidates.sortedWith(compareBy<Int>{quality(ideas.getJSONObject(it)).first}
            .thenBy{p.digest(w.getString("id")+ideas.getJSONObject(it).getString("literalSha256"))})
        // An internal arrangement contract is resolved separately from
        // creative authorship. Never prefer an idea because it contains
        // English technical labels or happens to resemble the control form.
        val selected=ordered.first()
        w.put("selected",selected).put("proposalObservation",JSONArray(candidates.map{i->
            val q=quality(ideas.getJSONObject(i))
            JSONObject().put("index",i).put("repeatedLines",q.first).put("nativeClaims",q.second).put("wordVariation",q.third)
        }))
        if(w.getString("profile")=="E05"&&w.optBoolean("song")&&w.optJSONObject("source")?.has("originalVoiceIdentity")!=true){
            val receipt=w.optJSONObject("vocalIntentReceipt")?:nativeIdea(c,binding(c,w,"ideation"),
                "Determine the naturally intended musical form of this exact original concept. Return only 1 for an intended original vocal song, or 0 for an instrumental composition. The numeral is internal execution metadata, not creative output. Concept: "+chosen(w).getString("text"),signal)
                .also{w.put("vocalIntentReceipt",it);put(c,w)}
            val mode=controlInteger(receipt,0)?.takeIf{it in 0..1}
            if(mode==null){phase(c,w,"unfinished","Actual native musical intent remained unresolved; original concept retained");return true}
            w.put("song",mode==1)
        }
        if(w.getString("profile") in setOf("E01","E02")&&!w.has("source")&&!w.has("characterDesign")){
            val idea=chosen(w)
            val receipt=w.optJSONObject("characterIntentReceipt")?:nativeIdea(c,binding(c,w,"ideation"),
                "Determine whether the actual authored concept intentionally defines one new named original character, rather than a scene or depiction of an existing character. If so return only its exact name as already written in the concept (in the original script). Otherwise return the internal datum 0. Concept: "+idea.getString("text"),signal)
                .also{w.put("characterIntentReceipt",it);put(c,w)}
            authoredName(idea,receipt)?.let{name->
                w.put("authoredCharacter",JSONObject().put("kind","native-character-creation").put("name",name)
                    .put("scope","authored-original-character").put("briefSha",idea.getString("literalSha256")).put("receiptSha",p.digest(receipt)))
            }
        }
        val title=chosen(w).getString("text").lineSequence().first{it.isNotBlank()}.trim().take(80)
        w.put("title",title).put("workspaceName",title+" · "+w.getString("id").take(8))
        phase(c,w,"workspace","Native proposal selected; not independently quality-rated");return true
    }
    private fun workspace(c:Context,w:JSONObject):Boolean{
        val space=DurableWorkspace(File(c.filesDir,"art-reconstruction-v1"))
        val parent=w.optString("requestedProject").takeIf{it.isNotBlank()}?:w.optJSONObject("projectVisualSource")?.getString("project")?:w.optJSONObject("projectRigSource")?.getString("project")?:w.optJSONObject("projectDialogueSource")?.getString("project")?:w.optJSONObject("projectNarrativeSpeaker")?.getString("project")?:w.optJSONObject("projectSceneDialogue")?.getString("project")?:w.optJSONObject("projectDuetSeed")?.getString("project")?:w.optJSONObject("projectCompositionSource")?.getString("project")?:w.optJSONObject("source")?.getString("project")
        val name=w.getString("workspaceName")
        val project=if(parent!=null)checkNotNull(space.projects().singleOrNull{it.id==parent})
            else space.projects().singleOrNull{it.name==name}?:space.createProject(name)
        w.put("project",project.id)
        if(w.has("authoredCharacter")&&!w.has("characterDesign"))w.put("characterDesign",authoredDesign(w,project.id))
        phase(c,w,if(w.has("requiredOriginal"))"await-reference"else "dispatch","Original editable Astra project retained");return true
    }
    private fun exactKnowledge(c:Context,w:JSONObject,signal:CancellationSignal):List<JSONObject>{
        val specialist=w.optJSONObject("specialistProposal")
        // A newly originated specialist project has no prior project
        // Knowledge. Do not walk/reopen every unrelated file just to select
        // the frozen reusable conditions a second time.
        val exact=specialist?.let{NexusSpecialistInitiative.selected(c,it,binding(c,w,"producer"),signal)}
        if(exact!=null&&w.has("characterDesign")){
            val design=w.getJSONObject("characterDesign")
            require(design.getString("designRole")=="source-conditioned-variant"&&design.getString("project")==w.getString("project"))
            val source=design.getJSONObject("workingKnowledge")
            val pin=NexusPrivateReviewSource.parse(c,Uri.parse(source.getString("uri")))
            val row=exact.single()
            require(pin.profile=="K01"&&NexusKnowledgeFiles.binding(row)==pin&&row.getString("manifestChunk")==source.getString("manifest")&&
                row.getJSONObject("originalProjectIdentity").getString("identityKey")==design.getString("identityKey")&&
                row.getJSONObject("originalProjectIdentity").getString("outputSha")==design.getString("primaryOriginalSha"))
            return exact
        }
        if(exact!=null&&(w.optString("requestedProject").isBlank()||specialist?.optJSONObject("continuity")?.optString("schema")=="nexus.original-visual-continuity/1"))return exact
        val e04=w.getString("profile")=="E04"
        val rows=NexusVisualKnowledge.list(c,w.getString("profile"),signal,responsiveRig=e04,typedConstruction=e04)
            .filter{it.optString("project")==w.getString("project")&&NexusVisualKnowledge.accepts(it,w.getString("profile"))}
            .filter{!e04||(!NexusSignedRigMotion.accepts(it)||w.has("projectRigSource"))&&(!w.has("projectRigDonor")||it.optString("profile")!="K06")}
        if(exact!=null)return (rows.filterNot{row->exact.any{if(e04)it.getString("namespace")==row.getString("namespace")else it.getString("profile")==row.getString("profile")}}+exact)
            .distinctBy{it.getString("namespace")}
        val design=w.optJSONObject("characterDesign")?:return rows
        // Primary original design never silently uses another project's or
        // another character's appearance. Follow-up selection is exact only.
        val nonCharacters=rows.filterNot{it.optString("profile")=="K01"}
        val source=design.optJSONObject("workingKnowledge")?:return nonCharacters
        val pin=NexusPrivateReviewSource.parse(c,Uri.parse(source.getString("uri")))
        val row=NexusKnowledgeFiles.metadata(c,pin)
        require(pin.profile=="K01"&&row.optString("project")==design.getString("project")&&row.getString("manifestChunk")==source.getString("manifest")&&
            NexusKnowledgeFiles.requireStudySelection(c,row)==pin&&NexusVisualKnowledge.accepts(row,w.getString("profile")))
        return nonCharacters+row
    }
    private fun offerDesign(c:Context,workId:String,signal:CancellationSignal){
        val row=checkNotNull(load(c,workId))
        val variant=row.getJSONObject("characterDesign").optString("designRole")=="source-conditioned-variant"
        val qualified=!variant||characterDesignReceipt(c,workId,signal)!=null
        if(qualified)NexusOriginalCharacterDesign.offer(c,workId,row.has("explicitBrief"))
        val store=Store(c.applicationContext)
        try{store.writableDatabase.execSQL("INSERT OR REPLACE INTO design_offers(work,offered) VALUES(?,?)",
            arrayOf<Any>(workId,if(qualified)System.currentTimeMillis()else -1L))}finally{store.close()}
    }
    private fun pendingVariant(c:Context,design:JSONObject,reason:String,source:JSONObject?){
        val body=p.copy(design).put("reason",reason).put("pending",true).put("independentIdentityAccepted",false)
        source?.let{body.put("selectedKnowledge",it.optString("sha256")).put("selectedKnowledgeRevision",it.optString("revision"))}
        val store=Store(c.applicationContext)
        try{store.writableDatabase.execSQL("INSERT OR REPLACE INTO design_variant_pending(identity,project,body) VALUES(?,?,?)",
            arrayOf<Any>(design.getString("identityKey"),design.getString("project"),p.canonical(body)))}finally{store.close()}
    }
    private fun recoverDesignOffer(c:Context,signal:CancellationSignal):Boolean{
        val candidate=read(c){db->db.rawQuery("SELECT d.work FROM design_offers d JOIN work w ON w.id=d.work WHERE d.offered=0 AND w.phase='finished' ORDER BY w.updated,w.id LIMIT 1",null).use{
            if(it.moveToFirst())it.getString(0)else null
        }}?:return false
        offerDesign(c,candidate,signal)
        return true
    }
    /** Already selected and delivered original native output, never a
     * rejected intermediate result or owner-derived personal judgement. */
    internal fun finishedMotionProof(c:Context,project:String,result:String,sha:String,receiptSha:String):JSONObject?{
        val work=read(c){rows(it,"project=? AND profile='E04' AND phase='finished'",arrayOf(project))}
            .singleOrNull{!it.has("explicitBrief")&&it.optJSONObject("result")?.optString("id")==result}?:return null
        val out=work.getJSONObject("result")
        require(out.getString("sha")==sha&&out.getString("profile")=="E04"&&out.getString("mime")=="image/apng"&&
            out.getString("job")==work.getString("job")&&work.get("independentQualityAccepted")==false&&work.get("ownerAccepted")==false)
        val job=checkNotNull(NexusAnimationStudioJobs.read(c,work.getString("job")))
        val request=job.getJSONObject("request")
        require(job.getString("state")=="complete"&&job.getString("requestDigest")==p.digest(request)&&
            request.getString("originalInitiative")==work.getString("id")&&request.getString("project")==project)
        val delivered=work.getJSONObject("delivery")
        val item=checkNotNull(NexusRegistry(c).findLocation(delivered.getLong("location"),delivered.getString("sha")))
        require(p.same(delivered,delivery(item))&&NexusRegistry(c).retainedOutput(item))
        require(p.sha.matches(receiptSha))
        return JSONObject().put("schema","nexus.finished-original-motion-observation/1").put("project",project)
            .put("initiative",work.getString("id")).put("job",work.getString("job")).put("requestDigest",p.digest(request))
            .put("result",result).put("originalSha256",sha).put("nativeReceiptSha256",receiptSha).put("independentQualityAccepted",false)
    }
    private fun recoverMotionOffer(c:Context,signal:CancellationSignal):Boolean{
        val store=Store(c.applicationContext)
        try{
            val db=store.writableDatabase
            db.beginTransactionNonExclusive()
            val id=try{
                motionOffers(db)
                val eligible=db.rawQuery("SELECT f.work FROM finished_motion_offers f JOIN work w ON w.id=f.work WHERE f.offered=0 AND f.not_before<=? AND w.phase='finished' ORDER BY w.updated,w.id LIMIT 1",arrayOf(System.currentTimeMillis().toString())).use{if(it.moveToFirst())it.getString(0)else null}
                db.setTransactionSuccessful();eligible
            }finally{db.endTransaction()}
            if(id==null)return false
            try{
                signal.throwIfCanceled()
                val w=checkNotNull(load(c,id))
                if(!w.has("explicitBrief")){
                    val out=w.getJSONObject("result");val outputId=out.getString("id")
                    val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,outputId))
                    val receiptSha=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))
                    val proof=checkNotNull(finishedMotionProof(c,w.getString("project"),outputId,out.getString("sha"),receiptSha))
                    NexusObservedKnowledgeDiscovery.enrollFinishedProject(c,JSONObject(raw.toString(Charsets.UTF_8)),receiptSha,proof)
                }
                db.execSQL("UPDATE finished_motion_offers SET offered=1 WHERE work=?",arrayOf(id))
                return true
            }catch(cancel:OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();db.execSQL("UPDATE finished_motion_offers SET not_before=? WHERE work=?",arrayOf<Any>(System.currentTimeMillis()+30*60*1000L,id));return false}
        }finally{store.close()}
    }
    /** Separate durable observation, not a K06 admission. This independent
     * task checks only exact selected finished rig originals; the rendered
     * APNG and retained derivative GLB must agree with the original project. */
    private fun recoverRigCycleObservation(c:Context,signal:CancellationSignal):Boolean{
        val store=Store(c.applicationContext)
        try{
            val db=store.writableDatabase
            db.beginTransactionNonExclusive()
            val id=try{
                motionOffers(db)
                val eligible=db.rawQuery("SELECT f.work FROM finished_rig_observations f JOIN work w ON w.id=f.work WHERE f.done=0 AND f.not_before<=? AND w.phase='finished' ORDER BY w.updated,w.id LIMIT 1",arrayOf(System.currentTimeMillis().toString())).use{if(it.moveToFirst())it.getString(0)else null}
                db.setTransactionSuccessful();eligible
            }finally{db.endTransaction()}
            if(id==null)return false
            try{
                signal.throwIfCanceled()
                val w=checkNotNull(load(c,id))
                val proof=if(w.has("explicitBrief")||!w.has("projectRigSource")||w.has("projectRigDonor")||w.has("projectRigCycle"))null else {
                    val source=w.getJSONObject("projectRigSource")
                    val pin=binding(c,w,"producer")
                    val model=projectRigOriginal(c,w,signal)
                    val out=w.getJSONObject("result");val result=out.getString("id")
                    val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,result))
                    val receiptSha=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))
                    val finished=checkNotNull(finishedMotionProof(c,w.getString("project"),result,out.getString("sha"),receiptSha))
                    val receipt=NexusIntegratedResults.evolutionReceipt(c,result,receiptSha,signal)
                    val native=receipt.getJSONObject("nativeResult")
                    val seq=NexusIntegratedResults.sequence(c,pin,native.getString("plan"))
                    require(seq.saved.id==result&&seq.saved.sha==out.getString("sha")&&NexusProjectRigReference.rendered(source,seq.record,seq.take.json()))
                    val key=seq.take.shots.map{checkNotNull(it.surface?.generalRigClip)}.distinct().single()
                    val clip=NexusAnimationGeneralRig.open(c,pin,key,model.sha,signal)
                    val base=NexusAnimationGeneralRig.inspectRetained(c,pin,model,signal)
                    require(p.same(source.getJSONObject("rigInspection"),NexusProjectRigReference.observation(model.sha,pin.sha,pin.namespace,pin.revision,base)))
                    val measured=NexusAnimationGeneralRig.observeRetainedCycle(c,pin,clip,base,signal)
                    signal.throwIfCanceled()
                    // Recheck local immutable receipt and finished authority before committing.
                    require(p.same(finished,checkNotNull(finishedMotionProof(c,w.getString("project"),result,out.getString("sha"),receiptSha))))
                    JSONObject().put("schema","nexus.finished-original-rig-cycle-observation/1")
                        .put("finished",finished).put("modelSha256",model.sha).put("rigSourceProofSha256",p.digest(source))
                        .put("baseRigDigest",base.getString("directRigDigest")).put("clipKey",key).put("clipSha256",clip.sha)
                        .put("clipBytes",clip.bytes).put("clipReceiptSha256",p.digest(clip.receipt)).put("producer",pin.sha)
                        .put("producerRevision",pin.revision).put("nativeObservation",measured)
                        .put("knowledgeIssued",false).put("independentlyAccepted",false)
                }
                db.beginTransactionNonExclusive()
                try{
                    db.execSQL("UPDATE finished_rig_observations SET done=1,receipt=? WHERE work=?",arrayOf(proof?.let(p::canonical),id))
                    val state=proof?.getJSONObject("nativeObservation")?.getString("state")
                    if(state in setOf("observed-repeated-local-phase","observed-finite-local-motion")){
                        db.execSQL("INSERT OR IGNORE INTO finished_rig_cycle_issuance(work) VALUES(?)",arrayOf(id))
                        if(state=="observed-finite-local-motion")
                            db.execSQL("UPDATE finished_rig_cycle_issuance SET done=0,not_before=0,detail=NULL WHERE work=? AND knowledge IS NULL",arrayOf(id))
                    }
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
                return true
            }catch(cancel:OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();db.execSQL("UPDATE finished_rig_observations SET not_before=? WHERE work=?",arrayOf<Any>(System.currentTimeMillis()+30*60*1000L,id));return false}
        }finally{store.close()}
    }
    /** Retained observation for future native source-grounded construction;
     * callers must still reopen the pinned originals and independently verify
     * the measured law. No authority or accepted Knowledge comes from it. */
    internal fun finishedRigCycleObservation(c:Context,initiative:String):JSONObject?=read(c){db->
        val exists=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='finished_rig_observations'",null).use{it.moveToFirst()}
        if(!exists)null else db.rawQuery("SELECT receipt FROM finished_rig_observations WHERE work=? AND done=1",arrayOf(initiative)).use{
            if(it.moveToFirst()&&!it.isNull(0))JSONObject(it.getString(0))else null
        }
    }
    /** The observed receipt is only a nomination. Reopen exact retained
     * finished work, clip and E09 authority; source-grounded native
     * construction then independently rechecks the entire measured curve. */
    private fun recoverRigCycleKnowledge(c:Context,signal:CancellationSignal):Boolean{
        val store=Store(c.applicationContext)
        try{
            val db=store.writableDatabase;db.beginTransactionNonExclusive()
            val id=try{
                motionOffers(db)
                val eligible=db.rawQuery("SELECT f.work FROM finished_rig_cycle_issuance f JOIN work w ON w.id=f.work JOIN finished_rig_observations o ON o.work=f.work AND o.done=1 WHERE f.done=0 AND f.not_before<=? AND w.phase='finished' ORDER BY w.updated,w.id LIMIT 1",arrayOf(System.currentTimeMillis().toString())).use{if(it.moveToFirst())it.getString(0)else null}
                db.setTransactionSuccessful();eligible
            }finally{db.endTransaction()}
            if(id==null)return false
            try{
                signal.throwIfCanceled()
                val proof=checkNotNull(finishedRigCycleObservation(c,id))
                val state=proof.getJSONObject("nativeObservation").getString("state")
                val finite=state=="observed-finite-local-motion"
                if(!finite&&state!="observed-repeated-local-phase"){
                    db.execSQL("UPDATE finished_rig_cycle_issuance SET done=1,detail='No supported measured source motion' WHERE work=?",arrayOf(id));return true
                }
                val motionField=if(finite)"observedFiniteRigMotion" else "observedPeriodicRigCycle"
                val w=checkNotNull(load(c,id));val source=w.getJSONObject("projectRigSource");val out=w.getJSONObject("result")
                require(!w.has("explicitBrief")&&!w.has("projectRigDonor")&&p.digest(source)==proof.getString("rigSourceProofSha256"))
                val pin=binding(c,w,"producer");require(pin.sha==proof.getString("producer")&&pin.revision==proof.getString("producerRevision"))
                val model=projectRigOriginal(c,w,signal);require(model.sha==proof.getString("modelSha256"))
                val observed=proof.getJSONObject("finished");val result=out.getString("id");val receiptSha=observed.getString("nativeReceiptSha256")
                require(p.same(observed,checkNotNull(finishedMotionProof(c,w.getString("project"),result,out.getString("sha"),receiptSha))))
                val receipt=NexusIntegratedResults.evolutionReceipt(c,result,receiptSha,signal)
                val native=receipt.getJSONObject("nativeResult");val seq=NexusIntegratedResults.sequence(c,pin,native.getString("plan"))
                require(seq.saved.id==result&&seq.saved.sha==out.getString("sha")&&NexusProjectRigReference.rendered(source,seq.record,seq.take.json()))
                val key=seq.take.shots.map{checkNotNull(it.surface?.generalRigClip)}.distinct().single();require(key==proof.getString("clipKey"))
                val clip=NexusAnimationGeneralRig.open(c,pin,key,model.sha,signal)
                require(clip.sha==proof.getString("clipSha256")&&clip.bytes==proof.getLong("clipBytes")&&p.digest(clip.receipt)==proof.getString("clipReceiptSha256"))
                val namespace=UUID.nameUUIDFromBytes(p.utf8((if(finite)"observed-rig-finite/" else "observed-rig-cycle/")+p.digest(proof))).toString()
                val existing=NexusKnowledgeFiles.current(c,namespace)
                val row=if(existing!=null){
                    require(existing.optBoolean(motionField)&&p.same(existing.getJSONObject("autonomousStudy").getJSONObject("observedRigCycle"),proof))
                    existing
                }else{
                    val creator=NexusApprovedCreateEdition.open(c,"E09",null,signal)
                    fun current(){
                        signal.throwIfCanceled()
                        require(p.same(proof,checkNotNull(finishedRigCycleObservation(c,id)))&&p.same(observed,checkNotNull(finishedMotionProof(c,w.getString("project"),result,out.getString("sha"),receiptSha))))
                        require(NexusIntegratedExecutables.creatorStudyPin(c,creator)==creator)
                    }
                    NexusIntegratedExecutables.learningLease(c,"E09"){
                        NexusPhoneBudget.exclusive(c,signal){
                            NexusVisualKnowledge.createObservedRigCycle(c,creator,namespace,w.getString("project"),clip,proof,signal,::current)
                        }
                    }
                }
                require(row.getString("namespace")==namespace&&row.getString("profile")=="K06"&&row.getBoolean(motionField)&&
                    row.get("qualityAccepted")==false&&row.get("personalApproval")==false)
                db.execSQL("UPDATE finished_rig_cycle_issuance SET done=1,knowledge=?,detail='Signed measured working Motion retained; independent acceptance not granted' WHERE work=?",arrayOf(row.getString("sha256"),id));return true
            }catch(cancel:OperationCanceledException){throw cancel}
            catch(e:Exception){
                signal.throwIfCanceled()
                if(e.message.orEmpty().contains("E_INCONCLUSIVE")){
                    db.execSQL("UPDATE finished_rig_cycle_issuance SET done=1,detail=? WHERE work=?",arrayOf(e.message.orEmpty().take(500),id));return true
                }
                db.execSQL("UPDATE finished_rig_cycle_issuance SET not_before=?,detail=? WHERE work=?",arrayOf<Any>(System.currentTimeMillis()+30*60*1000L,e.message.orEmpty().take(500),id));return false
            }
        }finally{store.close()}
    }

    private fun output(saved:NexusIntegratedResults.Saved)=JSONObject().put("profile",saved.profile).put("id",saved.id)
        .put("file",saved.file).put("sha",saved.sha).put("bytes",saved.bytes).put("producer",saved.producer)
        .put("namespace",saved.namespace).put("revision",saved.revision).put("mime",saved.mime)
    private fun delivery(item:NexusRegistry.Item)=JSONObject().put("location",item.locationId).put("sha",item.sha256).put("bytes",item.length).put("mime",item.mime)
    private fun repeatedSpecialistOutput(c:Context,w:JSONObject,sha:String):String?{
        if(!w.has("specialistProposal")||!p.sha.matches(sha))return null
        return read(c){db->db.rawQuery("SELECT work FROM specialist_directions WHERE profile=? AND output_sha=? AND phase='finished' AND work<>? ORDER BY work LIMIT 1",
            arrayOf(w.getString("profile"),sha,w.getString("id"))).use{if(it.moveToFirst())it.getString(0)else null}}
    }
    private fun finish(c:Context,w:JSONObject,result:JSONObject,item:NexusRegistry.Item?){
        w.put("result",result).put("ownerAccepted",false).put("independentQualityAccepted",false)
        repeatedSpecialistOutput(c,w,result.optString("sha"))?.let{prior->
            // Repeated bytes are an actual failure of independent novelty,
            // not an artistic quality judgment and not grounds to delete.
            failure(c,w,"specialist-output-repetition",JSONObject().put("sha",result.getString("sha")).put("prior",prior))
            phase(c,w,"unfinished","Native output is identical to a previous independent work; not counted as new creation")
            return
        }
        item?.let{w.put("delivery",delivery(it)).put("cloud",NexusCloudPublication.status(c,it))}
        phase(c,w,"finished","Native output retained; artistic judgement and verified cloud delivery are separate")
        // Primary identity was authored before production. Submit its
        // actual retained design immediately to the existing K01 pipeline.
        // The finished-row offer also survives interruption before this call.
        if(w.optJSONObject("characterDesign")?.optString("designRole","primary")=="primary")
            runCatching{NexusOriginalCharacterDesign.offer(c,w.getString("id"),w.has("explicitBrief"))}
    }
    private fun exactWriting(c:Context,pin:NexusPrivateReviewSource.Binding,native:JSONObject,project:String,signal:CancellationSignal):NexusIntegratedResults.Saved{
        val id=UUID.nameUUIDFromBytes(p.utf8("E07/"+pin.sha+"/"+native.getString("plan"))).toString()
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content").appendPath("E07")
            .appendPath(id).appendPath("output-0.txt").build()
        val (saved,file)=NexusIntegratedResults.resolve(c,uri)
        require(saved.project==project&&saved.producer==pin.sha&&saved.sha==native.getString("literalSha256"))
        NexusAnimationWriting.index(native,saved);NexusIntegratedResults.verify(file,saved,signal);return saved
    }
    internal fun positiveExtent(receipt:JSONObject):Int?=controlInteger(receipt,1)
    private fun controlInteger(receipt:JSONObject,minimum:Int):Int?{
        if(!receipt.optBoolean("complete"))return null
        val literal=receipt.optString("text")
        if(literal.isBlank()||p.digest(literal)!=receipt.optString("literalSha256"))return null
        val text=literal.trim()
        if(text.isEmpty())return null
        var n=0L
        for(cp in text.codePoints().toArray()){
            val digit=Character.digit(cp,10)
            if(digit<0||Character.getType(cp)!=Character.DECIMAL_DIGIT_NUMBER.toInt())return null
            n=n*10+digit;if(n>Int.MAX_VALUE)return null
        }
        return n.toInt().takeIf{it>=minimum}
    }

    private fun writeBook(c:Context,w:JSONObject,signal:CancellationSignal){
        val project=w.getString("project");val pin=binding(c,w,"producer")
        val request=w.optJSONObject("writingRequest")?.let{NexusWritingCreative.Request.read(it)}?:run{
            val concept=authoredBrief(w)
            val previous=w.optJSONObject("source")?.getString("excerpt")
            val history=if(!w.has("explicitBrief")&&w.optJSONObject("source")?.has("series")==true)
                validateSeries(c,w,signal)else null
            val genres=mutableListOf<String>()
            val evidence=w.getJSONObject("preference").getJSONArray("features")
            for(i in 0 until evidence.length()){
                val f=evidence.getJSONObject(i)
                if(!w.optBoolean("explore")&&(f.optString("role").equals("genre",true)||f.optString("key").equals("genre",true))&&f.optDouble("strength")>0&&
                    f.optDouble("confidence",0.0)>0&&f.optString("kind")=="owner-statement"&&
                    (f.optJSONArray("relationships")?.length()?:0)==0)f.optString("value").takeIf{it.isNotBlank()}?.let(genres::add)
            }
            val literary=w.optJSONObject("literaryDirectionApplied")?.takeIf{!w.has("explicitBrief")&&!w.has("derivedBrief")&&!w.has("source")&&
                w.optInt("selected",-1)==0&&it.getString("idea")==chosen(w).getString("literalSha256")}
                ?.getJSONObject("direction")?.takeIf{currentLiteraryDirection(c,it,signal)}
            val optionalLiterary=literary?.let{"\n"+NexusWritingPreferenceDirections.brief(it)}?.takeIf{
                p.utf8(concept+it).size<=NexusIntegratedExecutables.writingWindow(c).first/2}.orEmpty()
            val raw=concept+optionalLiterary+(previous?.let{
                "\nPrevious original work's exact passage: "+(if(history==null)it else
                    NexusOriginalSeriesText.tail(it,NexusIntegratedExecutables.writingWindow(c).first/5))
            }?:"")+(history?.takeIf{it.isNotBlank()}?.let{
                "\nWorking prior-volume chronology; preserve established consequences, not owner-accepted canon:\n"+it
            }?:"")
            val sources=exactKnowledge(c,w,signal).filter{it.optString("profile") in setOf("K01","K02","K03")}
                .map{NexusWritingCreative.Source.read(it)}
            val kind=w.optString("writingKind").takeIf{it.isNotBlank()}?.let{NexusWritingCreative.Kind.read(it)}?:NexusWritingCreative.Kind.NOVEL
            val extent=run{
                // Extent is a private execution datum, not a required
                // English line in the original premise/manuscript.
                // Retain a length already explicitly stated in the exact
                // pre-upgrade native concept, but never require that old
                // English marker for a new plan.
                val legacy=if(kind==NexusWritingCreative.Kind.NOVEL&&w.has("selected")&&w.has("ideation")&&!w.has("writingExtentReceipt")){
                    val prior=chosen(w)
                    prior.optString("text").takeIf{prior.optBoolean("complete")&&p.digest(it)==prior.optString("literalSha256")}
                        ?.let{Regex("(?im)^\\s*chapters\\s*:\\s*([0-9]+)\\s*$").find(it)?.groupValues?.get(1)?.toIntOrNull()?.takeIf{it>0}}
                }else null
                val count=legacy?:run{
                    val previousExtent=w.optJSONObject("writingExtentReceipt")
                    val actual=previousExtent?:nativeIdea(c,pin,
                        "Decide the useful number of ordered writing sections for this particular authored "+kind.title+". There is no predetermined length. Return only the positive integer as an internal execution datum, distinct from the manuscript. Concept: "+raw,signal)
                        .also{w.put("writingExtentReceipt",it);put(c,w)}
                    positiveExtent(actual)
                }
                if(count==null){
                    phase(c,w,"unfinished","Native planning did not establish the work's section extent; original concept and exact evidence retained")
                    return
                }
                count
            }
            val built=NexusWritingCreative.Request(kind,genres.distinctBy{it.lowercase()},raw,extent,sources)
            // Bound before native publication can observe the manuscript.
            w.put("writingRequest",built.wire());put(c,w);built
        }
        if(!w.has("explicitBrief")&&w.optJSONObject("source")?.has("series")==true)validateSeries(c,w,signal)
        val initial=NexusWritingCreativePlanning.prepare(c,pin,project,request,signal){}
        var plan=initial
        var record=NexusWritingSequence.runOriginal(c,pin,project,plan,signal){}
        var saved=exactWriting(c,pin,record,project,signal)
        val edits=w.optJSONArray("edits")?:JSONArray()
        // A complete output with precisely repeated whole sections despite
        // distinct planned directions is not independently established as a
        // finished novel. Attempt an exact corrective revision, preserving
        // all unrelated prose and any usable predecessor.
        var assessedSha=""
        var assessedIssues=emptyList<Int>()
        fun repeated(result:JSONObject,sourcePlan:NexusWritingSequence.Plan,artifact:NexusIntegratedResults.Saved):List<Int>{
            if(artifact.sha==assessedSha)return assessedIssues
            if(request.kind!=NexusWritingCreative.Kind.NOVEL)return emptyList()
            val sections=NexusWritingSequence.effectiveSections(result)
            if(sourcePlan.outline.size!=sections.size)return emptyList()
            val draft=NexusWritingEditorial.open(c,artifact,signal)
            require(draft.sections.size==sections.size)
            val priorDigests=mutableMapOf<String,String>()
            val priorSamples=mutableListOf<Pair<String,Set<Long>>>()
            val issues=mutableListOf<Int>()
            for(i in sections.indices){
                signal.throwIfCanceled()
                val digest=sections[i].getString("literalSha256");val direction=sourcePlan.outline[i].digest
                val first=priorDigests.putIfAbsent(digest,direction)
                val sketch=NexusOriginalNovelty.Sketch()
                var part=0L
                var parts:Long
                do{
                    val page=draft.page(i,part,signal)
                    parts=page.parts;sketch.consume(page.text);part++
                }while(part<parts)
                val sample=sketch.finish()
                if(first!=null&&first!=direction||priorSamples.any{(other,words)->other!=direction&&
                        NexusOriginalNovelty.substantiallyRepeated(words,sample)})issues.add(i)
                priorSamples.add(direction to sample)
            }
            assessedSha=artifact.sha;assessedIssues=issues
            return issues
        }
        // A selected E07 section may only have recalled a small part of the
        // earlier story. Reopen exact native readback for the full manuscript
        // and each previous volume in the actual working (not accepted) lineage.
        // Missing semantic observations contribute no invented claims.
        var coherenceSha=""
        var coherenceCache:NexusOriginalWritingCoherence.Assessment?=null
        fun chronology(artifact:NexusIntegratedResults.Saved):NexusOriginalWritingCoherence.Assessment{
            if(artifact.sha==coherenceSha)return checkNotNull(coherenceCache)
            if(request.kind!=NexusWritingCreative.Kind.NOVEL||w.has("explicitBrief"))
                return NexusOriginalWritingCoherence.Assessment(emptyMap(),emptyList())
            val vm=Runtime.getRuntime();var checks=0L
            val ledger=NexusOriginalWritingCoherence.Ledger{
                signal.throwIfCanceled()
                if(checks++%256L==0L&&vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())<vm.maxMemory()/16)
                    throw NexusResidentBudget.MemoryPressure()
            }
            w.optJSONObject("source")?.optJSONObject("series")?.getJSONArray("volumes")?.let{volumes->
                validateSeries(c,w,signal)
                for(i in 0 until volumes.length()){
                    val volume=volumes.getJSONObject(i)
                    val draft=priorNovel(c,checkNotNull(load(c,volume.getString("work"))),signal)
                    require(draft.saved.sha==volume.getJSONObject("exact").getString("sha"))
                    for(n in draft.sections.indices){
                        signal.throwIfCanceled()
                        val observation=draft.observedNarrative(n,signal)
                        if(observation==null)ledger.gap()else ledger.prior(NexusOriginalWritingCoherence.section(draft.saved.sha,n+1,observation))
                    }
                }
            }
            val draft=NexusWritingEditorial.open(c,artifact,signal)
            for(n in draft.sections.indices){
                signal.throwIfCanceled()
                val observation=draft.observedNarrative(n,signal)
                if(observation==null)ledger.gap()else ledger.current(NexusOriginalWritingCoherence.section(artifact.sha,n+1,observation))
            }
            return ledger.finish().also{coherenceSha=artifact.sha;coherenceCache=it}
        }
        // Replay a previously selected exact editorial retake without
        // treating its journaled boolean as a new independent observation.
        for(i in 0 until edits.length()){
            val edit=edits.getJSONObject(i)
            require(edit.getString("parent")==saved.sha)
            if(edit.has("failureType"))continue
            val proposed=NexusWritingSequence.plan(c,pin,project,edit.getString("plan"))
            val observed=NexusWritingSequence.runOriginal(c,pin,project,proposed,signal){}
            val artifact=exactWriting(c,pin,observed,project,signal);require(artifact.sha==edit.getString("sha"))
            if(edit.has("chronologyBefore")){
                val before=chronology(saved);val after=chronology(artifact)
                require(p.same(before.wire(),edit.getJSONObject("chronologyBefore"))&&p.same(after.wire(),edit.getJSONObject("chronologyAfter")))
                // Earlier v1 receipts did not include whole-manuscript
                // character-access observations. Keep exact prior decisions
                // replayable; the selected manuscript is evaluated again by
                // today's access ledger, not grandfathered as coherent.
                if(edit.has("accessBefore"))require(p.same(before.accessWire(),edit.getJSONObject("accessBefore"))&&p.same(after.accessWire(),edit.getJSONObject("accessAfter")))
                if(edit.getBoolean("improved")){
                    require(if(edit.has("accessBefore"))NexusOriginalWritingCoherence.noNewIssues(before,after)
                        else NexusOriginalWritingCoherence.noNewChronologyIssues(before,after))
                    if(edit.optString("reason") in setOf("observed-opposing-chronology","observed-unexplained-character-access")){
                        val target=checkNotNull(proposed.section)
                        val old=NexusWritingSequence.effectiveSections(record);val next=NexusWritingSequence.effectiveSections(observed)
                        require(old.size==next.size&&target in 1..old.size&&old.indices.all{it==target-1||old[it].getString("literalSha256")==next[it].getString("literalSha256")}&&
                            NexusOriginalWritingCoherence.methodologyNoRegression(old[target-1],next[target-1])&&
                            if(edit.getString("reason")=="observed-unexplained-character-access")edit.has("accessBefore")&&NexusOriginalWritingCoherence.explicitAccessRepair(before,after,target)
                            else NexusOriginalWritingCoherence.explicitRepair(before,after,target,signal::throwIfCanceled))
                    }
                }
            }
            if(edit.getBoolean("improved")){plan=proposed;record=observed;saved=artifact}
        }
        while(plan.outline.all{it.complete}){
            signal.throwIfCanceled()
            val old=NexusWritingSequence.effectiveSections(record)
            // A failed target must not starve other independently
            // established defects. Reconsider a target only if the actual
            // manuscript changed, not by manufacturing new attempts.
            fun eligible(reason:String,section:Int):Boolean=(0 until edits.length()).none{i->
                val edit=edits.getJSONObject(i)
                !edit.getBoolean("improved")&&edit.getString("parent")==saved.sha&&
                    edit.optString("reason")==reason&&edit.optInt("target",-1)==section
            }
            val incomplete=old.indices.firstOrNull{!old[it].getBoolean("complete")&&eligible("incomplete",it)}?:-1
            val duplicates=repeated(record,plan,saved)
            val duplicate=duplicates.firstOrNull{eligible("repeated-section",it)}
            val priorChronology=chronology(saved)
            val opposing=priorChronology.conflicts.firstOrNull{eligible("observed-opposing-chronology",it.current.source.section-1)}
            val access=priorChronology.accessConflicts.firstOrNull{eligible("observed-unexplained-character-access",it.current.source.section-1)}
            val temporalCorrection=incomplete<0&&duplicate==null&&opposing!=null
            val accessCorrection=incomplete<0&&duplicate==null&&opposing==null&&access!=null
            val target=if(incomplete>=0)incomplete else duplicate?:opposing?.current?.source?.section?.minus(1)
                ?:access?.current?.source?.section?.minus(1)?:break
            val reason=if(incomplete>=0)"incomplete"else if(temporalCorrection)"observed-opposing-chronology"
                else if(accessCorrection)"observed-unexplained-character-access"else "repeated-section"
            val correction=if(incomplete>=0)"Finish this incomplete section and resolve its actual narrative development. Preserve prior events, character knowledge, continuity and originally planned conclusion."
                else if(temporalCorrection)NexusOriginalWritingCoherence.correction(checkNotNull(opposing))
                else if(accessCorrection)NexusOriginalAccessContinuity.correction(checkNotNull(access))
                else "This section repeats substantial wording from another section planned for a different narrative purpose. Develop this section's own intended events and consequences instead. Preserve established facts, character information and unrelated prose."
            // An observed coherence repair has an exact implicated section.
            // Do not change downstream wording to hide an assertion.
            val revised=NexusWritingSequence.ExactPassage(NexusWritingSequence.Parent.from(saved),plan,target+1).revision(correction,carry=!(temporalCorrection||accessCorrection))
            val candidate=try{NexusWritingSequence.runOriginal(c,pin,project,revised,signal){}}
            catch(e:OperationCanceledException){throw e}
            catch(e:Exception){
                if(signal.isCanceled||NexusResidentBudget.retryablePressure(e))throw e
                edits.put(JSONObject().put("parent",saved.sha).put("improved",false).put("reason",reason).put("target",target).put("failureType",e.javaClass.simpleName))
                w.put("edits",edits);put(c,w);continue
            }
            val observed=exactWriting(c,pin,candidate,project,signal)
            val sections=NexusWritingSequence.effectiveSections(candidate)
            val noLoss=sections.size==old.size&&old.indices.none{old[it].getBoolean("complete")&&!sections[it].getBoolean("complete")}
            val revisedDuplicates=repeated(candidate,revised,observed)
            val nextChronology=chronology(observed)
            val chronologyNoRegression=NexusOriginalWritingCoherence.noNewIssues(priorChronology,nextChronology)
            val improved=noLoss&&revisedDuplicates.size<=duplicates.size&&candidate.optInt("unresolvedContinuity")<=record.optInt("unresolvedContinuity")&&chronologyNoRegression&&
                if(incomplete>=0)sections.count{it.getBoolean("complete")}>old.count{it.getBoolean("complete")}||candidate.getBoolean("complete")
                else if(temporalCorrection)candidate.getBoolean("complete")&&old.indices.all{it==target||old[it].getString("literalSha256")==sections[it].getString("literalSha256")}&&
                    NexusOriginalWritingCoherence.methodologyNoRegression(old[target],sections[target])&&
                    NexusOriginalWritingCoherence.explicitRepair(priorChronology,nextChronology,target+1,signal::throwIfCanceled)
                else if(accessCorrection)candidate.getBoolean("complete")&&old.indices.all{it==target||old[it].getString("literalSha256")==sections[it].getString("literalSha256")}&&
                    NexusOriginalWritingCoherence.methodologyNoRegression(old[target],sections[target])&&
                    NexusOriginalWritingCoherence.explicitAccessRepair(priorChronology,nextChronology,target+1)
                else candidate.getBoolean("complete")&&revisedDuplicates.size<duplicates.size
            edits.put(JSONObject().put("parent",saved.sha).put("plan",candidate.getString("plan")).put("sha",observed.sha)
                .put("improved",improved).put("reason",reason).put("target",target)
                .put("chronologyBefore",priorChronology.wire()).put("chronologyAfter",nextChronology.wire())
                .put("accessBefore",priorChronology.accessWire()).put("accessAfter",nextChronology.accessWire()))
            w.put("edits",edits);put(c,w)
            if(!improved)continue
            plan=revised;record=candidate;saved=observed
        }
        val unresolvedRepeat=repeated(record,plan,saved).isNotEmpty()
        val finalChronology=chronology(saved)
        val unresolvedChronology=finalChronology.conflicts.isNotEmpty()
        w.put("manuscriptChronology",finalChronology.wire().put("totalSections",NexusWritingSequence.effectiveSections(record).size))
        val unresolvedAccess=finalChronology.accessConflicts.isNotEmpty()
        w.put("manuscriptCharacterAccess",finalChronology.accessWire().put("totalSections",NexusWritingSequence.effectiveSections(record).size))
        if(!record.getBoolean("complete")||unresolvedRepeat||unresolvedChronology||unresolvedAccess){
            w.put("result",output(saved))
            failure(c,w,if(unresolvedRepeat)"writing-repeated-sections"else if(unresolvedChronology)"writing-opposing-chronology"else if(unresolvedAccess)"writing-unexplained-character-access"else "writing-native-incomplete",
                JSONObject().put("source",saved.sha).put("plan",record.getString("plan")).put("complete",record.getBoolean("complete")).put("edits",edits)
                    .put("chronology",w.getJSONObject("manuscriptChronology")).put("characterAccess",w.getJSONObject("manuscriptCharacterAccess")))
            phase(c,w,"unfinished",if(unresolvedRepeat)"Repeated sections remain unresolved despite revision; exact editable source retained"
                else if(unresolvedChronology)"Acquired opposing scoped chronology remains unresolved, including possible intentional ambiguity; editable draft retained, not an accepted finished edition"
                else if(unresolvedAccess)"Acquired character-information transition remains unexplained, including possible intentional plot development; exact editable draft retained"
                else "Incomplete native manuscript retained; excluded from finished book edition")
            return
        }
        // Native ordinary delivery is queued upon every complete candidate.
        // Only this exact selected final manuscript may become the original
        // reading edition; discarded revisions remain editable, not duplicate books.
        checkInitiative(c,w.getString("id"),signal)
        try{
            NexusOriginalStoryState.capture(c,saved,record,signal)
            val identities=NexusOriginalStoryState.identities(c,project,saved.sha)
            w.put("workingStoryIdentityPreviewCount",identities.size).put("workingStoryIdentityCount",NexusOriginalStoryState.identityCount(c,project,saved.sha))
        }catch(e:OperationCanceledException){throw e}
        catch(e:Exception){w.put("workingStoryUnresolved",e.message.orEmpty().take(400))}
        w.put("publicationCandidate",saved.sha);put(c,w)
        val item=checkNotNull(NexusWritingLibrary.publish(c,NexusWritingLibrary.Pending(saved.id,saved.sha),signal))
        require(item.mime==if(request.kind==NexusWritingCreative.Kind.NOVEL)"application/epub+zip"else "text/plain");finish(c,w,output(saved),item)
    }
    /** The actual previously published original initiative supplies voice
     * source custody. No metadata about an arbitrary generated file can
     * manufacture a project recording or its textual authorship. */
    private fun exactOriginalVoiceWork(c:Context,prior:JSONObject,definition:JSONObject,signal:CancellationSignal):JSONObject{
        val project=definition.getString("project")
        require(prior.getString("profile")=="E06"&&prior.getString("phase")=="finished"&&prior.getString("project")==project&&
            !prior.has("explicitBrief")&&p.same(prior.getJSONObject("originalVoiceIdentity"),definition))
        val narrative=prior.optJSONObject("projectNarrativeSpeaker")
        if(narrative!=null){
            require(definition.has("character")&&p.same(NexusOriginalArtistVoice.characterIdentity(project,narrative),definition))
            validateDerivedSource(c,prior,signal)
        }else{
            require(!definition.has("character")&&!prior.has("derivedBrief")&&prior.has("ideation")&&prior.has("selected"))
            val literal=chosen(prior);require(literal.getBoolean("complete")&&literal.getString("literalSha256")==p.digest(authoredBrief(prior)))
        }
        val source=prior.getJSONObject("result");val delivery=prior.getJSONObject("delivery")
        val registry=NexusRegistry(c);val item=checkNotNull(registry.findLocation(delivery.getLong("location"),delivery.getString("sha")))
        require(registry.retainedOutput(item)&&item.sha256==source.getString("sha")&&item.length==source.getLong("bytes")&&item.mime=="audio/wav")
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
            .appendPath("E06").appendPath(source.getString("id")).appendPath(source.getString("file")).build()
        val (saved,file)=NexusIntegratedResults.resolve(c,uri)
        require(saved.sha==item.sha256&&saved.bytes==item.length&&saved.project==project&&saved.producer==source.getString("producer")&&
            saved.revision==source.getString("revision")&&saved.namespace==source.getString("namespace"))
        NexusIntegratedResults.verify(file,saved,signal)
        val take=NexusVoiceRetake.inspect(c,saved,signal)
        require(take.data.optString("originalInitiative")==prior.getString("id"))
        return source
    }
    private fun originalVoiceDefinition(c:Context,w:JSONObject,signal:CancellationSignal):JSONObject?{
        w.optJSONObject("projectNarrativeSpeaker")?.let{source->
            validateDerivedSource(c,w,signal)
            val definition=NexusOriginalArtistVoice.characterIdentity(w.getString("project"),source)
            w.optJSONObject("originalVoiceIdentity")?.let{require(p.same(it,definition))}
            return definition
        }
        if(w.has("explicitBrief")||w.has("derivedBrief")||!w.has("ideation")||!w.has("selected"))return null
        val project=w.getString("project")
        val inherited=w.optJSONObject("source")?.optJSONObject("originalVoiceIdentity")
        val definition=inherited?:NexusOriginalArtistVoice.identity(project,w.getString("id"),w.getString("title"))
        NexusOriginalArtistVoice.validateIdentity(definition)
        require(definition.getString("project")==project)
        if(inherited!=null){
            require(!inherited.has("character"))
            val parent=w.getJSONObject("source")
            val previous=checkNotNull(load(c,parent.getString("id")))
            require(p.same(exactOriginalVoiceWork(c,previous,definition,signal),parent.getJSONObject("source"))&&
                parent.getString("excerpt")==authoredBrief(previous)&&parent.getString("excerptSha")==p.digest(authoredBrief(previous)))
            val root=checkNotNull(load(c,definition.getString("rootWork")))
            require(root.getString("phase")=="finished"&&p.same(root.getJSONObject("originalVoiceIdentity"),definition))
        }
        w.optJSONObject("originalVoiceIdentity")?.let{require(p.same(it,definition))}
        return definition
    }
    private fun originalVoiceSelection(c:Context,w:JSONObject,definition:JSONObject,signal:CancellationSignal):JSONObject?{
        val project=definition.getString("project")
        val fixed=w.optJSONObject("originalVoiceKnowledge")
        if(fixed!=null){
            val pin=NexusPrivateReviewSource.parse(c,Uri.parse(fixed.getString("uri")))
            val retained=NexusKnowledgeFiles.metadata(c,pin)
            require(retained.getString("manifestChunk")==fixed.getString("manifest"))
            return NexusOriginalArtistVoice.selection(c,definition,retained,signal)
        }
        if(w.optBoolean("originalVoiceSelectionClosed"))return null
        NexusOriginalArtistVoice.projectSelection(c,definition,signal)?.let{return it}
        // Per-project journal traversal. Three real source works
        // are the existing native Artist reference-construction admission,
        // not a creative production quota. Different output/text/route
        // cannot be conflated into the same performer.
        val prior=read(c){rows(it,"project=? AND profile='E06' AND phase='finished'",arrayOf(project),"updated DESC,id DESC")}
        val ok=prior.mapNotNull{row->row.optJSONObject("originalVoiceObservation")}
        val cohort=NexusOriginalArtistVoice.cohort(definition,ok)
        if(cohort.isEmpty())return null
        val creator=NexusApprovedCreateEdition.open(c,"E09",null,signal)
        val proof=NexusOriginalArtistVoice.proof(definition,cohort)
        val attempt=p.digest(JSONObject().put("creator",creator.sha).put("revision",creator.revision).put("cohort",proof))
        // An already retained but unusable closure is not repeatedly built.
        // Another acquired edition or distinct admitted sources can retry.
        if(prior.any{it.optJSONObject("originalVoiceConstruction")?.optString("attempt")==attempt&&
                it.getJSONObject("originalVoiceConstruction").optBoolean("retained")})return null
        w.put("originalVoiceConstruction",JSONObject().put("attempt",attempt).put("retained",false));put(c,w)
        fun current(){
            checkInitiative(c,w.getString("id"),signal)
            for(observation in cohort){
                val exact=checkNotNull(load(c,observation.getString("work")))
                require(exact.getString("phase")=="finished"&&p.same(exact.getJSONObject("originalVoiceObservation"),observation)&&
                    p.same(exact.getJSONObject("result"),observation.getJSONObject("source"))&&
                    p.same(exact.getJSONObject("originalVoiceIdentity"),definition))
            }
        }
        for(observation in cohort){
            val exact=checkNotNull(load(c,observation.getString("work")))
            require(p.same(exactOriginalVoiceWork(c,exact,definition,signal),observation.getJSONObject("source")))
        }
        val row=NexusOriginalArtistVoice.construct(c,creator,definition,cohort,signal,::current)
        w.getJSONObject("originalVoiceConstruction").put("retained",true).put("namespace",row.getString("namespace"))
            .put("revision",row.getString("revision")).put("sha",row.getString("sha256"));put(c,w)
        return NexusOriginalArtistVoice.selection(c,definition,row,signal)
    }
    /** Construct a distinct native working K05 only when a real paired
     * rejected/unproven use and new independent original speech coexist.
     * Held-out words/audio, including the current trial, never teach it. */
    private fun originalVoiceCorrectiveSelection(c:Context,w:JSONObject,definition:JSONObject,incumbent:JSONObject,literal:String,
                                                 signal:CancellationSignal):JSONObject?{
        val project=w.getString("project")
        val incumbentPin=NexusKnowledgeFiles.binding(incumbent)
        val oldProof=incumbent.getJSONObject("originalArtistIdentity")
        val old=oldProof.getJSONArray("sources").let{a->(0 until a.length()).map(a::getJSONObject)}
        if(old.any{it.getString("literalSha256")==literal})return null
        val previous=w.optJSONObject("originalVoiceCorrectiveConstruction")
        if(previous?.optBoolean("retained")==true){
            val pin=NexusPrivateReviewSource.parse(c,Uri.parse(previous.getString("uri")))
            val row=NexusKnowledgeFiles.metadata(c,pin)
            val proof=row.getJSONObject("originalArtistIdentity");val lineage=proof.getJSONObject("correctiveLineage")
            require(row.getString("manifestChunk")==previous.getString("manifest")&&p.same(proof,previous.getJSONObject("proof"))&&
                NexusCreatorDownstreamFeedback.exactVoiceRepairTrigger(c,incumbentPin,lineage)&&
                (0 until proof.getJSONArray("sources").length()).none{proof.getJSONArray("sources").getJSONObject(it).getString("literalSha256")==literal})
            return NexusOriginalArtistVoice.selection(c,definition,row,signal)
        }
        val evidence=NexusCreatorDownstreamFeedback.voiceRepairEvidence(c,incumbentPin)?:return null
        val prior=read(c){rows(it,"project=? AND profile='E06' AND phase='finished'",arrayOf(project),"updated DESC,id DESC")}
        // Even when a signed paired proof could not be retained, don't
        // recycle words from an already attempted held-out project work.
        val tested=prior.filter{work->work.optJSONObject("originalVoiceIdentity")?.let{p.same(it,definition)}==true&&
            (work.has("originalVoiceUse")||work.has("originalVoiceIncumbentUse"))}
        val testedWorks=tested.map{it.getString("id")}.toSet()
        val excludedLiterals=evidence.excludedLiterals+tested.map{p.digest(authoredBrief(it))}
        val excludedAudio=evidence.excludedAudio+tested.flatMap{work->listOfNotNull(work.optJSONObject("originalVoiceUse"),work.optJSONObject("originalVoiceIncumbentUse"))
            .flatMap{decision->listOf(decision.optString("baseline"),decision.optString("candidate"))}.filter(p.sha::matches)}
        fun permissible(source:JSONObject)=source.optString("work") !in testedWorks&&
            source.optJSONObject("definition")?.let{p.same(it,definition)}==true&&
            NexusOriginalVoiceRepairComparison.sourceAllowed(source,literal,excludedLiterals,excludedAudio,old.first().getString("route"))
        val originals=prior.mapNotNull{it.optJSONObject("originalVoiceObservation")}.filter(::permissible)
        val different=originals.filter{NexusOriginalVoiceRepairComparison.newSource(it,old)}
        if(different.isEmpty()){
            // A failed held-out monologue must never be recycled as teaching.
            // If no genuinely new source is available and this incumbent has
            // never delivered verified positive paired use, the next already
            // authored original may itself become an independent ordinary
            // source (no conditioned held-out trial of this text).
            val status=NexusCreatorDownstreamFeedback.summary(c,incumbentPin,pairedVoiceOnly=true)
            if(previous==null&&!status.optBoolean("verifiedPositiveUse")&&
                literal !in excludedLiterals&&!w.has("explicitBrief")&&!w.has("originalVoiceUse")&&!w.has("originalVoiceIncumbentUse")){
                w.put("originalVoiceIndependentSourceDuty",JSONObject().put("schema","nexus.original-voice-independent-source-duty/1")
                    .put("incumbent",incumbentPin.sha).put("literal",literal)
                    .put("triggerOutput",evidence.trigger.getString("outputSha256")).put("triggerEvidence",p.digest(evidence.trigger))
                    .put("conditionedVoiceClaimed",false));put(c,w)
            }
            return null
        }
        // New evidence first, then the still-eligible prior source roster,
        // keeping a shared vocal foundation wherever possible. Native K05
        // admission still demands its existing three distinct originals.
        val cohort=if(previous!=null){
            previous.getJSONObject("proof").getJSONArray("sources").let{a->(0 until a.length()).map(a::getJSONObject)}
        }else NexusOriginalArtistVoice.cohort(definition,listOf(different.first())+old.filter(::permissible)+different+originals)
        if(cohort.size!=3||cohort.none{NexusOriginalVoiceRepairComparison.newSource(it,old)}||!cohort.all(::permissible))return null
        val creator=NexusApprovedCreateEdition.open(c,"E09",null,signal)
        val attempt=p.digest(JSONObject().put("incumbent",incumbentPin.sha).put("creator",creator.sha)
            .put("roots",JSONArray(cohort.map{it.getJSONObject("source").getString("sha")}.sorted())))
        if(previous==null&&prior.any{it.optJSONObject("originalVoiceCorrectiveConstruction")?.optString("attempt")==attempt})return null
        val lineage=previous?.getJSONObject("proof")?.getJSONObject("correctiveLineage")
            ?:NexusOriginalVoiceRepairComparison.lineage(incumbent,evidence.trigger,attempt)
        require(lineage.getString("attempt")==attempt&&NexusCreatorDownstreamFeedback.exactVoiceRepairTrigger(c,incumbentPin,lineage))
        val proof=NexusOriginalArtistVoice.proof(definition,cohort,lineage)
        if(previous==null){
            w.put("originalVoiceCorrectiveConstruction",JSONObject().put("attempt",attempt).put("proof",proof).put("retained",false));put(c,w)
        }else require(p.same(previous.getJSONObject("proof"),proof))
        fun current(){
            checkInitiative(c,w.getString("id"),signal)
            require(NexusKnowledgeFiles.requireStudySelection(c,incumbent)==incumbentPin&&
                NexusCreatorDownstreamFeedback.exactVoiceRepairTrigger(c,incumbentPin,lineage))
            val currentEvidence=checkNotNull(NexusCreatorDownstreamFeedback.voiceRepairEvidence(c,incumbentPin))
            for(observation in cohort){
                require(observation.getString("literalSha256") !in currentEvidence.excludedLiterals&&
                    observation.getJSONObject("source").getString("sha") !in currentEvidence.excludedAudio)
                val exact=checkNotNull(load(c,observation.getString("work")))
                require(exact.getString("phase")=="finished"&&p.same(exact.getJSONObject("originalVoiceObservation"),observation)&&
                    p.same(exact.getJSONObject("result"),observation.getJSONObject("source"))&&
                    p.same(exact.getJSONObject("originalVoiceIdentity"),definition))
            }
        }
        current()
        for(observation in cohort){
            val exact=checkNotNull(load(c,observation.getString("work")))
            require(p.same(exactOriginalVoiceWork(c,exact,definition,signal),observation.getJSONObject("source")))
        }
        val row=NexusOriginalArtistVoice.construct(c,creator,definition,cohort,signal,::current,corrective=lineage)
        val pin=NexusKnowledgeFiles.requireStudySelection(c,row)
        w.getJSONObject("originalVoiceCorrectiveConstruction").put("retained",true).put("uri",NexusPrivateReviewSource.uri(c,pin).toString())
            .put("manifest",row.getString("manifestChunk")).put("sha",pin.sha);put(c,w)
        return NexusOriginalArtistVoice.selection(c,definition,row,signal)
    }
    private fun duetSource(c:Context,source:JSONObject,signal:CancellationSignal):JSONObject{
        val prior=checkNotNull(load(c,source.getString("work")));val scene=source.getJSONObject("scene")
        require(source.getString("schema")=="nexus.original-duet-seed/1"&&prior.getString("phase")=="finished"&&prior.getString("profile")=="E06"&&prior.getString("project")==source.getString("project")&&
            p.same(prior.getJSONObject("projectSceneDialogue"),scene)&&p.same(prior.getJSONObject("result"),source.getJSONObject("result"))&&
            p.digest(prior.getJSONObject("originalSceneQualification"))==source.getString("qualification"))
        NexusOriginalDuet.cast(scene)
        val exact=source.getJSONObject("result");val d=prior.getJSONObject("delivery");val registry=NexusRegistry(c)
        val registered=checkNotNull(registry.findLocation(d.getLong("location"),d.getString("sha")))
        require(registry.retainedOutput(registered)&&registered.sha256==exact.getString("sha")&&registered.length==exact.getLong("bytes"))
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content").appendPath("E06").appendPath(exact.getString("id")).appendPath(exact.getString("file")).build()
        val (saved,file)=NexusIntegratedResults.resolve(c,uri)
        require(saved.sha==registered.sha256&&saved.project==source.getString("project")&&saved.bytes==registered.length)
        NexusIntegratedResults.verify(file,saved,signal)
        val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,saved.id));val digest=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))
        val native=NexusIntegratedResults.evolutionReceipt(c,saved.id,digest,signal).getJSONObject("nativeResult")
        require(p.digest(NexusOriginalSceneDialogue.verified(native,scene))==source.getString("qualification")&&source.getString("key")==p.digest((if(source.optBoolean("parallel"))"original-parallel-duet/" else "original-duet/")+saved.sha+"/"+p.digest(scene)))
        return scene
    }
    private fun duetSound(c:Context,w:JSONObject,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal){
        val project=w.getString("project");val id=w.getString("id");val source=w.getJSONObject("projectDuetSeed")
        require(source.getString("project")==project&&!w.has("explicitBrief")&&!w.has("derivedBrief"))
        try{
            val scene=duetSource(c,source,signal);val ideator=binding(c,w,"ideation")
            val authored=w.optJSONObject("duetAuthorshipReceipt")?:nativeIdea(c,ideator,if(source.optBoolean("parallel"))NexusOriginalParallelSong.request(scene)else NexusOriginalDuet.request(scene),signal).also{
                w.put("duetAuthorshipReceipt",it);put(c,w)
            }
            if(source.optBoolean("parallel")){
                val parallel=NexusOriginalParallelSong.source(scene,authored,ideator)
                w.optJSONObject("parallelSongSource")?.let{require(p.same(it,parallel))}
                w.put("parallelSongSource",parallel);put(c,w);checkInitiative(c,id,signal)
                val result=NexusOriginalParallelSong.produce(c,parallel,id,project,pin,signal)
                require((result.evidence.optBoolean("simultaneousPerformance")||result.evidence.getBoolean("simultaneousHarmony"))&&!result.evidence.getBoolean("independentQualityAccepted")&&result.evidence.getString("mixSha256")==result.mix.item.sha256)
                w.put("originalParallelSongUse",result.evidence).put("actualMasterCorrection",checkNotNull(result.mix.correction));put(c,w)
                checkInitiative(c,id,signal)
                finish(c,w,JSONObject().put("stems",JSONArray(result.stems.map(::output))).put("mix",delivery(result.mix.item)),result.mix.item)
                return
            }
            val duet=NexusOriginalDuet.proof(scene,authored,ideator)
            val arrangement=checkNotNull(NexusOriginalMusicDirection.parse(authored.getString("text")))
            val idea=authoredBrief(w)
            val identity=NexusOriginalMusicDirection.context(NexusOriginalMusicDirection.definition(project,id,idea,arrangement,authored.getString("text")))
            val plan=NexusOriginalEnsemble.Plan(idea,arrangement.roles,arrangement.bpm,arrangement.beats,arrangement.bars,id,null,
                lyrics=duet.getString("lyrics"),musicalContext=identity,authoredDuet=duet)
            w.optJSONObject("soundPlan")?.let{require(p.same(it,plan.wire()))}
            w.put("soundPlan",plan.wire());put(c,w);checkInitiative(c,id,signal)
            val result=NexusOriginalEnsemble.run(c,pin,project,plan,signal,verifyOriginalMaster=true){}
            val proof=checkNotNull(result.authoredDuetUse)
            require(proof.getString("mixSha256")==result.mix.item.sha256&&proof.getString("duet")==p.digest(duet)&&!proof.getBoolean("simultaneousHarmony"))
            result.originalMusicalObservation?.let{observation->NexusOriginalMusicDirection.validateObservation(observation)
                require(observation.getString("mixSha256")==result.mix.item.sha256&&observation.getString("planSha256")==p.digest(plan.wire()))
                w.put("originalMusicalIdentity",JSONObject().put("definition",identity.getJSONObject("definition")).put("observation",observation))}
            w.put("originalDuetUse",proof).put("actualMasterCorrection",checkNotNull(result.mix.correction));put(c,w)
            checkInitiative(c,id,signal)
            finish(c,w,JSONObject().put("stems",JSONArray(result.stems.map(::output))).put("mix",delivery(result.mix.item)),result.mix.item)
        }catch(e:OperationCanceledException){throw e}catch(e:Exception){
            if(NexusResidentBudget.retryablePressure(e))throw e
            signal.throwIfCanceled();failure(c,w,if(source.optBoolean("parallel"))"native-original-parallel-duet-unqualified" else "native-original-alternating-duet-unqualified",JSONObject().put("source",source.getString("key")).put("failureType",e.javaClass.simpleName))
            phase(c,w,"unfinished","Exact acquired joint role-score or measured performer/master delivery could not qualify; earlier works and actual private parts preserved")
        }
    }
    /** Retained original acoustic character, usable without Writing or
     * prior external music. Independently reopen the exact earlier output
     * receipt and use only its actual whole-work aggregate measurements. */
    private fun specialistAcousticSource(c:Context,prior:JSONObject,signal:CancellationSignal):JSONObject?{
        if(prior.optString("profile")!="E05"||prior.optString("phase")!="finished"||!prior.has("specialistProposal"))return null
        val use=prior.optJSONObject("nativeSpecialistUse")?:return null
        val character=use.optJSONObject("acousticCharacter")?:return null
        val result=prior.getJSONObject("result");val project=prior.getString("project")
        val item=prior.getJSONObject("delivery")
        val registry=NexusRegistry(c);val original=checkNotNull(registry.findLocation(item.getLong("location"),item.getString("sha")))
        require(p.same(item,delivery(original))&&registry.retainedOutput(original)&&result.getString("sha")==original.sha256)
        val resultUri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
            .appendPath("E05").appendPath(result.getString("id")).appendPath(result.getString("file")).build()
        val (saved,_)=NexusIntegratedResults.resolve(c,resultUri)
        require(saved.sha==original.sha256&&saved.bytes==original.length&&saved.project==project&&p.same(output(saved),result))
        // evolutionReceipt rehashes the exact retained media itself; a
        // second immediate full scan of the same WAV adds no authority.
        val native=NexusIntegratedResults.evolutionReceipt(c,saved.id,use.getString("receipt"),signal).getJSONObject("nativeResult")
        require(native.getString("originalInitiative")==prior.getString("id")&&p.same(character,checkNotNull(NexusSpecialistInitiative.acousticCharacter(native,saved.sha))))
        return JSONObject().put("schema","nexus.original-acoustic-continuity/1").put("priorWork",prior.getString("id"))
            .put("project",project).put("result",result).put("receipt",use.getString("receipt")).put("character",character)
    }
    private fun specialistAcousticContinuation(c:Context,signal:CancellationSignal):JSONObject?{
        var after=Long.MAX_VALUE;var afterId="~"
        while(true){
            val candidates=read(c){rows(it,"profile='E05' AND phase='finished' AND (updated<? OR (updated=? AND id<?))",
                arrayOf(after.toString(),after.toString(),afterId),"updated DESC,id DESC","16")}
            if(candidates.isEmpty())return null
            for(prior in candidates){
                signal.throwIfCanceled()
                if(!prior.has("specialistProposal"))continue
                val project=prior.getString("project")
                val related=read(c){rows(it,"project=? AND profile='E05'",arrayOf(project))}
                if(related.any{it.getString("phase") !in terminal||it.optJSONObject("specialistProposal")?.optJSONObject("continuity")?.optString("priorWork")==prior.getString("id")})continue
                val source=try{specialistAcousticSource(c,prior,signal)}catch(e:OperationCanceledException){throw e}
                    catch(_:Exception){signal.throwIfCanceled();null}
                if(source!=null)return source
            }
            after=candidates.last().getLong("updated");afterId=candidates.last().getString("id")
        }
    }

    private fun specialistSound(c:Context,w:JSONObject,pin:NexusPrivateReviewSource.Binding,project:String,goal:String,signal:CancellationSignal){
        val proposal=w.getJSONObject("specialistProposal")
        require(NexusSpecialistInitiative.selected(c,proposal,pin,signal).isEmpty()&&proposal.getString("seed")==w.getString("id"))
        proposal.optJSONObject("continuity")?.let{source->
            val prior=checkNotNull(load(c,source.getString("priorWork")))
            require(project==source.getString("project")&&p.same(source,checkNotNull(specialistAcousticSource(c,prior,signal))))
        }
        val plan=proposal.getJSONObject("sound")
        val info=NexusSoundEstimate.inspect(c,pin,null,signal);val layout=info.layout
        require(layout.acousticGoal&&plan.getBoolean("harmonicGoal")==layout.harmonicGoal&&
            plan.getBoolean("wholeForm")== (layout.harmonicGoal&&layout.wholeForm)&&
            plan.getBoolean("timbreGoal")== (layout.harmonicGoal&&layout.wholeForm&&layout.timbreGoal))
        val micros=plan.getLong("durationUs");val space=NexusSoundEstimate.durationSpace(layout,1,micros,info.oneCopy)
        require(space.peak<=info.spendable){"Native acoustic work needs temporary private workspace"}
        checkInitiative(c,w.getString("id"),signal)
        val seed=p.digest("independent-acoustic-goal/"+w.getString("id"))
        val saved=NexusArrangement.run(c,pin,goal,listOf(plan.getString("section")),120,4,1,seed,null,signal,
            maximumWave=maxOf(1L shl 20,space.minimumMiB shl 20),project=project,durationUs=micros,autoGoal=true,
            harmonicGoal=plan.getBoolean("harmonicGoal"),wholeForm=plan.getBoolean("wholeForm"),timbreGoal=plan.getBoolean("timbreGoal"),
            originalInitiative=w.getString("id")){}
        checkInitiative(c,w.getString("id"),signal)
        val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,saved.id))
        val receiptSha=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))
        val native=NexusIntegratedResults.evolutionReceipt(c,saved.id,receiptSha,signal).getJSONObject("nativeResult")
        // A plan or nominal accelerator invocation cannot finish the work.
        // Confirm the actual retained WAV and the acquired original goals.
        require(saved.profile=="E05"&&saved.project==project&&saved.producer==pin.sha&&saved.revision==pin.revision&&
            native.getString("waveSha256")==saved.sha&&native.getString("brief")==goal&&native.getString("originalInitiative")==w.getString("id")&&native.getString("seed")==p.digest(seed)&&
            native.getLong("frames")==space.frames&&native.getJSONArray("acquiredAcousticGoals").length()>0)
        w.put("nativeSpecialistUse",JSONObject().put("receipt",receiptSha).put("acquiredGoals",p.digest(JSONObject()
            .put("goals",native.getJSONArray("acquiredAcousticGoals")))).put("completedAudioSha",saved.sha)
            .put("independentArtisticAcceptance",false).apply{NexusSpecialistInitiative.acousticCharacter(native,saved.sha)?.let{put("acousticCharacter",it)}})
        if(repeatedSpecialistOutput(c,w,saved.sha)!=null){
            finish(c,w,output(saved),null);return
        }
        w.put("audioCandidate",saved.sha);put(c,w)
        finish(c,w,output(saved),NexusSoundLibrary.publish(c,saved,signal).item)
    }
    private fun sound(c:Context,w:JSONObject,signal:CancellationSignal){
        val pin=binding(c,w,"producer");val project=w.getString("project");val idea=authoredBrief(w)
        if(w.getString("profile")=="E05"&&w.has("specialistProposal")){
            specialistSound(c,w,pin,project,idea,signal);return
        }
        if(w.getString("profile")=="E06"){
            w.optJSONObject("nativeExpression")?.let{expression->
                val phones=NexusIndependentVoiceExpression.phones(expression)
                val sequence=expression.getString("schema")==NexusIndependentVoiceExpression.SCHEMA
                require(!w.has("ideation")&&!w.has("source")&&!w.has("explicitBrief")&&
                    expression.getString("producer")==pin.sha&&expression.getString("revision")==pin.revision&&
                    expression.getString("lineSha256")==p.digest(idea))
                checkInitiative(c,w.getString("id"),signal)
                val saved=NexusVoicePhrases.produce(c,pin,idea,w.getString("id"),0,null,false,signal,
                    project=project,originalInitiative=w.getString("id"),
                    originalExpressionPhone=if(sequence)null else phones.single(),originalExpressionPhones=if(sequence)phones else null){}
                val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,saved.id))
                val digest=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))
                val actual=NexusIntegratedResults.evolutionReceipt(c,saved.id,digest,signal).getJSONObject("nativeResult")
                require(actual.getString("originalInitiative")==w.getString("id")&&
                    actual.getString("scriptDigest")==expression.getString("lineSha256")&&actual.getString("waveSha256")==saved.sha&&actual.getLong("frames")>0)
                if(sequence)NexusIndependentVoiceExpression.verifyRetained(actual,phones)
                else require(actual.getInt("originalExpressionPhone")==phones.single())
                w.put("nativeExpressionUse",JSONObject().put("receipt",digest).put("waveSha256",saved.sha)
                    .put("independentQualityAccepted",false)).put("audioCandidate",saved.sha);put(c,w)
                // Never publish identical bytes as another original expressive
                // performance. Keep the actual private result and evidence.
                var after=""
                while(true){
                    signal.throwIfCanceled()
                    val prior=read(c){rows(it,"profile='E06' AND phase='finished' AND id>?",arrayOf(after),"id","32")}
                    if(prior.isEmpty())break
                    val repeated=prior.firstOrNull{it.getString("id")!=w.getString("id")&&
                        it.optJSONObject("nativeExpressionUse")?.optString("waveSha256")==saved.sha}
                    if(repeated!=null){
                        failure(c,w,"native-expression-repetition",JSONObject().put("sha",saved.sha).put("prior",repeated.getString("id")))
                        w.put("result",output(saved))
                        phase(c,w,"unfinished","Acquired expression produced identical audio; private result retained, not counted as new")
                        return
                    }
                    after=prior.last().getString("id")
                }
                checkInitiative(c,w.getString("id"),signal)
                finish(c,w,output(saved),NexusSoundLibrary.publish(c,saved,signal).item)
                return
            }
            w.optJSONObject("projectSceneDialogue")?.let{scene->
                validateDerivedSource(c,w,signal)
                try{
                    val voices=NexusOriginalSceneDialogue.currentVoices(c,scene,signal)
                    val saved=NexusVoiceDialogue.produce(c,pin,idea,voices,scene.getString("key"),180,1L shl 32,project,signal,originalScene=scene,originalInitiative=w.getString("id")){}
                    val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,saved.id));val digest=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))
                    val native=NexusIntegratedResults.evolutionReceipt(c,saved.id,digest,signal).getJSONObject("nativeResult")
                    val proof=NexusOriginalSceneDialogue.verified(native,scene);require(proof.getString("waveSha256")==saved.sha)
                    w.put("originalSceneQualification",proof).put("audioCandidate",saved.sha);put(c,w)
                    checkInitiative(c,w.getString("id"),signal)
                    finish(c,w,output(saved),NexusSoundLibrary.publish(c,saved,signal).item)
                }catch(e:OperationCanceledException){throw e}catch(e:Exception){
                    if(NexusResidentBudget.retryablePressure(e))throw e
                    signal.throwIfCanceled()
                    failure(c,w,"native-original-scene-dialogue-unqualified",JSONObject().put("scene",scene.getString("key")).put("reason",e.javaClass.simpleName))
                    phase(c,w,"unfinished","Complete distinct native actor envelope/PCM not established; exact earlier utterances and incomplete private journals preserved")
                }
                return
            }
            val definition=originalVoiceDefinition(c,w,signal)
            val knowledge=if(definition==null)null else{
                w.put("originalVoiceIdentity",definition);put(c,w)
                try{originalVoiceSelection(c,w,definition,signal)?.also{row->
                    val exact=NexusKnowledgeFiles.requireStudySelection(c,row)
                    w.put("originalVoiceKnowledge",JSONObject().put("uri",NexusPrivateReviewSource.uri(c,exact).toString())
                        .put("manifest",row.getString("manifestChunk")))
                    put(c,w)
                }}catch(e:OperationCanceledException){throw e}catch(e:Exception){
                    if(NexusResidentBudget.retryablePressure(e))throw e
                    signal.throwIfCanceled();w.put("originalVoiceUnavailable",e.javaClass.simpleName);null
                }
            }
            if(definition!=null&&knowledge==null&&!w.has("originalVoiceKnowledge")){w.put("originalVoiceSelectionClosed",true);put(c,w)}
            val seed=if(definition?.has("character")==true)checkNotNull(definition).getString("identity")else w.getString("id")
            // Use the real ordinary native planner before rendering a long
            // authored narration. Persist the exact complete partition; a
            // restart must not silently change its wording or its take key.
            val speech=w.optJSONObject("originalSpeechPlan")?:run{
                // Exact historical corrections or already-chosen output
                // have a direct-script identity and must remain replayable.
                val alreadyRendered=w.has("voiceCorrections")||w.has("audioCandidate")||w.has("originalVoiceUse")||w.has("originalVoiceIncumbentUse")
                val planned=if(alreadyRendered)idea else NexusVoicePhrases.measuredPlan(c,pin,idea,signal,progress={})
                val parts=NexusVoiceScript.rows(planned,true).map{it.getString("text")}
                val split=NexusVoiceAutoJoins.plan(idea,parts)!=null
                val literal=if(split)planned else idea
                JSONObject().put("sourceSha256",p.digest(idea)).put("script",literal)
                    .put("scriptSha256",p.digest(literal)).put("producer",pin.sha).put("revision",pin.revision)
                    .also{w.put("originalSpeechPlan",it);put(c,w)}
            }
            val script=speech.getString("script")
            require(speech.getString("sourceSha256")==p.digest(idea)&&speech.getString("scriptSha256")==p.digest(script)&&
                speech.getString("producer")==pin.sha&&speech.getString("revision")==pin.revision)
            val splitSource=idea.takeIf{it!=script}
            splitSource?.let{require(NexusVoiceAutoJoins.plan(it,NexusVoiceScript.rows(script,true).map{row->row.getString("text")})!=null)}
            val result=NexusVoicePhrases.produce(c,pin,script,seed,180,null,false,signal,project=project,literalText=true,
                originalSpeechScript=splitSource,originalInitiative=w.getString("id"),progress={})
            var repair:JSONObject?=null
            if(knowledge!=null&&definition!=null&&!w.has("originalVoiceIndependentSourceDuty")){
                try{repair=originalVoiceCorrectiveSelection(c,w,definition,knowledge,p.digest(idea),signal)}
                catch(cancel:OperationCanceledException){throw cancel}
                catch(e:Exception){
                    signal.throwIfCanceled()
                    if(NexusResidentBudget.retryablePressure(e))throw e
                    w.put("originalVoiceCorrectionUnavailable",e.javaClass.simpleName);put(c,w)
                }
            }
            val sourceDuty=w.optJSONObject("originalVoiceIndependentSourceDuty")
            if(sourceDuty!=null){
                require(sourceDuty.getString("schema")=="nexus.original-voice-independent-source-duty/1"&&
                    (knowledge==null||sourceDuty.getString("incumbent")==knowledge.getString("sha256"))&&sourceDuty.getString("literal")==p.digest(idea)&&
                    !sourceDuty.getBoolean("conditionedVoiceClaimed"))
            }
            if(knowledge!=null&&sourceDuty==null){
                // The exact same original script is actually rendered both
                // with and without the selected native K05. Only the
                // delivered source-envelope witness and non-regressed PCM
                // can select the conditioned take.
                try{
                    val candidate=NexusVoicePhrases.produce(c,pin,script,seed,180,knowledge,false,signal,
                        project=project,literalText=true,originalSpeechScript=splitSource,originalInitiative=w.getString("id"),progress={})
                    val measurement=NexusOriginalArtistVoice.compare(c,knowledge,result,candidate,p.digest(idea),w.getString("id"),signal)
                    w.put("originalVoiceIncumbentUse",p.copy(measurement));put(c,w)
                    fun retainPair(row:JSONObject,output:NexusIntegratedResults.Saved,decision:JSONObject){
                        try{NexusCreatorDownstreamFeedback.retainPairedOriginalVoice(c,row,result,output,decision,signal)}
                        catch(cancel:OperationCanceledException){throw cancel}
                        catch(e:Exception){signal.throwIfCanceled();w.put("originalVoicePairEvidenceUnavailable",e.javaClass.simpleName);put(c,w)}
                    }
                    var selectedKnowledge=knowledge
                    var selectedOutput=candidate
                    var selectedMeasurement=measurement
                    val corrective=repair
                    if(definition!=null&&corrective!=null){
                        try{
                                val alternative=NexusVoicePhrases.produce(c,pin,script,seed,180,corrective,false,signal,
                                    project=project,literalText=true,originalSpeechScript=splitSource,originalInitiative=w.getString("id"),progress={})
                                val observed=NexusOriginalArtistVoice.compare(c,corrective,result,alternative,p.digest(idea),w.getString("id"),signal)
                                val comparison=NexusOriginalVoiceRepair.compare(c,candidate,alternative,knowledge,corrective,
                                    p.digest(idea),w.getString("id"),observed,signal)
                                val qualified=comparison.getBoolean("selected")&&NexusOriginalVoiceRepair.select(c,definition,knowledge,corrective,comparison,signal)
                                w.put("originalVoiceCorrectiveComparison",p.copy(comparison).put("activated",qualified));put(c,w)
                                observed.put("correctiveComparison",comparison).put("selected",qualified)
                                if(qualified){
                                    measurement.put("selected",false).put("supersededByMeasuredCorrection",true)
                                    retainPair(knowledge,candidate,measurement)
                                    selectedKnowledge=corrective;selectedOutput=alternative;selectedMeasurement=observed
                                }else retainPair(corrective,alternative,observed)
                        }catch(cancel:OperationCanceledException){throw cancel}
                        catch(e:Exception){
                            signal.throwIfCanceled()
                            if(NexusResidentBudget.retryablePressure(e))throw e
                            w.put("originalVoiceCorrectionUnavailable",e.javaClass.simpleName);put(c,w)
                        }
                    }
                    w.put("originalVoiceUse",selectedMeasurement);put(c,w)
                    if(!selectedMeasurement.getBoolean("selected"))retainPair(selectedKnowledge,selectedOutput,selectedMeasurement)
                    if(selectedMeasurement.getBoolean("selected")){
                        checkInitiative(c,w.getString("id"),signal)
                        NexusKnowledgeFiles.requireStudySelection(c,selectedKnowledge)
                        w.optJSONObject("projectNarrativeSpeaker")?.let{narrative->w.put("characterVoiceDelivered",JSONObject()
                            .put("utterance",narrative.getString("utteranceKey")).put("character",narrative.getJSONObject("character"))
                            .put("voiceDefinition",checkNotNull(definition).getString("identity")).put("sha256",selectedOutput.sha)
                            .put("measuredEnvelopeUse",true).put("independentIdentityAccepted",false))}
                        w.put("audioCandidate",selectedOutput.sha).put("unresolvedClipping",false).put("unresolvedSilentPhrase",false);put(c,w)
                        val delivered=NexusSoundLibrary.publish(c,selectedOutput,signal).item
                        retainPair(selectedKnowledge,selectedOutput,selectedMeasurement)
                        finish(c,w,output(selectedOutput),delivered);return
                    }
                }catch(e:OperationCanceledException){throw e}catch(e:Exception){
                    if(NexusResidentBudget.retryablePressure(e))throw e
                    signal.throwIfCanceled();w.put("originalVoiceUseUnavailable",e.javaClass.simpleName);put(c,w)
                }
            }
            val history=w.optJSONArray("voiceCorrections")?:JSONArray()
            val corrected=NexusOriginalVoiceCorrection.correct(c,result,script,w.getString("id"),history,signal){
                w.put("voiceCorrections",history);put(c,w)
            }
            w.put("unresolvedClipping",corrected.unresolvedClipping).put("unresolvedSilentPhrase",corrected.unresolvedSilent)
            if(corrected.unresolvedClipping)failure(c,w,"voice-native-boundary-unresolved",JSONObject().put("source",corrected.saved.sha).put("corrections",history))
            if(corrected.unresolvedSilent||corrected.unresolvedClipping){
                w.put("result",output(corrected.saved))
                if(corrected.unresolvedSilent)failure(c,w,"voice-native-silent-phrase",JSONObject().put("source",corrected.saved.sha).put("corrections",history))
                phase(c,w,"unfinished","Actual silent or clipped phrase remains unresolved after native corrective performance; retained privately")
                return
            }
            checkInitiative(c,w.getString("id"),signal)
            if(definition!=null&&!corrected.unresolvedClipping&&corrected.saved==result){
                try{w.put("originalVoiceObservation",NexusOriginalArtistVoice.observation(c,definition,w.getString("id"),
                    p.digest(idea),output(corrected.saved),signal,w.optJSONObject("projectNarrativeSpeaker")))}
                catch(e:OperationCanceledException){throw e}catch(e:Exception){signal.throwIfCanceled();w.put("originalVoiceObservationUnavailable",e.javaClass.simpleName)}
            }
            w.optJSONObject("projectNarrativeSpeaker")?.let{narrative->w.put("characterVoiceDelivered",JSONObject()
                .put("utterance",narrative.getString("utteranceKey")).put("character",narrative.getJSONObject("character"))
                .put("voiceDefinition",checkNotNull(definition).getString("identity")).put("sha256",corrected.saved.sha)
                .put("measuredEnvelopeUse",false).put("independentIdentityAccepted",false))}
            w.put("audioCandidate",corrected.saved.sha);put(c,w)
            finish(c,w,output(corrected.saved),NexusSoundLibrary.publish(c,corrected.saved,signal).item)
        }else{
            if(w.has("projectDuetSeed")){duetSound(c,w,pin,signal);return}
            // Original independent composition. No protected source melody,
            // recording or performer reference is used.
            val originalLyrics=if(w.optBoolean("song")){
                val previous=w.optJSONObject("lyricsReceipt")
                val lyric=previous?:nativeIdea(c,binding(c,w,"ideation"),
                    "Write the actual words of an original song for this newly invented composition in the language appropriate to its expression and intended performers. Develop distinct phrases and a meaningful lyrical progression. Do not copy song lyrics, melodies, artist voices or any existing song. Original direction: "+idea,signal).also{
                    w.put("lyricsReceipt",it);put(c,w)
                }
                if(lyric.getBoolean("complete")){
                    val actor=binding(c,w,"ideation");val text=lyric.getString("text")
                    require(actor.profile=="E07"&&lyric.getString("schema")=="asterion.writing-section/1"&&
                        lyric.getString("revision")==actor.revision&&lyric.getString("namespace")==actor.namespace&&
                        p.digest(text)==lyric.getString("literalSha256")&&!lyric.getBoolean("canonicalWrite")&&!lyric.getBoolean("qualityAccepted"))
                    text
                }else null
            }else null
            if(w.optBoolean("song")&&originalLyrics==null){
                // A failed lyric step must not be silently certified as a
                // finished song by publishing an unrelated instrumental mix.
                phase(c,w,"unfinished","Original song lyrics did not complete; actual authored concept and lyric receipt retained")
                return
            }
            // A complete original song uses the existing E06 vocal performance
            // and its measured clock. If the lyric proposal is unfinished, do
            // not label the instrumental result a finished song.
            val previous=w.optJSONObject("source")?.takeIf{it.has("musicalPlan")}
            // Revalidate the exact retained original work, identity and
            // noninvertible measurement before conditioning a new project
            // member. No external Artist or prior score/audio is reused.
            fun priorContext():JSONObject?{
                val source=previous?:return null
                val context=source.optJSONObject("originalMusicalIdentity")?:return null
                val prior=checkNotNull(load(c,source.getString("id")))
                require(prior.getString("phase")=="finished"&&prior.getString("project")==project&&prior.getString("profile")=="E05"&&
                    p.same(prior.getJSONObject("result"),source.getJSONObject("source"))&&p.same(prior.getJSONObject("soundPlan"),source.getJSONObject("musicalPlan")))
                val priorMix=source.getJSONObject("source").getJSONObject("mix")
                val registry=NexusRegistry(c);val exact=checkNotNull(registry.findLocation(priorMix.getLong("location"),priorMix.getString("sha")))
                require(registry.retainedOutput(exact)&&exact.length==priorMix.getLong("bytes"))
                val retained=prior.getJSONObject("originalMusicalIdentity")
                require(p.same(retained,context))
                val definition=retained.getJSONObject("definition");val observation=retained.getJSONObject("observation")
                NexusOriginalMusicDirection.validateObservation(observation)
                val plan=NexusOriginalEnsemble.Plan.read(prior.getJSONObject("soundPlan"))
                require(plan.artistSha==null&&p.same(checkNotNull(plan.musicalContext).getJSONObject("definition"),definition)&&
                    observation.getString("mixSha256")==exact.sha256&&observation.getString("planSha256")==p.digest(plan.wire()))
                return NexusOriginalMusicDirection.context(definition,observation)
            }
            val inherited=priorContext()
            val authored=w.optJSONObject("soundPlan")?.let{NexusOriginalEnsemble.Plan.read(it)}?:run{
                var authoredLiteral=idea
                var proposed=NexusOriginalMusicDirection.parse(authoredLiteral)
                if(proposed==null&&!w.has("explicitBrief")&&!w.has("derivedBrief")){
                    val receipt=w.optJSONObject("musicalArrangementReceipt")?:nativeIdea(c,binding(c,w,"ideation"),
                        NexusOriginalMusicDirection.REQUEST+"\nKeep the intended original concept and author its independently executable arrangement: "+idea,signal).also{
                        w.put("musicalArrangementReceipt",it);put(c,w)
                    }
                    if(receipt.getBoolean("complete")&&p.digest(receipt.getString("text"))==receipt.getString("literalSha256")){
                        authoredLiteral=receipt.getString("text")
                        proposed=NexusOriginalMusicDirection.parse(authoredLiteral)
                    }
                }
                val priorPlan=if(w.has("derivedBrief"))previous?.let{NexusOriginalEnsemble.Plan.read(it.getJSONObject("musicalPlan"))}else null
                if(proposed==null&&priorPlan==null&&!w.has("explicitBrief")){
                    // The native arrangement repair is an actual E07
                    // nativeWritingSection result, not a failed E05 renderer.
                    // A source-derived project without an acquired ideator
                    // cannot manufacture that failure witness.
                    val receipt=w.optJSONObject("musicalArrangementReceipt")
                    if(receipt!=null&&w.has("ideation")){
                        val actor=binding(c,w,"ideation")
                        require(actor.profile=="E07"&&receipt.getString("schema")=="asterion.writing-section/1"&&
                            receipt.getString("revision")==actor.revision&&receipt.getString("namespace")==actor.namespace&&
                            p.sha.matches(receipt.getString("operationDigest"))&&p.sha.matches(receipt.getString("capturedSha256"))&&
                            p.digest(receipt.getString("text"))==receipt.getString("literalSha256"))
                        failure(c,w,"native-musical-arrangement-unresolved",JSONObject().put("idea",p.digest(idea)).put("arrangement",receipt))
                    }else failure(c,w,"native-musical-arrangement-unavailable",JSONObject().put("idea",p.digest(idea)).put("arrangementRouteAvailable",false))
                    phase(c,w,"unfinished","Acquired native direction did not establish exact original arrangement controls; prior works preserved")
                    return
                }
                val context=inherited?:proposed?.takeIf{!w.has("explicitBrief")}?.let{
                    NexusOriginalMusicDirection.context(NexusOriginalMusicDirection.definition(project,w.getString("id"),idea,it,authoredLiteral))
                }
                // A source-derived independent piece may retain the prior
                // authored clock/roles as a starting point, but always has
                // a fresh native seed and no copied score or performance.
                val singer=if(originalLyrics!=null&&!w.has("explicitBrief")&&!w.has("derivedBrief")){
                    val source=w.optJSONObject("source")
                    if(source?.has("originalVoiceIdentity")==true){
                        val definition=source.getJSONObject("originalVoiceIdentity")
                        val exact=checkNotNull(load(c,source.getString("id")))
                        require(p.same(exactOriginalVoiceWork(c,exact,definition,signal),source.getJSONObject("source")))
                        val frozen=source.getJSONObject("originalSinger")
                        try{NexusOriginalArtistVoice.reopenSinger(c,project,frozen,signal);frozen}
                        catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();null}
                    }else readyProjectSinger(c,project,signal)
                }else null
                val form=if(!w.optBoolean("song")&&originalLyrics==null&&proposed!=null&&!w.has("explicitBrief")&&!w.has("derivedBrief")){
                    val selected=checkNotNull(proposed)
                    val producer=binding(c,w,"ideation")
                    val receipt=w.optJSONObject("musicalFormReceipt")?:nativeIdea(c,producer,
                        NexusOriginalInstrumentalForm.request(idea,selected.roles,selected.bars),signal).also{w.put("musicalFormReceipt",it);put(c,w)}
                    require(producer.profile=="E07"&&receipt.getString("schema")=="asterion.writing-section/1"&&
                        receipt.getString("revision")==producer.revision&&receipt.getString("namespace")==producer.namespace&&
                        !receipt.getBoolean("canonicalWrite")&&!receipt.getBoolean("qualityAccepted")&&
                        p.digest(receipt.getString("text"))==receipt.getString("literalSha256"))
                    val value=if(receipt.getBoolean("complete"))NexusOriginalInstrumentalForm.parse(receipt.getString("text"),selected.roles,selected.bars)else null
                    if(value==null)w.put("musicalFormUnavailable",true)
                    value?.wire()
                }else null
                NexusOriginalEnsemble.Plan(idea,proposed?.roles?:priorPlan?.roles?:listOf("melodic lead","harmonic development","rhythmic foundation"),
                    proposed?.bpm?:priorPlan?.bpm?:108,proposed?.beats?:priorPlan?.beats?:4,proposed?.bars?:priorPlan?.bars?:16,
                    w.getString("id"),null,lyrics=originalLyrics,musicalContext=context,authoredSinger=singer,instrumentalForm=form).also{
                    w.put("soundPlan",it.wire());put(c,w)
                }
            }
            authored.musicalContext?.let{context->
                // A resumed plan must still be the exact authored control
                // selection that reached native Sound, not a mutable guess.
                var literal=idea
                var controls=NexusOriginalMusicDirection.parse(literal)
                if(controls==null)w.optJSONObject("musicalArrangementReceipt")?.let{receipt->
                    require(receipt.getBoolean("complete")&&p.digest(receipt.getString("text"))==receipt.getString("literalSha256"))
                    literal=receipt.getString("text");controls=NexusOriginalMusicDirection.parse(literal)
                }
                if(controls!=null){
                    val selected=checkNotNull(controls)
                    require(authored.roles==selected.roles&&authored.bpm==selected.bpm&&authored.beats==selected.beats&&authored.bars==selected.bars)
                    if(inherited==null)require(p.same(context,NexusOriginalMusicDirection.context(
                        NexusOriginalMusicDirection.definition(project,w.getString("id"),idea,selected,literal))))
                }else {
                    require(w.has("derivedBrief")&&inherited!=null)
                    val before=NexusOriginalEnsemble.Plan.read(checkNotNull(previous).getJSONObject("musicalPlan"))
                    require(authored.roles==before.roles&&authored.bpm==before.bpm&&authored.beats==before.beats&&authored.bars==before.bars)
                }
            }
            if(inherited!=null)require(p.same(checkNotNull(authored.musicalContext),inherited))
            authored.instrumentalForm?.let{form->
                val receipt=w.getJSONObject("musicalFormReceipt");val producer=binding(c,w,"ideation")
                require(receipt.getString("schema")=="asterion.writing-section/1"&&receipt.getBoolean("complete")&&
                    receipt.getString("revision")==producer.revision&&receipt.getString("namespace")==producer.namespace&&
                    !receipt.getBoolean("canonicalWrite")&&!receipt.getBoolean("qualityAccepted")&&p.digest(receipt.getString("text"))==receipt.getString("literalSha256")&&
                    p.same(form,checkNotNull(NexusOriginalInstrumentalForm.parse(receipt.getString("text"),authored.roles,authored.bars)).wire()))
            }
            val native=try{NexusOriginalEnsemble.run(c,pin,project,authored,signal,verifyOriginalMaster=true){}}
            catch(e:NexusOriginalSongClock.UnresolvedDelivery){
                checkInitiative(c,w.getString("id"),signal)
                w.put("result",output(e.retained)).put("originalSingingDelivery",e.evidence)
                failure(c,w,"native-original-singing-delivery-unresolved",e.evidence)
                phase(c,w,"unfinished","Actual authored vocal note remains silent after same-score native correction; best private take retained")
                return
            }
            native.authoredSingerUse?.let{observed->
                require(authored.authoredSinger!=null&&observed.getString("knowledge")==authored.authoredSinger.getString("sha256"))
                if(observed.getBoolean("selected"))require(native.stems.single{it.profile=="E06"}.sha==observed.getString("candidate"))
                else require(native.stems.single{it.profile=="E06"}.sha==observed.getString("baseline"))
                w.put("originalSingerUse",observed);put(c,w)
            }
            native.originalMusicalObservation?.let{observation->
                // Only real retained independent compositions contribute;
                // this is a working authored identity, not a K05 voice or a
                // claim of independently learned artist recognition.
                NexusOriginalMusicDirection.validateObservation(observation)
                require(observation.getString("mixSha256")==native.mix.item.sha256&&observation.getString("planSha256")==p.digest(authored.wire()))
                w.put("originalMusicalIdentity",JSONObject().put("definition",checkNotNull(authored.musicalContext).getJSONObject("definition"))
                    .put("observation",observation))
            }
            native.mix.correction?.let{correction->
                w.put("actualMasterCorrection",correction)
                val final=if(correction.optBoolean("selected"))correction.optJSONObject("after")else correction.optJSONObject("before")
                if(final!=null&&final.optLong("clipped")>0)failure(c,w,"audio-master-boundary-unresolved",correction)
            }
            finish(c,w,JSONObject().put("stems",JSONArray(native.stems.map(::output))).put("mix",delivery(native.mix.item)),native.mix.item)
        }
    }
    private fun dispatch(c:Context,w:JSONObject,signal:CancellationSignal):Boolean{
        if(w.has("derivedBrief"))validateDerivedSource(c,w,signal)
        val profile=w.getString("profile");val project=w.getString("project");val id=w.getString("id")
        if(profile in setOf("E07","E05","E06")){
            phase(c,w,"native-worker","Persistent writing/audio production scheduled")
            schedule(c,id);return true
        }
        w.optJSONObject("characterDesign")?.let{design->
            require(w.getString("project")==design.getString("project"));validateDesignSource(c,design,signal)
        }
        val brief=authoredBrief(w)
        w.optJSONObject("specialistProposal")?.optJSONObject("continuity")?.let{source->
            if(profile in setOf("E01","E02")){
                val previous=checkNotNull(load(c,source.getString("priorWork")))
                require(project==source.getString("project")&&p.same(source,checkNotNull(specialistVisualSource(c,previous,signal))))
            }
        }
        if(profile in setOf("E01","E02")&&!w.has("explicitBrief")&&!w.has("derivedBrief")&&!w.has("specialistProposal")&&!w.optBoolean("themeAttempted")){
            try{NexusDirectWrittenCreator.fromAutonomousOriginal(c,"K03",w.getString("title"),chosen(w).getString("text"),project,id,signal)}
            catch(e:OperationCanceledException){throw e}
            catch(e:Exception){w.put("themeUnavailable",e.message.orEmpty().take(400))}
            w.put("themeAttempted",true);put(c,w)
        }
        if(w.has("projectCompositionSource")&&!w.has("compositionTheme")){
            val source=w.getJSONObject("projectCompositionSource")
            val refs=projectCompositionOriginals(c,source,signal)
            val pin=binding(c,w,"producer")
            val admission=NexusExactCompositionReference.admit(c,profile,pin,refs[1],null,refs[0].bytes,signal)
            val creator=NexusPrivateReviewSource.parse(c,Uri.parse(admission.getString("creator")))
            val roots=NexusProjectCompositionReference.roots(source)
            val row=NexusDirectReferenceCreator.run(c,"K03",w.getString("title")+" · verified spatial relations",brief,null,null,emptyList(),null,creator,project,signal,
                projectComposition=refs.map{it to checkNotNull(roots[it.sha])},autonomousComposition=source,recheck={
                    checkInitiative(c,id,signal);require(NexusControlAssetWork.general(c,"E09")==creator)
                    for(ref in refs)require(NexusRasterSurvey.originalStatus(c,ref.sha,ref.bytes,signal)==NexusRasterSurvey.OriginalStatus.EXACT)
                    require(NexusProjectCompositionReference.references(source).all{proof->
                        val prior=load(c,proof.getString("work"))
                        prior!=null&&prior.optString("phase")=="finished"&&prior.optJSONObject("result")?.optString("sha")==proof.getJSONObject("output").getString("sha")
                    })
                })
            val proof=NexusArtworkKnowledge.projectComposition(c,row,roots,signal)
            if(proof==null){
                phase(c,w,"unfinished","Actual held-out project spatial law could not be established; no composition result claimed")
                return true
            }
            w.put("compositionTheme",proof.put("uri",NexusPrivateReviewSource.uri(c,NexusKnowledgeFiles.binding(row)).toString()));put(c,w)
        }
        val composition=w.optJSONObject("compositionTheme")
        val knowledge=if(composition==null)exactKnowledge(c,w,signal)else {
            val pin=NexusPrivateReviewSource.parse(c,Uri.parse(composition.getString("uri")))
            val row=NexusKnowledgeFiles.metadata(c,pin)
            require(NexusKnowledgeFiles.requireStudySelection(c,row)==pin&&row.getString("manifestChunk")==composition.getJSONObject("theme").getString("manifestChunk"))
            val verified=NexusArtworkKnowledge.projectComposition(c,row,(w.optJSONObject("projectCompositionSource")?.let(NexusProjectCompositionReference::roots)?:NexusExactCompositionReference.roots(w.getJSONObject("requiredOriginal"))),signal)
            require(sameReference(verified,p.copy(composition).apply{remove("uri")}))
            exactKnowledge(c,w,signal).filterNot{it.optString("profile")=="K03"}+row
        }
        checkInitiative(c,id,signal)
        val selected=binding(c,w,"producer")
        val rig=w.optJSONObject("projectRigSource")?.let{source->
            val model=projectRigOriginal(c,w,signal)
            val inspected=NexusAnimationGeneralRig.inspectRetained(c,selected,model,signal)
            require(p.same(source.getJSONObject("rigInspection"),NexusProjectRigReference.observation(model.sha,selected.sha,selected.namespace,selected.revision,inspected)))
            model
        }
        val reference=if(w.has("requiredOriginal")){
            require(profile in setOf("E01","E02","E03","E04")&&referenceCurrent(c,w))
            val exact=retainedReference(c,w,signal)
            if(exact==null){phase(c,w,"await-reference","Exact required original needs recovery before native visual production");return true}
            require(p.same(exact.json(),w.getJSONObject("referenceOriginal")));listOf(exact)
        }else if(w.has("projectVisualSource")){
            val exact=projectVisualOriginal(c,w,signal)
            val previous=w.optJSONObject("referenceOriginal")
            require(previous==null||p.same(previous,exact.json()))
            if(previous==null){w.put("referenceOriginal",exact.json());put(c,w)}
            listOf(exact)
        }else emptyList()
        val authoredSource=w.optJSONObject("projectVisualSource")?.let{p.digest(it)}
        val existingJob=when(profile){
            "E03"->NexusGeometryJobs.read(c,id)
            "E04"->NexusAnimationStudioJobs.read(c,id)
            else->null
        }
        if(profile in setOf("E03","E04")&&existingJob==null&&producer(c,profile,signal)!=selected){
            failure(c,w,"native-producer-replaced-before-dispatch",JSONObject().put("selected",selected.sha).put("profile",profile))
            phase(c,w,"unfinished","Selected acquired native edition changed before dispatch; original objective preserved")
            return true
        }
        if(profile=="E04"&&authoredSource!=null&&existingJob==null&&!w.optBoolean("screenMotionConsidered")&&!w.has("projectDialogueSource")&&knowledge.all(NexusResponsiveMotion::accepts)){
            require(reference.size==1)
            val law=try{projectScreenMotion(c,w,reference.single(),signal)}catch(e:OperationCanceledException){throw e}
                catch(e:Exception){signal.throwIfCanceled();w.put("screenMotionUnavailable",e.message.orEmpty().take(400));null}
            law?.let{w.put("projectScreenMotion",it)}
            w.put("screenMotionConsidered",true);put(c,w)
        }
        val screen=w.optJSONObject("projectScreenMotion")
        val dialogue=w.optJSONObject("projectDialogueSource")
        dialogue?.let{require(rig==null&&screen==null){"The verified dialogue clock uses learned picture production; a separate exact direct rig/screen clock cannot be substituted."}}

        val donorProof=w.optJSONObject("projectRigDonor")
        val donor=donorProof?.let{projectRigDonorOriginal(c,w,signal,true)}
        val donorFps=donorProof?.getInt("fps")
        val donorSeconds=donorProof?.let{it.getInt("frames")/it.getInt("fps")}
        require(dialogue==null||donorProof==null)
        val screenRow=screen?.let{retainedScreenMotion(c,it,signal)}
        val rigCycle=w.optJSONObject("projectRigCycle")
        require(rigCycle==null||rig!=null&&dialogue==null&&donorProof==null&&screen==null)
        val rigCycleRow=rigCycle?.let{retainedRigCycle(c,w,signal)}
        val finiteClock=rigCycle?.let(::finiteRigClock)
        val job=when(profile){
            "E01","E02"->NexusArtworkJobs.forOriginal(c,project,profile,id)?.getString("id")
                ?:NexusArtworkJobs.enqueue(c,binding(c,w,"producer"),knowledge,1536,2048,id,project,NexusArtworkPlan(themeVersion=composition?.getString("version")),signal,
                    originalInitiative=id,originalBrief=brief,requiredArtworkHead=w.optJSONObject("specialistProposal")?.optJSONObject("composition")?.getString("head"),
                    originals=reference,referenceLayout=composition!=null&&reference.isNotEmpty())
            "E03"->NexusGeometryJobs.enqueue(c,project,knowledge,signal,instruction=brief,originals=reference,originalInitiative=id,originalProducer=selected,authoredReferenceSource=authoredSource)
            "E04"->NexusAnimationStudioJobs.enqueue(c,project,if(rig!=null)NexusAnimationStudioPlan.Mode.RIG else if(screen!=null)NexusAnimationStudioPlan.Mode.REFERENCE else NexusAnimationStudioPlan.Mode.PLANNED,brief,
                    rigCycleRow?.let{motion->if(finiteClock!=null)listOf(motion)else (knowledge.filter{it.optString("profile")!="K06"}+motion).distinctBy{it.getString("namespace")}}?:screenRow?.let{listOf(it)}?:knowledge,reference,
                    dialogue?.let{NexusOriginalAnimationDialogue.seconds(it,24)}?:donorSeconds?:finiteClock?.first?:8,donorFps?:finiteClock?.second?:24,false,NexusAnimationStudioPlan.Format.VIDEO,
                    dialogue?.let{listOf(E04Sound.read(it.getJSONObject("sound")))}?:emptyList(),signal,
                    rigModel=rig,motionSource=donor,motionClip=donorProof?.getInt("ordinal"),originalInitiative=id,originalProducer=selected,authoredReferenceSource=authoredSource,
                    authoredRigSource=w.optJSONObject("projectRigSource")?.let(p::digest),authoredScreenSource=screen,authoredDialogueClock=dialogue,authoredRigDonor=donorProof,
                    authoredFiniteRigMotion=rigCycle?.takeIf{finiteClock!=null})
            else->error("Unknown original profile")
        }
        // Reattach a previously admitted exact job after interruption; never
        // rebind to a different producer edition.
        val admitted=checkNotNull(when(profile){"E01","E02"->NexusArtworkJobs.read(c,job);"E03"->NexusGeometryJobs.read(c,job);"E04"->NexusAnimationStudioJobs.read(c,job);else->null})
        val request=admitted.getJSONObject("request")
        require(request.getString("originalInitiative")==id&&request.getString("project")==project)
        require(request.getString("producer")==w.getString("producer")){"The admitted original job producer differs from the frozen initiative edition"}
        w.optJSONObject("specialistProposal")?.let{proposal->
            val admitted=when(profile){"E01","E02","E04"->request.getString("originalBrief");"E03"->request.getString("instruction");else->error("Unsupported visual specialist")}
            require(admitted==authoredBrief(w))
            proposal.optJSONObject("composition")?.let{require(request.getString("head")==it.getString("head"))}
            val actual=request.getJSONArray("knowledge")
            val sources=proposal.getJSONArray("sources")
            for(i in 0 until sources.length()){
                val exact=sources.getJSONObject(i)
                require((0 until actual.length()).any{n->actual.getJSONObject(n).let{it.getString("uri")==exact.getString("uri")&&it.getString("manifest")==exact.getString("manifestChunk")}})
            }
        }
        if(reference.isNotEmpty()&&(profile !in setOf("E01","E02")||composition==null||request.has("ownerReferences")))
            requireReferenceJob(c,profile,selected,admitted,reference.single()) // historical exact K03 jobs retain their original admission
        if(authoredSource!=null&&profile in setOf("E03","E04"))require(request.getString("authoredReferenceSource")==authoredSource)
        w.optJSONObject("projectRigSource")?.let{requireRigJob(c,admitted,it)}
        screen?.let{require(p.same(request.getJSONObject("authoredScreenSource"),it))}
        dialogue?.let{require(p.same(request.getJSONObject("authoredDialogueClock"),it))}
        donorProof?.let{require(p.same(request.getJSONObject("authoredRigDonor"),it))}
        rigCycle?.let{requireRigCycleJob(request,it)}
        if(composition!=null){
            require(request.getJSONObject("plan").getString("themeVersion")==composition.getString("version"))
            val refs=request.getJSONArray("knowledge")
            require((0 until refs.length()).map(refs::getJSONObject).any{it.getString("uri")==composition.getString("uri")&&
                it.getString("manifest")==composition.getJSONObject("theme").getString("manifestChunk")})
        }
        w.put("job",job);phase(c,w,"await-output","Ordinary resumable native job dispatched");return true
    }
    private fun requireReferenceJob(c:Context,profile:String,selected:NexusPrivateReviewSource.Binding,job:JSONObject,source:E04Original){
        val request=job.getJSONObject("request")
        if(profile in setOf("E01","E02")){
            val refs=request.getJSONArray("ownerReferences")
            require(refs.length()==1&&p.same(refs.getJSONObject(0),source.json()))
        }else if(profile=="E03"){
            val refs=request.getJSONArray("originalReferences")
            require(refs.length()==1&&p.same(refs.getJSONObject(0),source.json()))
        }else{
            require(profile=="E04")
            val take=NexusAnimationTakes.read(NexusAnimationTakes.base(c,selected),checkNotNull(NexusAnimationStudioJobs.takeKey(job)))
            require(take.shots.flatMap{it.originalKeys}.map{it.original}.distinct()==listOf(source))
        }
    }
    private fun animationReferenceConsumed(w:JSONObject,sequence:NexusAnimationResult):Boolean{
        val authored=w.optJSONObject("projectVisualSource")
        val exact=w.optJSONObject("requiredOriginal")?:authored?.getJSONObject("output")?:return true
        val source=E04Original.read(w.getJSONObject("referenceOriginal"))
        if(source.sha!=exact.getString(if(authored==null)"sha256" else "sha")||source.bytes!=exact.getLong("bytes"))return false
        w.optJSONObject("projectScreenMotion")?.let{proof->
            return sequence.take.studioAuthoredMotion&&sequence.take.shots.flatMap{it.originalKeys}.map{it.original}.distinct()==listOf(source)&&
                p.same(proof.getJSONObject("original"),source.json())&&
                NexusProjectScreenMotion.consumed(proof,p.digest(checkNotNull(authored)),sequence.record)
        }
        return NexusExactAnimationReference.consumed(source,sequence.take,sequence.record)
    }

    private fun geometryReferenceConsumed(c:Context,w:JSONObject,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):Boolean{
        val authored=w.optJSONObject("projectVisualSource")
        val exact=w.optJSONObject("requiredOriginal")?:authored?.getJSONObject("output")?:return true
        val source=w.optJSONObject("referenceOriginal")?:return false
        val (retained,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,saved));require(retained==saved)
        NexusIntegratedResults.verify(file,saved,signal)
        val raw=File(file.parentFile,"receipt.json")
        require(raw.isFile&&NexusJournalWire.admitLocal(raw.length()))
        val receiptSha=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw.readBytes()))
        val native=NexusIntegratedResults.evolutionReceipt(c,saved.id,receiptSha,signal).getJSONObject("nativeResult")
        val studio=native.getJSONObject("geometryStudio")
        val use=studio.optJSONObject(if(authored==null)"ownerReferenceUse" else "projectReferenceUse")?:return false
        val refs=studio.optJSONArray(if(authored==null)"ownerOriginalReferences" else "projectOriginalReferences")?:return false
        val actual=studio.optJSONArray("canonicalAppearanceReferences")?:return false
        if(authored!=null){
            val digest=p.digest(authored)
            if(use.optString("authoredReferenceSource")!=digest||use.opt("ownerSelected")!=false)return false
            val proof=studio.optJSONObject("projectNativeReferenceProof")?:return false
            val handles=native.getJSONArray("objects")
            if(proof.optString("namespace")!=saved.namespace||proof.optString("revision")!=saved.revision||
                proof.optString("inputDigest")!=studio.optString("inputDigest")||
                (0 until handles.length()).map(handles::getJSONObject).none{it.optString("object")==proof.optString("object")&&it.optString("type")=="owned:E03-construction"}||
                !NexusProjectVisualReference.nativeGeometryMatches(proof.getJSONObject("observed"),actual,digest))return false
        }
        val used=(0 until actual.length()).map(actual::getJSONObject).any{row->
            row.optString("sourceRole")== (if(authored==null)"owner-selected-original" else NexusProjectVisualReference.ROLE)&&row.optString("sourceResourceSha256")==exact.getString(if(authored==null)"sha256" else "sha")&&row.optLong("sourceBytes")==exact.getLong("bytes")&&
                (authored==null||row.optString("authoredReferenceSource")==p.digest(authored))
        }
        return use.optInt("selected")==1&&use.optInt("supplied")==1&&refs.length()==1&&p.same(refs.getJSONObject(0),source)&&used
    }
    private fun observe(c:Context,w:JSONObject,signal:CancellationSignal,worker:Boolean=false):Boolean{
        val id=w.getString("job");val profile=w.getString("profile")
        if(w.has("projectVisualSource")||w.has("projectRigSource")||w.has("projectCompositionSource"))validateDerivedSource(c,w,signal)
        val job=checkNotNull(when(profile){"E01","E02"->NexusArtworkJobs.read(c,id);"E03"->NexusGeometryJobs.read(c,id);"E04"->NexusAnimationStudioJobs.read(c,id);else->null})
        require(job.getJSONObject("request").optString("project")==w.getString("project")&&
            job.getJSONObject("request").optString("originalInitiative")==w.getString("id")&&
            job.getJSONObject("request").getString("producer")==w.getString("producer"))
        w.optJSONObject("projectVisualSource")?.let{proof->
            val source=E04Original.read(w.getJSONObject("referenceOriginal"));val original=proof.getJSONObject("output")
            require(source.sha==original.getString("sha")&&source.bytes==original.getLong("bytes"))
            if(profile in setOf("E03","E04"))require(job.getJSONObject("request").getString("authoredReferenceSource")==p.digest(proof))
            requireReferenceJob(c,profile,binding(c,w,"producer"),job,source)
        }
        w.optJSONObject("projectRigSource")?.let{requireRigJob(c,job,it)}
        if(job.getString("state")!="complete"){
            if(profile=="E04"&&w.has("projectRigDonor")&&job.getString("state")=="blocked"){
                val donor=w.getJSONObject("projectRigDonor")
                when(NexusRasterSurvey.originalStatus(c,donor.getString("clipSha256"),donor.getLong("clipBytes"),signal)){
                    NexusRasterSurvey.OriginalStatus.ABSENT,NexusRasterSurvey.OriginalStatus.DAMAGED->{
                        projectRigDonorOriginal(c,w,signal,true)
                        NexusAnimationStudioJobs.resume(c,id)
                        delay(c,w,"Exact prior authored motion recovered; resuming the same transfer",1);return true
                    }
                    NexusRasterSurvey.OriginalStatus.UNCERTAIN->{delay(c,w,"Prior authored motion custody unavailable",15);return false}
                    NexusRasterSurvey.OriginalStatus.EXACT->Unit
                }
                failure(c,w,"native-ordinary-job-blocked",JSONObject().put("job",id).put("generation",job.optLong("generation")).put("request",p.digest(job.getJSONObject("request"))))
                w.put("rigDonorFailed",true)
                phase(c,w,"unfinished","Native cross-body transfer unavailable; retained originals preserved and independent movement can proceed")
                return true
            }
            if(profile in setOf("E03","E04")&&w.has("projectVisualSource")&&job.getString("state")=="blocked"){
                val reference=E04Original.read(w.getJSONObject("referenceOriginal"))
                val state=NexusRasterSurvey.originalStatus(c,reference.sha,reference.bytes,signal)
                if(state==NexusRasterSurvey.OriginalStatus.ABSENT||state==NexusRasterSurvey.OriginalStatus.DAMAGED){
                    require(projectVisualOriginal(c,w,signal)==reference)
                    if(profile=="E03")NexusGeometryJobs.resume(c,id)else NexusAnimationStudioJobs.resume(c,id)
                    delay(c,w,"Exact retained authored source recovered; resuming the same native job",1);return true
                }
            }
            if(profile in setOf("E03","E04")&&w.has("requiredOriginal")&&job.getString("state")=="blocked"&&retainedReference(c,w,signal)==null){
                phase(c,w,"await-reference","Exact required native original unavailable; reopening source before resume");return true
            }
            if(profile in setOf("E01","E02")&&job.getString("state")=="blocked"&&job.has("technicalFailure")){
                // A failed continuous creation is not authorization to create
                // another competing artwork for the same request. Preserve
                // exact partial work and its measured deficiency for the
                // independent specialist-improvement mechanism.
                val evidence=job.getJSONObject("technicalFailure")
                w.put("unresolvedArtworkDefect",evidence)
                failure(c,w,"artwork-native-construction-defect",evidence)
                phase(c,w,"unfinished","Actual construction defect remains; the single creation and exact learning evidence are retained")
                return true
            }
            if(profile=="E03"&&job.getString("state")=="blocked"&&w.has("geometryRepairOf")){
                val previous=checkNotNull(NexusGeometryJobs.read(c,w.getString("geometryRepairOf")))
                val retained=checkNotNull(NexusGeometryJobs.result(c,previous,signal,false))
                if(!geometryReferenceConsumed(c,w,retained,signal)){
                    phase(c,w,"unfinished","Required original was not actually consumed by retained Geometry result");return true
                }
                failure(c,w,"geometry-native-correction-blocked",JSONObject().put("job",id).put("predecessor",retained.sha))
                checkInitiative(c,w.getString("id"),signal)
                finish(c,w,output(retained).put("job",w.getString("geometryRepairOf")),NexusGeometryLibrary.publish(c,retained,signal))
                return true
            }
            if(job.getString("state")=="blocked")failure(c,w,"native-ordinary-job-blocked",
                JSONObject().put("job",id).put("generation",job.optLong("generation")).put("request",p.digest(job.getJSONObject("request"))))
            delay(c,w,job.optString("message","Native production waiting"),if(job.getString("state") in setOf("blocked","paused"))30 else 1);return false
        }
        if(profile in setOf("E03","E04")&&!worker){
            phase(c,w,"native-worker","Exact original result retained; independent correction and publication scheduled")
            schedule(c,w.getString("id"));return true
        }
        val actual=checkNotNull(when(profile){"E01","E02"->NexusArtworkJobs.result(c,job);"E03"->NexusGeometryJobs.result(c,job,signal,false)
            "E04"->NexusAnimationStudioJobs.result(c,job,signal)?.selection?.saved;else->null})
        val (saved,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,actual));require(saved==actual)
        NexusIntegratedResults.verify(file,saved,signal)
        if(profile=="E03"&&!geometryReferenceConsumed(c,w,saved,signal)){
            failure(c,w,"geometry-required-original-not-consumed",JSONObject().put("job",id).put("output",saved.sha))
            phase(c,w,"unfinished","Native Geometry did not prove actual required original consumption; unqualified output retained privately")
            return true
        }
        var finalOutput=saved
        val item=when(profile){
            "E01","E02"->{
                job.getJSONObject("request").optJSONArray("ownerReferences")?.let{refs->
                    val sources=(0 until refs.length()).map{E04Original.read(refs.getJSONObject(it))}
                    val review=NexusArtworkLibrary.review(c,saved,signal).native
                    val use=review.optJSONObject("artworkOwnerReferenceUse")
                    if(sources.isEmpty()||use==null||use.optString("sourceRoster")!=NexusArtworkOwnerReferences.manifest(sources)||
                        use.optInt("sourceCount")!=sources.size||use.optLong("actualNativeWindows")<=0L){
                        failure(c,w,"artwork-required-original-not-consumed",JSONObject().put("job",id).put("output",saved.sha))
                        phase(c,w,"unfinished","Selected original source conditioning was not independently retained; private output preserved")
                        return true
                    }
                }
                w.optJSONObject("compositionTheme")?.let{proof->
                    if(!NexusExactCompositionReference.consumed(c,saved,proof,signal)){
                        failure(c,w,"artwork-required-composition-not-consumed",JSONObject().put("job",id).put("output",saved.sha))
                        phase(c,w,"unfinished","Artwork did not prove actual selected source-composition registration; unqualified output retained privately")
                        return true
                    }
                }
                w.optJSONObject("characterDesign")?.takeIf{it.optString("designRole")=="source-conditioned-variant"}?.let{design->
                    // It is not a new view if the producer returned the
                    // exact earlier original. Do not publish duplicate
                    // bytes or advertise that the Character was preserved.
                    val primary=design.getString("primaryOriginalSha")
                    val duplicate=if(saved.sha==primary)true else read(c){db->
                        rows(db,"project=? AND phase='finished' AND id IN (SELECT work FROM design_offers)",arrayOf(w.getString("project"))).any{previous->
                            previous.getString("id")!=w.getString("id")&&previous.optJSONObject("characterDesign")?.optString("identityKey")==design.getString("identityKey")&&
                                previous.optJSONObject("result")?.optString("sha")==saved.sha
                        }}
                    val native=if(duplicate)null else NexusArtworkLibrary.review(c,saved,signal).native.also{actual->
                        require(actual.getString("originalInitiative")==w.getString("id")&&actual.getString("encodedSha256")==saved.sha&&
                            actual.getString("executable")==saved.producer)
                    }
                    val conditioned=if(native==null)null else observedCharacterCondition(c,design,job.getJSONObject("request"),native,signal)
                    if(conditioned==null){
                        w.put("result",output(saved).put("job",id))
                        failure(c,w,if(duplicate)"original-character-variant-repeated-bytes"else "original-character-required-appearance-not-consumed",
                            JSONObject().put("output",saved.sha).put("primary",primary).put("knowledge",design.getJSONObject("workingKnowledge")))
                        phase(c,w,"unfinished",if(duplicate)"Native Character result repeated an earlier exact image; not a new view"
                            else "Actual selected Character conditioning was not demonstrated; private candidate retained")
                        return true
                    }
                    w.put("characterProductionCondition",conditioned);put(c,w)
                }
                NexusArtworkLibrary.publish(c,saved,signal).item
            }
            "E03"->{
                val q=job.getJSONObject("request")
                val observed=try{NexusOriginalGeometryCorrection.observation(c,saved,signal)}catch(e:OperationCanceledException){throw e}
                    catch(e:Exception){w.put("geometryObservationUnavailable",e.message.orEmpty().take(400));null}
                if(w.has("geometryRepairOf")){
                    val priorJob=checkNotNull(NexusGeometryJobs.read(c,w.getString("geometryRepairOf")))
                    val previous=checkNotNull(NexusGeometryJobs.result(c,priorJob,signal,false))
                    val earlier=w.getJSONObject("geometryStudy")
                    val refit=w.optJSONObject("geometryReferenceRefit")
                    val comparison=observed?.let{
                        if(refit!=null){
                            val priorPlan=NexusGeometryReferenceRepair.plan(NexusOriginalGeometryCorrection.retainedStudio(c,previous,signal))
                            require(priorPlan!=null&&p.same(priorPlan,refit)&&p.same(q.getJSONObject("referenceRefit"),refit))
                            val alternative=try{NexusOriginalGeometryCorrection.retainedStudio(c,saved,signal)}
                            catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();null}
                            if(alternative==null){
                                failure(c,w,"geometry-native-reference-witness-unavailable",JSONObject().put("output",saved.sha).put("plan",p.digest(refit)))
                                null
                            }else NexusOriginalGeometryCorrection.compareReference(earlier,it,refit,alternative,q.getString("seed"))
                        }else NexusOriginalGeometryCorrection.compare(earlier,it,w.getJSONObject("geometryDefect"),q.getString("seed"))
                    }
                    if(comparison!=null){
                        w.put("geometryCorrectionComparison",comparison)
                        if(!comparison.optBoolean("selected"))failure(c,w,if(refit!=null)"geometry-native-reference-defect-unresolved" else "geometry-native-local-defect-unresolved",comparison)
                    }
                    finalOutput=if(comparison?.optBoolean("selected")==true)saved else previous
                    if(!geometryReferenceConsumed(c,w,finalOutput,signal)){
                        phase(c,w,"unfinished","Retained Geometry alternative lacks required original consumption proof");return true
                    }
                }else if(observed!=null){
                    val defect=NexusGeometryLabDiagnosis.select(observed)
                    val refit=if(defect==null&&!w.has("explicitBrief")&&!w.has("requiredOriginal")&&!w.has("projectVisualSource")&&!q.has("originalReferences")){
                        try{NexusGeometryReferenceRepair.plan(NexusOriginalGeometryCorrection.retainedStudio(c,saved,signal))}
                        catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();null}
                    }else null
                    w.put("geometryStudy",observed);put(c,w)
                    if(defect!=null||refit!=null){
                        val refs=q.getJSONArray("knowledge")
                        val exact=(0 until refs.length()).map{i->
                            val ref=refs.getJSONObject(i);val pin=NexusPrivateReviewSource.parse(c,Uri.parse(ref.getString("uri")))
                            val row=NexusKnowledgeFiles.metadata(c,pin)
                            require(row.getString("manifestChunk")==ref.getString("manifest")&&NexusKnowledgeFiles.binding(row)==pin)
                            NexusKnowledgeFiles.requireStudySelection(c,row);row
                        }
                        val corrected=if(defect!=null)NexusOriginalGeometryCorrection.correction(q.getString("instruction"),defect) else q.getString("instruction")
                        val candidate=try{NexusGeometryJobs.enqueue(c,w.getString("project"),exact,signal,instruction=corrected,
                            originals=q.optJSONArray("originalReferences")?.let{refs->List(refs.length()){E04Original.read(refs.getJSONObject(it))}}?:emptyList(),
                            originalInitiative=w.getString("id"),originalRepairOf=id,originalProducer=binding(c,w,"producer"),
                            authoredReferenceSource=w.optJSONObject("projectVisualSource")?.let{p.digest(it)},referenceRefit=refit)}
                        catch(e:OperationCanceledException){throw e}
                        catch(e:Exception){w.put("geometryCorrectionUnavailable",e.message.orEmpty().take(400));null}
                        if(candidate!=null){
                            w.put("geometryRepairOf",id).put("job",candidate)
                            if(refit!=null)w.put("geometryReferenceRefit",refit) else w.put("geometryDefect",checkNotNull(defect))
                            phase(c,w,"await-output",if(refit!=null)"Measured camera-view insufficiency; exact already-owned signed view alternative dispatched" else "Measured local geometry defect; matched native correction dispatched")
                            return true
                        }
                    }
                }
                checkInitiative(c,w.getString("id"),signal)
                NexusGeometryLibrary.publish(c,finalOutput,signal)
            }
            "E04"->{
                val target=checkNotNull(NexusAnimationStudioJobs.result(c,job,signal))
                val sequence=NexusIntegratedResults.sequence(c,target.pin,target.plan)
                require(sequence.saved==saved)
                val rig=w.optJSONObject("projectRigSource")
                if(rig!=null&&!NexusProjectRigReference.rendered(rig,sequence.record,sequence.take.json())){
                    failure(c,w,"animation-required-rig-not-consumed",JSONObject().put("job",id).put("output",saved.sha).put("source",rig.getJSONObject("output").getString("sha")))
                    phase(c,w,"unfinished","Actual source-bound native rig rendering not established; exact earlier model preserved")
                    return true
                }
                val donor=w.optJSONObject("projectRigDonor")
                if(donor!=null&&!NexusProjectRigDonor.rendered(donor,checkNotNull(rig),sequence.record,sequence.take.json())){
                    w.put("rigDonorFailed",true)
                    phase(c,w,"unfinished","Actual full native cross-body motion transfer not established; source and target originals retained")
                    return true
                }
                val cycle=w.optJSONObject("projectRigCycle")
                if(cycle!=null&&!rigCycleRendered(cycle,sequence)){
                    phase(c,w,"unfinished","Actual selected signed measured rig cycle application not established; source and result retained");return true
                }
                if(!animationReferenceConsumed(w,sequence)){
                    failure(c,w,"animation-required-original-not-consumed",JSONObject().put("job",id).put("output",saved.sha))
                    phase(c,w,"unfinished","Native Animation did not prove actual required original consumption; unqualified output retained privately")
                    return true
                }
                val history=w.optJSONArray("animationCorrections")?:JSONArray()
                val selected=if(w.has("explicitBrief")||w.has("projectScreenMotion")||donor!=null||cycle!=null)sequence else NexusOriginalAnimationCorrection.correct(c,target.pin,sequence,
                    job.getJSONObject("request"),w.getString("id"),history,signal){
                    w.put("animationCorrections",history);put(c,w)
                }
                if(rig!=null&&!NexusProjectRigReference.rendered(rig,selected.record,selected.take.json())){
                    phase(c,w,"unfinished","Selected animation alternative lacks actual retained rig consumption proof");return true
                }
                if(!animationReferenceConsumed(w,selected)){
                    phase(c,w,"unfinished","Selected animation alternative lacks actual retained source consumption proof");return true
                }
                finalOutput=selected.saved
                w.put("animationCoverageGaps",selected.record.getLong("coverageGaps"));put(c,w)
                if(history.length()>0&&selected.record.getLong("coverageGaps")>0)failure(c,w,"animation-projection-gap-unresolved",
                    JSONObject().put("source",selected.saved.sha).put("coverageGaps",selected.record.getLong("coverageGaps")).put("corrections",history))
                val dialogue=w.optJSONObject("projectDialogueSource")
                val dialogueUse=if(dialogue==null)null else try{
                    require(p.same(job.getJSONObject("request").getJSONObject("authoredDialogueClock"),dialogue))
                    NexusOriginalAnimationDialogue.consume(c,target.pin,dialogue,sequence.take,selected,signal).also{
                        w.put("originalDialogueUse",it);put(c,w)
                    }
                }catch(e:OperationCanceledException){throw e}catch(e:Exception){
                    if(NexusResidentBudget.retryablePressure(e))throw e
                    signal.throwIfCanceled()
                    failure(c,w,"animation-required-dialogue-not-consumed",JSONObject().put("job",id).put("output",selected.saved.sha).put("source",dialogue.getJSONObject("sound").getString("sha256")))
                    phase(c,w,"unfinished","Exact original dialogue clock and delivered audible movie PCM not established; source and unqualified output preserved")
                    return true
                }
                checkInitiative(c,w.getString("id"),signal)
                NexusAnimationLibrary.publish(c,target.pin,selected,NexusAnimationStudioPlan.Format.valueOf(job.getJSONObject("request").getString("format")),signal).also{
                    if(dialogueUse!=null)require(it.sha256==dialogueUse.getString("movie")&&it.mime=="video/quicktime")
                }
            }
            else->null
        }
        checkInitiative(c,w.getString("id"),signal)
        job.optJSONObject("technicalRepair")?.let{w.put("artworkRepairObservation",it)}
        finish(c,w,output(finalOutput).put("job",if(profile=="E03"&&finalOutput.id!=saved.id)w.getString("geometryRepairOf")else id),item);return true
    }
    /** Bound every independently scheduled original to the existing app
     * power epoch. Turning Nexus off cancels the exact worker; returning ON
     * lets the persistent ordinary job resume rather than inventing a new one. */
    internal fun powerWatch(c:Context,signal:CancellationSignal,initiative:String?=null):Closeable {
        val ticket=AppPower.ticket(c)
        val control=initiative?.let{load(c,it)?.optLong("controlRevision")}
        fun permitted():Boolean=runCatching{
            if(!AppPower.current(c,ticket))return@runCatching false
            if(initiative==null)return@runCatching true
            val row=load(c,initiative)?:return@runCatching false
            row.optLong("controlRevision")==control&&row.optString("phase") !in setOf("paused","withdrawn")&&objectiveCurrent(c,row)&&
                (row.has("explicitBrief")||NexusInitiativePower.intensiveReady(c))
        }.getOrDefault(false)
        if(!permitted())signal.cancel()
        val thread=Thread{
            try{while(!Thread.currentThread().isInterrupted&&!signal.isCanceled){
                if(!permitted()){signal.cancel();break};Thread.sleep(1000)
            }}catch(_:InterruptedException){}
        }.apply{isDaemon=true;start()}
        return Closeable{thread.interrupt()}
    }
    private fun schedule(c:Context,id:String){
        val owner=load(c,id)?.has("explicitBrief")?:return
        val task=OneTimeWorkRequestBuilder<NexusOriginalProductionWorker>().setInputData(workDataOf("id" to id))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
                .setRequiresCharging(!owner).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-original-"+id,ExistingWorkPolicy.KEEP,task)
    }
    internal fun execute(c:Context,id:String,signal:CancellationSignal):Boolean{
        val work=load(c,id)?:return false
        if(work.getString("phase")!="native-worker")return false
        checkInitiative(c,id,signal)
        NexusPhoneBudget.ready(c,signal)
        val selected=binding(c,work,"producer")
        // An independently admitted newer edition does not invalidate the
        // exact previously retained production checkpoint. Continue its own
        // authorized producer, or defer if that exact edition is unavailable.
        NexusIntegratedExecutables.retained(c,selected)
        try{
            powerWatch(c,signal,id).use{
                NexusBackgroundLearningDemand.observe(c,signal).use{
                    signal.throwIfCanceled()
                    if(work.has("derivedBrief"))validateDerivedSource(c,work,signal)
                    when(work.getString("profile")){
                        "E07"->writeBook(c,work,signal)
                        "E05","E06"->sound(c,work,signal)
                        "E03","E04"->observe(c,work,signal,worker=true)
                        else->error("Incorrect native worker scope")
                    }
                }
            }
            return true
        }catch(e:Exception){
            if(!signal.isCanceled){
                val current=load(c,id)
                if(current!=null&&current.optString("phase")=="native-worker"){
                    current.put("failures",current.optInt("failures")+1).put("note",e.message.orEmpty().take(500));put(c,current)
                    failure(c,current,"native-worker-failure",JSONObject().put("phase",current.getString("phase"))
                        .put("type",e.javaClass.simpleName).put("producer",current.getString("producer")))
                }
            }
            throw e
        }
    }
    private fun priorNovel(c:Context,row:JSONObject,signal:CancellationSignal):NexusWritingEditorial.Draft{
        require(row.getString("profile")=="E07"&&row.getString("phase")=="finished"&&
            row.optJSONObject("writingRequest")?.optString("kind")==NexusWritingCreative.Kind.NOVEL.wire)
        val exact=row.getJSONObject("result")
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content").appendPath("E07")
            .appendPath(exact.getString("id")).appendPath(exact.getString("file")).build()
        val (saved,_)=NexusIntegratedResults.resolve(c,uri)
        require(saved.sha==exact.getString("sha")&&saved.project==row.getString("project"))
        return NexusWritingEditorial.open(c,saved,signal)
    }
    /** Build the working series context from the exact selected prior
     * volumes, never from other universes or an imagined accepted canon.
     * The ledger records every parent and selected verified source claim;
     * only the bounded projection fits in the acquired Writing request. */
    private fun seriesContext(c:Context,latest:JSONObject,signal:CancellationSignal):JSONObject{
        val project=latest.getString("project");var row=latest
        val chain=mutableListOf<JSONObject>();val seen=hashSetOf<String>()
        while(true){
            signal.throwIfCanceled()
            require(seen.add(row.getString("id"))&&row.getString("project")==project)
            val draft=priorNovel(c,row,signal)
            chain.add(JSONObject().put("work",row.getString("id")).put("exact",p.copy(row.getJSONObject("result")))
                .put("sections",draft.sections.size))
            val parent=row.optJSONObject("source")?:break
            val prior=checkNotNull(load(c,parent.getString("id")))
            require(prior.getString("project")==project&&p.same(parent.getJSONObject("source"),prior.getJSONObject("result")))
            row=prior
        }
        chain.reverse()
        val budget=NexusIntegratedExecutables.writingWindow(c).first/5
        val witnesses=JSONArray();val projection=StringBuilder()
        // Prefer most recent observed state, then opening/middle events in
        // earlier volumes where budget permits; present retained facts in
        // actual volume/section order so changes are not merged as simultaneity.
        val entries=mutableListOf<Triple<Int,JSONObject,String>>()
        val perVolume=chain.map{volume->
            NexusOriginalStoryState.volumeClaims(c,project,volume.getJSONObject("exact").getString("sha"),maxOf(2,budget/90)).asReversed()
        }
        // Round-robin recent to old volumes: no single long volume gets
        // every available witness solely because it has more assertions.
        val rounds=perVolume.maxOfOrNull{it.size}?:0
        for(round in 0 until rounds)for(i in chain.indices.reversed()){
            signal.throwIfCanceled()
            val source=chain[i].getJSONObject("exact").getString("sha")
            val claim=perVolume[i].getOrNull(round)?:continue
            require(claim.getString("sourceSha256")==source&&claim.optBoolean("ownerAccepted")==false)
            val atom=claim.getJSONObject("claim").getJSONObject("atom")
            val line="Volume "+(i+1)+", section "+claim.getInt("section")+": "+p.canonical(atom)+"\n"
            if(p.utf8(projection.toString()+line).size>budget)continue
            projection.append(line);entries.add(Triple(i,claim,line))
        }
        val ordered=entries.sortedWith(compareBy<Triple<Int,JSONObject,String>>{it.first}.thenBy{it.second.getInt("section")})
        ordered.forEach{(volume,claim,_)->witnesses.put(JSONObject().put("volume",volume+1).put("claim",claim))}
        return JSONObject().put("schema","nexus.original-series-continuity/1").put("project",project)
            .put("volumes",JSONArray(chain)).put("selected",witnesses).put("projection",ordered.joinToString(""){it.third})
            .put("ownerAccepted",false)
    }
    private fun validateSeries(c:Context,w:JSONObject,signal:CancellationSignal):String?{
        val source=w.optJSONObject("source")?:return null
        val series=source.optJSONObject("series")?:return null
        require(series.getString("schema")=="nexus.original-series-continuity/1"&&!series.getBoolean("ownerAccepted")&&
            series.getString("project")==source.getString("project")&&p.digest(series)==source.getString("seriesSha"))
        val volumes=series.getJSONArray("volumes");require(volumes.length()>0)
        var previous:JSONObject?=null
        for(i in 0 until volumes.length()){
            val volume=volumes.getJSONObject(i);val row=checkNotNull(load(c,volume.getString("work")))
            require(row.getString("project")==series.getString("project")&&p.same(row.getJSONObject("result"),volume.getJSONObject("exact")))
            if(previous!=null){
                val parent=row.getJSONObject("source")
                require(parent.getString("id")==previous.getString("work")&&p.same(parent.getJSONObject("source"),previous.getJSONObject("exact")))
            }
            require(priorNovel(c,row,signal).sections.size==volume.getInt("sections"));previous=volume
        }
        require(previous?.getString("work")==source.getString("id")&&p.same(checkNotNull(previous).getJSONObject("exact"),source.getJSONObject("source")))
        return series.getString("projection")
    }
    /** A project singer is selected only from a real earlier finished
     * authored voice and its operative native K05. This is separate from
     * instrumental composition style, and shares no earlier recording/score. */
    private fun readyProjectSinger(c:Context,project:String,signal:CancellationSignal):JSONObject?{
        val prior=read(c){rows(it,"project=? AND profile='E06' AND phase='finished'",arrayOf(project),"updated DESC,id DESC")}
        for(work in prior){
            val definition=work.optJSONObject("originalVoiceIdentity")?:continue
            if(definition.has("character"))continue
            signal.throwIfCanceled()
            try{
                exactOriginalVoiceWork(c,work,definition,signal)
                val known=NexusOriginalArtistVoice.projectSelection(c,definition,signal)?:continue
                return NexusOriginalArtistVoice.singer(c,definition,known)
            }catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled()}
        }
        return null
    }
    private fun duetContinuation(c:Context,signal:CancellationSignal):JSONObject?{
        var after=0L;var afterId=""
        while(true){
            val page=read(c){db->rows(db,"profile='E06' AND phase='finished' AND (updated>? OR (updated=? AND id>?)) " +
                "AND NOT EXISTS(SELECT 1 FROM work active WHERE active.project=work.project AND active.phase NOT IN ('finished','unfinished','withdrawn'))",
                arrayOf(after.toString(),after.toString(),afterId),"updated,id","24")}
            if(page.isEmpty())return null
            for(prior in page){
                signal.throwIfCanceled();val scene=prior.optJSONObject("projectSceneDialogue")?:continue
                if(scene.getJSONArray("actors").length()!=2)continue
                val proof=prior.optJSONObject("originalSceneQualification")?:continue;val result=prior.getJSONObject("result")
                val keyA=p.digest("original-duet/"+result.getString("sha")+"/"+p.digest(scene))
                val keyB=p.digest("original-parallel-duet/"+result.getString("sha")+"/"+p.digest(scene))
                fun reserved(key:String)=read(c){db->db.rawQuery("SELECT 1 FROM visual_reference_uses WHERE source=? AND profile='E05'",arrayOf(key)).use{it.moveToFirst()}}
                val parallel=reserved(keyA);val key=if(parallel)keyB else keyA
                if(reserved(key))continue
                try{
                    val source=JSONObject().put("schema","nexus.original-duet-seed/1").put("project",prior.getString("project")).put("work",prior.getString("id"))
                        .put("scene",scene).put("result",result).put("qualification",p.digest(proof)).put("key",key).apply{if(parallel)put("parallel",true)}
                    duetSource(c,source,signal);NexusOriginalSceneDialogue.currentVoices(c,scene,signal)
                    return source
                }catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled()}
            }
            after=page.last().getLong("updated");afterId=page.last().getString("id")
        }
    }
    private fun originalSingerProject(c:Context,producer:NexusPrivateReviewSource.Binding,signal:CancellationSignal):JSONObject?{
        var after=0L;var afterId=""
        while(true){
            val page=read(c){rows(it,"profile='E06' AND phase='finished' AND (updated>? OR (updated=? AND id>?))",
                arrayOf(after.toString(),after.toString(),afterId),"updated,id","24")}
            if(page.isEmpty())return null
            for(work in page){
                signal.throwIfCanceled()
                val definition=work.optJSONObject("originalVoiceIdentity")?:continue
            if(definition.has("character"))continue
                val project=work.getString("project")
                val history=read(c){rows(it,"project=? AND profile='E05'",arrayOf(project))}
                if(history.any{it.getString("phase")=="finished"||it.getString("phase") !in terminal})continue
                try{
                    val known=NexusOriginalArtistVoice.projectSelection(c,definition,signal)?:continue
                    val uri=NexusPrivateReviewSource.uri(c,producer).toString()
                    if(history.any{it.optString("producer")==uri&&it.optJSONObject("source")?.optJSONObject("originalSinger")?.optString("sha256")==known.getString("sha256")})continue
                    val exact=exactOriginalVoiceWork(c,work,definition,signal)
                    val literal=authoredBrief(work)
                    return JSONObject().put("id",work.getString("id")).put("project",project).put("source",exact)
                        .put("excerpt",literal).put("excerptSha",p.digest(literal)).put("originalVoiceIdentity",definition)
                        .put("originalSinger",NexusOriginalArtistVoice.singer(c,definition,known))
                }catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled()}
            }
            after=page.last().getLong("updated");afterId=page.last().getString("id")
        }
    }
    private fun sceneFailed(db:SQLiteDatabase,prior:JSONObject):Boolean{
        if(prior.optString("phase")!="unfinished"||prior.has("originalSceneQualification"))return false
        return rowsForSceneFailure(db,prior.getString("id"))
    }
    private fun rowsForSceneFailure(db:SQLiteDatabase,id:String):Boolean=
        db.rawQuery("SELECT body FROM failure_events WHERE work=?",arrayOf(id)).use{r->
            while(r.moveToNext())if(JSONObject(r.getString(0)).optString("failureCode")=="native-original-scene-dialogue-unqualified")return@use true
            false
        }
    private fun sceneDialogueContinuation(c:Context,signal:CancellationSignal):JSONObject?{
        var after=0L;var afterId="";val seen=hashSetOf<String>()
        while(true){
            val page=read(c){db->rows(db,"profile='E06' AND phase='finished' AND (updated>? OR (updated=? AND id>?)) " +
                "AND NOT EXISTS(SELECT 1 FROM work active WHERE active.project=work.project AND active.phase NOT IN ('finished','unfinished','withdrawn'))",
                arrayOf(after.toString(),after.toString(),afterId),"updated,id","24")}
            if(page.isEmpty())return null
            for(work in page){
                signal.throwIfCanceled()
                if(!work.has("projectNarrativeSpeaker")||!work.has("characterVoiceDelivered"))continue
                val project=work.getString("project");if(!seen.add(project))continue
                val possible=read(c){db->rows(db,"project=? AND profile='E06' AND phase='finished'",arrayOf(project),"updated,id")}
                    .filter{it.has("projectNarrativeSpeaker")&&it.has("characterVoiceDelivered")&&!it.optBoolean("unresolvedClipping")&&!it.optBoolean("unresolvedSilentPhrase")}
                val grouped=possible.groupBy{NexusOriginalSceneDialogue.sceneKey(it.getJSONObject("projectNarrativeSpeaker"))}
                for(group in grouped.values){
                    val keys=group.map{it.getJSONObject("originalVoiceIdentity").getString("identity")}.distinct()
                    if(keys.size<2)continue
                    val narratives=group.map{it.getJSONObject("projectNarrativeSpeaker")}
                    val key=NexusOriginalSceneDialogue.keyFor(narratives)
                    val previous=read(c){db->db.rawQuery("SELECT initiative FROM visual_reference_uses WHERE source=? AND profile='E06'",arrayOf(key)).use{r->
                        if(r.moveToFirst())checkNotNull(rows(db,"id=?",arrayOf(r.getString(0)),limit="1").singleOrNull()) else null}}
                    if(previous!=null&&!read(c){sceneFailed(it,previous)})continue
                    try{
                        val definitions=group.map{it.getJSONObject("originalVoiceIdentity")}.distinctBy{it.getString("identity")}
                        val actors=definitions.map{definition->val row=checkNotNull(NexusOriginalArtistVoice.projectSelection(c,definition,signal))
                            NexusOriginalSceneDialogue.actor(c,definition,row)}
                        val turns=group.map{prior->
                            val definition=prior.getJSONObject("originalVoiceIdentity");val source=exactOriginalVoiceWork(c,prior,definition,signal)
                            val narrative=prior.getJSONObject("projectNarrativeSpeaker")
                            require(prior.getJSONObject("characterVoiceDelivered").getString("sha256")==source.getString("sha"))
                            NexusOriginalSceneDialogue.observed(c,narrative,prior.getString("id"),source,signal)
                        }
                        val next=NexusOriginalSceneDialogue.make(turns,actors).also{require(it.getString("key")==key)}
                        if(previous!=null){
                            val proof=NexusSceneVoiceReattempt.proof(previous,next){old,replacement->
                                NexusOriginalVoiceRepair.qualifiedTransition(c,old,replacement,signal)}?:continue
                            next.put("correctiveReattempt",proof)
                        }
                        return next
                    }catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled()}
                }
            }
            after=page.last().getLong("updated");afterId=page.last().getString("id")
        }
    }
    private fun narrativeSpeakerContinuation(c:Context,signal:CancellationSignal):JSONObject?{
        var after=0L;var afterId=""
        while(true){
            val stories=read(c){db->rows(db,"profile='E07' AND phase='finished' AND (updated>? OR (updated=? AND id>?)) " +
                "AND NOT EXISTS(SELECT 1 FROM work active WHERE active.project=work.project AND active.phase NOT IN ('finished','unfinished','withdrawn'))",
                arrayOf(after.toString(),after.toString(),afterId),"updated,id","24")}
            if(stories.isEmpty())return null
            for(story in stories){
                signal.throwIfCanceled()
                if(story.has("explicitBrief")||story.has("derivedBrief")||!story.has("selected")||!story.has("ideation"))continue
                try{
                    val source=story.getJSONObject("result")
                    val candidate=NexusOriginalNarrativeSpeaker.candidate(c,story.getString("project"),story.getString("id"),source,signal){key->
                        !read(c){db->db.rawQuery("SELECT 1 FROM visual_reference_uses WHERE source=? AND profile='E06'",arrayOf(key)).use{it.moveToFirst()}}
                    }
                    if(candidate!=null)return candidate
                }catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled()}
            }
            after=stories.last().getLong("updated");afterId=stories.last().getString("id")
        }
    }
    private fun lastVoiceContinuation(c:Context):String?{
        var before=Long.MAX_VALUE;var beforeId=""
        while(true){
            val page=read(c){db->rows(db,"profile='E06' AND (updated<? OR (updated=? AND id<?))",arrayOf(before.toString(),before.toString(),beforeId),"updated DESC,id DESC","24")}
            if(page.isEmpty())return null
            val adapt=page.firstOrNull{!it.has("explicitBrief")&&(it.has("projectSceneDialogue")||it.has("projectNarrativeSpeaker")||it.has("source"))}
            if(adapt!=null)return if(adapt.has("projectSceneDialogue"))"scene"else if(adapt.has("projectNarrativeSpeaker"))"narrative"else "project"
            before=page.last().getLong("updated");beforeId=page.last().getString("id")
        }
    }
    private fun voiceContinuation(c:Context,signal:CancellationSignal):JSONObject?{
        // Oldest eligible project voice progresses fairly rather than a
        // permanent newest-project bias that would strand the source cohort.
        var after=0L;var afterId=""
        while(true){
            val page=read(c){db->rows(db,"profile='E06' AND phase='finished' AND (updated>? OR (updated=? AND id>?))",
                arrayOf(after.toString(),after.toString(),afterId),"updated,id","24")}
            if(page.isEmpty())return null
            for(item in page){
                signal.throwIfCanceled()
                val definition=item.optJSONObject("originalVoiceIdentity")?:continue
                if(definition.has("character"))continue
                val project=item.getString("project");val work=item.getString("id")
                val related=read(c){db->rows(db,"project=? AND profile='E06'",arrayOf(project))}
                if(related.any{it.getString("phase") !in terminal||it.optJSONObject("source")?.optString("id")==work})continue
                try{
                    NexusOriginalArtistVoice.validateIdentity(definition)
                    val exact=exactOriginalVoiceWork(c,item,definition,signal)
                    // Work may have failed to establish an acoustic envelope,
                    // but its retained authored speech remains continuity.
                    val literal=authoredBrief(item)
                    return JSONObject().put("id",work).put("project",project).put("source",exact)
                        .put("excerpt",literal).put("excerptSha",p.digest(literal)).put("originalVoiceIdentity",definition)
                }catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled()}
            }
            after=page.last().getLong("updated");afterId=page.last().getString("id")
        }
    }
    private fun continuation(c:Context,profile:String,signal:CancellationSignal,derivedOnly:Boolean=false,
                             accepts:(JSONObject)->Boolean={true}):JSONObject?{
        if(profile=="E06"&&!derivedOnly)return voiceContinuation(c,signal)
        // Only exact completed authored work may be carried forward.
        // Discover the complete available project history incrementally.
        if(profile !in (if(derivedOnly)setOf("E01","E02","E03","E04","E05","E06")else setOf("E07","E01","E02","E05")))return null
        val sourceProfile=if(profile=="E05")"E05"else "E07"
        var afterTime=Long.MAX_VALUE;var afterId="~"
        while(true){
        signal.throwIfCanceled()
        val prior=read(c){db->rows(db,"profile=? AND phase='finished' AND (updated<? OR (updated=? AND id<?))",
            arrayOf(sourceProfile,afterTime.toString(),afterTime.toString(),afterId),"updated DESC,id DESC","32")}
        if(prior.isEmpty())return null
        for(item in prior){
            signal.throwIfCanceled();afterTime=item.getLong("updated");afterId=item.getString("id")
            if(profile=="E07"&&item.optJSONObject("writingRequest")?.optString("kind")!=NexusWritingCreative.Kind.NOVEL.wire)continue
            if(derivedOnly&&(item.has("explicitBrief")||item.has("derivedBrief")||!item.has("selected")||!item.has("ideation")))continue
            val project=item.getString("project")
            if(read(c){db->rows(db,"project=? AND profile=? AND phase NOT IN ('finished','unfinished','withdrawn','paused')",arrayOf(project,profile),limit="1").isNotEmpty()})continue
            val source=item.optJSONObject("result")?:continue
            val used=read(c){db->db.rawQuery("SELECT 1 FROM work WHERE project=? AND profile=? AND json_extract(body,'$.source.id')=? LIMIT 1",
                arrayOf(project,profile,item.getString("id"))).use{it.moveToFirst()}}
            if(used)continue
            try{
                if(profile=="E05"){
                    val mix=source.getJSONObject("mix")
                    val registry=NexusRegistry(c)
                    val exact=checkNotNull(registry.findLocation(mix.getLong("location"),mix.getString("sha")))
                    require(registry.retainedOutput(exact)&&exact.length==mix.getLong("bytes"))
                    val plan=checkNotNull(item.optJSONObject("soundPlan"))
                    val direction=plan.getString("brief")
                    if(derivedOnly)require(direction==authoredBrief(item)&&chosen(item).getBoolean("complete")&&chosen(item).getString("literalSha256")==p.digest(chosen(item).getString("text")))
                    return JSONObject().put("id",item.getString("id")).put("project",project).put("source",source)
                        .put("excerpt",direction).put("excerptSha",p.digest(direction)).put("musicalPlan",plan).apply{
                            item.optJSONObject("originalMusicalIdentity")?.takeIf{!item.has("explicitBrief")}?.let{identity->
                                put("originalMusicalIdentity",identity)
                            }
                        }
                }
                require(source.optString("profile")=="E07")
                val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content").appendPath("E07")
                    .appendPath(source.getString("id")).appendPath(source.getString("file")).build()
                val (saved,file)=NexusIntegratedResults.resolve(c,uri)
                require(saved.sha==source.getString("sha")&&saved.project==project);NexusIntegratedResults.verify(file,saved,signal)
                val draft=NexusWritingEditorial.open(c,saved,signal)
                val index=if(profile=="E07")draft.sections.lastIndex else 0
                val first=draft.page(index,0,signal);val page=if(profile=="E07"&&first.parts>1)draft.page(index,first.parts-1,signal)else first
                val context=JSONObject().put("id",item.getString("id")).put("project",project).put("source",source)
                    .put("section",index+1).put("page",page.part).put("excerpt",page.text).put("excerptSha",p.digest(page.text))
                // Only a native-observed identity actually named in this
                // exact working passage may condition the next work.
                NexusOriginalStoryState.matchIdentity(c,project,saved.sha,page.text,index+1)?.let{context.put("workingIdentity",it)}
                if(profile=="E07"){
                    val series=seriesContext(c,item,signal)
                    context.put("series",series).put("seriesSha",p.digest(series))
                }
                if(accepts(context))return context
            }catch(e:OperationCanceledException){throw e}catch(_:Exception){}
        }
        }
    }
    /** A project-created visual can supply actual native reference input to
     * another specialist. Source selection proves finished exact custody and
     * the prior authored job, not resemblance or owner artistic acceptance. */
    private fun verifiedVisualSource(c:Context,prior:JSONObject,signal:CancellationSignal):Pair<JSONObject,File>{
        signal.throwIfCanceled()
        require(prior.getString("phase")=="finished"&&prior.getString("profile") in setOf("E01","E02")&&
            !prior.has("explicitBrief")&&!prior.has("requiredOriginal")&&!prior.has("projectVisualSource"))
        val project=prior.getString("project");val id=prior.getString("id");val jobId=prior.getString("job")
        require(DurableWorkspace(File(c.filesDir,"art-reconstruction-v1")).projects().any{it.id==project})
        val job=checkNotNull(NexusArtworkJobs.read(c,jobId));val request=job.getJSONObject("request")
        require(job.getString("state")=="complete"&&p.digest(request)==jobId&&request.getString("project")==project&&
            request.getString("originalInitiative")==id&&request.getString("producer")==prior.getString("producer"))
        val brief=authoredBrief(prior);require(request.getString("originalBrief").startsWith(brief))
        val saved=checkNotNull(NexusArtworkJobs.result(c,job));require(saved.project==project&&saved.profile==prior.getString("profile"))
        require(p.same(prior.getJSONObject("result"),output(saved).put("job",jobId)))
        val (retained,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,saved));require(saved==retained)
        val native=NexusArtworkLibrary.review(c,saved,signal).native
        require(native.getString("originalInitiative")==id&&native.getString("encodedSha256")==saved.sha&&native.getString("executable")==saved.producer)
        val registry=NexusRegistry(c);val deliveryReceipt=prior.getJSONObject("delivery")
        val original=checkNotNull(registry.findLocation(deliveryReceipt.getLong("location"),deliveryReceipt.getString("sha")))
        require(p.same(deliveryReceipt,delivery(original))&&original.sha256==saved.sha&&original.length==saved.bytes&&original.mime==saved.mime&&registry.retainedOutput(original))
        val raw=File(file.parentFile,"receipt.json");require(raw.isFile&&NexusJournalWire.admitLocal(raw.length()))
        val receiptSha=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw.readBytes()))
        val proof=NexusProjectVisualReference.source(project,id,jobId,p.digest(request),receiptSha,output(saved),deliveryReceipt,brief)
        return proof to file
    }
    /** Actual selected original native artwork receipt, not a rejected
     * candidate. Different signed subject pins must have measured output
     * support; a free brief or generated identity guess is insufficient. */
    internal fun finishedStyleSource(c:Context,saved:NexusIntegratedResults.Saved,signal:CancellationSignal):JSONObject?{
        val project=saved.project?:return null
        val work=read(c){rows(it,"project=? AND profile=? AND phase='finished'",arrayOf(project,saved.profile))}
            .singleOrNull{!it.has("explicitBrief")&&it.optJSONObject("result")?.optString("id")==saved.id}?:return null
        val (proof,_)=verifiedVisualSource(c,work,signal)
        val receiptSha=proof.getString("nativeReceiptSha");val receipt=NexusIntegratedResults.evolutionReceipt(c,saved.id,receiptSha,signal)
        val refs=NexusKnowledgeObservationQueue.references(receipt)
        if(refs.any{it.profile=="K04"})return null // not generated by the very law being fitted
        val character=refs.filter{it.profile=="K01"}.singleOrNull()?:return null
        val native=receipt.getJSONObject("nativeResult")
        val observed=native.optJSONArray("artworkFinalK01ObservedAppearance")?:return null
        val subject=(0 until observed.length()).map(observed::getJSONObject).singleOrNull{
            val pin=it.optJSONObject("knowledge")
            pin!=null&&pin.optString("namespace")==character.namespace&&pin.optString("revision")==character.revision&&pin.optString("sha256")==character.sha&&
                it.optInt("stableChannels")>0&&it.optDouble("support")>0&&it.optString("rasterSha256")==native.getJSONObject("artworkFullRaster").getString("rgbaSha256")
        }?:return null
        return JSONObject().put("originalSha256",saved.sha).put("receipt",saved.id).put("receiptSha256",receiptSha)
            .put("finishedInitiative",work.getString("id")).put("subjectNamespace",character.namespace).put("subjectIdentity",subject.getString("identity"))
            .put("subjectRevision",character.revision).put("subjectObservationSha256",p.digest(subject)).put("independentQualityAccepted",false)
    }
    private fun projectVisualOriginal(c:Context,w:JSONObject,signal:CancellationSignal):E04Original{
        val source=w.getJSONObject("projectVisualSource")
        val (actual,file)=verifiedVisualSource(c,checkNotNull(load(c,source.getString("work"))),signal)
        require(p.same(actual,source)&&w.getString("project")==source.getString("project"))
        val out=source.getJSONObject("output");val sha=out.getString("sha");val bytes=out.getLong("bytes")
        val state=NexusRasterSurvey.originalStatus(c,sha,bytes,signal)
        if(state==NexusRasterSurvey.OriginalStatus.EXACT)return E04Original.reopenExact(c,sha,bytes,signal)
        require(state!=NexusRasterSurvey.OriginalStatus.UNCERTAIN){"Existing authored source custody is temporarily uncertain"}
        return E04Original.captureExact(c,Uri.fromFile(file),sha,bytes,signal)
    }
    /** Select only an unambiguous exact project-scoped authored screen law,
     * and execute the law's native timeline on this retained original's
     * dimensions before deciding that a screen motion adaptation is useful. */
    private fun projectScreenMotion(c:Context,w:JSONObject,original:E04Original,signal:CancellationSignal):JSONObject?{
        val project=w.getString("project")
        val rows=NexusVisualKnowledge.list(c,"E04",signal,responsiveRig=true)
            .filter{it.optString("project")==project&&NexusResponsiveMotion.accepts(it)&&NexusMotionAvailability.current(it)}
        val row=rows.singleOrNull()?:return null
        val pin=NexusKnowledgeFiles.requireStudySelection(c,row)
        val frames=8*24;val fps=24
        val field=NexusResponsiveMotion.openScreen(c,row,original.width,original.height,frames,fps,false,signal)
        val digest=NexusProjectScreenMotion.fieldDigest(field.positions,signal::throwIfCanceled)?:return null
        return NexusProjectScreenMotion.proof(project,p.digest(w.getJSONObject("projectVisualSource")),original.json(),NexusResponsiveMotion.pin(row),
            NexusPrivateReviewSource.uri(c,pin).toString(),digest,frames,fps)
    }
    private fun retainedScreenMotion(c:Context,proof:JSONObject,signal:CancellationSignal):JSONObject{
        signal.throwIfCanceled();NexusProjectScreenMotion.validate(proof)
        val selected=NexusPrivateReviewSource.parse(c,Uri.parse(proof.getString("uri")))
        val row=NexusKnowledgeFiles.metadata(c,selected)
        require(NexusKnowledgeFiles.requireStudySelection(c,row)==selected&&row.optString("project")==proof.getString("project")&&
            NexusResponsiveMotion.accepts(row)&&NexusMotionAvailability.current(row)&&p.same(NexusResponsiveMotion.pin(row),proof.getJSONObject("motion")))
        return row
    }
    /** Bind two independent source jobs to their exact original project passage. */
    private fun compositionScene(c:Context,w:JSONObject,signal:CancellationSignal):JSONObject{
        val context=w.getJSONObject("source")
        require(w.getString("project")==context.getString("project")&&!w.has("characterDesign")&&!w.has("compositionTheme"))
        val story=checkNotNull(load(c,context.getString("id")))
        val exact=story.getJSONObject("result")
        require(story.getString("phase")=="finished"&&story.getString("profile")=="E07"&&!story.has("explicitBrief")&&
            story.getString("project")==w.getString("project")&&p.same(exact,context.getJSONObject("source")))
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content").appendPath("E07")
            .appendPath(exact.getString("id")).appendPath(exact.getString("file")).build()
        val (saved,file)=NexusIntegratedResults.resolve(c,uri)
        require(saved.sha==exact.getString("sha")&&saved.project==w.getString("project"))
        NexusIntegratedResults.verify(file,saved,signal)
        val actual=NexusWritingEditorial.open(c,saved,signal).page(context.getInt("section")-1,context.getLong("page"),signal).text
        require(actual==context.getString("excerpt"));NexusProjectCompositionReference.scene(context)
        return context
    }
    private fun projectCompositionOriginals(c:Context,source:JSONObject,signal:CancellationSignal):List<E04Original>{
        NexusProjectCompositionReference.validate(source)
        return NexusProjectCompositionReference.references(source).map{proof->
            val w=checkNotNull(load(c,proof.getString("work")))
            require(NexusProjectCompositionReference.scene(compositionScene(c,w,signal))==source.getString("scene"))
            val (actual,file)=verifiedVisualSource(c,w,signal);require(p.same(actual,proof))
            val out=proof.getJSONObject("output");val sha=out.getString("sha");val bytes=out.getLong("bytes")
            when(NexusRasterSurvey.originalStatus(c,sha,bytes,signal)){
                NexusRasterSurvey.OriginalStatus.EXACT->E04Original.reopenExact(c,sha,bytes,signal)
                NexusRasterSurvey.OriginalStatus.UNCERTAIN->error("Project composition source custody uncertain")
                else->E04Original.captureExact(c,Uri.fromFile(file),sha,bytes,signal)
            }
        }
    }
    private fun compositionContinuation(c:Context,profile:String,signal:CancellationSignal):JSONObject?{
        val creator=try{producer(c,"E09",signal)}catch(e:OperationCanceledException){throw e}catch(_:Exception){return null}
        if(NexusControlAssetWork.general(c,"E09")!=creator)return null
        var before=Long.MAX_VALUE;var beforeId=""
        while(true){
            val candidates=read(c){db->rows(db,"profile='E01' AND phase='finished' AND (updated<? OR (updated=? AND id<?)) AND EXISTS(SELECT 1 FROM work b WHERE b.project=work.project AND b.profile='E02' AND b.phase='finished') AND NOT EXISTS(SELECT 1 FROM work active WHERE active.project=work.project AND active.phase NOT IN ('finished','unfinished','withdrawn'))",
                arrayOf(before.toString(),before.toString(),beforeId),"updated DESC,id DESC","8")}
            if(candidates.isEmpty())return null
            for(a in candidates){
                signal.throwIfCanceled()
                if(!a.has("source")||a.has("compositionTheme")||a.has("characterDesign"))continue
                try{
                    val scene=a.getJSONObject("source");val key=NexusProjectCompositionReference.scene(scene)
                    val peers=read(c){db->rows(db,"project=? AND profile='E02' AND phase='finished'",arrayOf(a.getString("project")),"updated DESC")}
                    for(b in peers){
                        signal.throwIfCanceled()
                        if(!b.has("source")||b.has("compositionTheme")||b.has("characterDesign")||
                            runCatching{NexusProjectCompositionReference.scene(b.getJSONObject("source"))}.getOrNull()!=key)continue
                        val roots=listOf(a,b).associate{it.getJSONObject("result").getString("sha") to p.digest(it.getString("id"))}
                        if(roots.size!=2)continue
                        val prospective=NexusProjectCompositionReference.candidateKey(key,roots)
                        val used=read(c){db->db.rawQuery("SELECT 1 FROM visual_reference_uses WHERE source=? AND profile=?",arrayOf(prospective,profile)).use{it.moveToFirst()}}
                        if(used)continue
                        if(NexusProjectCompositionReference.scene(compositionScene(c,a,signal))!=key||
                            NexusProjectCompositionReference.scene(compositionScene(c,b,signal))!=key)continue
                        val source=NexusProjectCompositionReference.create(scene,verifiedVisualSource(c,a,signal).first,verifiedVisualSource(c,b,signal).first)
                        require(NexusProjectCompositionReference.key(source)==prospective)
                        return source
                    }
                }catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled()}
            }
            before=candidates.last().getLong("updated");beforeId=candidates.last().getString("id")
        }
    }
    /** When a separately originated visual work actually achieved one or
     * more acquired controls, its project can continue in either visual
     * domain without E07. Keep the final broad composition observation, not
     * its pixels, unobserved subjects, or fictitious narrative continuity. */
    private fun specialistVisualSource(c:Context,prior:JSONObject,signal:CancellationSignal):JSONObject?{
        if(!prior.has("specialistProposal")||prior.optString("phase")!="finished"||prior.optString("profile") !in setOf("E01","E02"))return null
        val original=prior.getJSONObject("specialistProposal").optJSONObject("composition")?:return null
        val result=prior.getJSONObject("result")
        val id=prior.getString("id");val project=prior.getString("project");val jobId=prior.getString("job")
        require(DurableWorkspace(File(c.filesDir,"art-reconstruction-v1")).projects().any{it.id==project})
        val job=checkNotNull(NexusArtworkJobs.read(c,jobId));val request=job.getJSONObject("request")
        val brief=authoredBrief(prior)
        require(job.getString("state")=="complete"&&p.digest(request)==jobId&&request.getString("project")==project&&
            request.getString("originalInitiative")==id&&request.getString("producer")==prior.getString("producer")&&request.getString("originalBrief").startsWith(brief))
        val saved=checkNotNull(NexusArtworkJobs.result(c,job))
        require(saved.project==project&&saved.profile==prior.getString("profile")&&p.same(result,output(saved).put("job",jobId)))
        val registry=NexusRegistry(c);val delivered=prior.getJSONObject("delivery")
        val item=checkNotNull(registry.findLocation(delivered.getLong("location"),delivered.getString("sha")))
        require(p.same(delivered,delivery(item))&&registry.retainedOutput(item)&&item.sha256==saved.sha&&item.length==saved.bytes&&item.mime==saved.mime)
        val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,saved.id))
        val receiptSha=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))
        // This verifies the actual media and exact retained producer once.
        // Unlike image-to-image adaptation, this branch needs no extra
        // review of the raw-winner PNG or decoding of prior appearance.
        val native=NexusIntegratedResults.evolutionReceipt(c,saved.id,receiptSha,signal).getJSONObject("nativeResult")
        require(native.getString("originalInitiative")==id&&native.getString("encodedSha256")==saved.sha&&native.getString("executable")==saved.producer)
        val proof=NexusProjectVisualReference.source(project,id,jobId,p.digest(request),receiptSha,output(saved),delivered,brief)
        val observation=native.optJSONObject("review")?.optJSONObject("compositionControlObservation")?:return null
        require(observation.getString("schema")==original.getString("schema")&&
            observation.getString("revision")==result.getString("revision")&&observation.getString("artworkHead")==original.getString("head")&&
            !observation.getBoolean("actualControlAccuracyVerified")&&!observation.getBoolean("qualityAccepted"))
        val requested=original.getJSONArray("terms").let{a->List(a.length(),a::getString)}
        val observed=observation.getJSONArray("requested").let{a->List(a.length(),a::getString)}
        require(requested.sorted()==observed.sorted())
        val status=observation.getJSONObject("status")
        val matched=observed.filter{status.getString(it)=="matched"}
        if(matched.isEmpty())return null
        return JSONObject().put("schema","nexus.original-visual-continuity/1").put("priorWork",prior.getString("id"))
            .put("project",prior.getString("project")).put("source",proof).put("matchedControls",JSONArray(matched.sorted()))
            .put("observationDigest",p.digest(observation)).put("independentQualityAccepted",false)
    }
    /** Continue a previously authored fictional character with its actual
     * selected K01, without running or requiring a Writing ideator. The
     * prior exact authorship witness is retained; independent resemblance
     * still has to be established by the ordinary native output route.
     * A different producer or genuinely revised Knowledge may explore again;
     * a stalled or finished identical combination does not restart forever. */
    private fun specialistCharacterContinuation(c:Context,profile:String,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):Pair<JSONObject,JSONObject>?{
        require(profile in setOf("E01","E02")&&pin.profile==profile)
        val producerUri=NexusPrivateReviewSource.uri(c,pin).toString()
        var after=Long.MAX_VALUE;var afterId="~"
        while(true){
            val page=read(c){rows(it,"id IN (SELECT work FROM design_offers WHERE offered>0) AND profile IN ('E01','E02') AND phase='finished' AND (updated<? OR (updated=? AND id<?))",
                arrayOf(after.toString(),after.toString(),afterId),"updated DESC,id DESC","16")}
            if(page.isEmpty())return null
            for(prior in page){
                signal.throwIfCanceled()
                val original=prior.optJSONObject("characterDesign")?:continue
                if(original.optString("designRole","primary")!="primary"||
                    prior.has("explicitBrief")&&original.optString("originKind")!="explicit-character-creation")continue
                val project=prior.getString("project");val key=original.getString("identityKey")
                val busy=read(c){db->db.rawQuery("SELECT 1 FROM work WHERE project=? AND profile=? AND phase NOT IN ('finished','unfinished','withdrawn','paused') LIMIT 1",
                    arrayOf(project,profile)).use{it.moveToFirst()}}
                if(busy)continue
                val related=read(c){rows(it,"project=? AND profile=? AND id IN (SELECT work FROM specialist_directions UNION SELECT work FROM design_offers)",arrayOf(project,profile))}
                try{
                    val row=NexusOriginalCharacterDesign.workingKnowledge(c,project,key,signal)?:continue
                    if(!NexusSpecialistInitiative.compatible(row,profile,project))continue
                    val selected=NexusKnowledgeFiles.requireStudySelection(c,row)
                    val selection=JSONObject().put("uri",NexusPrivateReviewSource.uri(c,selected).toString())
                        .put("manifest",row.getString("manifestChunk"))
                    if(related.any{candidate->candidate.optString("profile")==profile&&candidate.optString("producer")==producerUri&&
                            candidate.optJSONObject("characterDesign")?.let{d->
                                d.optString("identityKey")==key&&d.optString("designRole")=="source-conditioned-variant"&&
                                    d.optJSONObject("workingKnowledge")?.let{p.same(it,selection)}==true
                            }==true})continue
                    val signed=row.getJSONObject("originalProjectIdentity")
                    require(signed.getString("work")==prior.getString("id")&&signed.getString("identityKey")==key&&
                        signed.getString("outputSha")==prior.getJSONObject("result").getString("sha"))
                    validateDesignSource(c,original,signal)
                    val primary=signed.getString("outputSha")
                    val roster=NexusArtworkKnowledge.localizerOriginals(c,row,signal)?.second?:continue
                    if(primary !in roster)continue
                    val exports=row.optJSONObject("signedCapabilities")?.optJSONArray("exports")?:JSONArray()
                    val typed=(0 until exports.length()).any{exports.getString(it)=="character.appearance"}
                    val mode=when{roster.size>=2->"direct-multi-view-reference";typed->"typed-single-source-appearance";else->continue}
                    val design=p.copy(original).put("designRole","source-conditioned-variant").put("workingCondition",mode)
                        .put("primaryOriginalSha",primary).put("workingKnowledge",selection)
                        .put("designInstruction","Create a distinct original view of "+original.getString("identity")+
                            " in this established fictional project. Preserve the exact selected Character appearance using its acquired visual representation, while inventing new composition, action and setting. Do not copy the earlier picture or claim independent identity verification.")
                    return design to row
                }catch(cancel:OperationCanceledException){throw cancel}
                catch(_:Exception){signal.throwIfCanceled()}
            }
            after=page.last().getLong("updated");afterId=page.last().getString("id")
        }
    }
    private fun specialistVisualContinuation(c:Context,profile:String,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):JSONObject?{
        val supported=try{NexusSpecialistInitiative.supportedComposition(c,pin,signal)}catch(e:OperationCanceledException){throw e}
            catch(_:Exception){signal.throwIfCanceled();emptySet()}
        if(supported.isEmpty())return null
        var after=Long.MAX_VALUE;var afterId="~"
        while(true){
            val candidates=read(c){rows(it,"profile IN ('E01','E02') AND phase='finished' AND (updated<? OR (updated=? AND id<?))",
                arrayOf(after.toString(),after.toString(),afterId),"updated DESC,id DESC","16")}
            if(candidates.isEmpty())return null
            for(prior in candidates){
                signal.throwIfCanceled()
                val previousTerms=prior.optJSONObject("specialistProposal")?.optJSONObject("composition")?.optJSONArray("terms")?:continue
                if((0 until previousTerms.length()).none{previousTerms.getString(it) in supported})continue
                val project=prior.getString("project")
                val related=read(c){rows(it,"project=?",arrayOf(project))}
                if(related.any{it.getString("phase") !in terminal||it.getString("profile")==profile&&
                        it.optJSONObject("specialistProposal")?.optJSONObject("continuity")?.optString("priorWork")==prior.getString("id")})continue
                val source=try{specialistVisualSource(c,prior,signal)}catch(e:OperationCanceledException){throw e}
                    catch(_:Exception){signal.throwIfCanceled();null}
                if(source!=null&&source.getJSONArray("matchedControls").let{a->(0 until a.length()).any{a.getString(it) in supported}})return source
            }
            after=candidates.last().getLong("updated");afterId=candidates.last().getString("id")
        }
    }

    /** Reopen exact selected E03 output, including a matched repair when that
     * was the published winner, instead of binding a later arbitrary model. */
    private fun verifiedRigSource(c:Context,prior:JSONObject,inspection:JSONObject,signal:CancellationSignal):Pair<JSONObject,NexusIntegratedResults.Saved>{
        signal.throwIfCanceled()
        require(prior.getString("phase")=="finished"&&prior.getString("profile")=="E03"&&!prior.has("explicitBrief")&&!prior.has("requiredOriginal"))
        val project=prior.getString("project");val id=prior.getString("id");val selected=prior.getJSONObject("result");val jobId=selected.getString("job")
        require(DurableWorkspace(File(c.filesDir,"art-reconstruction-v1")).projects().any{it.id==project})
        val job=checkNotNull(NexusGeometryJobs.read(c,jobId));val request=job.getJSONObject("request")
        require(job.getString("state")=="complete"&&job.getString("requestDigest")==p.digest(request)&&
            request.getString("project")==project&&request.getString("originalInitiative")==id&&request.getString("producer")==prior.getString("producer"))
        if(prior.has("derivedBrief"))validateDerivedSource(c,prior,signal)
        val brief=authoredBrief(prior);require(request.getString("instruction").startsWith(brief))
        val saved=checkNotNull(NexusGeometryJobs.result(c,job,signal,false))
        require(saved.project==project&&p.same(selected,output(saved).put("job",jobId)))
        val (retained,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,saved));require(retained==saved)
        NexusIntegratedResults.verify(file,saved,signal);NexusIntegratedResults.geometryState(c,saved,signal)
        val registry=NexusRegistry(c);val deliveryReceipt=prior.getJSONObject("delivery")
        val original=checkNotNull(registry.findLocation(deliveryReceipt.getLong("location"),deliveryReceipt.getString("sha")))
        require(p.same(deliveryReceipt,delivery(original))&&original.sha256==saved.sha&&original.length==saved.bytes&&original.mime==saved.mime&&registry.retainedOutput(original))
        val raw=File(file.parentFile,"receipt.json");require(raw.isFile&&NexusJournalWire.admitLocal(raw.length()))
        val receiptSha=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw.readBytes()))
        return NexusProjectRigReference.source(project,id,jobId,p.digest(request),receiptSha,output(saved),deliveryReceipt,brief,inspection) to saved
    }
    private fun projectRigOriginal(c:Context,w:JSONObject,signal:CancellationSignal):NexusIntegratedResults.Saved{
        val source=w.getJSONObject("projectRigSource");val pin=binding(c,w,"producer");val inspection=source.getJSONObject("rigInspection")
        require(w.getString("profile")=="E04"&&w.optString("project").ifBlank{source.getString("project")}==source.getString("project")&&
            inspection.getString("receiver")==pin.sha&&inspection.getString("namespace")==pin.namespace&&inspection.getString("revision")==pin.revision)
        val (proof,saved)=verifiedRigSource(c,checkNotNull(load(c,source.getString("work"))),inspection,signal)
        require(p.same(proof,source));return saved
    }
    /** Exact earlier selected original clip and actual new rig. The source
     * GLB's newly authored animation ordinal is verified against the unchanged
     * original E03 roster rather than assuming any embedded animation. */
    private fun verifiedRigDonor(c:Context,prior:JSONObject,target:JSONObject,receiver:NexusPrivateReviewSource.Binding,signal:CancellationSignal):Pair<JSONObject,NexusAnimationGeneralRig.Clip>{
        signal.throwIfCanceled()
        require(prior.getString("phase")=="finished"&&prior.getString("profile")=="E04"&&
            prior.getString("project")==target.getString("project")&&!prior.has("explicitBrief")&&!prior.has("projectRigDonor")&&!prior.has("projectRigCycle"))
        val source=prior.getJSONObject("projectRigSource")
        val sourceModel=projectRigOriginal(c,prior,signal)
        require(sourceModel.sha!=target.getJSONObject("output").getString("sha"))
        val out=prior.getJSONObject("result");val id=out.getString("id")
        val raw=checkNotNull(NexusIntegratedResults.observationReceipt(c,id))
        val receiptSha=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw))
        val finished=checkNotNull(finishedMotionProof(c,prior.getString("project"),id,out.getString("sha"),receiptSha))
        val receipt=NexusIntegratedResults.evolutionReceipt(c,id,receiptSha,signal)
        val native=receipt.getJSONObject("nativeResult")
        val sequence=NexusIntegratedResults.sequence(c,binding(c,prior,"producer"),native.getString("plan"))
        require(sequence.saved.id==id&&sequence.saved.sha==out.getString("sha")&&NexusProjectRigReference.rendered(source,sequence.record,sequence.take.json()))
        val key=sequence.take.shots.map{checkNotNull(it.surface?.generalRigClip)}.distinct().single()
        val clip=NexusAnimationGeneralRig.open(c,binding(c,prior,"producer"),key,sourceModel.sha,signal)
        val base=NexusAnimationGeneralRig.inspectRetained(c,receiver,sourceModel,signal).getJSONArray("authoredClips")
        val observed=NexusAnimationGeneralRig.inspectRetainedClip(c,receiver,clip,signal).getJSONArray("authoredClips")
        val originals=(0 until base.length()).map(base::getJSONObject).associateBy{it.getInt("ordinal")}
        val current=(0 until observed.length()).map(observed::getJSONObject).associateBy{it.getInt("ordinal")}
        require(originals.all{(ordinal,row)->p.same(row,current.getValue(ordinal))})
        val added=(current.keys-originals.keys).single()
        return NexusProjectRigDonor.proof(target,finished,sourceModel.sha,key,clip.receipt,added) to clip
    }
    private fun rigCycleDirection(source:JSONObject,cycle:JSONObject):String{
        require(cycle.getString("targetRig")==p.digest(source))
        val direction=if(finiteRigClock(cycle)!=null)
            "Animate the new retained editable 3D model with the project's exact measured finite reusable local joint Motion. Preserve the entire original action clock and compatible receiver bind charts without looping or extrapolation; do not infer contact, scale motion or physical capture."
        else "Animate the new retained editable 3D model with the project's exact measured reusable local joint Motion. Preserve source phase and compatible receiver bind charts; do not infer contact, scale motion or physical capture."
        return direction+"\nEarlier original scene direction:\n"+source.getString("brief")
    }
    /** Preserve every source frame. The integral seconds value is just the
     * Studio's duration envelope; its finite-source proof carries the exact
     * presentation extent independently of that display/input convention. */
    private fun finiteRigClock(proof:JSONObject):Pair<Int,Int>?{
        if(proof.getString("schema")=="nexus.project-observed-rig-cycle/1")return null
        require(proof.getString("schema")=="nexus.project-observed-finite-rig-motion/1")
        val frames=proof.getInt("sourceFrames");val fps=proof.getInt("sourceFps")
        require(fps in 1..65535&&frames>=2)
        return Math.toIntExact((frames.toLong()+fps-1)/fps) to fps
    }
    private fun measuredRigLaw(c:Context,row:JSONObject,signal:CancellationSignal):JSONObject{
        val pin=NexusKnowledgeFiles.requireStudySelection(c,row)
        val finite=row.optBoolean("observedFiniteRigMotion")
        require(finite!=row.optBoolean("observedPeriodicRigCycle"))
        return NexusVisualKnowledge.read(c,pin,signal){native->
            val closure=JSONObject(native.request("""{"method":"verifyClosure","semanticTables":true}"""));val report=closure.getJSONObject("report")
            require(closure.getBoolean("complete")&&report.getString("signedManifestChunk")==row.getString("manifestChunk")&&
                report.getString("namespace")==pin.namespace&&report.getString("revision")==pin.revision&&report.getString("profile")=="K06"&&
                report.getLong("committedBytes")==pin.bytes&&report.getLong("physicalBytes")==pin.bytes&&report.getLong("ignoredTailBytes")==0L)
            val manifest=JSONObject(native.request(JSONObject().put("method","nativeQuery").put("operation","manifestMetadata")
                .put("namespace",pin.namespace).put("revision",pin.revision).put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete"))
            val exports=manifest.getJSONObject("exports")
            checkNotNull(if(finite)NexusSignedRigMotion.finiteLaw(native,pin.namespace,pin.revision,exports) else NexusSignedRigMotion.periodicLaw(native,pin.namespace,pin.revision,exports))
        }
    }
    /** Select one exact project Motion only if its measured retained
     * source rig differs and actual destination has compatible named charts.
     * Native E04 still verifies every receiver binding and sampled output. */
    private fun selectProjectRigCycle(c:Context,w:JSONObject,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):JSONObject?{
        val target=w.getJSONObject("projectRigSource");val project=target.getString("project")
        val model=projectRigOriginal(c,w,signal)
        val candidates=NexusVisualKnowledge.list(c,"E04",signal,responsiveRig=true)
            .filter{it.optString("project")==project&&(it.optBoolean("observedPeriodicRigCycle")!=it.optBoolean("observedFiniteRigMotion"))&&NexusMotionAvailability.current(it)}
        if(candidates.isEmpty())return null
        val inspection=NexusAnimationGeneralRig.inspectRetained(c,pin,model,signal)
        val exact=ArrayList<JSONObject>()
        for(row in candidates){
            signal.throwIfCanceled()
            try{
                val source=row.getJSONObject("autonomousStudy").getJSONObject("observedRigCycle")
                if(source.getString("modelSha256")==model.sha)continue
                val law=measuredRigLaw(c,row,signal);require(law.getString("sourceSha256")==source.getString("clipSha256"))
                val finite=row.optBoolean("observedFiniteRigMotion")
                if(finite){
                    require(source.getJSONObject("nativeObservation").getString("state")=="observed-finite-local-motion")
                    require(law.getInt("sourceFrames")==source.getJSONObject("nativeObservation").getInt("frames")&&
                        law.getInt("sourceFps")==source.getJSONObject("nativeObservation").getInt("fps"))
                }
                val tracks=law.getJSONArray("tracks")
                for(i in 0 until tracks.length())NexusSignedRigMotion.bind(tracks.getJSONObject(i).getJSONObject("domain"),inspection.getJSONArray("directJointContexts"))
                val selected=NexusKnowledgeFiles.requireStudySelection(c,row)
                val proof=JSONObject().put("schema",if(finite)"nexus.project-observed-finite-rig-motion/1" else "nexus.project-observed-rig-cycle/1").put("project",project)
                    .put("targetRig",p.digest(target)).put("targetModel",model.sha).put("motion",NexusResponsiveMotion.pin(row))
                    .put("uri",NexusPrivateReviewSource.uri(c,selected).toString()).put("sourceObservationSha256",p.digest(source))
                    .put("lawSha256",p.digest(law)).put("sourceClipSha256",law.getString("sourceSha256"))
                if(finite)proof.put("sourceFrames",law.getInt("sourceFrames")).put("sourceFps",law.getInt("sourceFps"))
                finiteRigClock(proof)
                exact.add(proof)
            }catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled()}
        }
        return exact.singleOrNull()
    }
    private fun retainedRigCycle(c:Context,w:JSONObject,signal:CancellationSignal):JSONObject{
        val proof=w.getJSONObject("projectRigCycle");val target=w.getJSONObject("projectRigSource")
        val finite=finiteRigClock(proof)!=null
        require(proof.getString("project")==target.getString("project")&&
            proof.getString("targetRig")==p.digest(target)&&proof.getString("targetModel")==target.getJSONObject("output").getString("sha")&&
            !w.has("projectRigDonor"))
        val pin=NexusPrivateReviewSource.parse(c,Uri.parse(proof.getString("uri")))
        val row=NexusKnowledgeFiles.metadata(c,pin)
        require(NexusKnowledgeFiles.requireStudySelection(c,row)==pin&&row.optString("project")==proof.getString("project")&&
            row.optBoolean("observedFiniteRigMotion")==finite&&row.optBoolean("observedPeriodicRigCycle")!=finite&&
            p.same(NexusResponsiveMotion.pin(row),proof.getJSONObject("motion")))
        val source=row.getJSONObject("autonomousStudy").getJSONObject("observedRigCycle")
        val law=measuredRigLaw(c,row,signal)
        if(finite)require(law.getInt("sourceFrames")==proof.getInt("sourceFrames")&&law.getInt("sourceFps")==proof.getInt("sourceFps")&&
            source.getJSONObject("nativeObservation").let{it.getString("state")=="observed-finite-local-motion"&&
                it.getInt("frames")==proof.getInt("sourceFrames")&&it.getInt("fps")==proof.getInt("sourceFps")})
        require(source.getString("modelSha256")!=proof.getString("targetModel")&&p.digest(source)==proof.getString("sourceObservationSha256")&&
            p.digest(law)==proof.getString("lawSha256")&&law.getString("sourceSha256")==proof.getString("sourceClipSha256"))
        return row
    }
    private fun requireRigCycleJob(request:JSONObject,proof:JSONObject){
        val refs=request.getJSONArray("knowledge");if(finiteRigClock(proof)!=null)require(refs.length()==1)
        require((0 until refs.length()).any{i->val ref=refs.getJSONObject(i);ref.getString("uri")==proof.getString("uri")&&ref.getString("manifest")==proof.getJSONObject("motion").getString("manifestChunk")}&&
            !request.has("authoredRigDonor"))
        finiteRigClock(proof)?.let{(seconds,fps)->
            val pending=request.getJSONObject("pendingRig")
            require(pending.getInt("seconds")==seconds&&pending.getInt("fps")==fps&&!pending.getBoolean("loop"))
            val retained=request.optJSONObject("authoredFiniteRigMotion")
            if(retained!=null)
                require(p.same(retained,proof)&&pending.getInt("exactFrames")==proof.getInt("sourceFrames"))
            else require(!pending.has("exactFrames")&&seconds.toLong()*fps==proof.getInt("sourceFrames").toLong())
        }
    }
    private fun rigCycleRendered(proof:JSONObject,sequence:NexusAnimationResult):Boolean=runCatching{
        val shots=sequence.record.getJSONArray("shotEvidence")
        val finiteClock=finiteRigClock(proof)
        val matchesClock=finiteClock==null||sequence.record.getInt("frames")==proof.getInt("sourceFrames")&&sequence.record.getInt("fps")==proof.getInt("sourceFps")
        matchesClock&&shots.length()>0&&(0 until shots.length()).all{i->
            val native=shots.getJSONObject(i).getJSONObject("generalRig").getJSONObject("native").getJSONObject("witness").getJSONObject("motion")
            val pins=native.getJSONArray("sourcePins")
            native.getString("schema")==NexusSignedRigMotion.SCHEMA&&native.getBoolean("actualReceiverBindingVerified")&&
                pins.length()==1&&p.same(pins.getJSONObject(0),proof.getJSONObject("motion"))&&
                native.getInt("exactDeliveredFrames")==sequence.record.getInt("frames")&&native.getInt("fps")==sequence.record.getInt("fps")
        }
    }.getOrDefault(false)
    private fun selectRigDonor(c:Context,target:JSONObject,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):JSONObject?{
        val candidates=read(c){rows(it,"project=? AND profile='E04' AND phase='finished'",arrayOf(target.getString("project")),"updated DESC,id DESC")}
        for(prior in candidates){
            signal.throwIfCanceled()
            if(!prior.has("projectRigSource")||prior.has("projectRigDonor")||prior.has("projectRigCycle"))continue
            val law=try{verifiedRigDonor(c,prior,target,pin,signal).first}
                catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();null}
            if(law!=null){
                val failed=read(c){db->
                    val exists=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='project_rig_donor_failures'",null).use{it.moveToFirst()}
                    exists&&db.rawQuery("SELECT 1 FROM project_rig_donor_failures WHERE proof=?",arrayOf(p.digest(law))).use{it.moveToFirst()}
                }
                if(!failed)return law
            }
        }
        return null
    }
    private fun projectRigDonorOriginal(c:Context,w:JSONObject,signal:CancellationSignal,capture:Boolean):E04OriginalModel{
        val proof=w.getJSONObject("projectRigDonor");val target=w.getJSONObject("projectRigSource")
        NexusProjectRigDonor.validate(proof,target)
        val prior=checkNotNull(load(c,proof.getJSONObject("finishedSource").getString("initiative")))
        val (actual,clip)=verifiedRigDonor(c,prior,target,binding(c,w,"producer"),signal)
        require(p.same(actual,proof))
        val original=E04OriginalModel(clip.sha,clip.bytes)
        if(capture){
            when(NexusRasterSurvey.originalStatus(c,clip.sha,clip.bytes,signal)){
                NexusRasterSurvey.OriginalStatus.EXACT->original.open(c,signal)
                NexusRasterSurvey.OriginalStatus.UNCERTAIN->error("Retained authored motion custody uncertain")
                else->require(E04OriginalModel.capture(c,Uri.fromFile(clip.file),signal)==original)
            }
        }
        return original
    }
    private fun requireRigJob(c:Context,job:JSONObject,source:JSONObject){
        val request=job.getJSONObject("request");val pending=request.getJSONObject("pendingRig");val expected=source.getJSONObject("output")
        require(request.getString("authoredRigSource")==p.digest(source)&&pending.getString("modelSha256")==expected.getString("sha")&&pending.getJSONArray("references").length()==0)
        val model=NexusIntegratedResults.resolve(c,Uri.parse(pending.getString("model"))).first
        require(model.project==source.getString("project")&&p.same(expected,output(model)))
    }
    private fun rigContinuation(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):JSONObject?{
        // Independent dirty work/receiver stamps prevent repeatedly opening
        // the same unsupported retained model. Temporary availability failures
        // remain retryable and a new acquired edition/updated source is new work.
        val receiver=p.digest(JSONObject().put("producer",pin.sha).put("namespace",pin.namespace).put("revision",pin.revision))
        val store=Store(c.applicationContext)
        try{
            store.writableDatabase.execSQL("CREATE TABLE IF NOT EXISTS rig_candidate_probes(source TEXT NOT NULL,receiver TEXT NOT NULL,source_updated INTEGER NOT NULL,due INTEGER NOT NULL,PRIMARY KEY(source,receiver)) WITHOUT ROWID")
        }finally{store.close()}
        val candidates=read(c){db->rows(db,"profile='E03' AND phase='finished' " +
            "AND NOT EXISTS(SELECT 1 FROM visual_reference_uses v WHERE v.source=work.id AND v.profile='E04') " +
            "AND NOT EXISTS(SELECT 1 FROM work active WHERE active.project=work.project AND active.phase NOT IN ('finished','unfinished','withdrawn')) " +
            "AND NOT EXISTS(SELECT 1 FROM rig_candidate_probes p WHERE p.source=work.id AND p.receiver=? AND p.source_updated=work.updated AND p.due>?)",
            arrayOf(receiver,System.currentTimeMillis().toString()),"updated DESC,id DESC","8")}
        for(prior in candidates){
            signal.throwIfCanceled()
            try{
                require(!prior.has("explicitBrief")&&!prior.has("requiredOriginal"))
                val selected=prior.getJSONObject("result");val job=checkNotNull(NexusGeometryJobs.read(c,selected.getString("job")))
                val model=checkNotNull(NexusGeometryJobs.result(c,job,signal,false))
                require(model.sha==selected.getString("sha")&&model.project==prior.getString("project"))
                val inspection=NexusAnimationGeneralRig.inspectRetained(c,pin,model,signal)
                val witness=NexusProjectRigReference.observation(model.sha,pin.sha,pin.namespace,pin.revision,inspection)
                return verifiedRigSource(c,prior,witness,signal).first
            }catch(e:OperationCanceledException){throw e}catch(_:Exception){
                signal.throwIfCanceled()
                val retry=Store(c.applicationContext)
                try{retry.writableDatabase.execSQL("INSERT OR REPLACE INTO rig_candidate_probes VALUES(?,?,?,?)",
                    arrayOf(prior.getString("id"),receiver,prior.getLong("updated"),System.currentTimeMillis()+60L*60*1000))}
                finally{retry.close()}
            }
        }
        return null
    }
    private fun dialogueContinuation(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):JSONObject?{
        val capacity=try{NexusVisualKnowledge.read(c,pin,signal){native->
            val info=JSONObject(native.request(JSONObject().put("method","nativeAnimationSequence").put("mode","inspect")
                .put("studioControls",true).put("expected",pin.revision).toString()))
            require(info.getString("schema")=="asterion.e04-window/1"&&info.getString("revision")==pin.revision&&info.getString("namespace")==pin.namespace&&!info.getBoolean("qualityAccepted")&&info.getInt("frames")>=4)
            info.getInt("contextCapacity").also{require(it>2)}
        }}catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();return null}
        var after=0L;var afterId=""
        while(true){
            val candidates=read(c){db->rows(db,"profile='E06' AND phase='finished' AND (updated>? OR (updated=? AND id>?)) " +
                "AND NOT EXISTS(SELECT 1 FROM visual_reference_uses v WHERE v.source=work.id AND v.profile='E04') " +
                "AND NOT EXISTS(SELECT 1 FROM work active WHERE active.project=work.project AND active.phase NOT IN ('finished','unfinished','withdrawn'))",
                arrayOf(after.toString(),after.toString(),afterId),"updated,id","24")}
            if(candidates.isEmpty())return null
            for(prior in candidates){
                signal.throwIfCanceled()
                val multi=prior.optJSONObject("projectSceneDialogue")
                val definition=prior.optJSONObject("originalVoiceIdentity")
                if(multi==null&&definition==null||prior.optBoolean("unresolvedClipping")||prior.optBoolean("unresolvedSilentPhrase"))continue
                try{
                    val clock=if(multi!=null){
                        require(prior.has("originalSceneQualification"));val result=prior.getJSONObject("result");val d=prior.getJSONObject("delivery")
                        val registry=NexusRegistry(c);val item=checkNotNull(registry.findLocation(d.getLong("location"),d.getString("sha")))
                        require(registry.retainedOutput(item)&&item.sha256==result.getString("sha")&&item.length==result.getLong("bytes"))
                        NexusOriginalAnimationDialogue.captureScene(c,prior.getString("project"),prior.getString("id"),multi,result,signal)
                    }else{
                        val source=exactOriginalVoiceWork(c,prior,checkNotNull(definition),signal)
                        NexusOriginalAnimationDialogue.capture(c,prior.getString("project"),prior.getString("id"),authoredBrief(prior),source,signal)
                    }
                    // A complete actual native clock must fit the current
                    // admitted visual context before a project is reserved.
                    NexusOriginalAnimationDialogue.shots(clock,24){NexusAnimationStudioPlan.directionMinimum(it,capacity-2)}
                    return clock
                }catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled()}
            }
            after=candidates.last().getLong("updated");afterId=candidates.last().getString("id")
        }
    }
    /** Do not assume same-project artwork depicts the spoken scene. Only a
     * verified original rendition of the exact manuscript and section that
     * explicitly includes the opening attributed utterance can condition it. */
    private fun dialogueVisualCompatible(voice:JSONObject,artwork:JSONObject):Boolean{
        val scene=voice.optJSONObject("projectSceneDialogue")
        val narrative=scene?.getJSONArray("turns")?.optJSONObject(0)?.optJSONObject("narrative")
            ?:voice.optJSONObject("projectNarrativeSpeaker")?:return false
        val context=artwork.optJSONObject("source")?:return false
        val literal=narrative.getString("literal")
        return artwork.optString("project")==voice.optString("project")&&context.optString("project")==voice.optString("project")&&
            context.optString("id")==narrative.getString("storyWork")&&context.optInt("section")==narrative.getInt("section")&&
            context.optJSONObject("source")?.optString("sha")==narrative.getJSONObject("source").getString("sha")&&
            literal.isNotBlank()&&context.optString("excerpt").contains(literal)
    }
    private fun dialogueVisualContinuation(c:Context,source:JSONObject,signal:CancellationSignal):JSONObject?{
        val voice=checkNotNull(load(c,source.getString("work")))
        var before=Long.MAX_VALUE;var beforeId=""
        while(true){
            signal.throwIfCanceled()
            val candidates=read(c){db->rows(db,"project=? AND profile IN ('E01','E02') AND phase='finished' AND (updated<? OR (updated=? AND id<?)) "+
                "AND NOT EXISTS(SELECT 1 FROM visual_reference_uses v WHERE v.source=work.id AND v.profile='E04')",
                arrayOf(source.getString("project"),before.toString(),before.toString(),beforeId),"updated DESC,id DESC","24")}
            if(candidates.isEmpty())return null
            for(artwork in candidates){
                signal.throwIfCanceled()
                if(!dialogueVisualCompatible(voice,artwork))continue
                try{return verifiedVisualSource(c,artwork,signal).first}
                catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled()}
            }
            before=candidates.last().getLong("updated");beforeId=candidates.last().getString("id")
        }
    }
    private fun lastAnimationAdaptedDialogue(c:Context):Boolean=read(c){db->
        db.rawQuery("SELECT CASE WHEN MAX(CASE WHEN sourceWork.profile='E06' THEN 1 ELSE 0 END)=1 THEN 'E06' ELSE 'other' END FROM visual_reference_uses v JOIN work applied ON applied.id=v.initiative JOIN work sourceWork ON sourceWork.id=v.source WHERE v.profile='E04' GROUP BY applied.id ORDER BY applied.updated DESC LIMIT 1",null).use{
            it.moveToFirst()&&it.getString(0)=="E06"
        }
    }
    private fun visualContinuation(c:Context,profile:String,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):JSONObject?{
        require(profile in setOf("E03","E04"))
        // A real selected learned input must be available before selecting
        // this work. No speculative reference request or unsupported job.
        try{NexusVisualKnowledge.read(c,pin,signal){native->
            if(profile=="E03")require(NexusGeometryProduction.edition(native,pin,1,true).referenceShape!=null)
            else {
                val layout=JSONObject(native.request(JSONObject().put("method","nativeAnimationSequence").put("mode","inspect")
                    .put("studioControls",true).put("expected",pin.revision).toString()))
                require(layout.getString("schema")=="asterion.e04-window/1"&&layout.getString("revision")==pin.revision&&
                    layout.getString("namespace")==pin.namespace&&!layout.getBoolean("qualityAccepted")&&
                    layout.getInt("frames")>=4&&layout.getInt("contextCapacity")>2)
            }
        }}catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled();return null}
        // Deterministic bounded ordered traversal, not a forever newest
        // page. Repeatedly reused or unavailable sources cannot starve the
        // other project opportunities. No entire Library media scan.
        var before=Long.MAX_VALUE;var beforeId=""
        while(true){
            signal.throwIfCanceled()
            val candidates=read(c){db->rows(db,"profile IN ('E01','E02') AND phase='finished' AND (updated<? OR (updated=? AND id<?)) " +
                "AND NOT EXISTS(SELECT 1 FROM visual_reference_uses v WHERE v.source=work.id AND v.profile=?) " +
                "AND NOT EXISTS(SELECT 1 FROM work active WHERE active.project=work.project AND active.phase NOT IN ('finished','unfinished','withdrawn'))",
                arrayOf(before.toString(),before.toString(),beforeId,profile),"updated DESC,id DESC","24")}
            if(candidates.isEmpty())return null
            for(prior in candidates){
                signal.throwIfCanceled()
                if(prior.has("explicitBrief")||prior.has("requiredOriginal"))continue
                try{return verifiedVisualSource(c,prior,signal).first}
                catch(e:OperationCanceledException){throw e}catch(_:Exception){signal.throwIfCanceled()}
            }
            before=candidates.last().getLong("updated");beforeId=candidates.last().getString("id")
        }
    }
    /** Adapt only an exact prior authored source with the actual domain
     * producer. No new ideation receipt, owner brief or preference claim. */
    internal fun derivedDirection(profile:String,excerpt:String):String{
        require(excerpt.isNotBlank())
        return when(profile){
            "E01","E02"->"Create a new original visual interpretation of this retained original story passage, preserving its actual setting and character direction.\n"+excerpt
            "E03"->"Construct an original editable model of the subject or environment described in this retained original story passage.\n"+excerpt
            "E04"->"Adapt this retained original passage into a coherent original animated scene, not an external reproduction.\n"+excerpt
            "E05"->"Develop a distinct new original composition from this earlier authored musical direction only. Do not reproduce its score, recording, lyrics or melody.\n"+excerpt
            "E06"->excerpt // actual literal authored prose, never read instructions aloud
            else->error("No independent source adaptation route")
        }
    }
    private fun validateDerivedSource(c:Context,w:JSONObject,signal:CancellationSignal){
        signal.throwIfCanceled()
        w.optJSONObject("projectSceneDialogue")?.let{scene->
            require(w.getString("profile")=="E06"&&!w.has("explicitBrief")&&!w.has("ideation")&&!w.has("source")&&!w.has("projectNarrativeSpeaker")&&
                w.getJSONObject("derivedOrigin").getString("schema")=="nexus.authored-original-adaptation/1"&&
                w.getJSONObject("derivedOrigin").getString("sourceDigest")==p.digest(scene)&&
                w.optString("project").ifBlank{scene.getString("project")}==scene.getString("project")&&w.getString("derivedBrief")==NexusOriginalSceneDialogue.script(scene))
            val turns=scene.getJSONArray("turns")
            for(i in 0 until turns.length()){
                signal.throwIfCanceled();val turn=turns.getJSONObject(i);val prior=checkNotNull(load(c,turn.getString("work")))
                require(prior.getString("phase")=="finished"&&prior.getString("profile")=="E06"&&prior.getString("project")==scene.getString("project")&&
                    p.same(prior.getJSONObject("projectNarrativeSpeaker"),turn.getJSONObject("narrative"))&&p.same(prior.getJSONObject("result"),turn.getJSONObject("source"))&&
                    p.same(prior.getJSONObject("originalVoiceIdentity"),turn.getJSONObject("voiceDefinition")))
                NexusOriginalSceneDialogue.currentTurn(c,turn)
            }
            return
        }
        w.optJSONObject("projectNarrativeSpeaker")?.let{source->
            require(w.getString("profile")=="E06"&&!w.has("explicitBrief")&&!w.has("ideation")&&!w.has("source")&&
                w.getJSONObject("derivedOrigin").getString("schema")=="nexus.authored-original-adaptation/1"&&
                w.getJSONObject("derivedOrigin").getString("sourceDigest")==p.digest(source)&&
                w.optString("project").ifBlank{source.getString("project")}==source.getString("project")&&
                w.getString("derivedBrief")==source.getString("literal"))
            val story=checkNotNull(load(c,source.getString("storyWork")))
            require(story.getString("phase")=="finished"&&story.getString("profile")=="E07"&&story.getString("project")==source.getString("project")&&
                !story.has("explicitBrief")&&!story.has("derivedBrief")&&story.has("selected")&&story.has("ideation")&&
                p.same(story.getJSONObject("result"),source.getJSONObject("source")))
            NexusOriginalNarrativeSpeaker.reopen(c,source,signal);return
        }
        w.optJSONObject("projectDialogueSource")?.let{source->
            require(w.getString("profile")=="E04"&&!w.has("explicitBrief")&&!w.has("ideation")&&!w.has("requiredOriginal")&&!w.has("source")&&
                !w.has("projectRigSource")&&
                w.getJSONObject("derivedOrigin").getString("schema")=="nexus.authored-original-adaptation/1"&&
                w.getJSONObject("derivedOrigin").getString("sourceDigest")==p.digest(source)&&
                w.optString("project").ifBlank{source.getString("project")}==source.getString("project")&&
                w.getString("derivedBrief")==NexusOriginalAnimationDialogue.direction(source))
            val prior=checkNotNull(load(c,source.getString("work")))
            require(prior.getString("phase")=="finished"&&prior.getString("profile")=="E06"&&prior.getString("project")==source.getString("project")&&
                !prior.has("explicitBrief")&&authoredBrief(prior)==source.getString("script")&&p.same(prior.getJSONObject("result"),source.getJSONObject("original")))
            if(prior.has("projectSceneDialogue")){
                val scene=prior.getJSONObject("projectSceneDialogue")
                require(source.getString("originalScene")==p.digest(scene)&&source.getString("sceneQualification")==p.digest(prior.getJSONObject("originalSceneQualification"))&&
                    source.getString("script")==NexusOriginalSceneDialogue.script(scene))
            }else if(prior.has("projectNarrativeSpeaker")){
                val original=prior.getJSONObject("projectNarrativeSpeaker")
                require(original.getString("literal")==authoredBrief(prior)&&p.same(NexusOriginalArtistVoice.characterIdentity(prior.getString("project"),original),prior.getJSONObject("originalVoiceIdentity")))
                NexusOriginalNarrativeSpeaker.current(c,original)
            }else require(!prior.has("derivedBrief")&&prior.has("ideation")&&prior.has("selected"))
            w.optJSONObject("projectVisualSource")?.let{visual->
                val artwork=checkNotNull(load(c,visual.getString("work")))
                require(w.getJSONObject("derivedOrigin").getString("visualSourceDigest")==p.digest(visual)&&
                    dialogueVisualCompatible(prior,artwork)&&p.same(verifiedVisualSource(c,artwork,signal).first,visual))
            }
            NexusOriginalAnimationDialogue.current(c,source);return
        }
        w.optJSONObject("projectCompositionSource")?.let{source->
            require(!w.has("explicitBrief")&&!w.has("ideation")&&!w.has("requiredOriginal")&&!w.has("source")&&
                w.getJSONObject("derivedOrigin").getString("sourceDigest")==p.digest(source)&&
                w.getString("derivedBrief")==NexusProjectCompositionReference.direction(source))
            projectCompositionOriginals(c,source,signal);return
        }
        w.optJSONObject("projectRigSource")?.let{source->
            require(!w.has("explicitBrief")&&!w.has("ideation")&&!w.has("requiredOriginal")&&!w.has("source")&&!w.has("projectVisualSource")&&
                w.getJSONObject("derivedOrigin").getString("schema")=="nexus.authored-original-adaptation/1"&&
                w.getJSONObject("derivedOrigin").getString("sourceDigest")==p.digest(source)&&
                w.getString("derivedBrief")== (w.optJSONObject("projectRigCycle")?.let{rigCycleDirection(source,it)}?:w.optJSONObject("projectRigDonor")?.let{NexusProjectRigDonor.direction(source,it)}?:NexusProjectRigReference.direction(source)))
            projectRigOriginal(c,w,signal)
            w.optJSONObject("projectRigDonor")?.let{proof->
                require(w.getString("derivedBrief")==NexusProjectRigDonor.direction(source,proof)&&
                    w.getJSONObject("derivedOrigin").getString("motionSourceDigest")==p.digest(proof))
                projectRigDonorOriginal(c,w,signal,false)
            }
            w.optJSONObject("projectRigCycle")?.let{proof->
                require(w.getJSONObject("derivedOrigin").getString("motionSourceDigest")==p.digest(proof))
                retainedRigCycle(c,w,signal)
            }
            return
        }
        w.optJSONObject("projectVisualSource")?.let{source->
            require(!w.has("explicitBrief")&&!w.has("ideation")&&!w.has("requiredOriginal")&&!w.has("source")&&
                w.getJSONObject("derivedOrigin").getString("schema")=="nexus.authored-original-adaptation/1"&&
                w.getJSONObject("derivedOrigin").getString("sourceDigest")==p.digest(source)&&
                w.optString("project").ifBlank{source.getString("project")}==source.getString("project")&&
                w.getString("derivedBrief")==NexusProjectVisualReference.direction(w.getString("profile"),source))
            val (proof,_)=verifiedVisualSource(c,checkNotNull(load(c,source.getString("work"))),signal)
            require(p.same(proof,source))
            return
        }
        require(!w.has("explicitBrief")&&!w.has("ideation")&&w.getJSONObject("derivedOrigin").getString("schema")=="nexus.authored-original-adaptation/1")
        val source=w.getJSONObject("source")
        val prior=checkNotNull(load(c,source.getString("id")))
        require(prior.getString("phase")=="finished"&&prior.getString("project")==source.getString("project")&&!prior.has("derivedBrief")&&
            !prior.has("explicitBrief")&&prior.has("selected")&&prior.has("ideation")&&p.same(prior.getJSONObject("result"),source.getJSONObject("source")))
        val project=w.optString("project").takeIf{it.isNotBlank()}?:source.getString("project")
        require(project==source.getString("project"))
        val profile=w.getString("profile")
        val excerpt=if(profile=="E05"){
            require(prior.getString("profile")=="E05")
            val mix=prior.getJSONObject("result").getJSONObject("mix")
            val registry=NexusRegistry(c);val row=checkNotNull(registry.findLocation(mix.getLong("location"),mix.getString("sha")))
            require(registry.retainedOutput(row)&&row.length==mix.getLong("bytes"))
            val plan=prior.getJSONObject("soundPlan");require(p.same(plan,source.getJSONObject("musicalPlan")))
            plan.getString("brief").also{require(it==authoredBrief(prior)&&!w.optBoolean("song"))}
        }else{
            require(prior.getString("profile")=="E07")
            val exact=prior.getJSONObject("result")
            val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content").appendPath("E07")
                .appendPath(exact.getString("id")).appendPath(exact.getString("file")).build()
            val (saved,file)=NexusIntegratedResults.resolve(c,uri)
            require(saved.sha==exact.getString("sha")&&saved.project==project)
            NexusIntegratedResults.verify(file,saved,signal)
            val draft=NexusWritingEditorial.open(c,saved,signal)
            draft.page(source.getInt("section")-1,source.getLong("page"),signal).text
        }
        require(excerpt==source.getString("excerpt")&&p.digest(excerpt)==source.getString("excerptSha"))
        require(w.getString("derivedBrief")==derivedDirection(profile,excerpt)&&
            w.getJSONObject("derivedOrigin").getString("sourceDigest")==p.digest(source))
    }
    /** A parked explicit source requirement has no native production
     * running. Keep that objective recoverable while another independent
     * project can use the specialist. Never multiply stalled autonomous
     * adventures or run another native job over an admitted one. */
    internal fun occupiesSpecialist(work:JSONObject,now:Long):Boolean{
        val phase=work.getString("phase")
        return phase!="paused"&&phase !in terminal&&
            !(work.has("objective")&&phase=="await-reference"&&work.optLong("due")>now)
    }
    private data class SchedulerMigration(val changed:Boolean,val pending:Boolean)
    private fun normalizeWorkPriority(c:Context,signal:CancellationSignal):SchedulerMigration{
        val store=Store(c);try{
            val db=store.writableDatabase;db.beginTransactionNonExclusive()
            try{
                val selected=db.rawQuery("SELECT id,body FROM work WHERE owner_explicit IS NULL ORDER BY id LIMIT 128",null).use{r->
                    buildList{while(r.moveToNext())add(r.getString(0) to JSONObject(r.getString(1)).has("explicitBrief"))}
                }
                for((id,explicit)in selected){signal.throwIfCanceled();db.execSQL("UPDATE work SET owner_explicit=? WHERE id=? AND owner_explicit IS NULL",arrayOf(if(explicit)1 else 0,id))}
                val pending=db.rawQuery("SELECT 1 FROM work WHERE owner_explicit IS NULL LIMIT 1",null).use{it.moveToFirst()}
                db.setTransactionSuccessful();return SchedulerMigration(selected.isNotEmpty(),pending)
            }finally{db.endTransaction()}
        }finally{store.close()}
    }
    /** The native jobs themselves remain independent WorkManager work.
     * Recovery visits a durable bounded slice of unresolved native jobs,
     * not a fresh in-memory list of every ongoing or paused project. */
    private fun recoverNativeWorkers(c:Context,signal:CancellationSignal):Boolean{
        val cursor=read(c){db->db.rawQuery("SELECT value FROM initiative_scheduler_cursor WHERE key='native-worker'",null).use{r->if(r.moveToFirst())r.getString(0)else ""}}
        val page=read(c){db->rows(db,"phase='native-worker' AND id>?",arrayOf(cursor),"id","64")}
        val store=Store(c)
        try{
            val db=store.writableDatabase
            for(work in page){
                signal.throwIfCanceled()
                if(objectiveCurrent(c,work))try{schedule(c,work.getString("id"))}catch(e:OperationCanceledException){throw e}
                catch(_:Exception){signal.throwIfCanceled()} // retry next full recovery sweep
            }
            val last=page.lastOrNull()?.getString("id")
            val more=last!=null&&db.rawQuery("SELECT 1 FROM work WHERE phase='native-worker' AND id>? LIMIT 1",arrayOf(last)).use{it.moveToFirst()}
            // A system interruption before this write replays an idempotent
            // scheduling slice. New jobs behind the cursor are admitted by
            // their normal dispatch path and the next full recovery sweep.
            db.execSQL("INSERT OR REPLACE INTO initiative_scheduler_cursor(key,value) VALUES('native-worker',?)",arrayOf(if(more)last else ""))
            return more
        }finally{store.close()}
    }
    private fun specialistOccupied(c:Context,profile:String,now:Long,signal:CancellationSignal):Boolean{
        var after=""
        while(true){
            val page=read(c){db->rows(db,"profile=? AND phase NOT IN ('finished','unfinished','withdrawn','paused') AND id>?",arrayOf(profile,after),"id","64")}
            if(page.isEmpty())return false
            for(work in page){signal.throwIfCanceled();if(occupiesSpecialist(work,now))return true}
            after=page.last().getString("id")
        }
    }
    /** Reconsider the actual completed novel and its working chronology.
     * Continuing indefinitely is not a production rule. This private
     * decision is retained per exact source and native ideator; changed
     * source/producer or owner direction remains independently eligible. */
    private fun worthwhileNovelContinuation(c:Context,source:JSONObject,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):Boolean {
        val key=p.digest(JSONObject().put("schema","nexus.original-continuation-intent/1").put("producer",pin.sha)
            .put("revision",pin.revision).put("work",source.getString("id"))
            .put("source",source.getJSONObject("source").getString("sha")).put("series",source.getString("seriesSha")))
        val stored=read(c){db->db.rawQuery("SELECT value FROM initiative_scheduler_cursor WHERE key=?",arrayOf("novel-continuation/"+key)).use{
            if(it.moveToFirst())JSONObject(it.getString(0))else null
        }}
        val receipt=stored?:nativeIdea(c,pin,
            "Assess this actual finished original novel's retained final passage. Would a distinct new volume serve a genuine further story development, rather than repeat an already complete ending? Return only 1 if there is a substantively meaningful continuation, or 0 if this work can remain complete and a new unrelated book should be invented. This is internal project-choice metadata only. Prior passage: "+
                NexusOriginalSeriesText.tail(source.getString("excerpt"),NexusIntegratedExecutables.writingWindow(c).first/5),signal)
        val choice=controlInteger(receipt,0)?.takeIf{it in 0..1}?:return false
        if(stored==null){
            val helper=Store(c.applicationContext)
            try{signal.throwIfCanceled();helper.writableDatabase.execSQL("INSERT OR REPLACE INTO initiative_scheduler_cursor(key,value) VALUES(?,?)",
                arrayOf("novel-continuation/"+key,p.canonical(receipt)))}finally{helper.close()}
        }
        return choice==1
    }

    private fun projectOpportunity(c:Context,profile:String):Boolean {
        val sources=when(profile){
            "E01","E02"->listOf("E07",profile)
            "E03"->listOf("E01","E02","E07")
            "E04"->listOf("E01","E02","E03","E06")
            "E05"->listOf("E05","E06")
            "E06"->listOf("E07","E06")
            "E07"->listOf("E07")
            else->emptyList()
        }
        if(sources.isEmpty())return false
        return read(c){db->
            db.rawQuery("""SELECT 1 FROM work s WHERE s.phase='finished' AND s.project IS NOT NULL
                AND s.profile IN (${sources.joinToString(","){"?"}}) AND json_type(s.body,'$.result')='object'
                AND NOT EXISTS(SELECT 1 FROM visual_reference_uses v WHERE v.source=s.id AND v.profile=?)
                AND NOT EXISTS(SELECT 1 FROM work w WHERE w.project=s.project AND w.profile=?
                    AND (w.phase NOT IN ('finished','unfinished','withdrawn','paused') OR json_extract(w.body,'$.source.id')=s.id))
                LIMIT 1""",(sources+listOf(profile,profile)).toTypedArray()).use{it.moveToFirst()}
        }
    }

    fun advance(c:Context,stop:()->Boolean):Boolean{
        if(stop())return false
        val app=c.applicationContext;val signal=CancellationSignal()
        val watcher=Thread{
            try{while(!Thread.currentThread().isInterrupted){if(stop()){signal.cancel();break};Thread.sleep(250)}}catch(_:InterruptedException){}
        }.apply{isDaemon=true;start()}
        try{
            val intensive=NexusInitiativePower.intensiveReady(app)
            fun recoverIndependent(operation:()->Boolean):Boolean=if(!intensive)false else try{operation()}
                catch(e:OperationCanceledException){throw e}catch(e:NexusPhoneBudget.NotReady){throw e}
                catch(_:Exception){signal.throwIfCanceled();false}catch(_:LinkageError){signal.throwIfCanceled();false}
            val designOffered=recoverIndependent{recoverDesignOffer(app,signal)}
            val motionOffered=recoverIndependent{recoverMotionOffer(app,signal)}
            val rigObserved=recoverIndependent{recoverRigCycleObservation(app,signal)}
            val rigIssued=recoverIndependent{recoverRigCycleKnowledge(app,signal)}
            val now=System.currentTimeMillis()
            val migration=normalizeWorkPriority(app,signal)
            val moreNative=recoverNativeWorkers(app,signal)
            // Exact owner instructions retain priority. An interrupted one-
            // time index migration is resumable and does not let an inferred
            // creative task overtake unknown historical owner instructions.
            for(priority in if(migration.pending||!intensive)listOf(1)else listOf(1,0)){
                var afterTime=Long.MIN_VALUE;var afterId=""
                while(true){
                    signal.throwIfCanceled()
                    val ready=read(app){db->rows(db,"owner_explicit=? AND phase NOT IN ('finished','unfinished','withdrawn','native-worker','paused') AND due<=? AND updated<=? AND (updated>? OR (updated=? AND id>?))",
                        arrayOf(priority.toString(),now.toString(),now.toString(),afterTime.toString(),afterTime.toString(),afterId),"updated,id","64")}
                    if(ready.isEmpty())break
                    for(work in ready){
                        afterTime=work.getLong("updated");afterId=work.getString("id")
                        if(!objectiveCurrent(app,work))continue
                        signal.throwIfCanceled()
                        val localSignal=CancellationSignal()
                        signal.setOnCancelListener(localSignal::cancel)
                        try{
                            checkInitiative(app,work.getString("id"),localSignal);NexusPhoneBudget.ready(app,localSignal)
                            val progressed=powerWatch(app,localSignal,work.getString("id")).use{
                                localSignal.throwIfCanceled()
                                when(work.getString("phase")){
                                    "idea"->ideate(app,work,localSignal);"workspace"->workspace(app,work)
                                    "dispatch"->dispatch(app,work,localSignal);"await-reference"->acquireReference(app,work,localSignal);"await-output"->observe(app,work,localSignal)
                                    else->error("Invalid original phase")
                                }
                            }
                            if(progressed)return true
                            // A missing reference or unfinished worker did not
                            // make the whole creative lane idle. Check another due
                            // project before ending this productive activation.
                        }catch(e:OperationCanceledException){
                            if(stop())signal.cancel()
                            signal.throwIfCanceled()
                            // This exact objective was paused/revised; other
                            // independent projects retain the enclosing work slice.
                        }catch(e:NexusPhoneBudget.NotReady){throw e}
                        catch(e:Exception){
                            val current=load(app,work.getString("id"))
                            if(current!=null&&current.optLong("controlRevision")==work.optLong("controlRevision")&&current.getString("phase") !in terminal&&current.getString("phase")!="paused"){
                                val failures=current.optInt("failures")+1;current.put("failures",failures)
                                try{delay(app,current,e.message.orEmpty().take(500),1L shl failures.coerceAtMost(6))}
                                catch(cancel:OperationCanceledException){signal.throwIfCanceled()}
                            }
                        }finally{signal.setOnCancelListener(null)}
                    }
                }
            }
            if(migration.pending)return true
            if(!NexusInitiativePower.intensiveReady(app))return migration.changed||moreNative
            // Concrete compatible project opportunities take precedence over
            // ungrounded initiation. Equally ready independent domains are
            // not rotated by a production counter, previous date or quota.
            val seed=UUID.randomUUID().toString()
            val available=profiles.filter{profile->!specialistOccupied(app,profile,System.currentTimeMillis(),signal)}
                .map{profile->profile to projectOpportunity(app,profile)}
                .sortedWith(compareByDescending<Pair<String,Boolean>>{it.second}.thenBy{p.digest(seed+it.first)})
            for((profile,continuationOpportunity) in available){
                if(!NexusInitiativePower.intensiveReady(app))return false
                val pin=try{producer(app,profile,signal)}catch(e:OperationCanceledException){throw e}catch(_:Exception){continue}
                val ideation=try{producer(app,"E07",signal)}catch(e:OperationCanceledException){throw e}catch(_:Exception){null}
                val preference=preference(app,profile)
                // No mandatory alternating taste/exploration schedule.
                // Absence of supporting preference evidence leaves creation
                // free; native ideation always considers its own alternative.
                val features=preference.getJSONArray("features")
                val explore=(0 until features.length()).none{i->features.getJSONObject(i).optDouble("confidence",0.0)>0.0}
                val new=JSONObject().put("id",UUID.randomUUID().toString()).put("profile",profile).put("phase","idea").put("due",0L)
                    .put("producer",NexusPrivateReviewSource.uri(app,pin).toString())
                    .put("ideas",JSONArray()).put("preference",preference).put("explore",explore)
                ideation?.let{new.put("ideation",NexusPrivateReviewSource.uri(app,it).toString())}
                if(profile=="E05"){
                    val sung=if(ideation==null)false else try{producer(app,"E06",signal);true}catch(e:OperationCanceledException){throw e}catch(_:Exception){false}
                    new.put("song",sung)
                }
                // Independent exploration is not solely an emergency
                // fallback. Give specialized learned producers ordinary
                // opportunities to originate without the writing engine.
                // A fresh E05 work with an acquired writer and voice was
                // previously always consumed by prepareSpecialist(), which
                // intentionally produces an acoustic-only proposal and clears
                // the song flag. Let the independent concept actually choose
                // vocal versus instrumental form on that available route.
                // With no compatible vocal route, E05 still originates by
                // its own acquired acoustic capability.
                if(!continuationOpportunity&&!(profile=="E05"&&new.optBoolean("song"))&&
                    (prepareSpecialist(app,new,pin,signal)||prepareIndependentExpression(app,new,pin,signal))){put(app,new);return true}
                if(profile in setOf("E01","E02")&&continuationOpportunity){
                    specialistCharacterContinuation(app,profile,pin,signal)?.let{(design,character)->
                        new.put("requestedProject",design.getString("project")).put("characterDesign",design)
                        if(prepareSpecialist(app,new,pin,signal,character=character)){put(app,new);return true}
                        new.remove("characterDesign");new.remove("requestedProject")
                    }
                }
                if(profile in setOf("E01","E02")&&ideation==null&&continuationOpportunity){
                    specialistVisualContinuation(app,profile,pin,signal)?.let{source->
                        new.put("requestedProject",source.getString("project"))
                        if(prepareSpecialist(app,new,pin,signal,continuity=source)){put(app,new);return true}
                        new.remove("requestedProject")
                    }
                }
                if(profile=="E05"&&continuationOpportunity){
                    specialistAcousticContinuation(app,signal)?.let{source->
                        new.put("requestedProject",source.getString("project"))
                        if(prepareSpecialist(app,new,pin,signal,continuity=source)){put(app,new);return true}
                        new.remove("requestedProject")
                    }
                }
                if(profile in setOf("E01","E02")&&(ideation==null||continuationOpportunity)){
                    compositionContinuation(app,profile,signal)?.let{source->
                        val title=source.getJSONObject("context").getString("excerpt").lineSequence().first{it.isNotBlank()}.trim().take(80)
                        new.remove("ideation")
                        new.put("projectCompositionSource",source).put("derivedBrief",NexusProjectCompositionReference.direction(source))
                            .put("derivedOrigin",JSONObject().put("schema","nexus.authored-original-adaptation/1")
                                .put("sourceDigest",p.digest(source)).put("ownerAuthored",false).put("newNativeIdeation",false))
                            .put("title",title).put("workspaceName",title+" · "+new.getString("id").take(8)).put("phase","workspace")
                        validateDerivedSource(app,new,signal);put(app,new);return true
                    }
                }
                if(profile in setOf("E03","E04")&&(ideation==null||continuationOpportunity)){
                    fun admitDialogue():Boolean{
                        val source=dialogueContinuation(app,pin,signal)?:return false
                        val title=source.getString("script").lineSequence().first{it.isNotBlank()}.trim().take(80)
                        new.remove("ideation")
                        new.put("projectDialogueSource",source).put("derivedBrief",NexusOriginalAnimationDialogue.direction(source))
                            .put("derivedOrigin",JSONObject().put("schema","nexus.authored-original-adaptation/1")
                                .put("sourceDigest",p.digest(source)).put("ownerAuthored",false).put("newNativeIdeation",false))
                        dialogueVisualContinuation(app,source,signal)?.let{visual->
                            new.put("projectVisualSource",visual);new.getJSONObject("derivedOrigin").put("visualSourceDigest",p.digest(visual))
                        }
                        new
                            .put("title",title).put("workspaceName",title+" · "+new.getString("id").take(8)).put("phase","workspace")
                        validateDerivedSource(app,new,signal);put(app,new);return true
                    }
                    val dialogueFirst=profile=="E04"&&!lastAnimationAdaptedDialogue(app)
                    if(dialogueFirst&&admitDialogue())return true
                    if(profile=="E04")rigContinuation(app,pin,signal)?.let{source->
                        val title=source.getString("brief").lineSequence().first{it.isNotBlank()}.trim().take(80)
                        new.remove("ideation")
                        new.put("projectRigSource",source)
                        val cycle=selectProjectRigCycle(app,new,pin,signal)
                        val donor=if(cycle==null)selectRigDonor(app,source,pin,signal)else null
                        new.put("derivedBrief",cycle?.let{rigCycleDirection(source,it)}?:donor?.let{NexusProjectRigDonor.direction(source,it)}?:NexusProjectRigReference.direction(source))
                            .put("derivedOrigin",JSONObject().put("schema","nexus.authored-original-adaptation/1")
                                .put("sourceDigest",p.digest(source)).put("ownerAuthored",false).put("newNativeIdeation",false).apply{(cycle?:donor)?.let{put("motionSourceDigest",p.digest(it))}})
                        donor?.let{new.put("projectRigDonor",it)}
                        cycle?.let{new.put("projectRigCycle",it)}
                        new
                            .put("title",title).put("workspaceName",title+" · "+new.getString("id").take(8)).put("phase","workspace")
                        validateDerivedSource(app,new,signal);put(app,new);return true
                    }
                    val source=visualContinuation(app,profile,pin,signal)
                    if(source!=null){
                        val title=source.getString("brief").lineSequence().first{it.isNotBlank()}.trim().take(80)
                        new.remove("ideation")
                        new.put("projectVisualSource",source).put("derivedBrief",NexusProjectVisualReference.direction(profile,source))
                            .put("derivedOrigin",JSONObject().put("schema","nexus.authored-original-adaptation/1")
                                .put("sourceDigest",p.digest(source)).put("ownerAuthored",false).put("newNativeIdeation",false))
                            .put("title",title).put("workspaceName",title+" · "+new.getString("id").take(8)).put("phase","workspace")
                        validateDerivedSource(app,new,signal);put(app,new);return true
                    }
                    if(profile=="E04"&&!dialogueFirst&&admitDialogue())return true
                }
                if(profile=="E05"&&new.optBoolean("song")&&ideation!=null){
                    val lastSong=read(app){rows(it,"profile='E05' AND phase IN ('finished','unfinished')",emptyArray(),"updated DESC","24")}.firstOrNull{it.optBoolean("song")}
                    if(lastSong?.has("projectDuetSeed")!=true)duetContinuation(app,signal)?.let{source->
                        val title=if(source.optBoolean("parallel"))"Original a-cappella duet" else "Original alternating duet"
                        new.put("projectDuetSeed",source).put("title",title).put("workspaceName",title+" · "+new.getString("id").take(8)).put("phase","workspace")
                        put(app,new);return true
                    }
                }
                val singerProject=if(profile=="E05"&&new.optBoolean("song")&&ideation!=null)originalSingerProject(app,pin,signal)else null
                val shouldContinue=ideation==null||continuationOpportunity
                var context:JSONObject?=null
                if(profile=="E06"&&shouldContinue){
                    val last=lastVoiceContinuation(app)
                    fun admitScene():Boolean{
                        val scene=sceneDialogueContinuation(app,signal)?:return false
                        new.remove("ideation")
                        new.put("projectSceneDialogue",scene).put("derivedBrief",NexusOriginalSceneDialogue.script(scene))
                            .put("derivedOrigin",JSONObject().put("schema","nexus.authored-original-adaptation/1")
                                .put("sourceDigest",p.digest(scene)).put("ownerAuthored",false).put("newNativeIdeation",false))
                            .put("title","Original scene dialogue").put("workspaceName","Original scene dialogue · "+new.getString("id").take(8)).put("phase","workspace")
                        validateDerivedSource(app,new,signal);put(app,new);return true
                    }
                    if(last!="scene"&&last!="narrative"&&admitScene())return true
                    val preferNarrative=last!="narrative"
                    if(!preferNarrative)context=continuation(app,profile,signal,derivedOnly=ideation==null)
                    if(last=="narrative"&&context==null&&admitScene())return true
                    if(preferNarrative||context==null)narrativeSpeakerContinuation(app,signal)?.let{source->
                        val actor=source.getJSONObject("character");val title=actor.getString("speaker")+" · Original utterance"
                        new.remove("ideation")
                        new.put("projectNarrativeSpeaker",source).put("derivedBrief",source.getString("literal"))
                            .put("derivedOrigin",JSONObject().put("schema","nexus.authored-original-adaptation/1")
                                .put("sourceDigest",p.digest(source)).put("ownerAuthored",false).put("newNativeIdeation",false))
                            .put("title",title).put("workspaceName",title+" · "+new.getString("id").take(8)).put("phase","workspace")
                        validateDerivedSource(app,new,signal);put(app,new);return true
                    }
                }
                if(shouldContinue)(context?:singerProject?:continuation(app,profile,signal,derivedOnly=ideation==null,
                    accepts={source->profile!="E07"||worthwhileNovelContinuation(app,source,pin,signal)}))?.let{context->
                    new.put("source",context)
                    if(profile in setOf("E01","E02")){
                        val identity=context.optJSONObject("workingIdentity")
                        if(identity!=null){
                            val project=context.getString("project");val source=context.getJSONObject("source")
                            val name=identity.getString("identity");val scope=identity.getString("scope");val parser=identity.getString("parser")
                            val witness=NexusOriginalStoryState.witnesses(app,project,source.getString("sha"),name,scope,parser,0,1,context.getInt("section")).single()
                            val key=p.digest(JSONObject().put("project",project).put("identity",name).put("scope",scope))
                            val design=JSONObject().put("project",project).put("storyWork",context.getString("id")).put("storySha",source.getString("sha"))
                                .put("storySection",context.getInt("section")).put("identity",name).put("scope",scope).put("parser",parser).put("identityKey",key).put("claimWitnessSha",p.digest(witness))
                                .put("designInstruction","Create a single primary original character design for $name in this established fictional project; distinguish the subject clearly, preserve the observed story identity, and do not depict an external character. This is the author's intended local working design, not recognition evidence.")
                            val primary=read(app){db->rows(db,"project=? AND phase='finished'",arrayOf(project))}.any{
                                it.optJSONObject("characterDesign")?.optString("identityKey")==key&&
                                    it.getJSONObject("characterDesign").optString("designRole")!="source-conditioned-variant"
                            }
                            if(primary){
                                val existing=NexusOriginalCharacterDesign.workingKnowledge(app,project,key,signal)
                                if(existing==null||!NexusVisualKnowledge.accepts(existing,profile)){
                                    // Do not recreate an unconditioned primary merely because
                                    // its exact working Knowledge is not yet materialized.
                                    pendingVariant(app,design,"Exact working original Character not selectable",existing)
                                    new.remove("source")
                                }else{
                                    val exact=NexusKnowledgeFiles.requireStudySelection(app,existing)
                                    val primarySha=existing.getJSONObject("originalProjectIdentity").getString("outputSha")
                                    val roster=NexusArtworkKnowledge.localizerOriginals(app,existing,signal)?.second?:emptySet()
                                    val exports=existing.optJSONObject("signedCapabilities")?.optJSONArray("exports")?:JSONArray()
                                    val typed=(0 until exports.length()).any{exports.getString(it)=="character.appearance"}
                                    val mode=when{
                                        primarySha in roster&&roster.size>=2->"direct-multi-view-reference"
                                        primarySha in roster&&typed->"typed-single-source-appearance"
                                        else->null
                                    }
                                    if(mode==null){
                                        pendingVariant(app,design,"No acquired exact direct multi-view or typed single-source appearance route",existing)
                                        new.remove("source")
                                    }else{
                                        design.put("designRole","source-conditioned-variant").put("workingCondition",mode).put("primaryOriginalSha",primarySha)
                                            .put("workingKnowledge",JSONObject().put("uri",NexusPrivateReviewSource.uri(app,exact).toString()).put("manifest",existing.getString("manifestChunk")))
                                            .put("designInstruction","Create a new original view of $name in this established fictional project, using the exact retained Character design as visual conditioning. Do not copy the original composition or claim independent identity verification.")
                                        validateDesignSource(app,design,signal);new.put("characterDesign",design)
                                    }
                                }
                            }else{
                                design.put("designRole","primary")
                                validateDesignSource(app,design,signal);new.put("characterDesign",design)
                            }
                        }
                    }
                }
                if(ideation==null){
                    val source=new.optJSONObject("source")
                    if(source==null){
                        if(prepareSpecialist(app,new,pin,signal)||prepareIndependentExpression(app,new,pin,signal)){put(app,new);return true}
                        continue
                    }
                    val excerpt=source.getString("excerpt")
                    if(excerpt.isBlank())continue
                    val title=excerpt.lineSequence().firstOrNull{it.isNotBlank()}?.trim()?.take(80)?:continue
                    new.put("derivedBrief",derivedDirection(profile,excerpt))
                        .put("derivedOrigin",JSONObject().put("schema","nexus.authored-original-adaptation/1")
                            .put("sourceDigest",p.digest(source)).put("ownerAuthored",false).put("newNativeIdeation",false))
                        .put("title",title).put("workspaceName",title+" · "+new.getString("id").take(8)).put("phase","workspace")
                    validateDerivedSource(app,new,signal)
                }
                put(app,new);return true
            }
            return designOffered||motionOffered||rigObserved||rigIssued||migration.changed||moreNative
        }finally{watcher.interrupt()}
    }
}
class NexusOriginalProductionWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val id=inputData.getString("id")?:return Result.failure()
        return try{
            val c=applicationContext
            val manager=c.getSystemService(NotificationManager::class.java)
            val channel="nexus-original-production"
            manager.createNotificationChannel(NotificationChannel(channel,"Original creative work",NotificationManager.IMPORTANCE_LOW))
            val notification=Notification.Builder(c,channel).setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Asterion original creative work").setContentText("Developing a retained original project").setOngoing(true).build()
            // Some Android states prohibit foreground promotion. A normal
            // bounded WorkManager turn can still retain resumable progress.
            runCatching{setForegroundAsync(ForegroundInfo(1+(id.hashCode() and 0x3fffffff),notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)).get()}
            signal.throwIfCanceled()
            NexusOriginalInitiative.execute(c,id,signal);Result.success()
        }catch(e:Exception){if(isStopped)Result.failure()else Result.retry()}
    }
}
