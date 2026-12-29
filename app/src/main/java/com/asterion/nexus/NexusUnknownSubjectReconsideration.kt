package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.ailm.android.runtime.CoreOwnerArtworkAnalysis
import com.ailm.android.runtime.StandaloneRuntime
import com.ailm.android.runtime.exactReviewSourceRevision
import org.json.JSONObject

/** Revisit *archived* recurring unknowns when the actual admitted Character
 * roster changes. Ordinary Review-pending recognition already has a separate
 * reschedule path. A cohort only selects a representative for expensive
 * native comparison; its identity is never projected to other members. */
internal object NexusUnknownSubjectReconsideration {
    private val p=NexusCorpusProtocol
    private data class Work(val image:Int,val proof:String,val group:String?)
    private data class Checked(val ref:CoreOwnerArtworkAnalysis.Ref,val k07:Long,val at:Long)
    private var idle:Checked?=null
    private fun idle(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref):Boolean{
        val state=idle?:return false
        if(state.ref!=ref||state.k07!=NexusPhoneBudget.generation("K07")||System.currentTimeMillis()-state.at !in 0..10L*60*1000)return false
        val now=System.currentTimeMillis().toString()
        return !db.rawQuery("SELECT 1 FROM nx_unknown_reconsider_pending WHERE due<=? UNION ALL SELECT 1 FROM nx_unknown_group_eligible WHERE due<=? LIMIT 1",arrayOf(now,now)).use{it.moveToFirst()}
    }
    internal fun install(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_unknown_reconsider_cursor(
            slot INTEGER PRIMARY KEY CHECK(slot=1),scope TEXT NOT NULL,after_group TEXT NOT NULL,complete INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_unknown_reconsider_pending(
            image INTEGER PRIMARY KEY,proof TEXT NOT NULL,group_id TEXT,scope TEXT NOT NULL,due INTEGER NOT NULL)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_unknown_reconsider_due ON nx_unknown_reconsider_pending(scope,due,image)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_unknown_reconsider_attempt(
            image INTEGER NOT NULL,scope TEXT NOT NULL,prior_proof TEXT NOT NULL,result_proof TEXT,state TEXT NOT NULL,
            PRIMARY KEY(image,scope,prior_proof)) WITHOUT ROWID""")
    }
    internal fun changed(e:JSONObject,roster:NexusCoreRecognitionNative.RecognitionRoster):Boolean{
        val old=e.optString("recognitionRosterDigest")
        val character=e.optString("recognitionCharacterRosterDigest")
        return roster.characterCount>0&&p.sha.matches(old)&&old!=roster.full&&
            (!p.sha.matches(character)||character!=roster.characters)
    }
    private fun scoped(c:Context,pin:CoreOwnerArtworkAnalysis.KnowledgePin,sha:String,signal:CancellationSignal):Boolean{
        // A newly retained working K01's own original is not an unfamiliar
        // comparison. Only its exact signed actual edition/source roots are
        // relevant, and this result remains inferred, never independent K01
        // acceptance. Previously reviewed sources use existing Review routes.
        val row=NexusKnowledgeFiles.current(c,pin.namespace)?:return false
        if(row.optString("profile")!="K01"||row.optString("revision")!=pin.revision||row.optString("sha256")!=pin.sha||
            !(row.optBoolean("autonomousPublicRosterSource")||row.optBoolean("autonomousLibrarySource"))||
            NexusKnowledgeAutonomy.contradicted(c,row,signal))return false
        val roots=row.optJSONArray("sourceOriginals")?:return false
        val originals=(0 until roots.length()).map(roots::getString)
        return originals.size>=2&&originals.distinct().size==originals.size&&originals.all(p.sha::matches)&&sha !in originals
    }
    /** Threshold events may arrive behind the keyset (or after it finishes).
     * Drain only a bounded page, with the same prior-proof/current-roster
     * admission as the ordinary keyset. A conflicting pending proof keeps
     * the event temporarily held; it cannot silently disappear. */
    internal fun advanceEligibility(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,scope:String,roster:NexusCoreRecognitionNative.RecognitionRoster):Boolean{
        val now=System.currentTimeMillis()
        val rows=db.rawQuery("""SELECT group_id,anchor,proof FROM nx_unknown_group_eligible
            WHERE due<=? ORDER BY due,group_id LIMIT 32""",arrayOf(now.toString())).use{r->buildList{
            while(r.moveToNext())add(Work(r.getInt(1),r.getString(2),r.getString(0)))
        }}
        if(rows.isEmpty())return false
        var progressed=false
        db.beginTransactionNonExclusive();try{
            for(work in rows){
                val group=checkNotNull(work.group)
                val args=arrayOf(group,work.image.toString(),work.proof)
                val evidence=db.rawQuery("""SELECT n.evidence,a.state,a.organization_complete
                    FROM nx_unknown_group g JOIN nx_unknown_view v ON v.image=g.anchor AND v.proof=g.anchor_proof AND v.scope=g.scope
                    JOIN fusion_native_recognition_evidence n ON n.image_id=v.image AND n.proof=v.proof AND n.edition=? AND n.authority=?
                    LEFT JOIN fusion_automation_state a ON a.image_id=v.image
                    WHERE g.id=? AND g.anchor=? AND g.anchor_proof=? AND g.member_count>=3""",
                    arrayOf(ref.edition,ref.authority.toString(),*args)).use{r->
                    if(!r.moveToFirst())null else Triple(runCatching{JSONObject(r.getString(0))}.getOrNull(),r.getString(1),r.getInt(2))
                }
                val current=evidence?.first
                val eligible=current!=null&&changed(current,roster)&&NexusUnknownSubjectDiscovery.unknown(current)&&p.digest(current)==work.proof
                var hold=false
                if(eligible){
                    // Review-pending observations already have an ordinary recognition route.
                    // Retain the event until archived organization actually completes.
                    if(evidence?.second!="complete"||evidence?.third!=1)hold=true
                    else{
                        enqueue(db,work,scope)
                        // A different pending proof is not a receipt for this event.
                        hold=!db.rawQuery("""SELECT 1 FROM nx_unknown_reconsider_attempt WHERE image=? AND scope=? AND prior_proof=?
                            UNION ALL SELECT 1 FROM nx_unknown_reconsider_pending WHERE image=? AND scope=? AND proof=? LIMIT 1""",
                            arrayOf(work.image.toString(),scope,work.proof,work.image.toString(),scope,work.proof)).use{it.moveToFirst()}
                    }
                }
                if(hold)db.execSQL("UPDATE nx_unknown_group_eligible SET due=? WHERE group_id=? AND anchor=? AND proof=?",
                    arrayOf(now+30L*60*1000,group,work.image,work.proof))
                else{db.delete("nx_unknown_group_eligible","group_id=? AND anchor=? AND proof=?",args);progressed=true}
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return progressed
    }
    private fun enqueue(db:SQLiteDatabase,work:Work,scope:String){
        db.execSQL("""INSERT OR IGNORE INTO nx_unknown_reconsider_pending(image,proof,group_id,scope,due)
            SELECT ?,?,?,?,0 WHERE NOT EXISTS(SELECT 1 FROM nx_unknown_reconsider_attempt WHERE image=? AND scope=? AND prior_proof=?)""",
            arrayOf(work.image,work.proof,work.group,scope,work.image,scope,work.proof))
    }
    @Synchronized fun runSlice(c:Context,db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,s:CancellationSignal):Boolean{
        s.throwIfCanceled();if(StandaloneRuntime.automationPauseRequested())return false
        install(db)
        // No unresolved records means no expensive real roster opening.
        if(!db.rawQuery("SELECT 1 FROM nx_unknown_group WHERE member_count>=3 UNION ALL SELECT 1 FROM nx_unknown_reconsider_pending UNION ALL SELECT 1 FROM nx_unknown_group_eligible LIMIT 1",null).use{it.moveToFirst()})return false
        if(idle(db,ref))return false
        val roster=NexusCoreRecognitionNative(c).recognitionRosterSnapshot(ref,s)?:return false
        if(roster.characterCount==0)return false
        val scope=p.digest(ref.edition+":"+ref.authority+":"+roster.characters)
        db.beginTransactionNonExclusive();try{
            val cursor=db.rawQuery("SELECT scope FROM nx_unknown_reconsider_cursor WHERE slot=1",null).use{r->if(r.moveToFirst())r.getString(0)else null}
            if(cursor!=scope){
                db.execSQL("INSERT OR REPLACE INTO nx_unknown_reconsider_cursor VALUES(1,?,'',0)",arrayOf(scope))
                // Previously selected cohort members remain separate exact
                // originals even if another Character arrives before work
                // completes; never discard unfinished independent comparisons.
                db.execSQL("UPDATE nx_unknown_reconsider_pending SET scope=?,due=0",arrayOf(scope))
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        val work=db.rawQuery("""SELECT image,proof,group_id FROM nx_unknown_reconsider_pending
            WHERE scope=? AND due<=? ORDER BY due,image LIMIT 1""",arrayOf(scope,System.currentTimeMillis().toString())).use{r->
            if(r.moveToFirst())Work(r.getInt(0),r.getString(1),r.getString(2))else null
        }
        if(work==null){
            if(advanceEligibility(db,ref,scope,roster))return true
            val cursor=db.rawQuery("SELECT after_group,complete FROM nx_unknown_reconsider_cursor WHERE slot=1 AND scope=?",arrayOf(scope)).use{r->
                if(r.moveToFirst())r.getString(0) to (r.getInt(1)!=0)else null
            }?:return false
            if(cursor.second){
                idle=Checked(ref,NexusPhoneBudget.generation("K07"),System.currentTimeMillis());return false
            }
            val rows=db.rawQuery("""SELECT g.id,g.anchor,g.anchor_proof,n.evidence
                FROM nx_unknown_group g JOIN nx_unknown_view v ON v.image=g.anchor AND v.proof=g.anchor_proof AND v.scope=g.scope
                JOIN fusion_native_recognition_evidence n ON n.image_id=v.image AND n.proof=v.proof AND n.edition=? AND n.authority=?
                JOIN fusion_automation_state a ON a.image_id=v.image AND a.state='complete' AND a.organization_complete=1
                WHERE g.id>? AND g.member_count>=3 ORDER BY g.id LIMIT 32""",arrayOf(ref.edition,ref.authority.toString(),cursor.first)).use{r->buildList{
                    while(r.moveToNext())add(Work(r.getInt(1),r.getString(2),r.getString(0)) to JSONObject(r.getString(3)))
                }}
            db.beginTransactionNonExclusive();try{
                for((next,evidence) in rows){
                    if(!changed(evidence,roster)||!NexusUnknownSubjectDiscovery.unknown(evidence))continue
                    enqueue(db,next,scope)
                }
                db.execSQL("UPDATE nx_unknown_reconsider_cursor SET after_group=?,complete=? WHERE slot=1 AND scope=?",
                    arrayOf(rows.lastOrNull()?.first?.group?:cursor.first,if(rows.size<32)1 else 0,scope))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            // Advance beyond stale entries rather than repeatedly selecting
            // the first group. An actual changed roster restarts the bounded
            // index walk, never an exhaustive original Library scan.
            return rows.isNotEmpty()
        }
        // A withdrawn cohort cannot justify its representative. Do not stamp
        // an obsolete attempt: the same exact proof may qualify again later.
        if(work.group!=null&&!db.rawQuery("SELECT 1 FROM nx_unknown_group WHERE id=? AND anchor=? AND anchor_proof=? AND member_count>=3",
                arrayOf(work.group,work.image.toString(),work.proof)).use{it.moveToFirst()}){
            db.delete("nx_unknown_reconsider_pending","image=? AND scope=? AND proof=?",arrayOf(work.image.toString(),scope,work.proof));return true
        }
        val e=db.rawQuery("""SELECT evidence,source_revision FROM fusion_native_recognition_evidence WHERE image_id=? AND proof=? AND edition=? AND authority=?""",
            arrayOf(work.image.toString(),work.proof,ref.edition,ref.authority.toString())).use{r->
            if(r.moveToFirst())JSONObject(r.getString(0)) to r.getString(1)else null
        }
        fun complete(state:String,proof:String?=null){
            db.beginTransactionNonExclusive();try{
                db.execSQL("INSERT OR REPLACE INTO nx_unknown_reconsider_attempt VALUES(?,?,?,?,?)",arrayOf(work.image,scope,work.proof,proof.orEmpty(),state))
                db.delete("nx_unknown_reconsider_pending","image=? AND scope=? AND proof=?",arrayOf(work.image.toString(),scope,work.proof))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        if(e==null||!changed(e.first,roster)||!NexusUnknownSubjectDiscovery.unknown(e.first)||p.digest(e.first)!=work.proof){
            complete("obsolete");return true
        }
        val sha=e.first.getJSONObject("original").getString("sha256")
        val original=StandaloneRuntime.e08SemanticOriginal(sha,Long.MAX_VALUE)
        if(original?.imageId!=work.image||exactReviewSourceRevision(work.image,StandaloneRuntime.nexusRatingSource(work.image))!=e.second){
            complete("obsolete");return true
        }
        try{
            val result=StandaloneRuntime.reconsiderArchivedUnknown(original,work.proof,e.second,ref,roster.full,roster.characters,s,
                independent={pin->scoped(c,pin,sha,s)},beforeAccepted={writer,resultProof->
                    // The anchor won an actual calibrated native comparison;
                    // retain other exact member *tasks*, never its identity.
                    // Ordinary projection invalidates the historical cohort.
                    if(work.group!=null)require(writer.rawQuery("SELECT 1 FROM nx_unknown_group WHERE id=? AND anchor=? AND anchor_proof=? AND member_count>=3",
                        arrayOf(work.group,work.image.toString(),work.proof)).use{it.moveToFirst()})
                    writer.execSQL("INSERT OR REPLACE INTO nx_unknown_reconsider_attempt VALUES(?,?,?,?,?)",
                        arrayOf(work.image,scope,work.proof,resultProof,"accepted"))
                    writer.delete("nx_unknown_reconsider_pending","image=? AND scope=? AND proof=?",arrayOf(work.image.toString(),scope,work.proof))
                    work.group?.let{group->
                        writer.execSQL("""INSERT OR IGNORE INTO nx_unknown_reconsider_pending(image,proof,group_id,scope,due)
                            SELECT m.image,m.proof,NULL,?,0 FROM nx_unknown_group_member m
                            JOIN nx_unknown_group g ON g.id=m.group_id AND g.anchor=? AND g.anchor_proof=?
                            JOIN nx_unknown_view v ON v.image=m.image AND v.proof=m.proof AND v.scope=g.scope
                            WHERE g.id=? AND m.image<>? AND NOT EXISTS(SELECT 1 FROM nx_unknown_reconsider_attempt a
                                WHERE a.image=m.image AND a.scope=? AND a.prior_proof=m.proof)""",
                            arrayOf(scope,work.image,work.proof,group,work.image,scope))
                    }
                })
            if(result.state=="deferred")return defer(db,work,scope)
            complete(result.state,result.proof);return true
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(_:Exception){s.throwIfCanceled();return defer(db,work,scope)}
    }
    private fun defer(db:SQLiteDatabase,work:Work,scope:String):Boolean{
        db.execSQL("UPDATE nx_unknown_reconsider_pending SET due=? WHERE image=? AND scope=? AND proof=?",
            arrayOf(System.currentTimeMillis()+30L*60*1000,work.image,scope,work.proof))
        return false
    }
}
