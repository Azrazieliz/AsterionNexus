package com.asterion.nexus

import com.ailm.android.runtime.NexusAutomationPolicy
import com.ailm.android.runtime.NexusAutomationPolicy.Feature

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import com.ailm.android.runtime.PersonalRating
import com.azrael.pixivdumpsync.AppPower
import com.openlocal.office.core.FgTeraboxClient
import org.json.JSONObject

/** The owner's automatic low-rating policy over canonical Library media,
 * independent of Junk/duplicate assessment. Neither prediction, prior
 * automatic removal nor an external absence is new preference evidence.
 * The destructive operation is still the exact provider-selected object
 * and retains its separate recoverable policy receipt. */
internal object NexusAutomaticRatingDeletion {
    private class Store(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-low-rating-automation.db",null,4){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE pending(sequence INTEGER PRIMARY KEY AUTOINCREMENT,sha TEXT NOT NULL UNIQUE,
                retry_after INTEGER NOT NULL DEFAULT 0,attempts INTEGER NOT NULL DEFAULT 0,
                after_account TEXT NOT NULL DEFAULT '',after_id INTEGER NOT NULL DEFAULT 0,awaiting INTEGER NOT NULL DEFAULT 0)""")
            db.execSQL("CREATE INDEX pending_rating_due ON pending(retry_after,sequence)")
            createCloudLedger(db)
            createCalibrationLedger(db)
            db.execSQL("""CREATE TABLE frontier(slot INTEGER PRIMARY KEY CHECK(slot=1),basis TEXT NOT NULL,
                after_key TEXT,complete INTEGER NOT NULL,cloud_clock INTEGER NOT NULL,cloud_after TEXT,cloud_complete INTEGER NOT NULL,cloud_checked INTEGER NOT NULL)""")
            db.execSQL("INSERT INTO frontier VALUES(1,'',NULL,0,-1,NULL,0,0)")
        }
        private fun createCloudLedger(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE pending_cloud(sequence INTEGER PRIMARY KEY AUTOINCREMENT,account TEXT NOT NULL,
                object_id INTEGER NOT NULL,bytes INTEGER NOT NULL,modified INTEGER NOT NULL,md5 TEXT NOT NULL,
                retry_after INTEGER NOT NULL DEFAULT 0,attempts INTEGER NOT NULL DEFAULT 0,
                UNIQUE(account,object_id,bytes,modified,md5))""")
            db.execSQL("CREATE INDEX pending_cloud_due ON pending_cloud(retry_after,sequence)")
        }
        private fun createCalibrationLedger(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE calibration_frontier(domain TEXT PRIMARY KEY,applied INTEGER NOT NULL,
                target INTEGER NOT NULL,after_sha TEXT NOT NULL DEFAULT '',visited INTEGER NOT NULL DEFAULT 0)""")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            check(oldVersion in 1..3&&newVersion==4)
            if(oldVersion==1){
                db.execSQL("ALTER TABLE pending ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0")
                createCloudLedger(db)
            }
            if(oldVersion<3){
                db.execSQL("ALTER TABLE pending ADD COLUMN after_account TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE pending ADD COLUMN after_id INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE pending ADD COLUMN awaiting INTEGER NOT NULL DEFAULT 0")
            }
            createCalibrationLedger(db)
        }
    }
    private data class Candidate(val sequence:Long,val sha:String,val attempts:Int,val afterAccount:String,val afterId:Long,val awaiting:Boolean)
    private data class CloudCandidate(val sequence:Long,val work:NexusFilePreferenceReview.CloudWait,val attempts:Int)
    private fun retryAt(attempts:Int):Long=System.currentTimeMillis()+minOf(24L*60*60*1000,
        (30L*60*1000) shl attempts.coerceIn(0,6))
    private fun defer(db:SQLiteDatabase,table:String,sequence:Long,attempts:Int){
        check(table=="pending"||table=="pending_cloud")
        db.execSQL("UPDATE $table SET retry_after=?,attempts=? WHERE sequence=?",
            arrayOf(retryAt(attempts),minOf(attempts+1,7),sequence))
    }
    private fun retainCloud(db:SQLiteDatabase,work:NexusFilePreferenceReview.CloudWait,whenDue:Long){
        db.execSQL("""INSERT OR IGNORE INTO pending_cloud(account,object_id,bytes,modified,md5,retry_after)
            VALUES(?,?,?,?,?,?)""",arrayOf(work.account,work.id,work.bytes,work.modified,work.md5,whenDue))
    }
    private data class Frontier(val basis:String,val after:String?,val complete:Boolean,val cloudClock:Long,
                                val cloudAfter:String?,val cloudComplete:Boolean,val cloudChecked:Long)
    private val hash=Regex("[0-9a-f]{64}")
    @JvmStatic fun nudge(c:Context){
        if(c.applicationContext is android.app.Application)runCatching{NexusInitiativeWorker.nudge(c,"rating-removal")}
    }
    /** New genuine proof can make a previously unavailable rated work
     * actionable. Do not enqueue the entire unrated Library. */
    @JvmStatic fun sourceProofAvailable(c:Context,sha:String){
        if(!hash.matches(sha))return
        val threshold=PersonalRating.AUTOMATIC_DELETE_BELOW
        if(potential(c,sha,threshold))enqueue(c,sha)
    }
    private fun potential(c:Context,sha:String,threshold:Int):Boolean{
        val low=NexusRegistry(c).retainedResultIndex().use{h->h.readableDatabase.rawQuery("""SELECT 1 FROM (
            SELECT sha FROM preference_library_candidates WHERE sha=? AND score BETWEEN -100 AND ?
            UNION SELECT sha256 FROM preference_rating_clock WHERE sha256=? AND score BETWEEN -100 AND ?
            UNION SELECT sha256 FROM file_ratings WHERE sha256=? AND score BETWEEN -100 AND ?) LIMIT 1""",
            arrayOf(sha,(threshold-1).toString(),sha,(threshold-1).toString(),sha,(threshold-1).toString())).use{it.moveToFirst()}}
        return low||com.ailm.android.runtime.StandaloneRuntime.coreRatingPolicyPotential(c,sha,threshold)
    }
    @JvmStatic fun enqueue(c:Context,sha:String){
        if(!hash.matches(sha))return
        Store(c).use{h->h.writableDatabase.execSQL("INSERT OR REPLACE INTO pending(sha,retry_after) VALUES(?,0)",arrayOf(sha))}
        nudge(c)
    }
    private fun frontier(db:SQLiteDatabase):Frontier=db.rawQuery("SELECT basis,after_key,complete,cloud_clock,cloud_after,cloud_complete,cloud_checked FROM frontier WHERE slot=1",null).use{q->
        check(q.moveToFirst());Frontier(q.getString(0),q.getString(1),q.getInt(2)!=0,q.getLong(3),q.getString(4),q.getInt(5)!=0,q.getLong(6))}
        /** Automatic source custody is only the canonical cloud Library. A
     * caller-owned device original, explicit offline pin, executable/
     * Knowledge package or independently active processing reference is
     * never a substitute deletion target. */
    private fun allowed(c:Context,row:NexusFilePreferenceReview.Row):Boolean{
        val source=row.source;val cloud=source.cloud?:return false;val account=source.account?:return false
        if(!NexusAutomationPolicy.enabled(c,Feature.LOW_RATING)||!AppPower.enabled(c)||!FgTeraboxClient.scopeActive(c,account)||cloud.md5.isNullOrBlank()||
            NexusAsterionPackage.supports(source.name,source.mime))return false
        if(!row.manual&&source.sha==null)return false
        val registry=NexusRegistry(c);val objectRow=registry.remote(account,cloud.objectId)
        if(objectRow!=null&&(objectRow.pinned||objectRow.length!=cloud.size||objectRow.md5!=cloud.md5||
                source.sha!=null&&objectRow.sha256!=source.sha))return false
        if(source.sha!=null&&objectRow==null)return false
        if(source.sha!=null&&registry.retainedResultIndex().use{h->
                h.readableDatabase.rawQuery("SELECT 1 FROM publication_staging WHERE sha256=?",arrayOf(source.sha)).use{it.moveToFirst()}
            })return false
        return NexusDownloadV11Store(c).use{it.ratingDeletionAllowed(account,cloud.objectId,cloud.size,checkNotNull(cloud.md5),!row.manual)}
    }
    private enum class CandidateOutcome{REMOVED,HELD,RETRY;
        val terminal get()=this!=RETRY
    }
    private fun runCandidate(c:Context,row:NexusFilePreferenceReview.Row,threshold:Int,scopes:Set<String>,signal:CancellationSignal,stop:()->Boolean):CandidateOutcome{
        if(stop())return CandidateOutcome.RETRY
        val s=row.source;val cloud=checkNotNull(s.cloud);val account=checkNotNull(s.account)
        val md5=cloud.md5?:return CandidateOutcome.RETRY
        // A durable exact owner Restore is not another failed operation.
        // A genuinely newer owner decision requeues it through normal ingress.
        if(NexusDownloadV11Store(c).use{it.ratingRestoreException(account,cloud.objectId,cloud.size,md5)})
            return CandidateOutcome.HELD
        if(!allowed(c,row))return CandidateOutcome.RETRY
        val expected=NexusCloudOperations.Remote(account,cloud.objectId,cloud.path,cloud.size,checkNotNull(cloud.md5))
        val proof=NexusCorpusProtocol.digest(JSONObject().put("assessment",row.witness).put("policy","signed-low-rating/1")
            .put("threshold",threshold).put("score",row.score).put("manual",row.manual).put("account",account).put("object",cloud.objectId)
            .put("modified",cloud.modified).put("bytes",cloud.size).put("md5",cloud.md5))
        val result=NexusCloudOperations.deleteAutomaticallyRated(c,s.uri,expected,proof,stop){
            if(stop()||signal.isCanceled||threshold!=PersonalRating.AUTOMATIC_DELETE_BELOW||!allowed(c,row))false
            else runCatching{NexusFilePreferenceReview.checked(c,row,threshold,scopes,signal,false,respectDismissal=true);true}.getOrDefault(false)
        }
        // Only provider-acknowledged and independently reconciled removal
        // is completion. An unknown request is recovered by its own journal.
        return when(result.state){
            "DELETED"->CandidateOutcome.REMOVED
            "RESTORED"->CandidateOutcome.HELD
            else->CandidateOutcome.RETRY
        }
    }
    private data class CalibrationPage(val domain:String,val applied:Long,val target:Long,val after:String)
    /** Reconsider only the affected domain's already low raw predictions
     * when real independent feedback changes calibration. Do not rerun
     * recognition, recalculate unrelated Library descriptors, or treat old
     * confidence as current. Actual dispatch still recomputes confidence. */
    private fun advanceCalibration(c:Context,db:SQLiteDatabase,threshold:Int,signal:CancellationSignal):Boolean{
        val registry=NexusRegistry(c)
        registry.retainedResultIndex().use{h->
            val source=h.readableDatabase
            val domains=source.rawQuery("SELECT DISTINCT domain FROM preference_library_candidates",null,signal)
                .use{q->buildList{while(q.moveToNext())add(q.getString(0))}}
            for(domain in domains){
                signal.throwIfCanceled()
                val revision=NexusPreferencePredictionJournal.revision(c,domain)
                db.execSQL("INSERT OR IGNORE INTO calibration_frontier(domain,applied,target) VALUES(?,?,?)",
                    arrayOf(domain,revision,revision))
                // A complete current sweep is followed only by the next
                // actual calibration revision in this domain.
                db.execSQL("""UPDATE calibration_frontier SET target=?,after_sha='' WHERE domain=?
                    AND applied=target AND target<?""",arrayOf(revision,domain,revision))
            }
            val page=db.rawQuery("""SELECT domain,applied,target,after_sha FROM calibration_frontier
                WHERE target>applied ORDER BY visited,domain LIMIT 1""",null).use{q->
                if(q.moveToFirst())CalibrationPage(q.getString(0),q.getLong(1),q.getLong(2),q.getString(3))else null}?:return false
            val keys=source.rawQuery("""SELECT sha FROM preference_library_candidates WHERE domain=? AND sha>?
                AND score BETWEEN -100 AND ? ORDER BY sha LIMIT 64""",
                arrayOf(page.domain,page.after,(threshold-1).toString()),signal).use{q->buildList{while(q.moveToNext())add(q.getString(0))}}
            db.beginTransactionNonExclusive()
            try{
                for(sha in keys)if(hash.matches(sha))db.execSQL("INSERT OR REPLACE INTO pending(sha,retry_after) VALUES(?,0)",arrayOf(sha))
                db.execSQL("""UPDATE calibration_frontier SET applied=?,after_sha=?,visited=?
                    WHERE domain=? AND applied=? AND target=?""", arrayOf(if(keys.size<64)page.target else page.applied,
                    if(keys.size<64)"" else keys.last(),System.currentTimeMillis(),page.domain,page.applied,page.target))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            return true
        }
    }
    fun advance(c:Context,signal:CancellationSignal,stop:()->Boolean):Boolean{
        if(stop()||!AppPower.enabled(c))return false
        val accounts=FgTeraboxClient.accounts(c).filter{FgTeraboxClient.scopeActive(c,it.scope)}
        if(accounts.isEmpty())return false
        val scopes=accounts.mapTo(linkedSetOf()){it.scope}
        val threshold=PersonalRating.AUTOMATIC_DELETE_BELOW
        val basis="$threshold:"+NexusPersonalUnderstanding.PREDICTION_GENERATION+":exact-cloud-sha-dirty-alias-calibration-fixed/6:"+scopes.sorted().joinToString(",")
        var changed=false
        for(account in accounts){
            if(stop())return changed
            changed=NexusCloudOperations.recoverRatingDeletes(c,account.scope,stop)||changed
        }
        // A disabled feature still reconciles already-issued requests above;
        // it must not admit new work, consume dirty rows or advance cursors.
        fun featureStop()=stop()||!NexusAutomationPolicy.enabled(c,Feature.LOW_RATING)
        if(featureStop())return changed
        Store(c).use{h->
            val db=h.writableDatabase
            val current=frontier(db)
            if(current.basis!=basis){
                db.beginTransactionNonExclusive()
                try{
                    db.execSQL("""UPDATE frontier SET basis=?,after_key=NULL,complete=0,cloud_after=NULL,
                        cloud_complete=0,cloud_clock=-1 WHERE slot=1""",arrayOf(basis))
                    db.delete("calibration_frontier",null,null)
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
            }
            // Exact Undo Keep reaches the existing durable policy queue.
            // Transfer first, acknowledge second; repeating after a crash is
            // safe and never fabricates a rating or bypasses a newer Keep.
            for(event in NexusFilePreferenceReview.undoPending(c)){
                signal.throwIfCanceled();if(featureStop())return changed
                event.sha?.takeIf(hash::matches)?.let{
                    db.execSQL("INSERT OR REPLACE INTO pending(sha,retry_after) VALUES(?,0)",arrayOf(it))
                }
                event.cloud?.takeIf{it.md5.matches(Regex("[0-9a-f]{32}"))}?.let{exact->
                    db.execSQL("""INSERT OR REPLACE INTO pending_cloud(account,object_id,bytes,modified,md5,retry_after)
                        VALUES(?,?,?,?,?,0)""",arrayOf(exact.account,exact.id,exact.bytes,exact.modified,exact.md5))
                }
                NexusFilePreferenceReview.ackUndoPending(c,event.sequence);changed=true
            }
            try{changed=advanceCalibration(c,db,threshold,signal)||changed}
            catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(failure:Exception){
                signal.throwIfCanceled()
                android.util.Log.w("NexusRatingPolicy","Calibration source deferred; independent exact owner decisions continue",failure)
            }
            // Transfer transactionally captured exact Registry changes to
            // the local retry ledger before acknowledging their sequence.
            // Registry replay after a crash is idempotent; a newer event
            // cannot be acknowledged by an older worker.
            val registry=NexusRegistry(c)
            for(event in registry.dueShaRatingPolicyDirty(System.currentTimeMillis(),64)){
                signal.throwIfCanceled();if(featureStop())return changed
                try{
                    if(hash.matches(event.sha)&&potential(c,event.sha,threshold))
                        db.execSQL("INSERT OR REPLACE INTO pending(sha,retry_after) VALUES(?,0)",arrayOf(event.sha))
                    registry.ackShaRatingPolicyDirty(event.sequence)
                    changed=true
                }catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(_:Exception){
                    signal.throwIfCanceled();registry.deferShaRatingPolicyDirty(event.sequence,retryAt(0))
                }
            }
            for(event in registry.dueCloudRatingPolicyDirty(System.currentTimeMillis(),64)){
                signal.throwIfCanceled();if(featureStop())return changed
                try{
                    if(event.md5.matches(Regex("[0-9a-f]{32}"))){
                        // Independently queue the exact Core binding, if any,
                        // before consuming its Registry event. Generic resolution
                        // retains the non-Core path but cannot bypass Core Keep.
                        com.ailm.android.runtime.StandaloneRuntime.enqueueCoreRatingPolicyCloud(c,event.account,event.fsId,event.bytes,event.modified,event.md5)
                        db.execSQL("""INSERT OR REPLACE INTO pending_cloud(account,object_id,bytes,modified,md5,retry_after)
                            VALUES(?,?,?,?,?,0)""",arrayOf(event.account,event.fsId,event.bytes,event.modified,event.md5))
                    }
                    registry.ackCloudRatingPolicyDirty(event.sequence)
                    changed=true
                }catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(_:Exception){
                    signal.throwIfCanceled();registry.deferCloudRatingPolicyDirty(event.sequence,retryAt(0))
                }
            }
            val coreEvents=try{com.ailm.android.runtime.StandaloneRuntime.dueCoreRatingPolicyAliases(c,threshold,64)}
                catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(_:Exception){signal.throwIfCanceled();emptyList()}
            for(event in coreEvents){
                signal.throwIfCanceled();if(featureStop())return changed
                if(event.potential&&hash.matches(event.sha))db.execSQL("INSERT OR REPLACE INTO pending(sha,retry_after) VALUES(?,0)",arrayOf(event.sha))
                com.ailm.android.runtime.StandaloneRuntime.ackCoreRatingPolicyAlias(c,event.sequence)
                changed=true
            }
            val pending=db.rawQuery("SELECT sequence,sha,attempts,after_account,after_id,awaiting FROM pending WHERE retry_after<=? ORDER BY sequence LIMIT 6",
                arrayOf(System.currentTimeMillis().toString())).use{q->buildList{while(q.moveToNext())add(Candidate(q.getLong(0),q.getString(1),
                    q.getInt(2),q.getString(3),q.getLong(4),q.getInt(5)!=0))}}
            for(work in pending){
                signal.throwIfCanceled();if(featureStop())return changed
                try{
                    val page=NexusFilePreferenceReview.automaticAliasPage(c,work.sha,scopes,threshold,work.afterAccount,work.afterId,signal)
                    db.beginTransactionNonExclusive()
                    try{
                        for(target in page.targets)retainCloud(db,target,0L)
                        val waiting=work.awaiting||page.awaiting
                        if(!page.complete){
                            db.execSQL("UPDATE pending SET after_account=?,after_id=?,awaiting=? WHERE sequence=?",
                                arrayOf(page.afterAccount,page.afterId,if(waiting)1 else 0,work.sequence))
                        }else if(waiting){
                            db.execSQL("UPDATE pending SET after_account='',after_id=0,awaiting=0,retry_after=?,attempts=? WHERE sequence=?",
                                arrayOf(retryAt(work.attempts),minOf(work.attempts+1,7),work.sequence))
                        }else db.delete("pending","sequence=?",arrayOf(work.sequence.toString()))
                        db.setTransactionSuccessful()
                    }finally{db.endTransaction()}
                    changed=true
                }catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(_:Exception){signal.throwIfCanceled();defer(db,"pending",work.sequence,work.attempts)}
            }
            // The direct exact cloud-rating ledger is independent of SHA
            // registration, retains failed metadata checks, and is bounded
            // only per worker activation. Unknown dispatch is not replayed.
            val cloudPending=db.rawQuery("""SELECT sequence,account,object_id,bytes,modified,md5,attempts
                FROM pending_cloud WHERE retry_after<=? ORDER BY sequence LIMIT 6""",
                arrayOf(System.currentTimeMillis().toString())).use{q->buildList{while(q.moveToNext())
                add(CloudCandidate(q.getLong(0),NexusFilePreferenceReview.CloudWait(q.getString(1),q.getLong(2),q.getLong(3),
                    q.getLong(4),q.getString(5)),q.getInt(6)))}}
            for(p in cloudPending){
                signal.throwIfCanceled();if(featureStop())return changed
                try{
                    val assessment=NexusFilePreferenceReview.automaticCloudCandidate(c,p.work,scopes,threshold)
                    val row=assessment.row
                    if(row!=null&&runCandidate(c,row,threshold,scopes,signal,::featureStop).terminal||row==null&&!assessment.awaiting){
                        db.delete("pending_cloud","sequence=?",arrayOf(p.sequence.toString()));changed=true
                    }else defer(db,"pending_cloud",p.sequence,p.attempts)
                }catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(_:Exception){signal.throwIfCanceled();defer(db,"pending_cloud",p.sequence,p.attempts)}
            }
            // Historical and direct pre-SHA owner-rated objects have separate
            // durable indexed frontiers. New exact evidence enters pending
            // rather than restarting the whole historical population.
            val state=frontier(db)
            if(featureStop())return changed
            if(!state.complete||!state.cloudComplete){
                val historical=!state.complete
                val after=if(historical)state.after else state.cloudAfter?:"c:0"
                val page=NexusFilePreferenceReview.page(c,scopes,threshold,after,signal,automatic=true)
                for(sha in page.awaitingSources)db.execSQL("INSERT OR IGNORE INTO pending(sha,retry_after) VALUES(?,0)",arrayOf(sha))
                for(work in page.awaitingCloud){
                    com.ailm.android.runtime.StandaloneRuntime.enqueueCoreRatingPolicyCloud(c,work.account,work.id,work.bytes,work.modified,work.md5)
                    retainCloud(db,work,0L)
                }
                // The history reader has no mutation authority. Even an
                // unexpectedly returned current row enters the exact durable
                // cloud queue; only that queue revalidates and dispatches.
                for(row in page.rows){
                    signal.throwIfCanceled();if(featureStop())return changed
                    val cloud=row.source.cloud?:continue
                    val account=row.source.account?:continue
                    val checksum=cloud.md5?.takeIf{it.matches(Regex("[0-9a-f]{32}"))}?:continue
                    retainCloud(db,NexusFilePreferenceReview.CloudWait(account,cloud.objectId,cloud.size,cloud.modified,checksum),0L)
                }
                if(historical){
                    val finished=page.next==null||page.next.startsWith("c:")
                    db.execSQL("UPDATE frontier SET after_key=?,complete=? WHERE slot=1 AND basis=?",
                        arrayOf(if(finished)null else page.next,if(finished)1 else 0,basis))
                }else db.execSQL("UPDATE frontier SET cloud_after=?,cloud_complete=?,cloud_checked=? WHERE slot=1 AND basis=?",
                    arrayOf(page.next,if(page.next==null)1 else 0,System.currentTimeMillis(),basis))
                changed=true
            }
        }
        return changed
    }
}
