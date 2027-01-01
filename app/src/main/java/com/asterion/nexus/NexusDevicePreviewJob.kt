package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.ComponentName
import android.os.SystemClock
import java.util.UUID
import java.io.InterruptedIOException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Persistent local-only work. The exact observed inventory remains bound
 * across restarts; retries are per ordinal and never restart a population.
 * Explicit refresh creates a new observation, not a silent replacement. */
internal object NexusDevicePreviewPreparation{
    private const val JOB=9564
    private const val NEXT_JOB=9565
    private const val WATCHDOG=9566
    private val P=NexusCorpusProtocol
    private class Db(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-device-preview-v1.sqlite",null,4){
        override fun onConfigure(db:SQLiteDatabase){db.setForeignKeyConstraintsEnabled(true)}
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE work(collection TEXT PRIMARY KEY,request_key TEXT NOT NULL,inventory TEXT NOT NULL DEFAULT '',epoch TEXT NOT NULL,enabled INTEGER NOT NULL DEFAULT 1,next_ordinal INTEGER NOT NULL DEFAULT 0,ready INTEGER NOT NULL DEFAULT 0,skipped INTEGER NOT NULL DEFAULT 0,state TEXT NOT NULL DEFAULT 'queued',next_at INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE TABLE retry(collection TEXT NOT NULL REFERENCES work(collection) ON DELETE CASCADE,ordinal INTEGER NOT NULL,attempt INTEGER NOT NULL,next_at INTEGER NOT NULL,reason TEXT NOT NULL,PRIMARY KEY(collection,ordinal))")
            db.execSQL("CREATE INDEX retry_due ON retry(collection,next_at,ordinal)")
            results(db)
            animationGap(db,false)
            gridGap(db,false)
        }
        private fun animationGap(db:SQLiteDatabase,legacy:Boolean){
            db.execSQL("CREATE TABLE IF NOT EXISTS animation_gap(collection TEXT PRIMARY KEY REFERENCES work(collection) ON DELETE CASCADE,inventory TEXT NOT NULL,cursor INTEGER NOT NULL,ceiling INTEGER NOT NULL)")
            if(legacy){
                db.execSQL("INSERT OR IGNORE INTO animation_gap SELECT collection,inventory,0,next_ordinal FROM work WHERE inventory<>'' AND next_ordinal>0")
                db.execSQL("UPDATE work SET state='queued',next_at=0 WHERE enabled=1 AND state IN ('prepared','unresolved originals') AND EXISTS(SELECT 1 FROM animation_gap g WHERE g.collection=work.collection)")
            }
        }
        private fun gridGap(db:SQLiteDatabase,legacy:Boolean){
            db.execSQL("CREATE TABLE IF NOT EXISTS legacy_grid_gap(collection TEXT PRIMARY KEY REFERENCES work(collection) ON DELETE CASCADE,inventory TEXT NOT NULL,cursor INTEGER NOT NULL,ceiling INTEGER NOT NULL)")
            if(legacy){
                db.execSQL("INSERT OR IGNORE INTO legacy_grid_gap SELECT collection,inventory,0,next_ordinal FROM work WHERE inventory<>'' AND next_ordinal>0")
                db.execSQL("UPDATE work SET state='queued',next_at=0 WHERE enabled=1 AND state IN ('prepared','unresolved originals') AND EXISTS(SELECT 1 FROM legacy_grid_gap g WHERE g.collection=work.collection)")
            }
        }
        private fun results(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE IF NOT EXISTS prepared_rows(collection TEXT NOT NULL REFERENCES work(collection) ON DELETE CASCADE,inventory TEXT NOT NULL,ordinal INTEGER NOT NULL,ready INTEGER NOT NULL,PRIMARY KEY(collection,inventory,ordinal))")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){
            if(old<2){
                results(db)
                // Metadata-only coverage repair for media formerly skipped
                // by the device lane. Existing exact WebP payloads and
                // individual failed attempts are retained.
                db.execSQL("UPDATE work SET next_ordinal=0,ready=0,skipped=0,next_at=0,state=CASE WHEN enabled=1 THEN 'queued' ELSE state END")
            }
            if(old<3)animationGap(db,true)
            if(old<4)gridGap(db,true)
        }
    }
    private data class Work(val collection:String,val request:String,val inventory:String,val epoch:String,val next:Long)
    data class Status(val enabled:Boolean,val ready:Long,val skipped:Long,val visited:Long,val pending:Long,val state:String)
    private fun collection(tree:Uri)=NexusCorpusConsent.inheritedId("device-tree","",tree.toString())
    fun status(c:Context,tree:Uri):Status=Db(c).use{h->
        h.readableDatabase.rawQuery("SELECT enabled,ready,skipped,next_ordinal,state,(SELECT COUNT(*) FROM retry r WHERE r.collection=w.collection) FROM work w WHERE collection=?",arrayOf(collection(tree))).use{
            if(it.moveToFirst())Status(it.getInt(0)!=0,it.getLong(1),it.getLong(2),it.getLong(3),it.getLong(5),it.getString(4))
            else Status(false,0,0,0,0,"not started")
        }
    }
    private fun scope(c:Context,id:String):NexusCorpusConsent.Scope{
        val s=NexusCorpusConsent.requireScope(c,NexusPartnerBridge.embeddedOwner(c),id)
        P.require(s.kind=="device-tree"&&s.inherited,"PERMISSION","Connected device folder required");return s
    }
    /** Existing explicitly connected device trees are part of the preview
     * population automatically. A deliberate pause remains authoritative.
     * Retained metadata maintenance may publish a successor inventory; only
     * then traverse that exact new observation, reusing unchanged pixels. */
    @Synchronized fun configure(c:Context){
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val active=NexusSourceRegistry(c).roots().filter{it.authority!=com.openlocal.office.core.FgTeraboxDocumentsProvider.AUTHORITY}
        Db(c).use{h->
            val db=h.writableDatabase
            for(tree in active){
                val id=collection(tree)
                try{
                    scope(c,id)
                    val latest=NexusCorpusInventory.latestPreviewInventory(c,owner,id)
                    val row=db.rawQuery("SELECT enabled,inventory,state FROM work WHERE collection=?",arrayOf(id)).use{
                        if(it.moveToFirst())Triple(it.getInt(0)!=0,it.getString(1),it.getString(2))else null
                    }
                    if(row==null){
                        db.execSQL("INSERT OR IGNORE INTO work(collection,request_key,inventory,epoch) VALUES(?,?,?,?)",arrayOf(id,UUID.randomUUID().toString(),latest.orEmpty(),UUID.randomUUID().toString()))
                    }else if(row.first&&((latest!=null&&row.second!=latest&&row.third in setOf("prepared","source changed","revoked","unresolved originals"))||
                        row.third=="revoked")){
                        db.beginTransactionNonExclusive()
                        try{
                            db.execSQL("DELETE FROM retry WHERE collection=?",arrayOf(id))
                            db.execSQL("DELETE FROM prepared_rows WHERE collection=?",arrayOf(id))
                            db.execSQL("DELETE FROM animation_gap WHERE collection=?",arrayOf(id))
                            db.execSQL("DELETE FROM legacy_grid_gap WHERE collection=?",arrayOf(id))
                            db.execSQL("UPDATE work SET request_key=?,inventory=?,epoch=?,next_ordinal=0,ready=0,skipped=0,state='queued',next_at=0 WHERE collection=? AND enabled=1",
                                arrayOf(UUID.randomUUID().toString(),latest.orEmpty(),UUID.randomUUID().toString(),id))
                            db.setTransactionSuccessful()
                        }finally{db.endTransaction()}
                    }
                }catch(interrupted:InterruptedIOException){throw interrupted}
                catch(_:Exception){/* Other authorized roots remain independent. */}
            }
        }
        wake(c,1000L)
    }

    @Synchronized fun set(c:Context,tree:Uri,enabled:Boolean,refresh:Boolean=false){
        val id=collection(tree)
        if(enabled)scope(c,id)
        val owner=NexusPartnerBridge.embeddedOwner(c)
        val retained=if(enabled)NexusCorpusInventory.latestPreviewInventory(c,owner,id) else null
        Db(c).use{h->
            val db=h.writableDatabase;db.beginTransactionNonExclusive()
            try{
                if(enabled){
                    if(refresh){
                        db.delete("work","collection=?",arrayOf(id))
                    }
                    db.execSQL("INSERT OR IGNORE INTO work(collection,request_key,inventory,epoch) VALUES(?,?,?,?)",arrayOf(id,UUID.randomUUID().toString(),retained.orEmpty(),UUID.randomUUID().toString()))
                }
                db.execSQL("UPDATE work SET enabled=?,epoch=?,state=?,next_at=0 WHERE collection=?",arrayOf(if(enabled)1 else 0,UUID.randomUUID().toString(),if(enabled)"queued" else "paused",id))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        wake(c,1000L)
    }
    @Synchronized private fun wake(c:Context,delay:Long,finished:Int=-1){
        val scheduler=c.getSystemService(JobScheduler::class.java)
        val due=Db(c).use{h->h.readableDatabase.rawQuery("SELECT MIN(next_at) FROM work WHERE enabled=1 AND state NOT IN ('prepared','source changed','revoked','unresolved originals')",null).use{if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null}}
        if(due==null){scheduler.cancel(WATCHDOG);return}
        val component=ComponentName(c,NexusDevicePreviewJob::class.java)
        // Periodic recovery survives a killed process between journal commit
        // and one-shot scheduling. It performs no provider reads when idle.
        if(scheduler.getPendingJob(WATCHDOG)==null)
            check(scheduler.schedule(JobInfo.Builder(WATCHDOG,component).setPersisted(true)
                .setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
                .setPeriodic(15*60_000L).build())==JobScheduler.RESULT_SUCCESS){"Device preview recovery unavailable"}
        val next=if(finished==JOB)NEXT_JOB else JOB
        if(listOf(JOB,NEXT_JOB).any{it!=finished&&scheduler.getPendingJob(it)!=null})return
        check(scheduler.schedule(JobInfo.Builder(next,component)
            .setPersisted(true).setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
            .setMinimumLatency(maxOf(delay,due-System.currentTimeMillis())).build())==JobScheduler.RESULT_SUCCESS){"Device preview wake unavailable"}
    }
    fun afterJob(c:Context,finished:Int){wake(c,1000L,finished)}
    private fun active(db:SQLiteDatabase,w:Work,stop:()->Boolean){
        if(stop()||Thread.currentThread().isInterrupted||!db.rawQuery("SELECT 1 FROM work WHERE collection=? AND epoch=? AND enabled=1",arrayOf(w.collection,w.epoch)).use{it.moveToFirst()})
            throw InterruptedIOException("Device preview paused")
    }
    private fun state(db:SQLiteDatabase,w:Work,state:String,next:Long){
        db.execSQL("UPDATE work SET state=?,next_at=? WHERE collection=? AND epoch=? AND enabled=1",arrayOf(state,next,w.collection,w.epoch))
    }
    private fun retry(db:SQLiteDatabase,w:Work,ordinal:Long,attempt:Int,e:Exception){
        val reason=if(e is NexusCorpusProtocol.Denied)e.code else e.javaClass.simpleName
        // A stale row remains visible and requires a new observation.
        // Never retry it against a different version under its old identity.
        val next=if(reason in setOf("STALE","REVOKED","PERMISSION","UNSUPPORTED"))Long.MAX_VALUE else
            System.currentTimeMillis()+minOf(24*60*60_000L,60_000L*(1L shl attempt.coerceIn(0,10)))
        db.execSQL("INSERT OR REPLACE INTO retry VALUES(?,?,?,?,?)",arrayOf(w.collection,ordinal,attempt+1,next,reason))
    }
    private fun apply(c:Context,db:SQLiteDatabase,w:Work,s:NexusCorpusConsent.Scope,e:NexusCorpusInventory.Entry,attempt:Int,advance:Boolean,stop:()->Boolean){
        active(db,w,stop);scope(c,w.collection)
        var ready=false;var failure:Exception?=null
        try{ready=NexusDevicePreviews.prepare(c,s,e)}
        catch(x:InterruptedIOException){if(stop()||Thread.currentThread().isInterrupted)throw x else failure=x}
        catch(x:Exception){failure=x}
        db.beginTransactionNonExclusive()
        try{
            active(db,w,stop);scope(c,w.collection)
            val old=db.rawQuery("SELECT ready FROM prepared_rows WHERE collection=? AND inventory=? AND ordinal=?",
                arrayOf(w.collection,w.inventory,e.ordinal.toString())).use{if(it.moveToFirst())it.getInt(0)else null}
            if(failure==null){
                db.delete("retry","collection=? AND ordinal=?",arrayOf(w.collection,e.ordinal.toString()))
                val value=if(ready)1 else 0
                db.execSQL("INSERT OR REPLACE INTO prepared_rows VALUES(?,?,?,?)",arrayOf(w.collection,w.inventory,e.ordinal,value))
                db.execSQL("UPDATE work SET ready=ready+?,skipped=skipped+? WHERE collection=? AND epoch=?",
                    arrayOf(value-(old?:0),(1-value)-(old?.let{1-it}?:0),w.collection,w.epoch))
            }else{
                if(old!=null){
                    db.execSQL("DELETE FROM prepared_rows WHERE collection=? AND inventory=? AND ordinal=?",arrayOf(w.collection,w.inventory,e.ordinal))
                    db.execSQL("UPDATE work SET ready=ready-?,skipped=skipped-? WHERE collection=? AND epoch=?",
                        arrayOf(old,1-old,w.collection,w.epoch))
                }
                retry(db,w,e.ordinal,attempt,failure)
            }
            if(advance)db.execSQL("UPDATE work SET next_ordinal=? WHERE collection=? AND epoch=?",arrayOf(e.ordinal+1,w.collection,w.epoch))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        if(failure is com.openlocal.office.core.FgDerivedPreviewCache.StoragePressure)throw failure
    }
    fun slice(c:Context,stop:()->Boolean)=Db(c).use{h->
        val db=h.writableDatabase;val owner=NexusPartnerBridge.embeddedOwner(c)
        val jobs=db.rawQuery("SELECT collection,request_key,inventory,epoch,next_ordinal FROM work WHERE enabled=1 AND next_at<=? AND state NOT IN ('prepared','source changed','revoked','unresolved originals') ORDER BY next_at,collection LIMIT 8",arrayOf(System.currentTimeMillis().toString())).use{r->
            buildList{while(r.moveToNext())add(Work(r.getString(0),r.getString(1),r.getString(2),r.getString(3),r.getLong(4)))}
        }
        val deadline=SystemClock.elapsedRealtime()+25_000L
        for(saved in jobs){
            if(stop()||SystemClock.elapsedRealtime()>=deadline)break
            var w=saved
            try{
                active(db,w,stop);val s=scope(c,w.collection)
                if(w.inventory.isEmpty()){
                    val actual=NexusCorpusInventory.begin(c,owner,org.json.JSONObject().put("collectionId",w.collection).put("purpose","library_read").put("inventoryKey",w.request)).getJSONObject("inventory")
                    val id=actual.getString("inventoryId")
                    active(db,w,stop)
                    db.execSQL("UPDATE work SET inventory=? WHERE collection=? AND epoch=?",arrayOf(id,w.collection,w.epoch))
                    w=w.copy(inventory=id)
                }
                val inventory=NexusCorpusInventory.status(c,owner,w.inventory).getJSONObject("inventory")
                if(inventory.getString("state")=="FAILED"){
                    val error=inventory.optString("errorCode")
                    if(error in setOf("UNAVAILABLE","RESOURCE"))NexusCorpusInventory.resume(c,owner,w.inventory)
                    else {state(db,w,"source changed",Long.MAX_VALUE);continue}
                }
                // Format migrations own independent old metadata cursors.
                // A long producer or an interruption doesn't replay or
                // advance the ordinary inventory continuation.
                for(table in listOf("animation_gap","legacy_grid_gap")){
                    if(SystemClock.elapsedRealtime()>=deadline)break
                    val gap=db.rawQuery("SELECT inventory,cursor,ceiling FROM $table WHERE collection=?",arrayOf(w.collection)).use{r->
                        if(r.moveToFirst())Triple(r.getString(0),r.getLong(1),r.getLong(2))else null}?:continue
                    if(gap.first!=w.inventory||gap.second>=gap.third){
                        db.delete(table,"collection=?",arrayOf(w.collection))
                    }else{
                        val missing=if(table=="animation_gap")NexusCorpusInventory.previewAnimationRows(c,owner,w.inventory,gap.second,gap.third,2)
                            else NexusCorpusInventory.previewLegacyGridRows(c,owner,w.inventory,gap.second,gap.third,2)
                        if(missing.isEmpty())db.delete(table,"collection=?",arrayOf(w.collection))
                        else for(e in missing){
                            if(SystemClock.elapsedRealtime()>=deadline)break
                            apply(c,db,w,s,e,0,false,stop)
                            active(db,w,stop)
                            db.execSQL("UPDATE $table SET cursor=? WHERE collection=? AND inventory=?",arrayOf(e.ordinal+1,w.collection,w.inventory))
                        }
                    }
                }
                val retries=db.rawQuery("SELECT ordinal,attempt FROM retry WHERE collection=? AND next_at<=? ORDER BY next_at,ordinal LIMIT 2",arrayOf(w.collection,System.currentTimeMillis().toString())).use{r->
                    buildList{while(r.moveToNext())add(r.getLong(0) to r.getInt(1))}
                }
                for((ordinal,attempt) in retries){
                    if(SystemClock.elapsedRealtime()>=deadline)break
                    val e=NexusCorpusInventory.previewRows(c,owner,w.inventory,ordinal,1).single()
                    apply(c,db,w,s,e,attempt,false,stop)
                }
                val entries=NexusCorpusInventory.previewRows(c,owner,w.inventory,w.next,8)
                for(e in entries){
                    if(SystemClock.elapsedRealtime()>=deadline)break
                    val delayed=db.rawQuery("SELECT next_at FROM retry WHERE collection=? AND ordinal=?",
                        arrayOf(w.collection,e.ordinal.toString())).use{if(it.moveToFirst())it.getLong(0)else null}
                    if(delayed!=null&&delayed>System.currentTimeMillis()){
                        // The live cursor is independent of failed items.
                        db.execSQL("UPDATE work SET next_ordinal=? WHERE collection=? AND epoch=?",
                            arrayOf(e.ordinal+1,w.collection,w.epoch))
                    }else apply(c,db,w,s,e,0,true,stop)
                }
                if(entries.isNotEmpty()||db.rawQuery("SELECT 1 FROM animation_gap WHERE collection=? UNION ALL SELECT 1 FROM legacy_grid_gap WHERE collection=? LIMIT 1",arrayOf(w.collection,w.collection)).use{it.moveToFirst()}){
                    state(db,w,"preparing",0);continue
                }
                val retry=db.rawQuery("SELECT COUNT(*),MIN(next_at) FROM retry WHERE collection=?",arrayOf(w.collection)).use{it.moveToFirst();it.getLong(0) to if(it.isNull(1))Long.MAX_VALUE else it.getLong(1)}
                val complete=inventory.getString("state")=="READY"&&w.next==inventory.getLong("observedAssetCount")
                when{
                    !complete->state(db,w,"waiting for inventory",System.currentTimeMillis()+10_000L)
                    retry.first==0L->state(db,w,"prepared",Long.MAX_VALUE)
                    retry.second==Long.MAX_VALUE->state(db,w,"unresolved originals",Long.MAX_VALUE)
                    else->state(db,w,"previews awaiting retry",retry.second)
                }
            }catch(e:InterruptedIOException){if(stop()||Thread.currentThread().isInterrupted)break}
            catch(e:NexusCorpusProtocol.Denied){state(db,w,if(e.code=="REVOKED"||e.code=="PERMISSION")"revoked" else if(e.code=="STALE")"source changed" else "waiting for source",if(e.code in setOf("REVOKED","PERMISSION","STALE"))Long.MAX_VALUE else System.currentTimeMillis()+60_000L)}
            catch(e:Exception){state(db,w,"waiting for source",System.currentTimeMillis()+60_000L)}
        }
    }
}

class NexusDevicePreviewJob:JobService(){
    private val executor=Executors.newSingleThreadExecutor()
    @Volatile private var running:JobParameters?=null
    private var future:Future<*>?=null
    @Synchronized override fun onStartJob(params:JobParameters):Boolean{
        if(running!=null)return false
        running=params
        future=executor.submit{
            try{NexusDevicePreviewPreparation.slice(applicationContext){running!==params}}
            finally{synchronized(this){
                if(running===params){running=null;jobFinished(params,false)
                    runCatching{NexusDevicePreviewPreparation.afterJob(applicationContext,params.jobId)}}
            }}
        };return true
    }
    @Synchronized override fun onStopJob(params:JobParameters):Boolean{
        if(running===params){running=null;future?.cancel(true)}
        return true
    }
    @Synchronized override fun onDestroy(){running=null;future?.cancel(true);executor.shutdownNow();super.onDestroy()}
}
