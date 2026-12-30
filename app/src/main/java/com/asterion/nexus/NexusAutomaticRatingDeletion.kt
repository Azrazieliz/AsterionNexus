package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import com.ailm.android.runtime.PersonalRatingReviewThreshold
import com.azrael.pixivdumpsync.AppPower
import com.openlocal.office.core.FgTeraboxClient
import org.json.JSONObject

/** The owner's automatic low-rating policy over canonical Library media,
 * independent of Junk/duplicate assessment. Neither prediction, prior
 * automatic removal nor an external absence is new preference evidence.
 * The destructive operation is still the exact provider-selected object
 * and retains its separate recoverable policy receipt. */
internal object NexusAutomaticRatingDeletion {
    private class Store(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-low-rating-automation.db",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE pending(sequence INTEGER PRIMARY KEY AUTOINCREMENT,sha TEXT NOT NULL UNIQUE,
                retry_after INTEGER NOT NULL DEFAULT 0)""")
            db.execSQL("CREATE INDEX pending_rating_due ON pending(retry_after,sequence)")
            db.execSQL("""CREATE TABLE frontier(slot INTEGER PRIMARY KEY CHECK(slot=1),basis TEXT NOT NULL,
                after_key TEXT,complete INTEGER NOT NULL,cloud_clock INTEGER NOT NULL,cloud_after TEXT,cloud_complete INTEGER NOT NULL,cloud_checked INTEGER NOT NULL)""")
            db.execSQL("INSERT INTO frontier VALUES(1,'',NULL,0,-1,NULL,0,0)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unsupported low-rating work ledger")
    }
    private data class Candidate(val sequence:Long,val sha:String)
    private data class Frontier(val basis:String,val after:String?,val complete:Boolean,val cloudClock:Long,
                                val cloudAfter:String?,val cloudComplete:Boolean,val cloudChecked:Long)
    private val hash=Regex("[0-9a-f]{64}")
    fun enqueue(c:Context,sha:String){
        if(!hash.matches(sha))return
        Store(c).use{h->h.writableDatabase.execSQL("INSERT OR REPLACE INTO pending(sha,retry_after) VALUES(?,0)",arrayOf(sha))}
        NexusInitiativeWorker.nudge(c,"rating-removal")
    }
    private fun frontier(db:SQLiteDatabase):Frontier=db.rawQuery("SELECT basis,after_key,complete,cloud_clock,cloud_after,cloud_complete,cloud_checked FROM frontier WHERE slot=1",null).use{q->
        check(q.moveToFirst());Frontier(q.getString(0),q.getString(1),q.getInt(2)!=0,q.getLong(3),q.getString(4),q.getInt(5)!=0,q.getLong(6))}
    private fun clock(c:Context):Long=NexusRegistry(c).retainedResultIndex().use{h->
        h.readableDatabase.rawQuery("SELECT COALESCE(MAX(updated_at),0) FROM cloud_object_ratings",null).use{q->q.moveToFirst();q.getLong(0)}}
    /** Automatic source custody is only the canonical cloud Library. A
     * caller-owned device original, explicit offline pin, executable/
     * Knowledge package or independently active processing reference is
     * never a substitute deletion target. */
    private fun allowed(c:Context,row:NexusFilePreferenceReview.Row):Boolean{
        val source=row.source;val cloud=source.cloud?:return false;val account=source.account?:return false
        if(!AppPower.enabled(c)||!FgTeraboxClient.scopeActive(c,account)||cloud.md5.isNullOrBlank()||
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
    private fun runCandidate(c:Context,row:NexusFilePreferenceReview.Row,threshold:Int,scopes:Set<String>,signal:CancellationSignal,stop:()->Boolean):Boolean{
        if(stop()||!allowed(c,row))return false
        val s=row.source;val cloud=checkNotNull(s.cloud);val account=checkNotNull(s.account)
        val expected=NexusCloudOperations.Remote(account,cloud.objectId,cloud.path,cloud.size,checkNotNull(cloud.md5))
        val proof=NexusCorpusProtocol.digest(JSONObject().put("assessment",row.witness).put("policy","signed-low-rating/1")
            .put("threshold",threshold).put("score",row.score).put("manual",row.manual).put("account",account).put("object",cloud.objectId)
            .put("modified",cloud.modified).put("bytes",cloud.size).put("md5",cloud.md5))
        val result=NexusCloudOperations.deleteAutomaticallyRated(c,s.uri,expected,proof,stop){
            if(stop()||signal.isCanceled||PersonalRatingReviewThreshold.read(c)!=threshold||!allowed(c,row))false
            else runCatching{NexusFilePreferenceReview.checked(c,row,threshold,scopes,signal,false,respectDismissal=true);true}.getOrDefault(false)
        }
        // Only provider-acknowledged and independently reconciled removal
        // is completion. An unknown request is recovered by its own journal.
        return result.state=="DELETED"
    }
    fun advance(c:Context,signal:CancellationSignal,stop:()->Boolean):Boolean{
        if(stop()||!AppPower.enabled(c))return false
        val accounts=FgTeraboxClient.accounts(c).filter{FgTeraboxClient.scopeActive(c,it.scope)}
        if(accounts.isEmpty())return false
        val scopes=accounts.mapTo(linkedSetOf()){it.scope}
        val threshold=PersonalRatingReviewThreshold.read(c)
        val basis="$threshold:"+NexusPersonalUnderstanding.PREDICTION_GENERATION
        var changed=false
        for(account in accounts){
            if(stop())return changed
            changed=NexusCloudOperations.recoverRatingDeletes(c,account.scope,stop)||changed
        }
        Store(c).use{h->
            val db=h.writableDatabase
            val current=frontier(db)
            if(current.basis!=basis)db.execSQL("""UPDATE frontier SET basis=?,after_key=NULL,complete=0,cloud_after=NULL,
                cloud_complete=0,cloud_clock=-1 WHERE slot=1""",arrayOf(basis))
            val cloudClock=clock(c)
            val f=frontier(db)
            if(f.cloudClock!=cloudClock||f.cloudComplete&&System.currentTimeMillis()-f.cloudChecked>=24L*60*60*1000){
                db.execSQL("UPDATE frontier SET cloud_clock=?,cloud_after=NULL,cloud_complete=0 WHERE slot=1",arrayOf(cloudClock))
            }
            val pending=db.rawQuery("SELECT sequence,sha FROM pending WHERE retry_after<=? ORDER BY sequence LIMIT 6",
                arrayOf(System.currentTimeMillis().toString())).use{q->buildList{while(q.moveToNext())add(Candidate(q.getLong(0),q.getString(1)))}}
            for(work in pending){
                signal.throwIfCanceled();if(stop())return changed
                try{
                    val row=NexusFilePreferenceReview.automaticCandidate(c,work.sha,scopes,threshold,signal)
                    if(row==null||row.source.cloud==null){
                        db.delete("pending","sequence=?",arrayOf(work.sequence.toString()));changed=true;continue
                    }
                    val completed=runCandidate(c,row,threshold,scopes,signal,stop)
                    // There may be another actual proof of the same original
                    // in this account, so reselect only after current departure.
                    db.execSQL("UPDATE pending SET retry_after=? WHERE sequence=?",arrayOf(System.currentTimeMillis()+(if(completed)2000L else 30L*60*1000),work.sequence))
                    changed=changed||completed
                }catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(e:Exception){
                    signal.throwIfCanceled()
                    db.execSQL("UPDATE pending SET retry_after=? WHERE sequence=?",arrayOf(System.currentTimeMillis()+30L*60*1000,work.sequence))
                }
            }
            // Historical and direct pre-SHA owner-rated objects have separate
            // durable indexed frontiers. New exact evidence enters pending
            // rather than restarting the whole historical population.
            val state=frontier(db)
            if(stop())return changed
            if(!state.complete||!state.cloudComplete){
                val historical=!state.complete
                val after=if(historical)state.after else state.cloudAfter?:"c:0"
                val page=NexusFilePreferenceReview.page(c,scopes,threshold,after,signal,automatic=true)
                for(row in page.rows){
                    signal.throwIfCanceled();if(stop())return changed
                    if(row.source.cloud==null)continue
                    val success=try{runCandidate(c,row,threshold,scopes,signal,stop)}
                        catch(cancel:android.os.OperationCanceledException){throw cancel}
                        catch(_:Exception){signal.throwIfCanceled();false}
                    if(row.source.sha!=null){
                        // A temporarily protected or unsettled candidate
                        // stays independently due without rescanning the roster.
                        db.execSQL("INSERT OR IGNORE INTO pending(sha,retry_after) VALUES(?,?)",arrayOf(row.source.sha,
                            System.currentTimeMillis()+(if(success)2000L else 30L*60*1000)))
                    }
                    changed=changed||success
                }
                if(historical){
                    val finished=page.next==null||page.next.startsWith("c:")
                    db.execSQL("UPDATE frontier SET after_key=?,complete=? WHERE slot=1 AND basis=?",
                        arrayOf(if(finished)null else page.next,if(finished)1 else 0,basis))
                }else db.execSQL("UPDATE frontier SET cloud_after=?,cloud_complete=?,cloud_checked=? WHERE slot=1 AND cloud_clock=?",
                    arrayOf(page.next,if(page.next==null)1 else 0,System.currentTimeMillis(),cloudClock))
                changed=true
            }
        }
        return changed
    }
}
