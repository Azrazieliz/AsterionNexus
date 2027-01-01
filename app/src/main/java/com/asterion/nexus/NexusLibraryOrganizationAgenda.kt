package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.SystemClock
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.io.InterruptedIOException
import java.util.Locale

/** Durable revision-addressed nonvisual work from the one already-indexed
 * TeraBox inventory. No second remote walker and no opt-in folder roster.
 * Native E08 retains its ordinary visual catalogue; this agenda gives
 * other media an independent production route and isolates technical waits
 * from cases requiring an actual owner decision. */
internal object NexusLibraryOrganizationAgenda {
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus_library_organization_agenda.sqlite",null,3) {
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE frontier(scope TEXT PRIMARY KEY,generation INTEGER NOT NULL,revision INTEGER NOT NULL,path TEXT NOT NULL)")
            db.execSQL("""CREATE TABLE work(scope TEXT NOT NULL,path TEXT NOT NULL,id INTEGER NOT NULL,bytes INTEGER NOT NULL,
                modified INTEGER NOT NULL,checksum TEXT NOT NULL,kind TEXT NOT NULL,name TEXT NOT NULL,generation INTEGER NOT NULL,
                revision INTEGER NOT NULL,state TEXT NOT NULL DEFAULT 'PENDING',attempt INTEGER NOT NULL DEFAULT 0,
                retry_at INTEGER NOT NULL DEFAULT 0,evidence TEXT NOT NULL DEFAULT '',note TEXT NOT NULL DEFAULT '',handled INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,path))""")
            db.execSQL("CREATE INDEX organization_due ON work(scope,state,retry_at,path)")
            db.execSQL("CREATE INDEX organization_identity ON work(scope,id,bytes,modified,checksum)")
            stats(db);dirty(db)
        }
        private fun dirty(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE IF NOT EXISTS activity_dirty(seq INTEGER PRIMARY KEY AUTOINCREMENT,
                account TEXT NOT NULL,remote_id INTEGER NOT NULL,UNIQUE(account,remote_id))""")
            db.execSQL("CREATE INDEX IF NOT EXISTS activity_dirty_scope ON activity_dirty(account,seq)")
            fun mark(alias:String)="INSERT INTO activity_dirty(account,remote_id) SELECT $alias.scope,$alias.id WHERE $alias.id>0 ON CONFLICT(account,remote_id) DO UPDATE SET seq=excluded.seq;"
            db.execSQL("CREATE TRIGGER IF NOT EXISTS activity_work_insert AFTER INSERT ON work BEGIN "+mark("NEW")+" END")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS activity_work_update AFTER UPDATE OF id,path,modified,checksum,bytes,kind,state,handled ON work
                WHEN OLD.id IS NOT NEW.id OR OLD.path IS NOT NEW.path OR OLD.modified IS NOT NEW.modified OR OLD.checksum IS NOT NEW.checksum OR
                OLD.bytes IS NOT NEW.bytes OR OLD.kind IS NOT NEW.kind OR OLD.state IS NOT NEW.state OR OLD.handled IS NOT NEW.handled BEGIN """+
                mark("OLD")+mark("NEW")+" END")
            db.execSQL("CREATE TRIGGER IF NOT EXISTS activity_work_delete AFTER DELETE ON work BEGIN "+mark("OLD")+" END")
        }
        private fun stats(db:SQLiteDatabase){
            db.execSQL("CREATE INDEX IF NOT EXISTS organization_notices ON work(scope,state,path)")
            db.execSQL("CREATE TABLE counts(scope TEXT NOT NULL,state TEXT NOT NULL,n INTEGER NOT NULL,PRIMARY KEY(scope,state))")
            db.execSQL("INSERT INTO counts SELECT scope,state,COUNT(*) FROM work GROUP BY scope,state")
            db.execSQL("""CREATE TRIGGER organization_count_insert AFTER INSERT ON work BEGIN
                INSERT INTO counts(scope,state,n) VALUES(new.scope,new.state,1)
                ON CONFLICT(scope,state) DO UPDATE SET n=n+1; END""")
            db.execSQL("""CREATE TRIGGER organization_count_update AFTER UPDATE OF state ON work WHEN old.state<>new.state BEGIN
                UPDATE counts SET n=n-1 WHERE scope=old.scope AND state=old.state;
                INSERT INTO counts(scope,state,n) VALUES(new.scope,new.state,1)
                ON CONFLICT(scope,state) DO UPDATE SET n=n+1; END""")
            db.execSQL("""CREATE TRIGGER organization_count_delete AFTER DELETE ON work BEGIN
                UPDATE counts SET n=n-1 WHERE scope=old.scope AND state=old.state; END""")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            check(oldVersion in 1..2&&newVersion==3){"Unknown organization agenda schema"}
            if(oldVersion==1)stats(db)
            db.execSQL("ALTER TABLE work ADD COLUMN handled INTEGER NOT NULL DEFAULT 0")
            dirty(db)
        }
    }
    private data class Frontier(val generation:Int,val revision:Long,val path:String)
    private data class Task(val scope:String,val path:String,val id:Long,val bytes:Long,val modified:Long,
                            val checksum:String,val kind:String,val name:String,val generation:Int,val revision:Long,
                            val state:String,val attempt:Int,val evidence:String,val note:String)
    private const val EXACT="scope=? AND path=? AND id=? AND bytes=? AND modified=? AND checksum=? AND generation=? AND revision=?"
    private fun args(t:Task)=arrayOf(t.scope,t.path,t.id.toString(),t.bytes.toString(),t.modified.toString(),t.checksum,
        t.generation.toString(),t.revision.toString())
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Library organization paused")}
    private fun state(db:SQLiteDatabase,t:Task,value:String,note:String,retry:Long=0,evidence:String="",handled:Boolean?=null){
        db.execSQL("UPDATE work SET state=?,attempt=attempt+1,retry_at=?,evidence=?,note=?,handled=COALESCE(?,handled) WHERE $EXACT",
            arrayOf<Any?>(value,retry,evidence,note,handled?.let{if(it)1 else 0},*args(t)))
    }
    @Volatile private var activityProjectionReady=false
    @Synchronized fun prepareActivityProjection(c:Context){
        if(!activityProjectionReady){Store(c).use{it.writableDatabase};activityProjectionReady=true}
    }
    data class Counts(val completed:Long,val pending:Long,val technical:Long,val unresolved:Long,val review:Long)
    fun counts(c:Context,scope:String):Counts=Store(c).use{h->
        val grouped=h.readableDatabase.rawQuery("SELECT state,n FROM counts WHERE scope=?",arrayOf(scope)).use{r->
            buildMap{while(r.moveToNext())put(r.getString(0),r.getLong(1))}
        }
        Counts(grouped["COMPLETE"]?:0L,grouped["PENDING"]?:0L,grouped["RETRY"]?:0L,grouped["DEFERRED"]?:0L,grouped["REVIEW"]?:0L)
    }
    data class Notice(val path:String,val note:String,val retryAt:Long)
    fun technicalPage(c:Context,scope:String,after:String):List<Notice> = Store(c).use{h->
        h.readableDatabase.rawQuery("SELECT path,note,retry_at FROM work WHERE scope=? AND state='RETRY' AND path>? ORDER BY path COLLATE BINARY LIMIT 50",
            arrayOf(scope,after)).use{r->buildList{while(r.moveToNext())add(Notice(r.getString(0),r.getString(1),r.getLong(2)))}}
    }
    private fun retry(db:SQLiteDatabase,t:Task,note:String){
        val delay=(60_000L shl t.attempt.coerceAtMost(10)).coerceAtMost(24*60*60_000L)
        state(db,t,"RETRY",note,System.currentTimeMillis()+delay)
    }
    /** Reconsider only the exact affected object; accepted unchanged work
     * is not continuously rescanned. Called by owner/evidence correction. */
    fun reconsider(c:Context,scope:String,path:String){
        Store(c).use{h->h.writableDatabase.execSQL("UPDATE work SET state=CASE WHEN state='REVIEW' THEN 'REVIEW' ELSE 'PENDING' END,attempt=0,retry_at=0,evidence='' WHERE scope=? AND path=? AND state<>'DEPARTED'",arrayOf(scope,path))}
        NexusOrganizationJob.requestContinuation(c)
    }
    fun paused():Boolean=runCatching{
        StandaloneRuntime.automationOwnerHeld()
    }.getOrDefault(true)
    private fun capture(db:SQLiteDatabase,index:FgTeraboxSearchIndex,scope:String,stop:()->Boolean):Boolean {
        val inventory=index.previewFrontier();if(inventory.generation<=0)return false
        val old=db.rawQuery("SELECT generation,revision,path FROM frontier WHERE scope=?",arrayOf(scope)).use{r->
            if(r.moveToFirst())Frontier(r.getInt(0),r.getLong(1),r.getString(2))else null}
        val cursor=old?.takeIf{it.generation==inventory.generation}?:Frontier(inventory.generation,-1L,"")
        val page=index.galleryAssessmentMetadataPage(inventory.generation,cursor.revision,cursor.path,128)
        if(page.isEmpty())return false
        db.beginTransactionNonExclusive()
        try{
            for(entry in page){
                active(stop)
                val row=entry.media
                val id=row.objectId.toLongOrNull()?:0L
                val modified=FgCloudRevision.canonicalMillis(row.modified)
                val checksum=FgCloudRevision.checksum(row.checksum).orEmpty()
                // Preserve exact completed work across a catalogue generation
                // refresh. Only changed original identity/revision/path wakes.
                db.execSQL("""INSERT INTO work(scope,path,id,bytes,modified,checksum,kind,name,generation,revision)
                    VALUES(?,?,?,?,?,?,?,?,?,?) ON CONFLICT(scope,path) DO UPDATE SET
                    id=excluded.id,bytes=excluded.bytes,modified=excluded.modified,checksum=excluded.checksum,
                    kind=excluded.kind,name=excluded.name,generation=excluded.generation,revision=excluded.revision,
                    state=CASE WHEN work.id<>excluded.id OR work.bytes<>excluded.bytes OR work.modified<>excluded.modified
                        OR work.checksum<>excluded.checksum OR work.kind<>excluded.kind OR work.name<>excluded.name
                        OR work.state='DEPARTED' THEN 'PENDING' ELSE work.state END,
                    retry_at=CASE WHEN work.id<>excluded.id OR work.bytes<>excluded.bytes OR work.modified<>excluded.modified
                        OR work.checksum<>excluded.checksum OR work.kind<>excluded.kind OR work.name<>excluded.name
                        OR work.state='DEPARTED' THEN 0 ELSE work.retry_at END,
                    attempt=CASE WHEN work.id<>excluded.id OR work.bytes<>excluded.bytes OR work.modified<>excluded.modified
                        OR work.checksum<>excluded.checksum OR work.kind<>excluded.kind OR work.name<>excluded.name
                        OR work.state='DEPARTED' THEN 0 ELSE work.attempt END""",
                    arrayOf<Any>(scope,row.path,id,row.size,modified,checksum,row.kind,row.name,inventory.generation,entry.revision))
            }
            val edge=page.last()
            db.execSQL("INSERT OR REPLACE INTO frontier VALUES(?,?,?,?)",arrayOf<Any>(scope,inventory.generation,edge.revision,edge.media.path))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }
    private fun tasks(db:SQLiteDatabase,scope:String,preferRetry:Boolean):List<Task> {
        fun batch(fresh:Boolean)=db.rawQuery("""SELECT scope,path,id,bytes,modified,checksum,kind,name,generation,revision,state,attempt,evidence,note
            FROM work WHERE scope=? AND state """+
            (if(fresh)"='PENDING'" else " IN ('RETRY','DEFERRED','REVIEW')")+
            " AND retry_at<=? ORDER BY retry_at,path LIMIT 12",
            arrayOf(scope,System.currentTimeMillis().toString())).use{r->buildList{
                while(r.moveToNext())add(Task(r.getString(0),r.getString(1),r.getLong(2),r.getLong(3),r.getLong(4),
                    r.getString(5),r.getString(6),r.getString(7),r.getInt(8),r.getLong(9),r.getString(10),r.getInt(11),r.getString(12),r.getString(13)))
            }}
        val fresh=batch(true);val retry=batch(false)
        val first=if(preferRetry)retry else fresh;val second=if(preferRetry)fresh else retry
        return buildList{for(i in 0 until maxOf(first.size,second.size)){
            first.getOrNull(i)?.let{add(it)};second.getOrNull(i)?.let{add(it)}
        }}.take(12)
    }
    /** Receipt reconciliation only: this can finish bookkeeping for a
     * request issued before the switch was turned off, never dispatch or
     * resume a new organization mutation. */
    fun recoverIssued(c:Context,account:String,stop:()->Boolean):Int{
        val recovery=c.getSharedPreferences("nexus_library_organization_recovery",Context.MODE_PRIVATE)
        val now=System.currentTimeMillis()
        if(now-recovery.getLong(account,0L)<15*60_000L||stop())return 0
        val count=NexusCloudOperations.recoverAutomatic(c,account,stop){!stop()&&it.original.account==account}
        check(recovery.edit().putLong(account,now).commit())
        return count
    }
    fun run(c:Context,account:String,stop:()->Boolean):NexusAutomaticOrganization.Cycle {
        active(stop)
        var scanned=0;var moved=0;var review=0;var deferred=0
        var more=false
        val registry=NexusRegistry(c)
        val power=com.azrael.pixivdumpsync.AppPower.ticket(c)
        fun stopped()=stop()||Thread.currentThread().isInterrupted||
            !com.azrael.pixivdumpsync.AppPower.current(c,power)||paused()||
            !com.ailm.android.runtime.NexusAutomationPolicy.enabled(c,com.ailm.android.runtime.NexusAutomationPolicy.Feature.ORGANIZATION)
        if(stopped())return NexusAutomaticOrganization.Cycle(0,0,0,0,"Automation paused · progress retained")
        // Old acknowledged moves may already have left their original
        // directory. Recovery observes durable issued receipts only; it
        // cannot submit a new move. Throttle history traversal separately
        // from the fast metadata continuations.
        val recovery=c.getSharedPreferences("nexus_library_organization_recovery",Context.MODE_PRIVATE)
        try{moved+=recoverIssued(c,account,::stopped)}
        catch(failure:Exception){active(::stopped);deferred++}
        // A primary video can disappear from its old catalogue path after
        // the final rename. Recover the exact issued subtitle-group journal
        // independently of whether that source row remains visible. Give
        // ordinary rows and group recovery alternate first turns so either
        // kind of lengthy work can resume without permanently starving it.
        val groupTurn=account+":prefer_group_recovery"
        val groupFirst=recovery.getBoolean(groupTurn,false)
        check(recovery.edit().putBoolean(groupTurn,!groupFirst).commit())
        fun recoverGroup(){
            if(stopped())return
            try{
                val completed=NexusSubtitleGroupOrganization.recoverNext(c,account,::stopped)
                moved+=completed
                more=more||completed>0
            }catch(failure:Exception){active(::stopped);deferred++}
        }
        if(groupFirst)recoverGroup()
        val client=FgTeraboxClient.forScope(c,account)
        FgTeraboxSearchIndex(c,client,account,null).use{index->
            Store(c).use{h->
                val db=h.writableDatabase
                more=capture(db,index,account,::stopped)||more
                val until=SystemClock.elapsedRealtime()+10_000L
                val turnKey=account+":prefer_retry"
                val preferred=recovery.getBoolean(turnKey,false)
                check(recovery.edit().putBoolean(turnKey,!preferred).commit())
                for(t in tasks(db,account,preferred)){
                    if(stopped()||SystemClock.elapsedRealtime()>=until){more=true;break}
                    var activityReceipt:com.ailm.android.runtime.NexusAutomationActivityJournal.Handle?=null
                    try{
                        val front=index.previewFrontier()
                        if(front.generation<=0||!index.galleryAssessmentCurrent(front.generation,t.path,t.id,t.bytes,t.modified,t.checksum.ifEmpty{null})){
                            if(front.complete){
                                state(db,t,"DEPARTED","Exact revision no longer in the retained complete catalogue")
                                registry.resolveOrganizationReview(account,t.path,t.id)
                            }else retry(db,t,"Retained inventory reconciliation pending")
                            continue
                        }
                        if(t.name.endsWith(".asterion",true)){
                            state(db,t,"COMPLETE","Internal signed computational package; specialist custody unchanged")
                            continue
                        }
                        if(t.id<=0||t.bytes<0||t.modified<=0){
                            retry(db,t,"Original identity or exact revision not yet available");deferred++;continue
                        }
                        // A missing provider digest is insufficient for a
                        // structural/mutation decision, but not owner ambiguity.
                        var pin=FgCloudRevision.Selection(t.path,t.id,t.bytes,t.modified,t.checksum.ifEmpty{null})
                        if(pin.md5==null){
                            val detail=client.selectedFileMetadata(t.path);pin.requireDetails(detail)
                            val digest=FgCloudRevision.checksum(detail.optString("md5"))
                            if(digest==null){retry(db,t,"Provider original checksum unavailable");deferred++;continue}
                            pin=pin.withObservedChecksum(digest)
                        }
                        val evidence=NexusAcquiredOrganization.evidenceRevision(c,account,pin)
                        if(t.state in setOf("DEFERRED","REVIEW")&&t.evidence==evidence){
                            // Exact unchanged support does not re-open media or
                            // recreate owner questions. A later source/identity
                            // correction can be noticed by this cheap check.
                            db.execSQL("UPDATE work SET retry_at=? WHERE $EXACT",
                                arrayOf<Any>(System.currentTimeMillis()+24*60*60_000L,*args(t)))
                            continue
                        }
                        active(::stopped);scanned++
                        val uri=com.openlocal.office.core.FgTeraboxDocumentsProvider.uriForAccountSelection(account,pin)
                        activityReceipt=com.ailm.android.runtime.NexusAutomationActivityJournal.begin(c,com.ailm.android.runtime.NexusAutomationActivityJournal.Source(uri.toString(),pin.path,t.kind,account,
                            pin.objectId,pin.size,pin.modified,pin.md5.orEmpty()),"Organization","Checking original and metadata")
                        val extension=t.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                        if(t.bytes>0&&NexusNonvisualMediaObservation.supported(t.kind,extension)){
                            val observed=NexusNonvisualMediaObservation.observe(c,client,account,pin,t.kind,extension,::stopped)
                            if(!observed.agrees(t.kind,extension)){
                                retry(db,t,"Independent container observation does not yet establish this media type")
                                activityReceipt?.finish("Container verification pending","unresolved")
                                deferred++;continue
                            }
                        }
                        val title=runCatching{NexusNonvisualMediaObservation.retainedMetadata(c,account,pin)?.optString("embeddedTitle")?.takeIf(String::isNotBlank)}.getOrNull()
                        activityReceipt?.stage("Checking identity and filing",
                            com.ailm.android.runtime.NexusAutomationActivityJournal.Detail(identity=title))
                        val outcome=NexusAcquiredOrganization.organize(c,account,pin,::stopped,activityReceipt)
                        when(outcome.state){
                            "COMPLETE","MOVED"->{
                                state(db,t,"COMPLETE",outcome.reason,evidence=evidence,handled=!outcome.delegatedToVisual)
                                if(outcome.state=="MOVED"||outcome.destination.isNotBlank()&&outcome.destination!=t.path)moved++
                                if(t.note.isNotBlank())registry.resolveOrganizationReviewReason(account,t.path,t.id,t.note)
                            }
                            "REVIEW"->{
                                registry.noteAgendaOrganizationReview(account,t.path,t.id,t.bytes,outcome.reason,outcome.destination,t.note.takeIf{it.isNotBlank()})
                                state(db,t,"REVIEW",outcome.reason,System.currentTimeMillis()+24*60*60_000L,evidence,handled=!outcome.delegatedToVisual);review++
                            }
                            "DEFERRED"->{
                                state(db,t,"DEFERRED",outcome.reason,System.currentTimeMillis()+24*60*60_000L,evidence,handled=!outcome.delegatedToVisual);deferred++
                            }
                            else->{retry(db,t,outcome.reason);deferred++}
                        }
                        val eventState=when(outcome.state){
                            "COMPLETE","MOVED"->"complete"
                            "REVIEW"->"review"
                            "DEFERRED"->"unresolved"
                            else->"failed"
                        }
                        activityReceipt?.finish(when{
                            eventState=="complete"&&outcome.destination.isNotBlank()->"Filed and verified"
                            eventState=="complete"&&t.kind=="image"->"Organization checked"
                            eventState=="complete"->"Organization complete"
                            eventState=="review"->"Review needed"
                            eventState=="unresolved"->"Awaiting verified evidence"
                            else->"Processing failed; retry retained"
                        },eventState,com.ailm.android.runtime.NexusAutomationActivityJournal.Detail(
                            destination=outcome.destination.takeIf{eventState=="complete"&&it.isNotBlank()},note=outcome.reason))
                    }catch(failure:Exception){
                        active(::stopped)
                        retry(db,t,"Technical retry: "+failure.javaClass.simpleName);deferred++
                        activityReceipt?.finish("Processing failed; retry retained","failed",
                            com.ailm.android.runtime.NexusAutomationActivityJournal.Detail(note=failure.javaClass.simpleName))
                    }finally{activityReceipt?.close()}
                }
                more=more||tasks(db,account,!preferred).isNotEmpty()
            }
        }
        if(!groupFirst)recoverGroup()
        return NexusAutomaticOrganization.Cycle(scanned,moved,review,deferred,
            "Checked $scanned · moved $moved · owner review $review · pending/technical $deferred",more&&!stopped())
    }
}
