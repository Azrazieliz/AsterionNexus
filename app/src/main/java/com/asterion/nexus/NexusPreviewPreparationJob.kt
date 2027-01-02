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
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import com.openlocal.office.core.FgProviderRateGate
import java.io.InterruptedIOException
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlinx.coroutines.flow.first

/** Automatic preparation of persistent indexed Library previews, not acquisition/training.
 * One retained delta cursor per authorized account + folder. A restart
 * resumes the exact cursor; a later metadata revision becomes new work.
 * Temporary failures are separate persistent retries, never a full rescan. */
internal object NexusPreviewPreparation {
    private const val PERIODIC=9561
    private const val NOW=9562
    private const val RETRY=9563
    private val catalogueChanged=java.util.concurrent.atomic.AtomicBoolean(false)
    internal val linkedEpoch=kotlinx.coroutines.flow.MutableStateFlow(0L)
    /** Reference-counted local waiters. An unrelated produced tile must
     * not wake every visible miss and make them all repeat disk/identity
     * lookups. A change published before suspension is retained in StateFlow. */
    private data class Waiter(val flow:kotlinx.coroutines.flow.MutableStateFlow<Long>,var readers:Int)
    private val waiters=mutableMapOf<Pair<String,String>,Waiter>()
    private val readyEpoch=kotlinx.coroutines.flow.MutableStateFlow(0L)
    suspend fun awaitPreviewChange(){
        val observed=readyEpoch.value
        kotlinx.coroutines.withTimeoutOrNull(30_000L){readyEpoch.first{it!=observed}}
    }
    internal class PreviewWatch internal constructor(
        private val flow:kotlinx.coroutines.flow.MutableStateFlow<Long>,private val release:()->Unit
    ):AutoCloseable{
        private var closed=false
        fun version()=flow.value
        suspend fun awaitChange(seen:Long){
            kotlinx.coroutines.withTimeoutOrNull(30_000L){flow.first{it!=seen}}
        }
        override fun close(){if(!closed){closed=true;release()}}
    }
    fun watch(scope:String,path:String):PreviewWatch{
        val key=scope to path
        val waiter=synchronized(waiters){
            waiters.getOrPut(key){Waiter(kotlinx.coroutines.flow.MutableStateFlow(0L),0)}.also{it.readers++}
        }
        return PreviewWatch(waiter.flow){
            synchronized(waiters){
                if(--waiter.readers==0&&waiters[key]===waiter)waiters.remove(key)
            }
        }
    }
    private fun signalPreviewReady(scope:String?=null,path:String?=null){
        synchronized(waiters){
            readyEpoch.value=readyEpoch.value+1L
            if(scope!=null&&path!=null){
                waiters[scope to path]?.let{it.flow.value=it.flow.value+1L}
                // Folder watchers are registered by slash-terminated prefix.
                // Notify only ancestors of this committed ready candidate.
                var slash=path.lastIndexOf('/')
                while(slash>=0){
                    waiters[scope to path.substring(0,slash+1)]?.let{it.flow.value=it.flow.value+1L}
                    slash=path.lastIndexOf('/',slash-1)
                }
            }else waiters.values.forEach{it.flow.value=it.flow.value+1L}
        }
    }
    // A retry poll for the same visible revision is not another scheduling
    // request. Limit this process-local hint by size and time; the actual
    // retry/priority record remains durable and independent of the viewport.
    private val visibleRequests=android.util.LruCache<String,Long>(512)
    private data class VisibleHint(val scope:String,val path:String,val size:Long,val modified:Long,val id:String,val checksum:String?) {
        val key get()="$scope\u0000$path\u0000$id\u0000$size\u0000$modified\u0000$checksum"
    }
    private val visibleHints=NexusDeferredPreviewHints<VisibleHint>()
    private val visibleHintExecutor=Executors.newSingleThreadExecutor{task->
        Thread(task,"nexus-gallery-visible-hints").apply{isDaemon=true}
    }
    private var running=false
    private var followup=false
    private class Db(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-preview-preparation-v1.db",null,18){
        init {setWriteAheadLoggingEnabled(true)}
        override fun onConfigure(db:SQLiteDatabase){db.setForeignKeyConstraintsEnabled(true)}
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE jobs(scope TEXT NOT NULL,folder TEXT NOT NULL,enabled INTEGER NOT NULL DEFAULT 1,generation INTEGER NOT NULL DEFAULT 0,catalogue TEXT NOT NULL DEFAULT '',revision INTEGER NOT NULL DEFAULT -1,path TEXT NOT NULL DEFAULT '',ready INTEGER NOT NULL DEFAULT 0,visited INTEGER NOT NULL DEFAULT 0,state TEXT NOT NULL DEFAULT 'queued',next_at INTEGER NOT NULL DEFAULT 0,preview_lane INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,folder))")
            db.execSQL("CREATE TABLE retries(scope TEXT NOT NULL,folder TEXT NOT NULL,path TEXT NOT NULL,revision INTEGER NOT NULL,attempt INTEGER NOT NULL,retry_at INTEGER NOT NULL,reason TEXT NOT NULL,PRIMARY KEY(scope,folder,path),FOREIGN KEY(scope,folder) REFERENCES jobs(scope,folder) ON DELETE CASCADE)")
            db.execSQL("CREATE INDEX retry_due ON retries(scope,folder,retry_at,path)")
            createRegistryTables(db)
            createRegistryAddedFrontier(db,false)
            createProofGap(db,false)
            createCoverage(db,false)
            createBookCoverage(db,false)
            createAnimationCoverage(db,false)
            createLegacyGridCoverage(db,false)
            createQualityAgenda(db,false)
            createBannerAdoption(db)
            createIntegrityFrontiers(db)
        }
        private fun createIntegrityFrontiers(db:SQLiteDatabase){
            // Integrity checking is an independent local cursor, never a
            // reset of catalogue coverage or download/preview generation.
            db.execSQL("CREATE TABLE IF NOT EXISTS preview_integrity_frontier(scope TEXT NOT NULL,folder TEXT NOT NULL,epoch TEXT NOT NULL,path TEXT NOT NULL DEFAULT '',next_at INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,folder),FOREIGN KEY(scope,folder) REFERENCES jobs(scope,folder) ON DELETE CASCADE)")
            db.execSQL("CREATE INDEX IF NOT EXISTS preview_integrity_ready ON preview_results(scope,folder,epoch,path) WHERE ready=1")
            db.execSQL("CREATE TABLE IF NOT EXISTS registry_preview_integrity(id INTEGER PRIMARY KEY CHECK(id=1),cursor INTEGER NOT NULL DEFAULT 0,next_at INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("INSERT OR IGNORE INTO registry_preview_integrity(id) VALUES(1)")
            db.execSQL("CREATE INDEX IF NOT EXISTS registry_preview_integrity_ready ON registry_preview_results(location) WHERE ready=1")
        }
        private fun createBannerAdoption(db:SQLiteDatabase){
            // A positive hint from an actual durable cache hit. Separate
            // from progress accounting: cache-only observation never
            // closes a provider preparation retry.
            db.execSQL("CREATE TABLE IF NOT EXISTS banner_adoptions(scope TEXT NOT NULL,path TEXT NOT NULL,PRIMARY KEY(scope,path))")
            db.execSQL("CREATE TABLE IF NOT EXISTS banner_adoption_frontier(scope TEXT PRIMARY KEY,epoch TEXT NOT NULL,revision INTEGER NOT NULL,path TEXT NOT NULL)")
        }
        private fun createQualityAgenda(db:SQLiteDatabase,legacy:Boolean){
            db.execSQL("CREATE TABLE IF NOT EXISTS preview_quality_gap(scope TEXT NOT NULL,folder TEXT NOT NULL,generation INTEGER NOT NULL,through_revision INTEGER NOT NULL,through_path TEXT NOT NULL,revision INTEGER NOT NULL DEFAULT -1,path TEXT NOT NULL DEFAULT '',PRIMARY KEY(scope,folder),FOREIGN KEY(scope,folder) REFERENCES jobs(scope,folder) ON DELETE CASCADE)")
            db.execSQL("CREATE TABLE IF NOT EXISTS preview_quality_agenda(identity TEXT PRIMARY KEY,scope TEXT NOT NULL,path TEXT NOT NULL,revision INTEGER NOT NULL,done INTEGER NOT NULL DEFAULT 0,attempt INTEGER NOT NULL DEFAULT 0,retry_at INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE INDEX IF NOT EXISTS quality_due ON preview_quality_agenda(scope,done,retry_at,path)")
            if(legacy){
                db.execSQL("INSERT OR IGNORE INTO preview_quality_gap(scope,folder,generation,through_revision,through_path) SELECT scope,folder,generation,revision,path FROM jobs WHERE generation>0 AND revision>=0")
                db.execSQL("UPDATE jobs SET next_at=0 WHERE enabled=1")
            }
        }
        private fun createProofGap(db:SQLiteDatabase,legacy:Boolean){
            db.execSQL("CREATE TABLE IF NOT EXISTS preview_proof_gap(scope TEXT NOT NULL,folder TEXT NOT NULL,generation INTEGER NOT NULL,through_revision INTEGER NOT NULL,through_path TEXT NOT NULL,revision INTEGER NOT NULL DEFAULT -1,path TEXT NOT NULL DEFAULT '',PRIMARY KEY(scope,folder),FOREIGN KEY(scope,folder) REFERENCES jobs(scope,folder) ON DELETE CASCADE)")
            if(legacy){
                db.execSQL("INSERT OR IGNORE INTO preview_proof_gap(scope,folder,generation,through_revision,through_path) SELECT scope,folder,generation,revision,path FROM jobs WHERE generation>0 AND revision>=0")
                db.execSQL("UPDATE jobs SET next_at=0 WHERE state IN ('indexed previews prepared','waiting for catalogue','previews awaiting retry') AND EXISTS(SELECT 1 FROM preview_proof_gap g WHERE g.scope=jobs.scope AND g.folder=jobs.folder)")
            }
        }
        private fun createRegistryAddedFrontier(db:SQLiteDatabase,legacy:Boolean){
            db.execSQL("CREATE TABLE IF NOT EXISTS registry_added_preview_frontier(id INTEGER PRIMARY KEY CHECK(id=1),cursor INTEGER NOT NULL,ceiling INTEGER NOT NULL,next_lane INTEGER NOT NULL DEFAULT 0)")
            db.execSQL(if(legacy)"INSERT OR IGNORE INTO registry_added_preview_frontier(id,cursor,ceiling) SELECT 1,0,cursor FROM registry_frontier WHERE id=1"
                else "INSERT OR IGNORE INTO registry_added_preview_frontier(id,cursor,ceiling) VALUES(1,0,0)")
        }
        private fun createRegistryTables(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE IF NOT EXISTS registry_frontier(id INTEGER PRIMARY KEY CHECK(id=1),cursor INTEGER NOT NULL)")
            db.execSQL("INSERT OR IGNORE INTO registry_frontier VALUES(1,0)")
            db.execSQL("CREATE TABLE IF NOT EXISTS registry_retries(location INTEGER PRIMARY KEY,sha TEXT NOT NULL,attempt INTEGER NOT NULL,retry_at INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS registry_preview_due ON registry_retries(retry_at,location)")
        }
        private fun createCoverage(db:SQLiteDatabase,legacy:Boolean){
            db.execSQL("CREATE TABLE IF NOT EXISTS preview_results(scope TEXT NOT NULL,folder TEXT NOT NULL,path TEXT NOT NULL,epoch TEXT NOT NULL,revision INTEGER NOT NULL,ready INTEGER NOT NULL,PRIMARY KEY(scope,folder,path),FOREIGN KEY(scope,folder) REFERENCES jobs(scope,folder) ON DELETE CASCADE)")
            db.execSQL("CREATE INDEX IF NOT EXISTS preview_banner_ready ON preview_results(scope,path) WHERE ready=1")
            db.execSQL("CREATE TABLE IF NOT EXISTS preview_removal_frontier(scope TEXT NOT NULL,folder TEXT NOT NULL,epoch TEXT NOT NULL,revision INTEGER NOT NULL,path TEXT NOT NULL,PRIMARY KEY(scope,folder),FOREIGN KEY(scope,folder) REFERENCES jobs(scope,folder) ON DELETE CASCADE)")
            db.execSQL("CREATE TABLE IF NOT EXISTS registry_preview_results(location INTEGER PRIMARY KEY,sha TEXT NOT NULL,ready INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS registry_preview_counts(id INTEGER PRIMARY KEY CHECK(id=1),ready INTEGER NOT NULL,visited INTEGER NOT NULL)")
            db.execSQL("INSERT OR IGNORE INTO registry_preview_counts VALUES(1,0,0)")
            db.execSQL("CREATE TABLE IF NOT EXISTS registry_coverage_gap(id INTEGER PRIMARY KEY CHECK(id=1),cursor INTEGER NOT NULL,ceiling INTEGER NOT NULL)")
            db.execSQL(if(legacy)"INSERT OR IGNORE INTO registry_coverage_gap(id,cursor,ceiling) SELECT 1,0,cursor FROM registry_frontier WHERE id=1"
                else "INSERT OR IGNORE INTO registry_coverage_gap VALUES(1,0,0)")
            if(legacy){
                // Old null results could silently erase retry rows. Recover
                // all earlier observations via bounded cache-only checks;
                // never reset the live media cursor or discard good pixels.
                db.execSQL("DELETE FROM preview_proof_gap")
                db.execSQL("INSERT INTO preview_proof_gap(scope,folder,generation,through_revision,through_path) SELECT scope,folder,generation,revision,path FROM jobs WHERE generation>0 AND revision>=0")
                db.execSQL("UPDATE jobs SET ready=0,visited=0,next_at=0,state='queued'")
            }
        }
        private fun createBookCoverage(db:SQLiteDatabase,legacy:Boolean){
            db.execSQL("CREATE TABLE IF NOT EXISTS registry_book_preview_gap(id INTEGER PRIMARY KEY CHECK(id=1),cursor INTEGER NOT NULL,ceiling INTEGER NOT NULL)")
            db.execSQL(if(legacy)"INSERT OR IGNORE INTO registry_book_preview_gap SELECT 1,0,cursor FROM registry_frontier WHERE id=1"
                else "INSERT OR IGNORE INTO registry_book_preview_gap VALUES(1,0,0)")
        }
        private fun createAnimationCoverage(db:SQLiteDatabase,legacy:Boolean){
            db.execSQL("CREATE TABLE IF NOT EXISTS registry_animation_preview_gap(id INTEGER PRIMARY KEY CHECK(id=1),cursor INTEGER NOT NULL,ceiling INTEGER NOT NULL)")
            db.execSQL(if(legacy)"INSERT OR IGNORE INTO registry_animation_preview_gap SELECT 1,0,cursor FROM registry_frontier WHERE id=1"
                else "INSERT OR IGNORE INTO registry_animation_preview_gap VALUES(1,0,0)")
        }
        private fun createLegacyGridCoverage(db:SQLiteDatabase,legacy:Boolean){
            db.execSQL("CREATE TABLE IF NOT EXISTS registry_grid_preview_gap(id INTEGER PRIMARY KEY CHECK(id=1),cursor INTEGER NOT NULL,ceiling INTEGER NOT NULL)")
            db.execSQL(if(legacy)"INSERT OR IGNORE INTO registry_grid_preview_gap SELECT 1,0,cursor FROM registry_frontier WHERE id=1"
                else "INSERT OR IGNORE INTO registry_grid_preview_gap VALUES(1,0,0)")
            db.execSQL("CREATE TABLE IF NOT EXISTS preview_grid_gap(scope TEXT NOT NULL,folder TEXT NOT NULL,generation INTEGER NOT NULL,through_revision INTEGER NOT NULL,through_path TEXT NOT NULL,revision INTEGER NOT NULL DEFAULT -1,path TEXT NOT NULL DEFAULT '',PRIMARY KEY(scope,folder),FOREIGN KEY(scope,folder) REFERENCES jobs(scope,folder) ON DELETE CASCADE)")
            if(legacy){
                db.execSQL("INSERT OR IGNORE INTO preview_grid_gap(scope,folder,generation,through_revision,through_path) SELECT scope,folder,generation,revision,path FROM jobs WHERE generation>0 AND revision>=0")
                db.execSQL("UPDATE jobs SET next_at=0 WHERE state IN ('indexed previews prepared','waiting for catalogue','previews awaiting retry') AND EXISTS(SELECT 1 FROM preview_grid_gap g WHERE g.scope=jobs.scope AND g.folder=jobs.folder)")
            }
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){
            if(old<2){
                createRegistryTables(db)
                // The old optional root cursor omitted audio and may have
                // passed those rows permanently. Retain its exact history and
                // start one coverage-only metadata traversal; existing verified
                // image/video/book previews remain local and are reused.
                db.execSQL("CREATE TABLE IF NOT EXISTS legacy_preview_root_frontiers AS SELECT * FROM jobs WHERE folder='/'")
                db.execSQL("UPDATE jobs SET revision=-1,path='',state='queued',next_at=0,ready=0,visited=0 WHERE folder='/'")
            }
            if(old<3){
                db.execSQL("CREATE TABLE IF NOT EXISTS legacy_preview_package_frontiers AS SELECT * FROM jobs WHERE folder='/'")
                db.execSQL("UPDATE jobs SET revision=-1,path='',state='queued',next_at=0,ready=0,visited=0 WHERE folder='/'")
                db.execSQL("UPDATE registry_frontier SET cursor=0 WHERE id=1")
            }
            if(old<4){
                db.execSQL("CREATE TABLE IF NOT EXISTS legacy_preview_model_frontiers AS SELECT * FROM jobs WHERE folder='/'")
                db.execSQL("UPDATE jobs SET revision=-1,path='',state='queued',next_at=0,ready=0,visited=0 WHERE folder='/'")
                db.execSQL("UPDATE registry_frontier SET cursor=0 WHERE id=1")
            }
            if(old<7){
                db.execSQL("CREATE TABLE IF NOT EXISTS legacy_preview_text_page_frontiers AS SELECT * FROM jobs WHERE folder='/'")
                db.execSQL("UPDATE jobs SET revision=-1,path='',state='queued',next_at=0,ready=0,visited=0 WHERE folder='/'")
                db.execSQL("UPDATE registry_frontier SET cursor=0 WHERE id=1")
            }
            if(old<8)createRegistryAddedFrontier(db,true)
            if(old<9){
                db.execSQL("ALTER TABLE jobs ADD COLUMN catalogue TEXT NOT NULL DEFAULT ''")
                createProofGap(db,true)
            }
            if(old<10)createCoverage(db,true)
            if(old<11)createBookCoverage(db,true)
            if(old<12)createQualityAgenda(db,true)
            if(old<13)db.execSQL("ALTER TABLE jobs ADD COLUMN preview_lane INTEGER NOT NULL DEFAULT 0")
            if(old<14)db.execSQL("CREATE INDEX IF NOT EXISTS preview_banner_ready ON preview_results(scope,path) WHERE ready=1")
            if(old<15)createBannerAdoption(db)
            if(old<16)createIntegrityFrontiers(db)
            if(old<17)createAnimationCoverage(db,true)
            if(old<18)createLegacyGridCoverage(db,true)
        }
    }
    /** Only previously verified durable results participate in the ordinary
     * folder lookup. These rows are hints, not pixel or revision authority;
     * the caller must check the current catalogue and locally retained bytes. */
    fun bannerReadyPaths(c:Context,scope:String,folder:String,after:String,limit:Int):List<String>{
        val prefix=folder.trimEnd('/')+"/"
        val upper=prefix.dropLast(1)+"0"
        return Db(c).use{h->
            val args=arrayOf(scope,prefix,upper,after,limit.toString())
            // The two independently bounded index pages are ordered using
            // the catalogue's BINARY collation, not UTF-16 Kotlin ordering.
            h.readableDatabase.rawQuery(
                "SELECT path FROM (SELECT DISTINCT path FROM preview_results WHERE scope=? AND ready=1 AND path>=? AND path<? AND path>? ORDER BY path LIMIT ?) "+
                    "UNION SELECT path FROM (SELECT path FROM banner_adoptions WHERE scope=? AND path>=? AND path<? AND path>? ORDER BY path LIMIT ?) ORDER BY path LIMIT ?",
                args+args+limit.toString()).use{rows->buildList{while(rows.moveToNext())add(rows.getString(0))}}

        }
    }
    private fun knownBanner(db:SQLiteDatabase,scope:String,path:String):Boolean{
        val args=arrayOf(scope,path)
        return db.rawQuery("SELECT 1 FROM preview_results WHERE scope=? AND path=? AND ready=1 LIMIT 1",args).use{it.moveToFirst()}||
            db.rawQuery("SELECT 1 FROM banner_adoptions WHERE scope=? AND path=? LIMIT 1",args).use{it.moveToFirst()}
    }
    private fun adoptBanner(db:SQLiteDatabase,scope:String,path:String):Boolean =
        db.compileStatement("INSERT OR IGNORE INTO banner_adoptions VALUES(?,?)").use{statement->
            statement.bindString(1,scope);statement.bindString(2,path);statement.executeInsert()!=-1L
        }
    private val observedBanners=android.util.LruCache<String,Boolean>(2048)
    private val bannerHints=NexusDeferredBannerHints()
    private val bannerHintExecutor=Executors.newSingleThreadExecutor{task->
        Thread(task,"nexus-gallery-banner-hints").apply{isDaemon=true}
    }
    /** A local hit is already safe to display. Publishing an ancestor hint
     * is independent bookkeeping, never part of the foreground disk-read
     * latency. Durable legacy adoption still discovers every eligible path,
     * including hints not accepted during a busy viewport. */
    fun observedDurableBanner(c:Context,scope:String,path:String){
        val hint=NexusDeferredBannerHints.Hint(scope,path)
        synchronized(observedBanners){if(observedBanners.get(hint.key)==true)return}
        if(!bannerHints.offer(hint))return
        val context=c.applicationContext
        bannerHintExecutor.execute{
                while(true){
                    val batch=bannerHints.take()
                    if(batch.isEmpty())return@execute
                    val accepted=ArrayList<NexusDeferredBannerHints.Hint>()
                    val added=ArrayList<NexusDeferredBannerHints.Hint>()
                    try{
                        Db(context).use{helper->
                            val db=helper.writableDatabase
                            db.beginTransactionNonExclusive()
                            try{
                                for(row in batch){
                                    if(!FgTeraboxClient.retainedScopeActive(context,row.scope))continue
                                    if(!knownBanner(db,row.scope,row.path)&&adoptBanner(db,row.scope,row.path))
                                        added.add(row)
                                    accepted.add(row)
                                }
                                db.setTransactionSuccessful()
                            }finally{db.endTransaction()}
                        }
                    }catch(_:Exception){
                        // This hint is not authoritative. Do not mark the
                        // failed transaction seen or close ordinary retries.
                        continue
                    }
                    synchronized(observedBanners){accepted.forEach{observedBanners.put(it.key,true)}}
                    added.forEach{signalPreviewReady(it.scope,it.path)}
                }
        }
    }
    /** Reconcile historical derivatives from exact retained metadata without
     * creating an authenticated cloud client, opening originals, changing
     * preparation outcomes, or moving the transfer frontier. Positive rows
     * and the independent metadata cursor commit atomically. */
    private fun adoptLegacyBannerSlice(c:Context,db:SQLiteDatabase,scope:String,stop:()->Boolean):Boolean{
        if(!FgTeraboxClient.retainedScopeActive(c,scope))return false
        val old=db.rawQuery("SELECT epoch,revision,path FROM banner_adoption_frontier WHERE scope=?",arrayOf(scope)).use{r->
            if(r.moveToFirst())Triple(r.getString(0),r.getLong(1),r.getString(2))else Triple("",-1L,"")
        }
        val page=FgTeraboxSearchIndex.cachedPreviewAdoptionPage(c,scope,old.first,old.second,old.third,64)?:return false
        if(page.epoch!=old.first)db.execSQL("INSERT OR REPLACE INTO banner_adoption_frontier VALUES(?,?,-1,'')",arrayOf(scope,page.epoch))
        val deadline=SystemClock.elapsedRealtime()+2_000L
        for(item in page.items){
            if(stop()||Thread.currentThread().isInterrupted||!FgTeraboxClient.retainedScopeActive(c,scope))return false
            if(SystemClock.elapsedRealtime()>=deadline)return true
            val media=item.media
            var available=false
            if(!knownBanner(db,scope,media.path)){
                val s=source(item)
                if(s!=null&&media.size>0&&media.modified>0&&media.objectId.matches(Regex("[1-9][0-9]*"))){
                    // Local integrity validation includes the retained exact
                    // model dependencies and video frame validity. A miss
                    // here is not a request to decode an original.
                    available=try{s.hasDurable(c)}
                        catch(e:InterruptedIOException){throw e}
                        catch(e:InterruptedException){throw e}
                        catch(_:Exception){false}
                    if(available){
                        val exact=FgTeraboxSearchIndex.cachedPreviewMetadata(c,scope,media.path,media.size)
                        available=exact!=null&&exact.objectId==media.objectId&&exact.modified==media.modified&&exact.checksum==media.checksum
                    }
                }
            }
            if(!FgTeraboxClient.retainedScopeActive(c,scope))return false
            var added=false
            db.beginTransactionNonExclusive()
            try{
                if(available)added=adoptBanner(db,scope,media.path)
                db.execSQL("INSERT OR REPLACE INTO banner_adoption_frontier VALUES(?,?,?,?)",arrayOf(scope,page.epoch,item.revision,media.path))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            if(added)signalPreviewReady(scope,media.path)
        }
        return page.items.size==64
    }
    private data class Job(val scope:String,val folder:String,val generation:Int,val revision:Long,val path:String,val catalogue:String){
        val epoch get()=catalogue+":"+generation
    }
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
    data class RegistryStatus(val ready:Long,val visited:Long,val pending:Long,val recovering:Boolean)
    fun registryStatus(c:Context)=Db(c).use{h->
        h.readableDatabase.rawQuery("SELECT ready,visited,(SELECT COUNT(*) FROM registry_retries),((SELECT cursor<ceiling FROM registry_coverage_gap WHERE id=1) OR (SELECT cursor<ceiling FROM registry_book_preview_gap WHERE id=1) OR (SELECT cursor<ceiling FROM registry_animation_preview_gap WHERE id=1) OR (SELECT cursor<ceiling FROM registry_grid_preview_gap WHERE id=1)) FROM registry_preview_counts WHERE id=1",null).use{
            it.moveToFirst();RegistryStatus(it.getLong(0),it.getLong(1),it.getLong(2),it.getInt(3)!=0)
        }
    }
    fun configure(c:Context){
        // One authoritative filesystem identity. Preserve old account journals
        // and legacy folder frontiers, but do not run duplicate folder scans.
        val scope=com.openlocal.office.core.FgPermanentStorage.current(c)?.browser
        val enabled=Db(c).use{h->
            val db=h.writableDatabase
            db.beginTransactionNonExclusive()
            try{
                if(scope!=null){
                    db.execSQL("INSERT OR IGNORE INTO jobs(scope,folder) VALUES(?,'/')",arrayOf(scope))
                    db.execSQL("UPDATE jobs SET enabled=1,state=CASE WHEN enabled=0 THEN 'queued' ELSE state END,next_at=CASE WHEN enabled=0 THEN 0 ELSE next_at END WHERE scope=? AND folder='/'",arrayOf(scope))
                    db.execSQL("UPDATE jobs SET enabled=0 WHERE scope<>? OR folder<>'/'",arrayOf(scope))
                }else db.execSQL("UPDATE jobs SET enabled=0")
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            true
        }
        val scheduler=c.getSystemService(JobScheduler::class.java)
        if(!enabled){scheduler.cancel(PERIODIC);scheduler.cancel(NOW);scheduler.cancel(RETRY);return}
        val existing=scheduler.getPendingJob(PERIODIC)
        if(existing!=null&&existing.networkType==JobInfo.NETWORK_TYPE_NONE){
            // Old installed periodic jobs survive an upgrade. Do not wait
            // for their next 15-minute wake to begin the cache-only adoption.
            if(scope!=null)request(c,1000L)
            return
        }
        scheduler.schedule(JobInfo.Builder(PERIODIC,ComponentName(c,NexusPreviewPreparationJob::class.java))
            .setPersisted(true)
            .setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).setPeriodic(15*60_000L).build())
        request(c,1000L)
    }
    private fun schedule(c:Context,id:Int,delay:Long){
        val scheduler=c.getSystemService(JobScheduler::class.java)
        check(scheduler.schedule(JobInfo.Builder(id,ComponentName(c,NexusPreviewPreparationJob::class.java))
            .setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true)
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
        // Separate worker/queue: a long preview cannot block metadata
        // movement of independently registered original identities.
        runCatching{NexusRegisteredRelocation.configure(c);NexusRegisteredRelocation.request(c)}
        configure(c)
        if(c.getSystemService(JobScheduler::class.java).getPendingJob(PERIODIC)==null)return
        // Durable wake for new catalogue work, even if the process dies
        // before the immediate worker consumes its in-memory nudge. Do not
        // change individual retry delays or provider/storage backoff.
        Db(c).use{h->h.writableDatabase.execSQL(
            "UPDATE jobs SET next_at=0 WHERE enabled=1 AND state IN ('indexed previews prepared','waiting for catalogue','previews awaiting retry')")}
        catalogueChanged.set(true)
        linkedEpoch.value=linkedEpoch.value+1
        request(c,1000L)
    }
    /** Prioritise a visible exact current miss whether never visited or
     * previously prepared. Only the indexed identity may enter this queue;
     * existing failed attempts keep their own backoff. No original read
     * takes place from a tile and no ordinary catalogue frontier is reset. */
    fun visibleMissing(c:Context,scope:String,path:String,size:Long,modified:Long,id:String,checksum:String?){
        if(size<=0||modified<=0||!id.matches(Regex("[1-9][0-9]*"))||
            !FgTeraboxClient.retainedScopeActive(c,scope))return
        val hint=VisibleHint(scope,path,size,modified,id,checksum)
        val now=SystemClock.elapsedRealtime()
        val admission=synchronized(visibleRequests){
            val prior=visibleRequests.get(hint.key)
            if(prior!=null&&now>=prior&&now-prior<20_000L)return
            visibleHints.offer(hint).also{if(it!=NexusDeferredPreviewHints.Admission.SKIPPED)visibleRequests.put(hint.key,now)}
        }
        if(admission!=NexusDeferredPreviewHints.Admission.SCHEDULE)return
        val context=c.applicationContext
        visibleHintExecutor.execute{
            while(true){
                val batch=visibleHints.take();if(batch.isEmpty())return@execute
                for(row in batch){
                    try{commitVisibleMissing(context,row)}catch(_:Exception){
                        synchronized(visibleRequests){visibleRequests.remove(row.key)}
                    }
                }
            }
        }
    }
    private fun commitVisibleMissing(c:Context,hint:VisibleHint){
        val (scope,path,size,modified,id,checksum)=hint
        if(!FgTeraboxClient.retainedScopeActive(c,scope))return
        val queued=Db(c).use database@{h->
            val db=h.writableDatabase
            val job=db.rawQuery("SELECT generation,revision,path,catalogue FROM jobs WHERE scope=? AND folder='/' AND enabled=1",
                arrayOf(scope)).use{r->if(r.moveToFirst())Job(scope,"/",r.getInt(0),r.getLong(1),r.getString(2),r.getString(3))else null}
                ?:return@database false
            val cloud=FgTeraboxClient.forScope(c,scope)
            FgTeraboxSearchIndex(c,cloud,scope,null).use catalogue@{index->
                val frontier=index.previewFrontier()
                if(frontier.generation<=0)return@catalogue false
                val item=index.previewExact(frontier.generation,path)?:return@catalogue false
                val m=item.media
                if(m.size!=size||m.modified!=modified||m.objectId!=id||
                    checksum!=null&&m.checksum!=checksum||source(item)==null)return@catalogue false
                // The worker checks the same durable cache before decoding.
                // A race with an already committed preview therefore cannot
                // cause a second network read.
                db.beginTransactionNonExclusive()
                try{
                    val enabled=db.rawQuery("SELECT 1 FROM jobs WHERE scope=? AND folder='/' AND enabled=1",
                        arrayOf(scope)).use{it.moveToFirst()}
                    if(!enabled)return@catalogue false
                    db.execSQL("INSERT OR IGNORE INTO retries(scope,folder,path,revision,attempt,retry_at,reason) VALUES(?,'/',?,?,0,0,'visible preview requested')",
                        arrayOf(scope,path,item.revision))
                    // Preserve existing exact retry deadlines, including
                    // provider cooldown. Prioritize only a fresh ready row.
                    if(job.generation==frontier.generation&&job.catalogue==index.corpusCatalogueIdentity()){
                        val wasReady=db.rawQuery("SELECT 1 FROM preview_results WHERE scope=? AND folder='/' AND path=? AND epoch=? AND revision=? AND ready=1",
                            arrayOf(scope,path,job.epoch,item.revision.toString())).use{it.moveToFirst()}
                        if(wasReady)outcome(db,job,path,item.revision,false)
                    }
                    db.execSQL("UPDATE jobs SET next_at=0,state='previews awaiting retry' WHERE scope=? AND folder='/' AND state IN ('indexed previews prepared','waiting for catalogue','previews awaiting retry') AND EXISTS(SELECT 1 FROM retries WHERE scope=? AND folder='/' AND path=? AND retry_at<=?)",
                        arrayOf(scope,scope,path,System.currentTimeMillis()))
                    db.setTransactionSuccessful()
                    true
                }finally{db.endTransaction()}
            }
        }
        if(queued)request(c,1000L)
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
                "SELECT MIN(wake) FROM (SELECT next_at AS wake FROM jobs WHERE enabled=1 AND state IN ('queued','preparing','previews awaiting retry','waiting for source','storage pressure') UNION ALL SELECT retry_at FROM registry_retries UNION ALL SELECT next_at FROM registry_preview_integrity WHERE id=1 UNION ALL SELECT MAX(i.next_at,j.next_at) FROM preview_integrity_frontier i JOIN jobs j USING(scope,folder) WHERE j.enabled=1)",null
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
    /** Count each assessed path once per current catalogue generation.
     * A retry or linked invalidation removes a prior ready assertion until
     * its exact current durable pixels are independently confirmed again. */
    private fun outcome(db:SQLiteDatabase,j:Job,path:String,revision:Long,ready:Boolean){
        val args=arrayOf(j.scope,j.folder,path)
        val old=db.rawQuery("SELECT epoch,revision,ready FROM preview_results WHERE scope=? AND folder=? AND path=?",args).use{
            if(it.moveToFirst())Triple(it.getString(0),it.getLong(1),it.getInt(2))else null
        }
        val prior=old?.takeIf{it.first==j.epoch}
        if(prior!=null&&prior.second>revision)return
        val value=if(ready)1 else 0
        db.execSQL("INSERT OR REPLACE INTO preview_results VALUES(?,?,?,?,?,?)",arrayOf(j.scope,j.folder,path,j.epoch,revision,value))
        db.execSQL("UPDATE jobs SET visited=visited+?,ready=ready+? WHERE scope=? AND folder=?",arrayOf(if(prior==null)1 else 0,value-(prior?.third?:0),j.scope,j.folder))
    }
    private fun registryOutcome(db:SQLiteDatabase,item:NexusRegistry.Item,ready:Boolean){
        val old=db.rawQuery("SELECT sha,ready FROM registry_preview_results WHERE location=?",arrayOf(item.locationId.toString())).use{
            if(it.moveToFirst())it.getString(0) to it.getInt(1)else null
        }
        val value=if(ready)1 else 0
        db.execSQL("INSERT OR REPLACE INTO registry_preview_results VALUES(?,?,?)",arrayOf(item.locationId,item.sha256,value))
        db.execSQL("UPDATE registry_preview_counts SET visited=visited+?,ready=ready+? WHERE id=1",arrayOf(if(old==null)1 else 0,value-(old?.second?:0)))
    }
    private fun removeRegistryOutcome(db:SQLiteDatabase,location:Long,sha:String){
        val ready=db.rawQuery("SELECT ready FROM registry_preview_results WHERE location=? AND sha=?",arrayOf(location.toString(),sha)).use{
            if(it.moveToFirst())it.getInt(0)else null
        }?:return
        db.execSQL("DELETE FROM registry_preview_results WHERE location=? AND sha=?",arrayOf(location,sha))
        db.execSQL("UPDATE registry_preview_counts SET visited=visited-1,ready=ready-? WHERE id=1",arrayOf(ready))
    }
    private fun removalSlice(db:SQLiteDatabase,index:FgTeraboxSearchIndex,j:Job,stop:()->Boolean):Boolean{
        val old=db.rawQuery("SELECT epoch,revision,path FROM preview_removal_frontier WHERE scope=? AND folder=?",arrayOf(j.scope,j.folder)).use{
            if(it.moveToFirst())Triple(it.getString(0),it.getLong(1),it.getString(2))else null
        }?.takeIf{it.first==j.epoch}
        val rows=index.previewRemovalPage(j.folder,j.generation,old?.second?:-1L,old?.third.orEmpty(),32)
        for(item in rows){
            checkActive(db,j,stop)
            val path=item.media.path
            // A newer current row takes precedence over historical departure.
            val live=index.previewExact(j.generation,path)
            db.beginTransactionNonExclusive()
            try{
                if(live==null){
                    val ready=db.rawQuery("SELECT ready FROM preview_results WHERE scope=? AND folder=? AND path=? AND epoch=? AND revision<=?",
                        arrayOf(j.scope,j.folder,path,j.epoch,item.revision.toString())).use{if(it.moveToFirst())it.getInt(0)else null}
                    if(ready!=null){
                        db.execSQL("DELETE FROM preview_results WHERE scope=? AND folder=? AND path=? AND epoch=? AND revision<=?",arrayOf(j.scope,j.folder,path,j.epoch,item.revision))
                        db.execSQL("UPDATE jobs SET visited=visited-1,ready=ready-? WHERE scope=? AND folder=?",arrayOf(ready,j.scope,j.folder))
                    }
                    // Only the catalogue's explicit confirmed departure can
                    // retire missing work, not a preview error or null lookup.
                    db.execSQL("DELETE FROM retries WHERE scope=? AND folder=? AND path=?",arrayOf(j.scope,j.folder,path))
                }
                db.execSQL("INSERT OR REPLACE INTO preview_removal_frontier VALUES(?,?,?,?,?)",arrayOf(j.scope,j.folder,j.epoch,item.revision,path))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        return rows.size==32
    }
    private fun retryDelay(attempt:Int)=minOf(24*60*60_000L,60_000L*(1L shl attempt.coerceIn(0,10)))
    private fun paused(stop:()->Boolean)=stop()||Thread.currentThread().isInterrupted
    /** Persist unfinished work BEFORE entering the producer. If Android
     * interrupts or kills a worker mid-decode, the live frontier can move
     * forward and the pending original returns through the due retry lane.
     * A claim is never counted as a completed preview. */
    private fun claim(db:SQLiteDatabase,j:Job,item:FgTeraboxSearchIndex.PreviewItem,attempt:Int,advance:Boolean){
        db.beginTransactionNonExclusive()
        try{
            db.execSQL("INSERT OR REPLACE INTO retries(scope,folder,path,revision,attempt,retry_at,reason) VALUES(?,?,?,?,?,?,'preview attempt interrupted unless completed')",
                arrayOf(j.scope,j.folder,item.media.path,item.revision,minOf(30,attempt+1),System.currentTimeMillis()+retryDelay(attempt)))
            outcome(db,j,item.media.path,item.revision,false)
            if(advance)db.execSQL("UPDATE jobs SET revision=?,path=? WHERE scope=? AND folder=?",arrayOf(item.revision,item.media.path,j.scope,j.folder))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private fun failure(db:SQLiteDatabase,j:Job,item:FgTeraboxSearchIndex.PreviewItem,attempt:Int,e:Exception){
        val wait=retryDelay(attempt)
        val provider=(e as? FgProviderRateGate.RateLimitedException)?.retryAtMs?:0L
        db.execSQL("INSERT OR REPLACE INTO retries(scope,folder,path,revision,attempt,retry_at,reason) VALUES(?,?,?,?,?,?,?)",arrayOf(j.scope,j.folder,item.media.path,item.revision,minOf(30,attempt+1),maxOf(System.currentTimeMillis()+wait,provider),e.javaClass.simpleName))
        outcome(db,j,item.media.path,item.revision,false)
    }
    private fun source(item:FgTeraboxSearchIndex.PreviewItem):NexusCloudPreviewSource?{
        val m=item.media
        val mime=FgTeraboxClient.mime(m.name)
        val audio=m.kind=="audio"
        val embedded=com.openlocal.office.core.FgEmbeddedPackagePreview.supported(m.name)
        val textPage=NexusTextPagePreview.supports(m.name)
        val mesh=NexusMeshPreview.supports(m.name)
        val renderedModel=NexusFilamentPreview.supports(m.name)
        // A document can use its genuine embedded cover or actual native
        // reading-page projection; no fabricated cover for absent content.
        val book=m.kind in setOf("book","comic","pdf")||NexusMediaPreviews.bookCover(m.path)
        if(m.kind!="image"&&m.kind!="video"&&!book&&!audio&&!embedded&&!mesh&&!renderedModel&&!textPage)return null
        val checksum=m.checksum?.takeIf{it.matches(Regex("[0-9a-f]{32}"))}
        return NexusCloudPreviewSource(m.scope,m.path,m.name,m.size,m.modified,m.objectId,checksum,book)
    }
    private data class Gap(val generation:Int,val throughRevision:Long,val throughPath:String,val revision:Long,val path:String)
    /** Historical coverage repair, cache-only. Earlier false completions
     * and weak proof gaps are recovered without refetching durable originals.
     * Cursor and retry admission commit together; old backoff is preserved. */
    private fun proofGapSlice(c:Context,db:SQLiteDatabase,index:FgTeraboxSearchIndex,j:Job,deadline:Long,stop:()->Boolean,table:String="preview_proof_gap"):Boolean{
        require(table in setOf("preview_proof_gap","preview_grid_gap"))
        val gap=db.rawQuery("SELECT generation,through_revision,through_path,revision,path FROM $table WHERE scope=? AND folder=?",
            arrayOf(j.scope,j.folder)).use{r->if(r.moveToFirst())Gap(r.getInt(0),r.getLong(1),r.getString(2),r.getLong(3),r.getString(4))else null}?:return false
        fun finished(){db.execSQL("DELETE FROM $table WHERE scope=? AND folder=?",arrayOf(j.scope,j.folder))}
        // A changed generation already has its ordinary complete coverage
        // cursor. Do not replay an obsolete metadata identity.
        if(gap.generation!=j.generation){finished();return false}
        val rows=if(table=="preview_grid_gap")index.previewLegacyGridGapPage(j.folder,j.generation,gap.revision,gap.path,gap.throughRevision,gap.throughPath,32)
            else index.previewCoverageGapPage(j.folder,j.generation,gap.revision,gap.path,gap.throughRevision,gap.throughPath,32)
        if(rows.isEmpty()){finished();return false}
        val sliceDeadline=minOf(deadline,SystemClock.elapsedRealtime()+3_000L)
        for(item in rows){
            checkActive(db,j,stop)
            if(SystemClock.elapsedRealtime()>=sliceDeadline)return true
            val s=source(item)
            val durable=try{s!=null&&s.hasDurable(c)}
            catch(e:InterruptedIOException){throw e}catch(e:InterruptedException){throw e}catch(_:Exception){false}
            db.beginTransactionNonExclusive()
            try{
                // Missing/no-producer/failed old rows are unresolved, never
                // completed observations. Existing backoff survives migration.
                if(!durable){
                    db.execSQL("INSERT OR IGNORE INTO retries(scope,folder,path,revision,attempt,retry_at,reason) VALUES(?,?,?,?,0,0,'historical preview not durably prepared')",
                        arrayOf(j.scope,j.folder,item.media.path,item.revision))
                    outcome(db,j,item.media.path,item.revision,false)
                }else{
                    // A known linked invalidation still needs its own retry
                    // confirmation. Do not clear outstanding work here.
                    val pending=db.rawQuery("SELECT 1 FROM retries WHERE scope=? AND folder=? AND path=?",arrayOf(j.scope,j.folder,item.media.path)).use{it.moveToFirst()}
                    outcome(db,j,item.media.path,item.revision,!pending)
                }
                db.execSQL("UPDATE $table SET revision=?,path=? WHERE scope=? AND folder=?",
                    arrayOf(item.revision,item.media.path,j.scope,j.folder))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            if(durable)signalPreviewReady(j.scope,item.media.path)
        }
        if(rows.size<32){finished();return false}
        return true
    }
    /**
     * The ordinary watermark cannot discover an unchanged file whose local
     * derived payload disappeared or was corrupted after preparation.
     * Inspect only the exact ready ledger, using a local keyset and a
     * persisted cursor. Never read remote originals in this lane. Re-admit
     * losses to the ordinary retry queue atomically with removing readiness.
     *
     * A slice is a resource budget, not an inventory ceiling. At the end
     * of a sweep cool down; while incomplete allow a future activation to
     * continue, without occupying the producer's retry or catalogue lane.
     */
    private fun integritySlice(c:Context,db:SQLiteDatabase,index:FgTeraboxSearchIndex,j:Job,deadline:Long,stop:()->Boolean):Boolean{
        val now=System.currentTimeMillis()
        val frontier=db.rawQuery("SELECT epoch,path,next_at FROM preview_integrity_frontier WHERE scope=? AND folder=?",arrayOf(j.scope,j.folder)).use{
            if(it.moveToFirst())Triple(it.getString(0),it.getString(1),it.getLong(2)) else null
        }?.takeIf{it.first==j.epoch}
        if(frontier!=null&&frontier.third>now)return false
        var after=frontier?.second.orEmpty()
        val sliceDeadline=minOf(deadline,SystemClock.elapsedRealtime()+2_000L)
        var repaired=false
        fun save(path:String,next:Long){
            db.execSQL("INSERT OR REPLACE INTO preview_integrity_frontier VALUES(?,?,?,?,?)",arrayOf(j.scope,j.folder,j.epoch,path,next))
        }
        while(SystemClock.elapsedRealtime()<sliceDeadline){
            checkActive(db,j,stop)
            // The banner catalogue also contains positive legacy-adoption
            // hints, which may have no preview_results row yet. Audit both
            // bounded indexes with the same durable cursor. A missing hint
            // must not persist forever merely because no progress receipt
            // ever existed for that historical derivative.
            val prefix=j.folder.trimEnd('/')+"/";val upper=prefix.dropLast(1)+"0"
            val rows=db.rawQuery("""SELECT path,MAX(revision) FROM (
                SELECT path,revision FROM (SELECT path,revision FROM preview_results WHERE scope=? AND folder=? AND epoch=? AND ready=1 AND path>? ORDER BY path LIMIT 64)
                UNION ALL SELECT path,-1 AS revision FROM (SELECT path FROM banner_adoptions WHERE scope=? AND path>=? AND path<? AND path>? ORDER BY path LIMIT 64)
                ) GROUP BY path ORDER BY path LIMIT 64""",
                arrayOf(j.scope,j.folder,j.epoch,after,j.scope,prefix,upper,after)).use{q->buildList{while(q.moveToNext())add(q.getString(0) to q.getLong(1))}}
            if(rows.isEmpty()){
                save("",now+24*60*60_000L)
                return repaired
            }
            for((path,revision) in rows){
                checkActive(db,j,stop)
                if(SystemClock.elapsedRealtime()>=sliceDeadline)break
                val item=index.previewExact(j.generation,path)
                // Directory mutations/new exact revisions are owned by the
                // catalogue delta and explicit removal lanes.
                var missing=false
                if(item!=null&&(revision<0L||item.revision==revision)){
                    val source=source(item)
                    if(source!=null){
                        missing=try{!source.hasDurable(c)}
                        catch(e:InterruptedException){throw e}
                        catch(e:InterruptedIOException){throw e}
                        catch(_:Exception){false} // transient inability to inspect is not disappearance
                    }
                }
                checkActive(db,j,stop)
                db.beginTransactionNonExclusive()
                try{
                    if(missing&&item!=null&&index.previewExact(j.generation,path)?.revision==item.revision){
                        db.execSQL("INSERT OR IGNORE INTO retries(scope,folder,path,revision,attempt,retry_at,reason) VALUES(?,?,?,?,0,0,'persistent preview integrity repair')",
                            arrayOf(j.scope,j.folder,path,item.revision))
                        // Adoption is a positive hint only. Do not invent a
                        // prior counted outcome for an unobserved adoption.
                        if(revision>=0L)outcome(db,j,path,revision,false)
                        db.execSQL("DELETE FROM banner_adoptions WHERE scope=? AND path=?",arrayOf(j.scope,path))
                        synchronized(observedBanners){observedBanners.remove(NexusDeferredBannerHints.Hint(j.scope,path).key)}
                        repaired=true
                    }
                    // If interrupted before this commit the exact row is
                    // inspected again, not silently skipped.
                    save(path,now+60_000L)
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
                after=path
            }
        }
        return repaired
    }
    private fun queueQuality(c:Context,db:SQLiteDatabase,item:FgTeraboxSearchIndex.PreviewItem){
        val s=source(item)?:return
        // Model/book/audio assets have their own semantics; a larger frame
        // alone cannot establish that an independently adopted cover or
        // rendering is better. Only exact original still/video pixels enter.
        if(s.checksum==null||s.kind!="original-still"&&
            !(s.kind=="visible"&&com.openlocal.office.core.FgRounderVideoPreviews.isVideo(s.path)))return
        if(!FgDerivedPreviewCache.legacyResolutionCandidate(c,s.key))return
        db.execSQL("INSERT OR IGNORE INTO preview_quality_agenda(identity,scope,path,revision) VALUES(?,?,?,?)",
            arrayOf(s.key,s.scope,s.path,item.revision))
        // Relocations retain content identity and completed assessments.
        db.execSQL("UPDATE preview_quality_agenda SET path=?,revision=? WHERE identity=? AND done=0",
            arrayOf(s.path,item.revision,s.key))
    }
    private fun qualitySlice(c:Context,db:SQLiteDatabase,index:FgTeraboxSearchIndex,client:FgTeraboxClient,j:Job,
                             deadline:Long,stop:()->Boolean):Boolean{
        val gap=db.rawQuery("SELECT generation,through_revision,through_path,revision,path FROM preview_quality_gap WHERE scope=? AND folder=?",
            arrayOf(j.scope,j.folder)).use{r->if(r.moveToFirst())Gap(r.getInt(0),r.getLong(1),r.getString(2),r.getLong(3),r.getString(4))else null}
        var more=false
        if(gap!=null){
            val rows=if(gap.generation==j.generation)
                index.previewCoverageGapPage(j.folder,j.generation,gap.revision,gap.path,gap.throughRevision,gap.throughPath,32)else emptyList()
            var complete=true
            val budget=minOf(deadline,SystemClock.elapsedRealtime()+2_000L)
            for(item in rows){
                checkActive(db,j,stop)
                if(SystemClock.elapsedRealtime()>=budget){complete=false;break}
                // Cache-only scan: no remote original is opened while
                // enumerating the historical complete frontier.
                try{queueQuality(c,db,item)}
                catch(e:InterruptedIOException){throw e}
                catch(e:InterruptedException){throw e}
                catch(_:Exception){complete=false;break}
                db.execSQL("UPDATE preview_quality_gap SET revision=?,path=? WHERE scope=? AND folder=?",
                    arrayOf(item.revision,item.media.path,j.scope,j.folder))
            }
            if(complete&&rows.size<32)db.execSQL("DELETE FROM preview_quality_gap WHERE scope=? AND folder=?",arrayOf(j.scope,j.folder))
            else more=true
        }
        data class Candidate(val key:String,val path:String,val revision:Long,val attempt:Int)
        val due=db.rawQuery("SELECT identity,path,revision,attempt FROM preview_quality_agenda WHERE scope=? AND done=0 AND retry_at<=? ORDER BY retry_at,path LIMIT 1",
            arrayOf(j.scope,System.currentTimeMillis().toString())).use{rows->if(rows.moveToFirst())Candidate(rows.getString(0),rows.getString(1),rows.getLong(2),rows.getInt(3))else null}
        if(due!=null&&SystemClock.elapsedRealtime()<deadline){
            checkActive(db,j,stop)
            val item=index.previewExact(j.generation,due.path)
            val s=item?.let(::source)
            if(s==null||s.key!=due.key){
                // Do not infer permanent removal from a missing lookup.
                // A later matching live revision can rebind the same row.
                db.execSQL("UPDATE preview_quality_agenda SET retry_at=? WHERE identity=?",
                    arrayOf(System.currentTimeMillis()+24*60*60_000L,due.key))
            }else{
                val current=checkNotNull(item)
                db.execSQL("UPDATE preview_quality_agenda SET revision=?,attempt=?,retry_at=? WHERE identity=?",
                    arrayOf(current.revision,minOf(30,due.attempt+1),System.currentTimeMillis()+retryDelay(due.attempt),due.key))
                try{
                    if(FgDerivedPreviewCache.legacyResolutionCandidate(c,s.key)){
                        val improved=com.openlocal.office.core.FgRounderOriginalPreviews(c,client)
                            .improvePreparedResolution(s.path,s.size,s.modified,s.objectId,s.checksum)
                        check(improved!=null&&FgDerivedPreviewCache.hasVerifiedDurable(c,s.key)){"No durable assessed preview"}
                        signalPreviewReady(s.scope,s.path)
                    }
                    // A decoded source-limited candidate is complete too.
                    // Ordinary preview coverage and readiness never change.
                    checkActive(db,j,stop)
                    db.execSQL("UPDATE preview_quality_agenda SET done=1,retry_at=0 WHERE identity=?",arrayOf(due.key))
                }catch(e:InterruptedException){throw e}
                catch(e:Exception){
                    if(e is InterruptedIOException&&paused(stop))throw e
                    val provider=(e as? FgProviderRateGate.RateLimitedException)?.retryAtMs?:0L
                    db.execSQL("UPDATE preview_quality_agenda SET retry_at=MAX(retry_at,?) WHERE identity=?",arrayOf(provider,due.key))
                }
            }
        }
        val immediate=db.rawQuery("SELECT 1 FROM preview_quality_agenda WHERE scope=? AND done=0 AND retry_at<=? LIMIT 1",
            arrayOf(j.scope,System.currentTimeMillis().toString())).use{it.moveToFirst()}
        return more||immediate
    }
    private fun prepare(c:Context,client:FgTeraboxClient,index:FgTeraboxSearchIndex,j:Job,item:FgTeraboxSearchIndex.PreviewItem,
                        enrich:Boolean=true,qualityDb:SQLiteDatabase?=null):FgTeraboxSearchIndex.PreviewItem{
        val m=item.media
        val source=source(item)?:throw IOException("No persistent preview producer available for this format")
        if(m.modified<=0||m.objectId=="0"||m.objectId.isBlank())throw IOException("Exact provider revision not yet observed")
        client.requireScope(j.scope)
        val current=index.previewExact(j.generation,m.path)
        if(current==null||current.revision!=item.revision||current.media.objectId!=m.objectId)
            throw IOException("Preview revision changed before preparation")
        val checksum=source.checksum
        val linked=source.linked(c)
        val linkedReady=linked!=null&&FgDerivedPreviewCache.hasVerifiedDurable(c,linked)&&
            index.rebindModelPreview(m.path,m.objectId,m.size,m.modified,checksum,linked)
        var reused=linkedReady||source.hasDurable(c,includeLinked=false)
        if(!reused){
            if(enrich&&checksum==null){
                val exact=index.enrichPreviewChecksum(j.generation,item)
                if(exact.media.checksum!=null){
                    // The outer page still advances only through its old
                    // ordered row, so intervening revisions are not skipped.
                    return prepare(c,client,index,j,exact,enrich=false,qualityDb=qualityDb)
                }
            }
            // Same independently verified registered object, same original
            // preview semantics. Rekey its already durable derived pixels
            // without decoding or reading the TeraBox original again.
            reused=NexusContentThumbnail.adoptRegisteredCloudPreview(c,source)
            if(!reused){
                if(source.produce(c,client)==null)throw IOException("Original preview producer returned no verified image")
            }
            if(!source.hasDurable(c))throw IOException("Durable original-quality preview not available yet")
            if(source.linked(c)!=null)linkedEpoch.value=linkedEpoch.value+1
        }
        client.requireScope(j.scope)
        val confirmed=index.previewExact(j.generation,m.path)
        if(confirmed==null||confirmed.revision!=item.revision||confirmed.media.objectId!=m.objectId)
            throw IOException("Preview revision changed")
        // Newly decoded previews already used the current 1080p target.
        // Never re-read a fresh source merely because its natural dimensions
        // happen to equal the historical boundary.
        if(qualityDb!=null)runCatching{
            if(reused)queueQuality(c,qualityDb,confirmed)
            else if(source.checksum!=null&&(source.kind=="original-still"||
                    source.kind=="visible"&&com.openlocal.office.core.FgRounderVideoPreviews.isVideo(source.path))&&
                    FgDerivedPreviewCache.legacyResolutionCandidate(c,source.key)){
                // Persist a source-limited current-policy decode as assessed
                // for this exact content, even after metadata-only changes.
                qualityDb.execSQL("INSERT OR REPLACE INTO preview_quality_agenda(identity,scope,path,revision,done) VALUES(?,?,?,?,1)",
                    arrayOf(source.key,source.scope,source.path,confirmed.revision))
            }
        }.onFailure{
            if(it is InterruptedException||it is InterruptedIOException)throw it
        }
        return confirmed
    }
    private fun registrySlice(c:Context,db:SQLiteDatabase,stop:()->Boolean,online:Boolean):Boolean{
        val registry=NexusRegistry(c)
        val deadline=SystemClock.elapsedRealtime()+10_000L
        fun retry(item:NexusRegistry.Item,attempt:Int,error:Exception){
            val wait=retryDelay(attempt)
            val provider=(error as? FgProviderRateGate.RateLimitedException)?.retryAtMs?:0L
            db.execSQL("INSERT OR REPLACE INTO registry_retries VALUES(?,?,?,?)",arrayOf(
                item.locationId,item.sha256,minOf(30,attempt+1),maxOf(System.currentTimeMillis()+wait,provider)))
            registryOutcome(db,item,false)
        }
        fun ready(item:NexusRegistry.Item):Boolean{
            return if(item.sourceKind=="cloud-verified")NexusContentThumbnail.sharedCloudReady(c,item)
                else NexusContentThumbnail.localReady(c,item)
        }
        fun record(item:NexusRegistry.Item,success:Boolean,error:Exception?,attempt:Int){
            db.beginTransactionNonExclusive()
            try{
                if(success){
                    db.execSQL("DELETE FROM registry_retries WHERE location=?",arrayOf(item.locationId))
                    registryOutcome(db,item,true)
                }else retry(item,attempt,checkNotNull(error))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun prepare(item:NexusRegistry.Item,attempt:Int,frontier:String?=null){
            require(frontier==null||frontier in setOf("registry_frontier","registry_added_preview_frontier"))
            val due=db.rawQuery("SELECT sha,retry_at FROM registry_retries WHERE location=?",arrayOf(item.locationId.toString())).use{
                if(it.moveToFirst())it.getString(0) to it.getLong(1)else null
            }
            if(due!=null&&due.first==item.sha256&&due.second>System.currentTimeMillis())return
            try{
                if(!ready(item)){
                    // Durable interrupted-attempt recovery, independent of
                    // job stop callbacks or a later cache publication.
                    db.beginTransactionNonExclusive()
                    try{
                        db.execSQL("INSERT OR REPLACE INTO registry_retries VALUES(?,?,?,?)",arrayOf(
                            item.locationId,item.sha256,minOf(30,attempt+1),System.currentTimeMillis()+retryDelay(attempt)))
                        registryOutcome(db,item,false)
                        if(frontier!=null)db.execSQL("UPDATE "+frontier+" SET cursor=? WHERE id=1",arrayOf(item.locationId))
                        db.setTransactionSuccessful()
                    }finally{db.endTransaction()}
                    if(item.sourceKind=="cloud-verified"&&(!online||!FgTeraboxClient.scopeActive(c,item.accountKey)))
                        throw IOException("Cloud source unavailable")
                    val cover=NexusContentThumbnail.loadChecked(c,item)
                    if(cover==null||!ready(item))throw IOException("Original-derived persistent registered preview is unavailable")
                    signalPreviewReady()
                }
                record(item,true,null,attempt)
            }catch(e:InterruptedException){throw e}
            catch(e:InterruptedIOException){
                // SocketTimeoutException is also InterruptedIOException;
                // only actual job/thread cancellation exits the lane.
                if(paused(stop))throw e
                record(item,false,e,attempt)
            }
            catch(e:Exception){record(item,false,e,attempt)}
        }
        fun inspectHistorical(item:NexusRegistry.Item,frontier:String="registry_coverage_gap"){
            require(frontier in setOf("registry_coverage_gap","registry_book_preview_gap","registry_animation_preview_gap","registry_grid_preview_gap"))
            // No original read during the historical coverage repair.
            val available=try{ready(item)}catch(e:InterruptedIOException){throw e}catch(e:InterruptedException){throw e}catch(_:Exception){false}
            db.beginTransactionNonExclusive()
            try{
                val pending=db.rawQuery("SELECT 1 FROM registry_retries WHERE location=? AND sha=?",arrayOf(item.locationId.toString(),item.sha256)).use{it.moveToFirst()}
                if(!available&&!pending)db.execSQL("INSERT OR REPLACE INTO registry_retries VALUES(?,?,0,0)",arrayOf(item.locationId,item.sha256))
                val revisedProducer=frontier in setOf("registry_animation_preview_gap","registry_grid_preview_gap")
                val repaired=available&&pending&&revisedProducer&&item.sourceKind!="cloud-verified"
                if(repaired)db.execSQL("DELETE FROM registry_retries WHERE location=? AND sha=?",arrayOf(item.locationId,item.sha256))
                if(!available&&pending&&revisedProducer&&item.sourceKind!="cloud-verified")
                    db.execSQL("UPDATE registry_retries SET retry_at=0 WHERE location=? AND sha=?",arrayOf(item.locationId,item.sha256))
                registryOutcome(db,item,available&&(!pending||repaired))
                db.execSQL("UPDATE "+frontier+" SET cursor=? WHERE id=1",arrayOf(item.locationId))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun integrityRegistry(){
            val (cursor,next)=db.rawQuery("SELECT cursor,next_at FROM registry_preview_integrity WHERE id=1",null).use{
                it.moveToFirst();it.getLong(0) to it.getLong(1)
            }
            val now=System.currentTimeMillis()
            if(next>now)return
            val rows=db.rawQuery("SELECT location,sha FROM registry_preview_results WHERE ready=1 AND location>? ORDER BY location LIMIT 64",arrayOf(cursor.toString())).use{
                q->buildList{while(q.moveToNext())add(q.getLong(0) to q.getString(1))}
            }
            if(rows.isEmpty()){
                db.execSQL("UPDATE registry_preview_integrity SET cursor=0,next_at=? WHERE id=1",arrayOf(now+24*60*60_000L))
                return
            }
            val sliceDeadline=minOf(deadline,SystemClock.elapsedRealtime()+2_000L)
            for((location,sha) in rows){
                if(paused(stop)||SystemClock.elapsedRealtime()>=sliceDeadline)return
                val item=registry.findLocation(location,sha)
                val missing=item!=null&&try{!ready(item)}
                    catch(e:InterruptedException){throw e}
                    catch(e:InterruptedIOException){throw e}
                    catch(_:Exception){false}
                if(paused(stop))return
                db.beginTransactionNonExclusive()
                try{
                    if(missing&&item!=null){
                        db.execSQL("INSERT OR IGNORE INTO registry_retries VALUES(?,?,0,0)",arrayOf(location,sha))
                        registryOutcome(db,item,false)
                    }
                    db.execSQL("UPDATE registry_preview_integrity SET cursor=?,next_at=? WHERE id=1",arrayOf(location,now+60_000L))
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
            }
        }
        // Rotate retry, targeted historical gap and ordinary frontier so
        // a single genuinely long preview from one lane cannot indefinitely
        // starve other indexed content. Persist the next start before work;
        // a process/worker interruption never needs an in-memory epoch.
        val first=db.rawQuery("SELECT next_lane FROM registry_added_preview_frontier WHERE id=1",null)
            .use{it.moveToFirst();it.getInt(0)}
        db.execSQL("UPDATE registry_added_preview_frontier SET next_lane=? WHERE id=1",arrayOf((first+1)%8))
        var more=false
        for(offset in 0..7){
            if(stop()||Thread.currentThread().isInterrupted)return false
            if(SystemClock.elapsedRealtime()>=deadline)return true
            when((first+offset)%8){
                0->{
                    val due=db.rawQuery("SELECT location,sha,attempt FROM registry_retries WHERE retry_at<=? ORDER BY retry_at,location LIMIT 4",
                        arrayOf(System.currentTimeMillis().toString())).use{rows->
                        buildList{while(rows.moveToNext())add(Triple(rows.getLong(0),rows.getString(1),rows.getInt(2)))}
                    }
                    if(due.size==4)more=true
                    for(r in due){
                        if(stop()||Thread.currentThread().isInterrupted)return false
                        if(SystemClock.elapsedRealtime()>=deadline)return true
                        val item=registry.findLocation(r.first,r.second)
                        if(item==null){
                            db.beginTransactionNonExclusive()
                            try{
                                db.execSQL("DELETE FROM registry_retries WHERE location=? AND sha=?",arrayOf(r.first,r.second))
                                removeRegistryOutcome(db,r.first,r.second)
                                db.setTransactionSuccessful()
                            }finally{db.endTransaction()}
                        }else prepare(item,r.third)
                    }
                }
                1->{
                    val (cursor,ceiling)=db.rawQuery("SELECT cursor,ceiling FROM registry_added_preview_frontier WHERE id=1",null)
                        .use{it.moveToFirst();it.getLong(0) to it.getLong(1)}
                    if(cursor>=ceiling)continue
                    val page=registry.previewAdditionalCandidatesAfter(cursor,ceiling,4)
                    for(item in page.items){
                        if(stop()||Thread.currentThread().isInterrupted)return false
                        if(SystemClock.elapsedRealtime()>=deadline)return true
                        prepare(item,0,"registry_added_preview_frontier")
                        db.execSQL("UPDATE registry_added_preview_frontier SET cursor=? WHERE id=1",arrayOf(item.locationId))
                    }
                    db.execSQL("UPDATE registry_added_preview_frontier SET cursor=? WHERE id=1",arrayOf(page.cursor))
                    more=more||page.more
                }
                2->{
                    val (cursor,ceiling)=db.rawQuery("SELECT cursor,ceiling FROM registry_coverage_gap WHERE id=1",null)
                        .use{it.moveToFirst();it.getLong(0) to it.getLong(1)}
                    if(cursor>=ceiling)continue
                    val page=registry.previewCandidatesThrough(cursor,ceiling,16)
                    for(item in page.items){
                        if(stop()||Thread.currentThread().isInterrupted)return false
                        if(SystemClock.elapsedRealtime()>=deadline)return true
                        inspectHistorical(item)
                    }
                    db.execSQL("UPDATE registry_coverage_gap SET cursor=? WHERE id=1",arrayOf(page.cursor))
                    more=more||page.more
                }
                3->{
                    val (cursor,ceiling)=db.rawQuery("SELECT cursor,ceiling FROM registry_book_preview_gap WHERE id=1",null)
                        .use{it.moveToFirst();it.getLong(0) to it.getLong(1)}
                    if(cursor>=ceiling)continue
                    val page=registry.previewNewBookCandidatesThrough(cursor,ceiling,16)
                    for(item in page.items){
                        if(stop()||Thread.currentThread().isInterrupted)return false
                        if(SystemClock.elapsedRealtime()>=deadline)return true
                        inspectHistorical(item,"registry_book_preview_gap")
                    }
                    db.execSQL("UPDATE registry_book_preview_gap SET cursor=? WHERE id=1",arrayOf(page.cursor))
                    more=more||page.more
                }
                4->{integrityRegistry()}
                5->{
                    val (cursor,ceiling)=db.rawQuery("SELECT cursor,ceiling FROM registry_animation_preview_gap WHERE id=1",null)
                        .use{it.moveToFirst();it.getLong(0) to it.getLong(1)}
                    if(cursor>=ceiling)continue
                    val page=registry.previewAnimationCandidatesThrough(cursor,ceiling,16)
                    for(item in page.items){
                        if(stop()||Thread.currentThread().isInterrupted)return false
                        if(SystemClock.elapsedRealtime()>=deadline)return true
                        inspectHistorical(item,"registry_animation_preview_gap")
                    }
                    db.execSQL("UPDATE registry_animation_preview_gap SET cursor=? WHERE id=1",arrayOf(page.cursor))
                    more=more||page.more
                }
                6->{
                    val (cursor,ceiling)=db.rawQuery("SELECT cursor,ceiling FROM registry_grid_preview_gap WHERE id=1",null)
                        .use{it.moveToFirst();it.getLong(0) to it.getLong(1)}
                    if(cursor>=ceiling)continue
                    val page=registry.previewLegacyGridCandidatesThrough(cursor,ceiling,16)
                    for(item in page.items){
                        if(stop()||Thread.currentThread().isInterrupted)return false
                        if(SystemClock.elapsedRealtime()>=deadline)return true
                        inspectHistorical(item,"registry_grid_preview_gap")
                    }
                    db.execSQL("UPDATE registry_grid_preview_gap SET cursor=? WHERE id=1",arrayOf(page.cursor))
                    more=more||page.more
                }
                else->{
                    val cursor=db.rawQuery("SELECT cursor FROM registry_frontier WHERE id=1",null).use{it.moveToFirst();it.getLong(0)}
                    val page=registry.previewCandidatesAfter(cursor,16)
                    for(item in page.items){
                        if(stop()||Thread.currentThread().isInterrupted)return false
                        if(SystemClock.elapsedRealtime()>=deadline)return true
                        // A crash between prepare and frontier update reuses the cache.
                        prepare(item,0,"registry_frontier")
                        db.execSQL("UPDATE registry_frontier SET cursor=? WHERE id=1",arrayOf(item.locationId))
                    }
                    db.execSQL("UPDATE registry_frontier SET cursor=? WHERE id=1",arrayOf(page.cursor))
                    more=more||page.more
                }
            }
        }
        return more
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
        val manager=c.getSystemService(android.net.ConnectivityManager::class.java)
        val online=manager?.activeNetwork!=null
        val owner=com.openlocal.office.core.FgPermanentStorage.current(c)
        // Historical readiness adoption needs retained account authority,
        // not an available network or usable cloud session.
        val adoptionMore=try{owner?.browser?.let{scope->adoptLegacyBannerSlice(c,db,scope,stop)}?:false}
            catch(e:InterruptedException){Thread.currentThread().interrupt();return@use false}
            catch(e:InterruptedIOException){if(paused(stop))return@use false else false}
            catch(_:Exception){false}
        val registryMore=registrySlice(c,db,stop,online)||adoptionMore
        if(!online||owner==null||owner.expired){
            db.execSQL("UPDATE jobs SET state='waiting for source',next_at=? WHERE enabled=1 AND next_at<=?",
                arrayOf(System.currentTimeMillis()+15*60_000L,System.currentTimeMillis()))
            return@use registryMore
        }
        val deadline=SystemClock.elapsedRealtime()+25_000L
        val jobs=db.rawQuery("SELECT scope,folder,generation,revision,path,catalogue FROM jobs WHERE enabled=1 AND next_at<=? ORDER BY next_at,scope,folder LIMIT 16",arrayOf(System.currentTimeMillis().toString())).use{rows->
            buildList{while(rows.moveToNext())add(Job(rows.getString(0),rows.getString(1),rows.getInt(2),rows.getLong(3),rows.getString(4),rows.getString(5)))}
        }
        var more=registryMore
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
                    val catalogue=index.corpusCatalogueIdentity()
                    val replaced=saved.catalogue.isNotEmpty()&&saved.catalogue!=catalogue
                    val j=if(saved.generation!=frontier.generation||replaced){
                        // Only an actual catalogue identity change starts a
                        // new metadata cursor; existing WebPs are reused.
                        db.beginTransactionNonExclusive()
                        try{
                            db.execSQL("UPDATE jobs SET generation=?,catalogue=?,revision=-1,path='',ready=0,visited=0 WHERE scope=? AND folder=?",arrayOf(frontier.generation,catalogue,saved.scope,saved.folder))
                            db.execSQL("DELETE FROM preview_proof_gap WHERE scope=? AND folder=?",arrayOf(saved.scope,saved.folder))
                            db.execSQL("DELETE FROM preview_grid_gap WHERE scope=? AND folder=?",arrayOf(saved.scope,saved.folder))
                            // Keep exact retry locations. Their current
                            // revision is rebound below rather than losing
                            // an already acknowledged linked invalidation.
                            db.setTransactionSuccessful()
                        }finally{db.endTransaction()}
                        saved.copy(generation=frontier.generation,revision=-1,path="",catalogue=catalogue)
                    }else if(saved.catalogue.isEmpty()){
                        // Legacy cursor did not identify the catalogue
                        // database. Bind the first retained authority once;
                        // a later replacement cannot alias generation IDs.
                        db.execSQL("UPDATE jobs SET catalogue=? WHERE scope=? AND folder=?",arrayOf(catalogue,saved.scope,saved.folder))
                        saved.copy(catalogue=catalogue)
                    }else saved
                    state(db,j,"preparing",0)
                    val gapMore=proofGapSlice(c,db,index,j,deadline,stop)
                    if(gapMore)more=true
                    if(SystemClock.elapsedRealtime()<deadline&&proofGapSlice(c,db,index,j,deadline,stop,table="preview_grid_gap"))more=true
                    if(removalSlice(db,index,j,stop))more=true
                    // Reserve a small local integrity slice before potentially
                    // long remote decodes. New originals still have the
                    // ordinary worker budget and independently durable cursor.
                    val integrityMore=if(SystemClock.elapsedRealtime()<deadline)integritySlice(c,db,index,j,deadline,stop)else false
                    if(integrityMore)more=true
                    val dirty=index.dirtyModelPreviews()
                    if(dirty.size==16)more=true
                    for(event in dirty){
                        val path=event.model
                        val item=index.previewExact(j.generation,path)
                        if(item!=null){
                            db.beginTransactionNonExclusive()
                            try{
                                db.execSQL("INSERT OR REPLACE INTO retries(scope,folder,path,revision,attempt,retry_at,reason) VALUES(?,?,?,?,0,0,'linked dependency changed')",arrayOf(j.scope,j.folder,path,item.revision))
                                outcome(db,j,path,item.revision,false)
                                db.setTransactionSuccessful()
                            }finally{db.endTransaction()}
                        }else{
                            db.beginTransactionNonExclusive()
                            try{
                                db.execSQL("INSERT OR IGNORE INTO retries(scope,folder,path,revision,attempt,retry_at,reason) VALUES(?,?,?,-1,0,?,'linked location awaiting reconciliation')",arrayOf(j.scope,j.folder,path,System.currentTimeMillis()+60_000L))
                                val known=db.rawQuery("SELECT revision FROM preview_results WHERE scope=? AND folder=? AND path=? AND epoch=?",arrayOf(j.scope,j.folder,path,j.epoch)).use{if(it.moveToFirst())it.getLong(0)else null}
                                if(known!=null)outcome(db,j,path,known,false)
                                db.setTransactionSuccessful()
                            }finally{db.endTransaction()}
                        }
                        // A second dependency mutation between observation,
                        // durable queue handoff and acknowledgement remains
                        // dirty. It cannot be consumed by the older witness.
                        if(!index.acknowledgeModelPreview(event))more=true
                    }
                    // Rotate visible priority, ordinary frontier and
                    // recovery across wakes. Even a single very slow visible
                    // original cannot permanently starve unseen content.
                    val lane=db.rawQuery("SELECT preview_lane FROM jobs WHERE scope=? AND folder=?",arrayOf(j.scope,j.folder))
                        .use{if(it.moveToFirst())it.getInt(0).coerceIn(0,2)else 0}
                    db.execSQL("UPDATE jobs SET preview_lane=? WHERE scope=? AND folder=?",arrayOf((lane+1)%3,j.scope,j.folder))
                    val due=if(lane==1)emptyList() else db.rawQuery(
                        "SELECT path,revision,attempt FROM retries WHERE scope=? AND folder=? AND retry_at<=?"+
                            (if(lane==0)" AND reason='visible preview requested' ORDER BY retry_at,path LIMIT 1"
                            else " ORDER BY retry_at,path LIMIT 4"),
                        arrayOf(j.scope,j.folder,System.currentTimeMillis().toString())).use{rows->
                        buildList{while(rows.moveToNext())add(Retry(rows.getString(0),rows.getLong(1),rows.getInt(2)))}
                    }
                    for(retry in due){
                        if(SystemClock.elapsedRealtime()>=deadline){more=true;break}
                        checkActive(db,j,stop)
                        val item=index.previewExact(j.generation,retry.path)
                        if(item==null){
                            // A null current lookup is not independently
                            // confirmed deletion; only removalSlice retires it.
                            db.execSQL("UPDATE retries SET retry_at=?,reason='source awaiting reconciliation' WHERE scope=? AND folder=? AND path=?",arrayOf(System.currentTimeMillis()+15*60_000L,j.scope,j.folder,retry.path))
                            continue
                        }
                        val attempt=if(item.revision==retry.revision)retry.attempt else 0
                        if(item.revision!=retry.revision)db.execSQL("UPDATE retries SET revision=?,attempt=0 WHERE scope=? AND folder=? AND path=?",
                            arrayOf(item.revision,j.scope,j.folder,retry.path))
                        claim(db,j,item,attempt,false)
                        try{
                            val prepared=prepare(c,cloud,index,j,item,qualityDb=db)
                            checkActive(db,j,stop)
                            db.beginTransactionNonExclusive()
                            try{
                                db.execSQL("DELETE FROM retries WHERE scope=? AND folder=? AND path=?",arrayOf(j.scope,j.folder,retry.path))
                                outcome(db,j,prepared.media.path,prepared.revision,true)
                                db.setTransactionSuccessful()
                            }finally{db.endTransaction()}
                            signalPreviewReady(j.scope,prepared.media.path)
                        }catch(e:InterruptedException){throw e}
                        catch(e:Exception){
                            if(e is InterruptedIOException&&paused(stop))throw e
                            db.beginTransactionNonExclusive()
                            try{failure(db,j,item,attempt,e);db.setTransactionSuccessful()}finally{db.endTransaction()}
                            if(e is FgProviderRateGate.RateLimitedException||e is FgDerivedPreviewCache.StoragePressure)throw e
                        }
                    }
                    if(SystemClock.elapsedRealtime()>=deadline){more=true;return@indexUse}
                    val rows=index.previewDeltaPage(j.folder,j.generation,j.revision,j.path,16)
                    for(item in rows){
                        if(SystemClock.elapsedRealtime()>=deadline){more=true;break}
                        checkActive(db,j,stop)
                        var prepared:FgTeraboxSearchIndex.PreviewItem?=null;var error:Exception?=null
                        // Preserve an existing failure's exact retry delay even
                        // when the live frontier encounters the same revision.
                        val pending=db.rawQuery("SELECT revision,retry_at,attempt FROM retries WHERE scope=? AND folder=? AND path=?",arrayOf(j.scope,j.folder,item.media.path)).use{
                            if(it.moveToFirst())Triple(it.getLong(0),it.getLong(1),it.getInt(2))else null
                        }
                        if(pending!=null&&pending.first==item.revision&&pending.second>System.currentTimeMillis()){
                            db.beginTransactionNonExclusive()
                            try{
                                outcome(db,j,item.media.path,item.revision,false)
                                db.execSQL("UPDATE jobs SET revision=?,path=? WHERE scope=? AND folder=?",arrayOf(item.revision,item.media.path,j.scope,j.folder))
                                db.setTransactionSuccessful()
                            }finally{db.endTransaction()}
                            continue
                        }
                        val attempt=pending?.takeIf{it.first==item.revision}?.third?:0
                        claim(db,j,item,attempt,true)
                        try{prepared=prepare(c,cloud,index,j,item,qualityDb=db)}
                        catch(e:InterruptedException){throw e}
                        catch(e:Exception){
                            if(e is InterruptedIOException&&paused(stop))throw e
                            error=e
                        }
                        checkActive(db,j,stop)
                        db.beginTransactionNonExclusive()
                        try{
                            if(error!=null)failure(db,j,item,attempt,error)
                            else{
                                val exact=checkNotNull(prepared)
                                db.execSQL("DELETE FROM retries WHERE scope=? AND folder=? AND path=?",arrayOf(j.scope,j.folder,item.media.path))
                                outcome(db,j,exact.media.path,exact.revision,true)
                            }
                            db.execSQL("UPDATE jobs SET revision=?,path=? WHERE scope=? AND folder=?",arrayOf(item.revision,item.media.path,j.scope,j.folder))
                            db.setTransactionSuccessful()
                        }finally{db.endTransaction()}
                        if(error==null)signalPreviewReady(j.scope,checkNotNull(prepared).media.path)
                        error?.let{if(it is FgProviderRateGate.RateLimitedException||it is FgDerivedPreviewCache.StoragePressure)throw it}
                    }
                    val qualityMore=if(SystemClock.elapsedRealtime()<deadline)qualitySlice(c,db,index,cloud,j,deadline,stop)else false
                    if(rows.isNotEmpty()||gapMore||qualityMore||integrityMore){more=true;state(db,j,"preparing",0)}
                    else{
                        val retries=db.rawQuery("SELECT COUNT(*),COALESCE(MIN(retry_at),0) FROM retries WHERE scope=? AND folder=?",arrayOf(j.scope,j.folder)).use{it.moveToFirst();it.getLong(0) to it.getLong(1)}
                        val now=System.currentTimeMillis()
                        val qualityDue=db.rawQuery("SELECT MIN(retry_at) FROM preview_quality_agenda WHERE scope=? AND done=0",
                            arrayOf(j.scope)).use{r->if(r.moveToFirst()&&!r.isNull(0))r.getLong(0)else Long.MAX_VALUE}
                        val auditDue=db.rawQuery("SELECT next_at FROM preview_integrity_frontier WHERE scope=? AND folder=? AND epoch=?",
                            arrayOf(j.scope,j.folder,j.epoch)).use{r->if(r.moveToFirst())r.getLong(0)else now+60_000L}
                        state(db,j,when{
                            retries.first>0->"previews awaiting retry"
                            frontier.complete->"indexed previews prepared"
                            else->"waiting for catalogue"
                        },minOf(if(retries.first>0)retries.second else now+60_000L,qualityDue,auditDue.coerceAtLeast(now+1000L)))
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
