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
import com.openlocal.office.core.FgDerivedPreviewCache
import com.openlocal.office.core.FgRounderOriginalPreviews
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import com.openlocal.office.core.FgProviderRateGate
import java.io.InterruptedIOException
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** Opt-in preparation of disposable previews, not acquisition/training.
 * One retained delta cursor per authorized account + folder. A restart
 * resumes the exact cursor; a later metadata revision becomes new work.
 * Temporary failures are separate persistent retries, never a full rescan. */
internal object NexusPreviewPreparation {
    private const val PERIODIC=9561
    private const val NOW=9562
    private const val RETRY=9563
    private val catalogueChanged=java.util.concurrent.atomic.AtomicBoolean(false)
    private var running=false
    private var followup=false
    private class Db(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-preview-preparation-v1.db",null,1){
        override fun onConfigure(db:SQLiteDatabase){db.setForeignKeyConstraintsEnabled(true)}
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE jobs(scope TEXT NOT NULL,folder TEXT NOT NULL,enabled INTEGER NOT NULL DEFAULT 1,generation INTEGER NOT NULL DEFAULT 0,revision INTEGER NOT NULL DEFAULT -1,path TEXT NOT NULL DEFAULT '',ready INTEGER NOT NULL DEFAULT 0,visited INTEGER NOT NULL DEFAULT 0,state TEXT NOT NULL DEFAULT 'queued',next_at INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,folder))")
            db.execSQL("CREATE TABLE retries(scope TEXT NOT NULL,folder TEXT NOT NULL,path TEXT NOT NULL,revision INTEGER NOT NULL,attempt INTEGER NOT NULL,retry_at INTEGER NOT NULL,reason TEXT NOT NULL,PRIMARY KEY(scope,folder,path),FOREIGN KEY(scope,folder) REFERENCES jobs(scope,folder) ON DELETE CASCADE)")
            db.execSQL("CREATE INDEX retry_due ON retries(scope,folder,retry_at,path)")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){}
    }
    private data class Job(val scope:String,val folder:String,val generation:Int,val revision:Long,val path:String)
    private data class Retry(val path:String,val revision:Long,val attempt:Int)
    data class Status(val enabled:Boolean,val ready:Long,val visited:Long,val pending:Long,val state:String)
    fun status(c:Context,scopes:List<String>,folder:String):List<Status> = Db(c).use{h->
        scopes.map{scope->
            h.readableDatabase.rawQuery("SELECT enabled,ready,visited,state,(SELECT COUNT(*) FROM retries r WHERE r.scope=j.scope AND r.folder=j.folder) FROM jobs j WHERE scope=? AND folder=?",arrayOf(scope,folder)).use{
                if(it.moveToFirst())Status(it.getInt(0)!=0,it.getLong(1),it.getLong(2),it.getLong(4),it.getString(3))
                else Status(false,0,0,0,"not started")
            }
        }
    }
    fun setEnabled(c:Context,scopes:List<String>,folder:String,enabled:Boolean){
        require(folder.startsWith("/")&&!folder.contains("//")&&folder.split('/').none{it==".."||it=="."})
        val connected=FgTeraboxClient.accounts(c).map{it.scope}.toSet()
        require(scopes.isNotEmpty()&&scopes.all{it in connected}){"Connect the selected accounts"}
        Db(c).use{h->
            val db=h.writableDatabase;db.beginTransactionNonExclusive()
            try{
                for(scope in scopes){
                    if(enabled)db.execSQL("INSERT OR IGNORE INTO jobs(scope,folder) VALUES(?,?)",arrayOf(scope,folder))
                    db.execSQL("UPDATE jobs SET enabled=?,state=?,next_at=0 WHERE scope=? AND folder=?",arrayOf(if(enabled)1 else 0,if(enabled)"queued" else "paused",scope,folder))
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        configure(c)
        if(enabled)request(c,1000L)
    }
    fun configure(c:Context){
        val enabled=Db(c).use{h->h.readableDatabase.rawQuery("SELECT 1 FROM jobs WHERE enabled=1 LIMIT 1",null).use{it.moveToFirst()}}
        val scheduler=c.getSystemService(JobScheduler::class.java)
        if(!enabled){scheduler.cancel(PERIODIC);scheduler.cancel(NOW);scheduler.cancel(RETRY);return}
        if(scheduler.getPendingJob(PERIODIC)!=null)return
        scheduler.schedule(JobInfo.Builder(PERIODIC,ComponentName(c,NexusPreviewPreparationJob::class.java))
            .setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).setPeriodic(15*60_000L).build())
    }
    private fun schedule(c:Context,id:Int,delay:Long){
        val scheduler=c.getSystemService(JobScheduler::class.java)
        check(scheduler.schedule(JobInfo.Builder(id,ComponentName(c,NexusPreviewPreparationJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
            .setPersisted(true).setMinimumLatency(delay.coerceAtLeast(1000L)).build())==JobScheduler.RESULT_SUCCESS){
            "Preview preparation wake could not be queued"
        }
    }
    @Synchronized fun request(c:Context,delay:Long){
        if(running){followup=true;return}
        val scheduler=c.getSystemService(JobScheduler::class.java)
        if(scheduler.getPendingJob(NOW)==null)schedule(c,NOW,delay)
    }
    @Synchronized fun onCatalogueChanged(c:Context){
        if(c.getSystemService(JobScheduler::class.java).getPendingJob(PERIODIC)==null)return
        catalogueChanged.set(true)
        request(c,1000L)
    }
    @Synchronized fun beginActivation():Boolean{
        if(running){followup=true;return false}
        running=true
        return true
    }
    @Synchronized fun endActivation(c:Context,more:Boolean){
        running=false
        val again=more||followup||catalogueChanged.get()
        followup=false
        val scheduler=c.getSystemService(JobScheduler::class.java)
        if(scheduler.getPendingJob(PERIODIC)==null)return
        if(again)schedule(c,NOW,1000L)
        else{
            val next=Db(c).use{h->h.readableDatabase.rawQuery(
                "SELECT MIN(next_at) FROM jobs WHERE enabled=1 AND state IN ('queued','preparing','previews awaiting retry','waiting for source','storage pressure')",null
            ).use{if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null}}
            if(next==null)scheduler.cancel(RETRY)
            else schedule(c,RETRY,next-System.currentTimeMillis())
        }
    }
    @Synchronized fun interrupted(){running=false}

    private fun active(db:SQLiteDatabase,j:Job):Boolean=db.rawQuery("SELECT 1 FROM jobs WHERE scope=? AND folder=? AND enabled=1",arrayOf(j.scope,j.folder)).use{it.moveToFirst()}
    private fun checkActive(db:SQLiteDatabase,j:Job,stop:()->Boolean){
        if(stop()||Thread.currentThread().isInterrupted||!active(db,j))throw InterruptedIOException("Preview preparation paused")
    }
    private fun state(db:SQLiteDatabase,j:Job,state:String,next:Long){
        db.execSQL("UPDATE jobs SET state=?,next_at=? WHERE scope=? AND folder=? AND enabled=1",arrayOf(state,next,j.scope,j.folder))
    }
    private fun failure(db:SQLiteDatabase,j:Job,item:FgTeraboxSearchIndex.PreviewItem,attempt:Int,e:Exception){
        val wait=minOf(24*60*60_000L,60_000L*(1L shl minOf(attempt,10)))
        val provider=(e as? FgProviderRateGate.RateLimitedException)?.retryAtMs?:0L
        db.execSQL("INSERT OR REPLACE INTO retries(scope,folder,path,revision,attempt,retry_at,reason) VALUES(?,?,?,?,?,?,?)",arrayOf(j.scope,j.folder,item.media.path,item.revision,attempt+1,maxOf(System.currentTimeMillis()+wait,provider),e.javaClass.simpleName))
    }
    private fun prepare(c:Context,client:FgTeraboxClient,index:FgTeraboxSearchIndex,j:Job,item:FgTeraboxSearchIndex.PreviewItem):Boolean{
        val m=item.media
        val book=NexusFolderPolicy.visible("Books",m.path,FgTeraboxClient.mime(m.name),false)
        if(m.kind!="image"&&m.kind!="video"&&!book)return false
        if(m.modified<=0||m.objectId=="0"||m.objectId.isBlank())throw IOException("Exact provider revision not yet observed")
        client.requireScope(j.scope)
        val current=index.previewExact(j.generation,m.path)
        if(current==null||current.revision!=item.revision||current.media.uri()!=m.uri())
            throw IOException("Preview revision changed before preparation")
        val key=FgDerivedPreviewCache.cloudIdentity(j.scope,m.path,m.objectId,m.size,m.modified,
            if(book)"book-cover" else if(m.kind=="image")"original-still" else "visible",m.checksum)
        if(!FgDerivedPreviewCache.hasVerifiedDurable(c,key)){
            if(book)NexusBookCovers.load(c,m.uri(),m.name,m.size,m.modified,m.objectId)
            else FgRounderOriginalPreviews(c,client,m.checksum).loadPreview(m.path,m.size,m.modified,m.objectId,m.parent,m.page,true)
            if(!FgDerivedPreviewCache.hasVerifiedDurable(c,key))throw IOException("Durable original-quality preview not available yet")
        }
        client.requireScope(j.scope)
        val confirmed=index.previewExact(j.generation,m.path)
        if(confirmed==null||confirmed.revision!=item.revision||confirmed.media.uri()!=m.uri())
            throw IOException("Preview revision changed")
        return true
    }
    /** Return true only if there is immediately runnable work. Provider and
     * disk backoff never restart the catalogue or a completed cursor. */
    fun slice(c:Context,stop:()->Boolean):Boolean=Db(c).use{h->
        val db=h.writableDatabase
        if(catalogueChanged.getAndSet(false)){
            // Wake only catalogue waiters. Individual retry_at values and
            // provider/storage backoff are not bypassed by metadata changes.
            db.execSQL("UPDATE jobs SET next_at=0 WHERE enabled=1 AND state IN ('indexed previews prepared','waiting for catalogue','previews awaiting retry')")
        }
        val deadline=SystemClock.elapsedRealtime()+25_000L
        val jobs=db.rawQuery("SELECT scope,folder,generation,revision,path FROM jobs WHERE enabled=1 AND next_at<=? ORDER BY next_at,scope,folder LIMIT 16",arrayOf(System.currentTimeMillis().toString())).use{rows->
            buildList{while(rows.moveToNext())add(Job(rows.getString(0),rows.getString(1),rows.getInt(2),rows.getLong(3),rows.getString(4)))}
        }
        var more=false
        for(saved in jobs){
            if(stop()||Thread.currentThread().isInterrupted)return@use false
            if(SystemClock.elapsedRealtime()>=deadline){more=true;break}
            try{
                checkActive(db,saved,stop)
                val cloud=FgTeraboxClient.forScope(c,saved.scope);cloud.requireScope(saved.scope)
                FgTeraboxSearchIndex(c,cloud,saved.scope,null).use indexUse@{index->
                    val frontier=index.previewFrontier()
                    if(frontier.generation<=0){
                        state(db,saved,"waiting for catalogue",System.currentTimeMillis()+60_000L)
                        return@indexUse
                    }
                    val j=if(saved.generation!=frontier.generation){
                        // Only an actual catalogue identity change starts a
                        // new metadata cursor; existing WebPs are reused.
                        db.beginTransactionNonExclusive()
                        try{
                            db.execSQL("UPDATE jobs SET generation=?,revision=-1,path='' WHERE scope=? AND folder=?",arrayOf(frontier.generation,saved.scope,saved.folder))
                            db.execSQL("DELETE FROM retries WHERE scope=? AND folder=?",arrayOf(saved.scope,saved.folder))
                            db.setTransactionSuccessful()
                        }finally{db.endTransaction()}
                        saved.copy(generation=frontier.generation,revision=-1,path="")
                    }else saved
                    state(db,j,"preparing",0)
                    val due=db.rawQuery("SELECT path,revision,attempt FROM retries WHERE scope=? AND folder=? AND retry_at<=? ORDER BY retry_at,path LIMIT 4",arrayOf(j.scope,j.folder,System.currentTimeMillis().toString())).use{rows->
                        buildList{while(rows.moveToNext())add(Retry(rows.getString(0),rows.getLong(1),rows.getInt(2)))}
                    }
                    for(retry in due){
                        if(SystemClock.elapsedRealtime()>=deadline){more=true;break}
                        checkActive(db,j,stop)
                        val item=index.previewExact(j.generation,retry.path)
                        if(item==null||item.revision!=retry.revision){
                            db.execSQL("DELETE FROM retries WHERE scope=? AND folder=? AND path=?",arrayOf(j.scope,j.folder,retry.path));continue
                        }
                        try{
                            val ready=prepare(c,cloud,index,j,item)
                            checkActive(db,j,stop)
                            db.beginTransactionNonExclusive()
                            try{
                                db.execSQL("DELETE FROM retries WHERE scope=? AND folder=? AND path=?",arrayOf(j.scope,j.folder,retry.path))
                                if(ready)db.execSQL("UPDATE jobs SET ready=ready+1 WHERE scope=? AND folder=?",arrayOf(j.scope,j.folder))
                                db.setTransactionSuccessful()
                            }finally{db.endTransaction()}
                        }catch(e:InterruptedIOException){throw e}
                        catch(e:InterruptedException){throw e}
                        catch(e:Exception){
                            failure(db,j,item,retry.attempt,e)
                            if(e is FgProviderRateGate.RateLimitedException||e is FgDerivedPreviewCache.StoragePressure)throw e
                        }
                    }
                    if(SystemClock.elapsedRealtime()>=deadline){more=true;return@indexUse}
                    val rows=index.previewDeltaPage(j.folder,j.generation,j.revision,j.path,16)
                    for(item in rows){
                        if(SystemClock.elapsedRealtime()>=deadline){more=true;break}
                        checkActive(db,j,stop)
                        var ready=false;var error:Exception?=null
                        try{ready=prepare(c,cloud,index,j,item)}
                        catch(e:InterruptedIOException){throw e}
                        catch(e:InterruptedException){throw e}
                        catch(e:Exception){error=e}
                        checkActive(db,j,stop)
                        db.beginTransactionNonExclusive()
                        try{
                            if(error!=null)failure(db,j,item,0,error)
                            else db.execSQL("DELETE FROM retries WHERE scope=? AND folder=? AND path=?",arrayOf(j.scope,j.folder,item.media.path))
                            db.execSQL("UPDATE jobs SET revision=?,path=?,visited=visited+1,ready=ready+? WHERE scope=? AND folder=?",arrayOf(item.revision,item.media.path,if(ready)1 else 0,j.scope,j.folder))
                            db.setTransactionSuccessful()
                        }finally{db.endTransaction()}
                        error?.let{if(it is FgProviderRateGate.RateLimitedException||it is FgDerivedPreviewCache.StoragePressure)throw it}
                    }
                    if(rows.isNotEmpty()){more=true;state(db,j,"preparing",0)}
                    else{
                        val retries=db.rawQuery("SELECT COUNT(*),COALESCE(MIN(retry_at),0) FROM retries WHERE scope=? AND folder=?",arrayOf(j.scope,j.folder)).use{it.moveToFirst();it.getLong(0) to it.getLong(1)}
                        val now=System.currentTimeMillis()
                        state(db,j,when{
                            retries.first>0->"previews awaiting retry"
                            frontier.complete->"indexed previews prepared"
                            else->"waiting for catalogue"
                        },if(retries.first>0)retries.second else now+60_000L)
                    }
                }
            }catch(e:InterruptedException){Thread.currentThread().interrupt();return@use false}
            catch(e:InterruptedIOException){if(stop()||Thread.currentThread().isInterrupted)return@use false}
            catch(e:Exception){
                val next=(e as? FgProviderRateGate.RateLimitedException)?.retryAtMs?:System.currentTimeMillis()+60_000L
                state(db,saved,if(e is FgDerivedPreviewCache.StoragePressure)"storage pressure" else "waiting for source",next)
            }
        }
        more
    }
}
class NexusPreviewPreparationJob:JobService(){
    private val worker=Executors.newSingleThreadExecutor()
    @Volatile private var running:JobParameters?=null
    private var future:Future<*>?=null
    @Synchronized override fun onStartJob(params:JobParameters):Boolean{
        if(!NexusPreviewPreparation.beginActivation())return false
        running=params
        future=worker.submit{
            var more=false
            try{more=NexusPreviewPreparation.slice(applicationContext){running!==params}}
            catch(e:Exception){android.util.Log.w("NexusPreview","Preparation checkpoint retained",e)}
            finally{
                synchronized(this){
                    if(running===params){
                        running=null
                        jobFinished(params,false)
                        runCatching{NexusPreviewPreparation.endActivation(applicationContext,more)}
                            .onFailure{android.util.Log.w("NexusPreview","Wake deferred to recovery watchdog",it)}
                    }
                }
            }
        }
        return true
    }
    @Synchronized override fun onStopJob(params:JobParameters):Boolean{
        if(running===params){running=null;future?.cancel(true);NexusPreviewPreparation.interrupted()}
        return true
    }
    @Synchronized override fun onDestroy(){if(running!=null)NexusPreviewPreparation.interrupted();running=null;future?.cancel(true);worker.shutdownNow();super.onDestroy()}
}
