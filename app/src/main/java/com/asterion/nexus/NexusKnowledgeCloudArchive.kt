package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.azrael.pixivdumpsync.AppPower
import com.openlocal.office.core.FgPermanentStorage
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Durable Nexus-side archive intake for actual issued Knowledge receipts.
 * One metadata backfill per owner, then exact incremental publication hooks.
 * Reuses the existing signed package/page archive and keeps local packages;
 * neither an absent receipt nor an unfinished Creator proposal is uploaded. */
internal object NexusKnowledgeCloudArchive {
    private class Ledger(c:Context):SQLiteOpenHelper(c,"nexus-knowledge-cloud-intake.sqlite",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE issued(scope TEXT NOT NULL,namespace TEXT NOT NULL,sha TEXT NOT NULL,profile TEXT NOT NULL,revision TEXT NOT NULL,bytes INTEGER NOT NULL,done INTEGER NOT NULL DEFAULT 0,next_at INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,namespace,sha)) WITHOUT ROWID")
            db.execSQL("CREATE INDEX issued_due ON issued(scope,done,next_at)")
            db.execSQL("CREATE TABLE backfill(scope TEXT PRIMARY KEY NOT NULL) WITHOUT ROWID")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,next:Int)=error("Knowledge archive migration required")
        fun insert(scope:String,pin:NexusPrivateReviewSource.Binding){
            NexusPrivateReviewSource.validate(pin);require(pin.kind=="knowledge")
            writableDatabase.insertWithOnConflict("issued",null,ContentValues().apply{
                put("scope",scope);put("namespace",pin.namespace);put("sha",pin.sha);put("profile",pin.profile)
                put("revision",pin.revision);put("bytes",pin.bytes)
            },SQLiteDatabase.CONFLICT_IGNORE)
        }
        /** A local issued file created before connection has no historic
         * remote account. Assign only that unbound source once; a previously
         * scoped archive obligation always keeps its original owner. */
        fun bindUnassigned(scope:String){
            val db=writableDatabase;db.beginTransactionNonExclusive()
            try{
                db.execSQL("""INSERT OR IGNORE INTO issued(scope,namespace,sha,profile,revision,bytes,done,next_at)
                    SELECT ?,a.namespace,a.sha,a.profile,a.revision,a.bytes,0,0 FROM issued a WHERE a.scope='' AND NOT EXISTS
                    (SELECT 1 FROM issued prior WHERE prior.scope<>'' AND prior.namespace=a.namespace AND prior.sha=a.sha)""",arrayOf(scope))
                db.execSQL("DELETE FROM issued WHERE scope=''")
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun backfilled(scope:String)=readableDatabase.rawQuery("SELECT 1 FROM backfill WHERE scope=?",arrayOf(scope)).use{it.moveToFirst()}
        fun completeBackfill(scope:String){writableDatabase.execSQL("INSERT OR IGNORE INTO backfill(scope) VALUES(?)",arrayOf(scope))}
        fun next(scope:String):NexusPrivateReviewSource.Binding?=readableDatabase.rawQuery(
            "SELECT namespace,sha,profile,revision,bytes FROM issued WHERE scope=? AND done=0 AND next_at<=? ORDER BY next_at,namespace,sha LIMIT 1",
            arrayOf(scope,System.currentTimeMillis().toString())).use{r->
            if(!r.moveToFirst())null else NexusPrivateReviewSource.Binding("knowledge",r.getString(1),r.getString(0),r.getString(2),r.getString(3),r.getString(1),r.getLong(4))
        }
        fun committed(pin:NexusPrivateReviewSource.Binding){
            // Wake only the same durable intent and its existing scope. A
            // receipt update must never reopen a verified archive.
            writableDatabase.execSQL("UPDATE issued SET next_at=0 WHERE namespace=? AND sha=? AND revision=? AND bytes=? AND done=0",
                arrayOf(pin.namespace,pin.sha,pin.revision,pin.bytes))
        }
        fun result(scope:String,pin:NexusPrivateReviewSource.Binding,done:Boolean){
            writableDatabase.execSQL("UPDATE issued SET done=?,next_at=? WHERE scope=? AND namespace=? AND sha=? AND revision=? AND bytes=?",
                arrayOf(if(done)1 else 0,if(done)0L else System.currentTimeMillis()+15*60_000L,scope,pin.namespace,pin.sha,pin.revision,pin.bytes))
        }
    }
    private val workerLock=java.util.concurrent.locks.ReentrantLock()
    private const val NOW="nexus-issued-knowledge-archive"
    private const val PERIODIC="nexus-issued-knowledge-archive-periodic"
    /** Persist intake *before* the local signed receipt is committed. A
     * crash at any later boundary leaves an exact queued pin independent of
     * Library index/UI publication. The worker must reopen the actual issued
     * receipt before any transfer, so a not-yet-committed intent cannot upload. */
    fun recordIntent(c:Context,pin:NexusPrivateReviewSource.Binding){
        val scope=FgPermanentStorage.current(c)?.browser.orEmpty()
        Ledger(c).use{it.insert(scope,pin)}
    }
    fun receiptCommitted(c:Context,pin:NexusPrivateReviewSource.Binding){
        Ledger(c).use{it.committed(pin)}
        schedule(c)
    }
    fun offer(c:Context,refs:List<NexusResultIndex.Ref>){
        if(refs.isEmpty())return
        val scope=FgPermanentStorage.current(c)?.browser.orEmpty()
        Ledger(c).use{db->for(ref in refs){require(ref.knowledge);db.insert(scope,
            NexusPrivateReviewSource.Binding("knowledge",ref.sha,ref.id,ref.profile,ref.revision,ref.sha,ref.bytes))}}
        schedule(c)
    }
    fun schedule(c:Context){
        if(!AppPower.enabled(c)||NexusCloudPublication.directDestination(c)==null)return
        val constraints=Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()
        val manager=WorkManager.getInstance(c)
        manager.enqueueUniquePeriodicWork(PERIODIC,ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<NexusKnowledgeCloudArchiveWorker>(15L,TimeUnit.MINUTES).setConstraints(constraints).build())
        manager.enqueueUniqueWork(NOW,ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<NexusKnowledgeCloudArchiveWorker>().setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,1L,TimeUnit.MINUTES).build())
    }
    fun run(c:Context,stop:AtomicBoolean,signal:CancellationSignal):Boolean{
        val owner=FgPermanentStorage.current(c)?:return true
        if(owner.paused||owner.expired||!AppPower.enabled(c))return true
        if(!workerLock.tryLock())return false
        try{
            fun active(){signal.throwIfCanceled();require(!stop.get()&&AppPower.enabled(c)&&
                FgPermanentStorage.current(c)?.let{it.generation==owner.generation&&!it.paused&&!it.expired}==true)}
            Ledger(c).use{db->
                active();db.bindUnassigned(owner.browser)
                if(!db.backfilled(owner.browser)){
                    var complete=true
                    NexusKnowledgeFiles.visitReceipts(c){_,read->
                        active()
                        try{db.insert(owner.browser,NexusKnowledgeFiles.binding(read()))}
                        catch(error:Exception){signal.throwIfCanceled();if(error.message!="Canonical K07 belongs to the authority review")complete=false}
                    }
                    active();if(complete)db.completeBackfill(owner.browser)
                }
                val deadline=android.os.SystemClock.elapsedRealtime()+6L*60_000L
                while(android.os.SystemClock.elapsedRealtime()<deadline){
                    active();val pin=db.next(owner.browser)?:return true
                    // Reopen the exact issued receipt, then reuse the existing
                    // native package archive. No newer revision substitutes.
                    val completed=try{
                        require(NexusKnowledgeFiles.binding(NexusKnowledgeFiles.metadata(c,pin))==pin)
                        if(!NexusLearningCloudArchive.backupKnowledge(c,pin,owner.browser,stop,signal))return false
                        true
                    }catch(_:Exception){signal.throwIfCanceled();false}
                    active();db.result(owner.browser,pin,completed)
                }
                return db.next(owner.browser)==null
            }
        }finally{workerLock.unlock()}
    }
}
class NexusKnowledgeCloudArchiveWorker(c:Context,params:WorkerParameters):Worker(c,params){
    private val stop=AtomicBoolean(false);private val signal=CancellationSignal()
    override fun onStopped(){stop.set(true);signal.cancel();super.onStopped()}
    override fun doWork():Result=try{
        if(NexusKnowledgeCloudArchive.run(applicationContext,stop,signal))Result.success()else Result.retry()
    }catch(_:Exception){if(isStopped)Result.success()else Result.retry()}
}
