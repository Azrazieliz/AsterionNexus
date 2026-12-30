package com.asterion.nexus

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.SystemClock
import com.openlocal.office.core.FgPermanentStorage
import com.openlocal.office.core.FgProviderRateGate
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.io.InterruptedIOException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Independent metadata-only reconciliation. A bounded initial join visits
 * only registered SHA-certified cloud originals. Thereafter independent
 * live and confirmed departure keysets cover every format; neither absence
 * nor a different provider object grants retirement, taste or replacement. */
internal object NexusRegisteredRelocation {
    private const val PERIODIC=9577
    private const val NOW=9578
    private const val RETRY=9579
    private var running=false
    private var followup=false
    private class Journal(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-registered-relocation-v1.db",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE frontier(scope TEXT PRIMARY KEY,catalogue TEXT NOT NULL,generation INTEGER NOT NULL,baseline INTEGER NOT NULL,ceiling INTEGER NOT NULL,live_rev INTEGER NOT NULL,live_path TEXT NOT NULL,removed_rev INTEGER NOT NULL,removed_path TEXT NOT NULL,lane INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE pending(scope TEXT NOT NULL,fs_id INTEGER NOT NULL,path TEXT NOT NULL,sha TEXT NOT NULL,bytes INTEGER NOT NULL,md5 TEXT NOT NULL,attempt INTEGER NOT NULL,next_at INTEGER NOT NULL,PRIMARY KEY(scope,fs_id))")
            db.execSQL("CREATE INDEX pending_due ON pending(scope,next_at,fs_id)")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int)=Unit
    }
    private data class Cursor(val catalogue:String,val generation:Int,val baseline:Long,val ceiling:Long,
        val liveRev:Long,val livePath:String,val removedRev:Long,val removedPath:String,val lane:Int)
    private data class Pending(val id:Long,val path:String,val sha:String,val bytes:Long,val md5:String,val attempt:Int)
    data class Wake(val more:Boolean,val next:Long?)
    private fun current(c:Context)=FgPermanentStorage.current(c)?.takeUnless{it.paused||it.expired}?.browser
    private fun scheduler(c:Context)=c.getSystemService(JobScheduler::class.java)
    fun cancel(c:Context){val jobs=scheduler(c);jobs.cancel(PERIODIC);jobs.cancel(NOW);jobs.cancel(RETRY)}
    @Synchronized fun configure(c:Context){
        if(current(c)==null){cancel(c);return}
        val jobs=scheduler(c)
        if(jobs.getPendingJob(PERIODIC)==null){
            check(jobs.schedule(JobInfo.Builder(PERIODIC,ComponentName(c,NexusRegisteredRelocationJob::class.java))
                .setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setRequiresBatteryNotLow(true).setPeriodic(15*60_000L).build())==JobScheduler.RESULT_SUCCESS)
            request(c)
        }
    }
    private fun schedule(c:Context,id:Int,delay:Long){
        check(scheduler(c).schedule(JobInfo.Builder(id,ComponentName(c,NexusRegisteredRelocationJob::class.java))
            .setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setRequiresBatteryNotLow(true).setMinimumLatency(delay.coerceAtLeast(1000L)).build())==JobScheduler.RESULT_SUCCESS)
    }
    @Synchronized fun request(c:Context){
        if(current(c)==null)return
        if(running){followup=true;return}
        if(scheduler(c).getPendingJob(NOW)==null)schedule(c,NOW,1000L)
    }
    @Synchronized fun begin():Boolean{
        if(running){followup=true;return false}
        running=true;return true
    }
    @Synchronized fun finish(c:Context,wake:Wake){
        running=false
        val again=wake.more||followup
        followup=false
        if(current(c)==null)return
        if(again)schedule(c,NOW,1000L)
        val next=wake.next
        if(next!=null&&(!again||next>System.currentTimeMillis()))schedule(c,RETRY,next-System.currentTimeMillis())
        else scheduler(c).cancel(RETRY)
    }
    @Synchronized fun interrupted(){running=false;followup=true}
    private fun cursor(db:SQLiteDatabase,scope:String):Cursor?=db.rawQuery(
        "SELECT catalogue,generation,baseline,ceiling,live_rev,live_path,removed_rev,removed_path,lane FROM frontier WHERE scope=?",
        arrayOf(scope)).use{if(it.moveToFirst())Cursor(it.getString(0),it.getInt(1),it.getLong(2),it.getLong(3),it.getLong(4),it.getString(5),it.getLong(6),it.getString(7),it.getInt(8))else null}
    private fun saveBaseline(db:SQLiteDatabase,scope:String,id:Long)=db.execSQL("UPDATE frontier SET baseline=? WHERE scope=?",arrayOf(id,scope))
    private fun queue(db:SQLiteDatabase,old:NexusRegistry.RemoteLocation){
        // Keep a failure's backoff unless the actual selected old binding
        // changes. A new unrelated catalogue revision cannot reset it.
        db.execSQL("DELETE FROM pending WHERE scope=? AND fs_id=? AND (path<>? OR sha<>? OR bytes<>? OR md5<>?)",
            arrayOf(old.account,old.fsId,old.path,old.sha256,old.length,old.md5))
        db.execSQL("INSERT OR IGNORE INTO pending VALUES(?,?,?,?,?,?,0,0)",arrayOf(old.account,old.fsId,old.path,old.sha256,old.length,old.md5))
    }
    private fun remove(db:SQLiteDatabase,scope:String,id:Long)=db.execSQL("DELETE FROM pending WHERE scope=? AND fs_id=?",arrayOf(scope,id))
    private fun retry(db:SQLiteDatabase,scope:String,p:Pending,provider:Long=0L){
        val delay=minOf(24*60*60_000L,60_000L*(1L shl p.attempt.coerceIn(0,10)))
        db.execSQL("UPDATE pending SET attempt=?,next_at=? WHERE scope=? AND fs_id=?",
            arrayOf(minOf(30,p.attempt+1),maxOf(System.currentTimeMillis()+delay,provider),scope,p.id))
    }
    fun slice(c:Context,stop:()->Boolean):Wake=Journal(c).use{helper->
        val scope=current(c)?:return@use Wake(false,null)
        val deadline=SystemClock.elapsedRealtime()+15_000L
        fun checkActive(){if(stop()||Thread.currentThread().isInterrupted||current(c)!=scope)throw InterruptedIOException("Relocation paused")}
        fun time()=SystemClock.elapsedRealtime()<deadline
        val db=helper.writableDatabase
        val registry=NexusRegistry(c)
        val client=FgTeraboxClient.forScope(c,scope)
        FgTeraboxSearchIndex(c,client,scope,null).use indexUse@{index->
            checkActive()
            val observed=index.previewFrontier()
            if(observed.generation<=0)return@indexUse Wake(false,System.currentTimeMillis()+60_000L)
            val identity=index.corpusCatalogueIdentity()
            val previous=cursor(db,scope)
            if(previous==null||previous.catalogue!=identity||previous.generation!=observed.generation){
                // Store a fixed baseline ceiling and exact catalogue delta
                // boundary together. A current generation change does not
                // discard pending exact identities or restart previews.
                val ceiling=registry.relocationCeiling(scope)
                db.execSQL("INSERT OR REPLACE INTO frontier VALUES(?,?,?,?,?,?,?,?,?,0)",
                    arrayOf(scope,identity,observed.generation,0L,ceiling,observed.revision,"",observed.revision,""))
                // Include all rows at the captured revision: an equal-revision
                // path may be committed around the metadata boundary.
            }
            val progress=checkNotNull(cursor(db,scope))
            var more=false
            val first=progress.lane
            db.execSQL("UPDATE frontier SET lane=? WHERE scope=?",arrayOf((first+1)%4,scope))
            fun admitPage(rows:List<FgTeraboxSearchIndex.PreviewItem>,removed:Boolean){
                if(rows.isEmpty())return
                val ids=rows.mapNotNull{it.media.objectId.toLongOrNull()?.takeIf{id->id>0}}.distinct().toLongArray()
                val known=registry.relocationCandidates(scope,ids).associateBy{it.fsId}
                for(row in rows){
                    checkActive()
                    val m=row.media;val old=m.objectId.toLongOrNull()?.let{known[it]}?:continue
                    if(old.length!=m.size||old.md5!=m.checksum)continue
                    if(!removed&&old.path!=m.path||removed&&old.path==m.path&&NexusCloudRegisteredRelocation.hasObservedAlternative(c,old))
                        queue(db,old)
                }
                val last=rows.last()
                val sql=if(removed)"UPDATE frontier SET removed_rev=?,removed_path=? WHERE scope=?" else "UPDATE frontier SET live_rev=?,live_path=? WHERE scope=?"
                db.execSQL(sql,arrayOf(last.revision,last.media.path,scope))
            }
            for(offset in 0..3){
                checkActive();if(!time()){more=true;break}
                when((first+offset)%4){
                    0->{
                        if(progress.baseline>=progress.ceiling)continue
                        val page=registry.relocationBaseline(scope,progress.baseline,progress.ceiling,64)
                        for(old in page){
                            checkActive();if(!time()){more=true;break}
                            if(NexusCloudRegisteredRelocation.hasObservedAlternative(c,old))queue(db,old)
                            saveBaseline(db,scope,old.fsId)
                        }
                        if(time()&&page.size<64)saveBaseline(db,scope,progress.ceiling) else more=true
                    }
                    1,2->{
                        val removal=(first+offset)%4==2
                        val page=if(removal)index.duplicateCohortRemovalPage(observed.generation,progress.removedRev,progress.removedPath,128)
                            else index.relocationDeltaPage(observed.generation,progress.liveRev,progress.livePath,128)
                        checkActive()
                        // Queue + cursor commit together; a stopped process
                        // cannot lose a nomination behind the delta.
                        db.beginTransactionNonExclusive()
                        try{admitPage(page,removal);db.setTransactionSuccessful()}finally{db.endTransaction()}
                        if(page.size==128)more=true
                    }
                    else->{
                        val rows=db.rawQuery("SELECT fs_id,path,sha,bytes,md5,attempt FROM pending WHERE scope=? AND next_at<=? ORDER BY next_at,fs_id LIMIT 8",
                            arrayOf(scope,System.currentTimeMillis().toString())).use{r->buildList{while(r.moveToNext())add(Pending(r.getLong(0),r.getString(1),r.getString(2),r.getLong(3),r.getString(4),r.getInt(5)))}}
                        val known=registry.relocationCandidates(scope,rows.map{it.id}.toLongArray()).associateBy{it.fsId}
                        for(p in rows){
                            checkActive();if(!time()){more=true;break}
                            val old=known[p.id]
                            if(old==null||old.path!=p.path||old.sha256!=p.sha||old.length!=p.bytes||old.md5!=p.md5){remove(db,scope,p.id);continue}
                            try{
                                // A confirmed disappearance with no observed
                                // alternative becomes historical custody,
                                // not an endless network retry or deletion.
                                if(!NexusCloudRegisteredRelocation.hasObservedAlternative(c,old)){remove(db,scope,p.id);continue}
                                val next=NexusCloudRegisteredRelocation.recovered(c,registry,old)
                                if(next.path!=old.path)remove(db,scope,p.id) else retry(db,scope,p)
                            }catch(e:InterruptedIOException){throw e}
                            catch(e:Exception){retry(db,scope,p,(e as? FgProviderRateGate.RateLimitedException)?.retryAtMs?:0L)}
                        }
                        if(rows.size==8)more=true
                    }
                }
            }
            val next=db.rawQuery("SELECT MIN(next_at) FROM pending WHERE scope=?",arrayOf(scope)).use{
                if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null}
            // A catalogue mutation during processing gets another bounded
            // page even if the earlier page happened to be below its budget.
            if(index.previewFrontier().revision!=observed.revision)more=true
            Wake(more||next!=null&&next<=System.currentTimeMillis(),next)
        }
    }
}

class NexusRegisteredRelocationJob:JobService(){
    private val executor=Executors.newSingleThreadExecutor()
    @Volatile private var active:JobParameters?=null
    private var future:Future<*>?=null
    @Synchronized override fun onStartJob(params:JobParameters):Boolean{
        if(!NexusRegisteredRelocation.begin())return false
        active=params
        future=executor.submit{
            var wake=NexusRegisteredRelocation.Wake(false,System.currentTimeMillis()+60_000L)
            try{wake=NexusRegisteredRelocation.slice(applicationContext){active!==params}}
            catch(e:Exception){android.util.Log.w("NexusRelocation","Custody reconciliation deferred",e)}
            finally{synchronized(this){
                if(active===params){active=null;jobFinished(params,false)
                    runCatching{NexusRegisteredRelocation.finish(applicationContext,wake)}
                }
            }}
        }
        return true
    }
    @Synchronized override fun onStopJob(params:JobParameters):Boolean{
        if(active===params){active=null;future?.cancel(true);NexusRegisteredRelocation.interrupted()}
        return true
    }
    @Synchronized override fun onDestroy(){
        if(active!=null)NexusRegisteredRelocation.interrupted()
        active=null;future?.cancel(true);executor.shutdownNow();super.onDestroy()
    }
}
