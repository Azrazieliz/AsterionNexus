package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import org.json.JSONObject

/** Exact new teaching evidence can wake an already owner-enabled local
 * Creator campaign. No library scan, repeated old lesson, external model
 * or permission to rewrite Knowledge is implied by this queue. */
internal object NexusCreatorAutoStudy {
    private val p=NexusCorpusProtocol
    // Scheduling identity only, not a model or numerical parent's SHA. An
    // unsuccessful exact source may be reconsidered once a real parent has
    // subsequently acquired competence, never repeatedly from no parent.
    internal val unacquiredScope=p.digest("nexus.creator-unacquired-source-experiment/1")
    internal fun experimentScope(parent:String?,freshAllowed:Boolean):String?=
        parent?.takeIf(p.sha::matches)?:unacquiredScope.takeIf{parent==null&&freshAllowed}
    private data class Entry(val sha:String,val namespace:String,val revision:String,val profile:String,val family:String?,val term:String?)
    private class Queue(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-creator-new-verified-study.db",null,4){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE evidence(sha TEXT PRIMARY KEY, namespace TEXT NOT NULL, revision TEXT NOT NULL, profile TEXT NOT NULL, offered INTEGER NOT NULL, attempted INTEGER NOT NULL DEFAULT 0, family TEXT, term TEXT, nextAt INTEGER NOT NULL DEFAULT 0, lastCourse TEXT, outcome TEXT NOT NULL DEFAULT 'pending')")
            db.execSQL("CREATE INDEX evidence_pending ON evidence(attempted,nextAt,offered,sha)")
            db.execSQL("CREATE TABLE rejected(source TEXT NOT NULL,parent TEXT NOT NULL,course TEXT NOT NULL,PRIMARY KEY(source,parent)) WITHOUT ROWID")
            createIntake(db)
        }
        private fun createIntake(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE IF NOT EXISTS teaching_frontier(slot INTEGER PRIMARY KEY CHECK(slot=1),ordinal INTEGER NOT NULL)")
            db.execSQL("INSERT OR IGNORE INTO teaching_frontier VALUES(1,0)")
            db.execSQL("CREATE TABLE IF NOT EXISTS teaching_pending(sha TEXT PRIMARY KEY,namespace TEXT NOT NULL,profile TEXT NOT NULL,ordinal INTEGER NOT NULL,nextAt INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE INDEX IF NOT EXISTS teaching_pending_due ON teaching_pending(nextAt,ordinal)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            require(oldVersion in 1..3&&newVersion==4)
            if(oldVersion==3){createIntake(db);return}
            if(oldVersion==1){db.execSQL("ALTER TABLE evidence ADD COLUMN family TEXT");db.execSQL("ALTER TABLE evidence ADD COLUMN term TEXT")}
            db.execSQL("ALTER TABLE evidence ADD COLUMN nextAt INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE evidence ADD COLUMN lastCourse TEXT")
            db.execSQL("ALTER TABLE evidence ADD COLUMN outcome TEXT NOT NULL DEFAULT 'pending'")
            // Old attempted bits are not independently reviewed outcomes.
            // Preserve their suppression rather than invent acceptance or
            // blindly retrain an unknown historical experiment.
            db.execSQL("UPDATE evidence SET outcome='historical-attempt' WHERE attempted=1")
            db.execSQL("DROP INDEX evidence_pending")
            db.execSQL("CREATE INDEX evidence_pending ON evidence(attempted,nextAt,offered,sha)")
            db.execSQL("CREATE TABLE rejected(source TEXT NOT NULL,parent TEXT NOT NULL,course TEXT NOT NULL,PRIMARY KEY(source,parent)) WITHOUT ROWID")
            createIntake(db)
        }
        fun frontier():Long=readableDatabase.rawQuery("SELECT ordinal FROM teaching_frontier WHERE slot=1",null).use{q->check(q.moveToFirst());q.getLong(0)}
        fun discover(rows:List<NexusResultIndex.TeachingChange>,eligible:Set<String>){
            if(rows.isEmpty())return
            val db=writableDatabase;db.beginTransactionNonExclusive()
            try{
                for(row in rows)if(row.sha in eligible)db.execSQL("""INSERT OR IGNORE INTO teaching_pending(sha,namespace,profile,ordinal)
                    SELECT ?,?,?,? WHERE NOT EXISTS(SELECT 1 FROM evidence WHERE sha=?)""",arrayOf(row.sha,row.namespace,row.profile,row.ordinal,row.sha))
                db.execSQL("UPDATE teaching_frontier SET ordinal=max(ordinal,?) WHERE slot=1",arrayOf(rows.last().ordinal))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        /** The construction writer stages this hint before committing its
         * exact proof. It must not be lost if the index already advanced or
         * the process exits before WorkManager enrollment. Ordinal zero is
         * an event, not an accepted lesson or a publication cursor. */
        fun stageConstruction(namespace:String,sha:String,profile:String){
            require(p.uuid.matches(namespace)&&p.sha.matches(sha)&&profile in setOf("K01","K02","K03","K04","K05","K06"))
            writableDatabase.execSQL("""INSERT OR IGNORE INTO teaching_pending(sha,namespace,profile,ordinal)
                SELECT ?,?,?,0 WHERE NOT EXISTS(SELECT 1 FROM evidence WHERE sha=?)""",arrayOf(sha,namespace,profile,sha))
        }
        fun pending():NexusResultIndex.TeachingChange?=readableDatabase.rawQuery("SELECT ordinal,namespace,sha,profile FROM teaching_pending WHERE nextAt<=? ORDER BY ordinal LIMIT 1",
            arrayOf(System.currentTimeMillis().toString())).use{q->if(q.moveToFirst())NexusResultIndex.TeachingChange(q.getLong(0),q.getString(1),q.getString(2),q.getString(3))else null}
        fun constructionReady(sha:String){writableDatabase.execSQL("UPDATE teaching_pending SET nextAt=0 WHERE sha=?",arrayOf(sha))}
        fun discharge(sha:String){writableDatabase.delete("teaching_pending","sha=?",arrayOf(sha))}
        fun postpone(sha:String){writableDatabase.execSQL("UPDATE teaching_pending SET nextAt=? WHERE sha=?",arrayOf(System.currentTimeMillis()+86_400_000L,sha))}
        fun offer(pin:NexusPrivateReviewSource.Binding,source:String=pin.sha,family:String?=null,term:String?=null){
            writableDatabase.insertWithOnConflict("evidence",null,ContentValues().apply{
                put("sha",source);put("namespace",pin.namespace);put("revision",pin.revision);put("profile",pin.profile);put("offered",System.currentTimeMillis());put("family",family);put("term",term)
            },SQLiteDatabase.CONFLICT_IGNORE)
        }
        fun next(parent:String):Entry?=readableDatabase.rawQuery(
            "SELECT sha,namespace,revision,profile,family,term FROM evidence WHERE attempted=0 AND nextAt<=? AND NOT EXISTS(SELECT 1 FROM rejected WHERE source=evidence.sha AND parent=?) ORDER BY offered,sha LIMIT 1",
            arrayOf(System.currentTimeMillis().toString(),parent)
        ).use{r->if(r.moveToFirst())Entry(r.getString(0),r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5))else null}
        fun resolved(sha:String,outcome:String){
            require(p.sha.matches(sha)&&outcome in setOf("accepted","superseded"))
            writableDatabase.execSQL("UPDATE evidence SET attempted=1,outcome=? WHERE sha=?",arrayOf(outcome,sha))
        }
        fun defer(sha:String,reason:String){
            require(p.sha.matches(sha)&&reason in setOf("source-unavailable","not-admitted"))
            writableDatabase.execSQL("UPDATE evidence SET nextAt=?,outcome=? WHERE sha=? AND attempted=0",
                arrayOf(System.currentTimeMillis()+900_000L,reason,sha))
        }
        fun complete(sha:String,id:String,parent:String,outcome:String){
            require(p.sha.matches(sha)&&p.uuid.matches(id)&&p.sha.matches(parent))
            require(outcome in setOf("accepted","regressed","deferred"))
            // Exactly one signed course outcome, even if the worker dies
            // after committing its native ledger but before its callback.
            val values=ContentValues().apply{
                put("lastCourse",id);put("outcome",outcome)
                when(outcome){
                    "accepted"->put("attempted",1)
                    "regressed"->put("nextAt",0L)
                    else->put("nextAt",System.currentTimeMillis()+900_000L)
                }
            }
            val db=writableDatabase
            db.beginTransaction()
            try{
                val changed=db.update("evidence",values,"sha=? AND attempted=0 AND (lastCourse IS NULL OR lastCourse<>?)",arrayOf(sha,id))
                if(changed>0&&outcome=="regressed")db.insertWithOnConflict("rejected",null,ContentValues().apply{
                    put("source",sha);put("parent",parent);put("course",id)
                },SQLiteDatabase.CONFLICT_IGNORE)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }

    /** The signed laboratory's actual independent holdout, never queue
     * admission, decides whether the course improved. A negative comparison
     * retains the existing numerical edition; a genuinely different acquired
     * parent may revisit the same still-current source later. */
    fun noteCompletion(c:Context,status:JSONObject){
        if(status.optString("profile")!="E09"||status.optString("phase")!="complete")return
        val source=status.optString("creatorAutoEvidenceSha").takeIf(p.sha::matches)?:return
        val parent=experimentScope(status.optJSONObject("creatorAutoCourseFocus")?.optString("parentRequest"),
            status.optBoolean("creatorFreshSourceCourse"))?:return
        val id=status.optString("id").takeIf(p.uuid::matches)?:return
        val accepted=NexusSelfTraining.creatorAlreadyStudied(c,source)
        val outcome=when{
            accepted->"accepted"
            status.has("fullCreatorComparison")&&status.has("fullCreatorImproved")&&!status.optBoolean("fullCreatorImproved")->"regressed"
            else->"deferred"
        }
        Queue(c).use{it.complete(source,id,parent,outcome)}
    }
    /** Called only after the existing verifier has checked the exact source
     * and confirmed it provides an independently admissible native lesson. */
    fun offer(c:Context,pin:NexusPrivateReviewSource.Binding,s:CancellationSignal){
        if(pin.kind!="knowledge"||!p.sha.matches(pin.sha)||!NexusSelfTraining.creatorFutureAllowed(c))return
        if(!NexusCreatorLabFeedback.eligibleExactTeaching(c,pin,s))return
        s.throwIfCanceled()
        Queue(c).use{it.offer(pin)}
        wake(c,s)
    }
    fun offerTaxonomy(c:Context,pin:NexusPrivateReviewSource.Binding,family:String,term:String,s:CancellationSignal){
        if(pin.kind!="first"||pin.profile!="K07"||!NexusSelfTraining.creatorFutureAllowed(c))return
        val pair=NexusCreatorTaxonomyLessons.exact(c,pin,family,term,s)?:return
        val source=pair.getString("sourceSha256")
        if(NexusSelfTraining.creatorAlreadyStudied(c,source))return
        if(NexusCreatorTaxonomyLessons.heldout(c,s,pair)==null)return
        s.throwIfCanceled()
        Queue(c).use{it.offer(pin,source,family,term)}
        wake(c,s)
    }
    /** Journal an exact eligible-profile candidate independently of its
     * numerical permission. Future learning remains governed entirely by
     * the existing owner-enabled course, native verifier and separate test.
     * This hint grants no authority, and never enters a training pair. */
    fun stageConstruction(c:Context,namespace:String,sha:String,profile:String){
        Queue(c).use{it.stageConstruction(namespace,sha,profile)}
    }
    fun constructionReady(c:Context,sha:String,s:CancellationSignal){
        Queue(c).use{it.constructionReady(sha)}
        if(NexusSelfTraining.creatorFutureAllowed(c))wake(c,s)
    }
    fun wake(c:Context,s:CancellationSignal){s.throwIfCanceled();NexusInitiativeWorker.nudge(c,"improvement")}

    /** Recover old verified construction sources which predate enabling the
     * existing Creator Train policy or whose feedback worker was interrupted.
     * This bounded receipt slice never invents an attributed teaching pair. */
    private fun recoverTeaching(c:Context,queue:Queue,s:CancellationSignal):Boolean{
        s.throwIfCanceled()
        val row=queue.pending()
        if(row!=null){
            try{
                if(NexusSelfTraining.creatorAlreadyStudied(c,row.sha))queue.discharge(row.sha)
                else {
                    val current=NexusKnowledgeFiles.current(c,row.namespace)
                    if(current==null)queue.postpone(row.sha)
                    else {
                        val pin=NexusKnowledgeFiles.binding(current)
                        if(pin.sha!=row.sha||pin.profile!=row.profile)queue.discharge(row.sha)
                        else if(NexusCreatorLabFeedback.eligibleExactTeaching(c,pin,s)){
                            if(!NexusSelfTraining.creatorFutureAllowed(c))return false
                            queue.offer(pin)
                            queue.discharge(row.sha)
                        }else queue.postpone(row.sha)
                    }
                }
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(pressure:NexusPhoneBudget.NotReady){throw pressure}
            catch(failure:Exception){s.throwIfCanceled();queue.postpone(row.sha)}
            return true
        }
        val after=queue.frontier()
        val rows=NexusResultIndex.teachingChanges(c,after,32,true)
        if(rows.isEmpty())return false
        val eligible=rows.filter{row->s.throwIfCanceled();p.sha.matches(row.sha)&&NexusCreatorLabFeedback.retainedConstructionPresent(c,row.sha)}.mapTo(hashSetOf()){it.sha}
        queue.discover(rows,eligible)
        return true
    }

    /** Ordinary idle continuation, not a second training authority. Only the
     * verified retained source and the already enabled Creator course are
     * eligible. A started course is not an accepted improvement. */
    @Synchronized fun advance(c:Context,s:CancellationSignal):Boolean{
        if(!NexusInitiativePower.intensiveReady(c)||!NexusSelfTraining.creatorFutureAllowed(c))return false
        val status=NexusSelfTraining.status(c,"E09")?:return false
        noteCompletion(c,status)
        Queue(c).use{queue->
            if(status.optString("phase")!="complete"){
                NexusSelfTraining.recoverCreatorAutomatic(c)
                return false
            }
            s.throwIfCanceled()
            val acquired=NexusIntegratedExecutables.acquisition(c,"E09")?.optString("requestSha256")
            val fresh=NexusSelfTraining.creatorFreshSourceAllowed(c)
            val parent=experimentScope(acquired,fresh)?:return false
            if(NexusIntegratedExecutables.focus(c,"E09")!=null||NexusIntegratedExecutables.expansion(c,"E09")!=null)return false
            // Missing independent constructor incidence is a property of the
            // exact retained request, not of each queued lesson. Wait for a
            // genuinely different parent instead of cycling the entire queue.
            if(status.optJSONObject("creatorDeferredEvidence")?.let{
                it.optString("condition")=="constructor-incidence"&&it.optString("parentRequest")==parent
            }==true)return false
            val row=queue.next(parent)?:return recoverTeaching(c,queue,s)
            if(NexusSelfTraining.creatorAlreadyStudied(c,row.sha)){queue.resolved(row.sha,"accepted");return true}
            if(row.profile=="K07"){
                val family=checkNotNull(row.family);val term=checkNotNull(row.term)
                val catalog=NexusK07Transfer.catalogs(c,s).singleOrNull{it.optString("namespace")==row.namespace}
                if(catalog==null){queue.defer(row.sha,"source-unavailable");return true}
                val pin=NexusFirstFiles.binding(catalog)
                val current=NexusCreatorTaxonomyLessons.exact(c,pin,family,term,s)
                if(current==null){queue.defer(row.sha,"source-unavailable");return true}
                if(current.optString("sourceSha256")!=row.sha){queue.resolved(row.sha,"superseded");return true}
                if(!NexusSelfTraining.creatorFutureAllowed(c))return false
                if(NexusSelfTraining.startCreatorFromEvidence(c,pin,row.sha,family,term,s))return true
                if(NexusSelfTraining.creatorFutureAllowed(c)){
                    if(NexusSelfTraining.status(c,"E09")?.optJSONObject("creatorDeferredEvidence")?.let{
                        it.optString("condition")=="constructor-incidence"&&it.optString("parentRequest")==parent
                    }==true)return false
                    queue.defer(row.sha,"not-admitted");return true
                }
                return false
            }
            val current=NexusKnowledgeFiles.current(c,row.namespace)
            if(current==null){queue.defer(row.sha,"source-unavailable");return true}
            val pin=NexusKnowledgeFiles.binding(current)
            if(pin.sha!=row.sha||pin.revision!=row.revision||pin.profile!=row.profile){queue.resolved(row.sha,"superseded");return true}
            if(!NexusSelfTraining.creatorFutureAllowed(c))return false
            if(NexusSelfTraining.startCreatorFromEvidence(c,pin,signal=s))return true
            if(NexusSelfTraining.creatorFutureAllowed(c)){
                if(NexusSelfTraining.status(c,"E09")?.optJSONObject("creatorDeferredEvidence")?.let{
                        it.optString("condition")=="constructor-incidence"&&it.optString("parentRequest")==parent
                    }==true)return false
                queue.defer(row.sha,"not-admitted");return true
            }
            return false
        }
    }
}
