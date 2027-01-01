package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.openlocal.office.core.FgTeraboxClient

/** A derived count of current physical identities and established processing
 * receipts. It never schedules work, scans a remote folder, opens originals
 * or changes a processing receipt. Unlike a pass-stage counter, there is
 * only one projection row per stable provider file in the retained generation.
 *
 * A metadata generation receives one indexed baseline. Subsequent reads
 * consume only the catalogue delta and transactional receipt dirty keys;
 * unchanged snapshots use the tiny retained count table. A failed refresh
 * leaves the previously committed projection usable. */
internal object NexusAutomationProgress {
    data class Count(val processed:Long,val total:Long,val settled:Long=0){
        operator fun plus(other:Count)=Count(processed+other.processed,total+other.total,settled+other.settled)
    }
    data class Snapshot(val counts:Map<String,Count>,val complete:Boolean,val scopes:Set<String>){
        fun count(kind:String?):Count=if(kind==null)counts.values.fold(Count(0,0),Count::plus)
            else counts[kind]?:Count(0,0)
    }
    private data class Frontier(val basis:String,val generation:Int,val revision:Long,val core:Long,val agenda:Long,val video:Long,val complete:Boolean)
    private class Projection(c:Context):SQLiteOpenHelper(c,"nexus_automation_progress.sqlite",null,1){
        init{setWriteAheadLoggingEnabled(true)}
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE frontier(scope TEXT PRIMARY KEY,basis TEXT NOT NULL,generation INTEGER NOT NULL,
                revision INTEGER NOT NULL,core INTEGER NOT NULL,agenda INTEGER NOT NULL,video INTEGER NOT NULL,complete INTEGER NOT NULL)""")
            db.execSQL("""CREATE TABLE files(scope TEXT NOT NULL,identity TEXT NOT NULL,kind TEXT NOT NULL,examined INTEGER NOT NULL,path TEXT NOT NULL,settled INTEGER NOT NULL,
                PRIMARY KEY(scope,identity)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX progress_file_path ON files(scope,path)")
            db.execSQL("""CREATE TABLE counts(scope TEXT NOT NULL,kind TEXT NOT NULL,population INTEGER NOT NULL,examined INTEGER NOT NULL,settled INTEGER NOT NULL,
                PRIMARY KEY(scope,kind)) WITHOUT ROWID""")
            db.execSQL("""CREATE TRIGGER progress_file_insert AFTER INSERT ON files BEGIN
                INSERT INTO counts VALUES(new.scope,new.kind,1,new.examined,new.settled) ON CONFLICT(scope,kind) DO UPDATE SET
                    population=population+1,examined=examined+excluded.examined,settled=settled+excluded.settled; END""")
            db.execSQL("""CREATE TRIGGER progress_file_delete AFTER DELETE ON files BEGIN
                UPDATE counts SET population=population-1,examined=examined-old.examined,settled=settled-old.settled WHERE scope=old.scope AND kind=old.kind; END""")
            db.execSQL("""CREATE TRIGGER progress_file_change AFTER UPDATE OF kind,examined,settled ON files
                WHEN old.kind<>new.kind OR old.examined<>new.examined OR old.settled<>new.settled BEGIN
                UPDATE counts SET population=population-1,examined=examined-old.examined,settled=settled-old.settled WHERE scope=old.scope AND kind=old.kind;
                INSERT INTO counts VALUES(new.scope,new.kind,1,new.examined,new.settled) ON CONFLICT(scope,kind) DO UPDATE SET
                    population=population+1,examined=examined+excluded.examined,settled=settled+excluded.settled; END""")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unknown activity count projection")
    }
    // Historical provider timestamps could be in seconds, while the
    // authoritative processing receipt records their canonical milliseconds.
    private const val MODIFIED="CASE WHEN o.modified>=1000000000 AND o.modified<100000000000 THEN o.modified*1000 ELSE o.modified END"
    private const val IDENTITY="CASE WHEN o.fs_id>0 THEN 'id:'||o.fs_id ELSE 'path:'||o.path END"
    private const val CORE="""EXISTS(SELECT 1 FROM core.nexus_artwork_catalog_bindings b
            JOIN core.images i ON i.image_id=b.image_id
            JOIN core.fusion_automation_state s ON s.image_id=i.image_id
            WHERE b.account=o.scope AND b.remote_id=o.fs_id AND b.path=o.path AND b.authorized=1
            AND b.conflicted=0 AND i.active=1 AND i.size_bytes=o.size AND lower(b.checksum)=lower(o.checksum)
            AND COALESCE(i.modified_at_ms,i.last_modified_ms,0)=($MODIFIED)
            AND s.source_modified_at_ms=COALESCE(i.modified_at_ms,i.last_modified_ms,0)
            AND s.state IN ('complete','review_pending','organization_pending')
            AND (s.pipeline_complete=1 OR (s.state='review_pending' AND EXISTS(
                SELECT 1 FROM core.review_items r WHERE r.image_id=i.image_id AND r.image_uri=i.uri AND r.status='pending'
                AND r.review_type NOT IN ('source_unavailable','unreadable_image','runtime_failure','organization_failure',
                    'organization_unresolved','relocation_interrupted','source_cleanup_pending')))))"""
    private const val AGENDA="""EXISTS(SELECT 1 FROM agenda.work w
            WHERE w.scope=o.scope AND o.fs_id>0 AND w.path=o.path AND w.id=o.fs_id AND w.bytes=o.size
            AND w.modified=($MODIFIED) AND lower(w.checksum)=lower(COALESCE(o.checksum,''))
            AND w.state IN ('COMPLETE','REVIEW','DEFERRED') AND (o.kind<>'image' OR w.handled=1))"""
    private const val VIDEO="""EXISTS(SELECT 1 FROM video.work v WHERE v.account=o.scope AND o.fs_id>0 AND v.fs_id=o.fs_id
        AND v.activity_path=o.path AND v.activity_bytes=o.size AND v.activity_modified=($MODIFIED)
        AND lower(v.activity_checksum)=lower(o.checksum) AND v.state='observed')"""
    internal fun sql(core:Boolean,agenda:Boolean,byIdentity:Boolean=false,providerId:Boolean=true,video:Boolean=false):String {
        val visual=if(core)CORE else "0"
        val file=if(agenda)AGENDA else "0"
        val observedVideo=if(video)VIDEO else "0"
        // 'handled' proves a PNG card/other visual container was really
        // handled by nonvisual organization; an ordinary delegated E08
        // image never earns completion from that agenda's no-op.
        val selected=if(!byIdentity)"" else if(providerId)" AND o.fs_id=?" else " AND o.fs_id<=0 AND o.path=?"
        val coreSettled=visual.replace("s.state IN ('complete','review_pending','organization_pending')","s.state='complete'")
        val agendaSettled=file.replace("w.state IN ('COMPLETE','REVIEW','DEFERRED')","w.state='COMPLETE'")
        // A contradictory alias/old-revision row must not inherit another
        // physical occurrence's completion. Count the identity once, but
        // conservatively require exact receipts for every retained location.
        return """SELECT $IDENTITY AS identity,MIN(o.kind) AS kind,MIN(CASE
                    WHEN o.kind='image' AND ($visual) THEN 1
                    WHEN o.kind='video' AND ($observedVideo) THEN 1
                    WHEN ($file) THEN 1 ELSE 0 END) AS examined,MIN(o.path) AS path,
                MIN(CASE WHEN o.kind='image' AND ($coreSettled) THEN 1
                    WHEN ($agendaSettled) THEN 1 ELSE 0 END) AS settled
            FROM objects o WHERE o.scope=? AND o.generation=? AND o.folder=0$selected
            GROUP BY identity"""
    }
    private fun attach(db:SQLiteDatabase,c:Context,file:String,alias:String,requiredTable:String):Boolean{
        val path=c.getDatabasePath(file)
        if(!path.isFile)return false
        db.execSQL("ATTACH DATABASE ? AS "+alias,arrayOf(path.toURI().toASCIIString()+"?mode=ro"))
        return db.rawQuery("SELECT 1 FROM $alias.sqlite_master WHERE type='table' AND name=?",arrayOf(requiredTable)).use{it.moveToFirst()}
    }
    private fun highwater(db:SQLiteDatabase,table:String,scope:String)=db.rawQuery(
        "SELECT COALESCE(MAX(seq),0) FROM $table WHERE account=?",arrayOf(scope)).use{r->r.moveToFirst();r.getLong(0)}
    private const val UPSERT="""INSERT INTO files VALUES(?,?,?,?,?,?) ON CONFLICT(scope,identity) DO UPDATE SET
        kind=excluded.kind,examined=excluded.examined,path=excluded.path,settled=excluded.settled
        WHERE files.kind<>excluded.kind OR files.examined<>excluded.examined OR files.path<>excluded.path OR files.settled<>excluded.settled"""
    private fun updateFile(statement:android.database.sqlite.SQLiteStatement,scope:String,identity:String,kind:String,examined:Int,path:String,settled:Int){
        statement.clearBindings();statement.bindString(1,scope);statement.bindString(2,identity)
        statement.bindString(3,kind);statement.bindLong(4,examined.toLong());statement.bindString(5,path);statement.bindLong(6,settled.toLong());statement.execute()
    }
    private fun refresh(source:SQLiteDatabase,target:SQLiteDatabase,scope:String,core:Boolean,agenda:Boolean,video:Boolean,epoch:String):Boolean{
        val next=source.rawQuery("SELECT active,building,intake_revision,completed_at,error FROM accounts WHERE scope=?",arrayOf(scope)).use{r->
            if(!r.moveToFirst())null else{
                val active=r.getInt(0);val building=r.getInt(1)
                val generation=if(active>0)active else building
                if(generation<=0)null else Frontier(epoch+":"+core+":"+agenda+":"+video,generation,r.getLong(2),
                    if(core)highwater(source,"core.nexus_activity_dirty",scope)else 0L,
                    if(agenda)highwater(source,"agenda.activity_dirty",scope)else 0L,
                    if(video)highwater(source,"video.activity_dirty",scope)else 0L,
                    building==0&&r.getLong(3)>0L&&r.getString(4).orEmpty().isEmpty())
            }
        }?:return false
        val before=target.rawQuery("SELECT basis,generation,revision,core,agenda,video,complete FROM frontier WHERE scope=?",arrayOf(scope)).use{r->
            if(r.moveToFirst())Frontier(r.getString(0),r.getInt(1),r.getLong(2),r.getLong(3),r.getLong(4),r.getLong(5),r.getInt(6)!=0)else null}
        if(before==next)return true
        val baseline=before==null||before.basis!=next.basis||before.generation!=next.generation||
            next.revision<before.revision||next.core<before.core||next.agenda<before.agenda||next.video<before.video
        target.beginTransactionNonExclusive()
        try{
            val args=arrayOf(scope,next.generation.toString())
            target.compileStatement(UPSERT).use{upsert->
            if(baseline){
                target.delete("files","scope=?",arrayOf(scope))
                target.delete("counts","scope=?",arrayOf(scope))
                source.rawQuery(sql(core,agenda,video=video),args).use{rows->
                    while(rows.moveToNext()){
                        if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Activity projection interrupted")
                        updateFile(upsert,scope,rows.getString(0),rows.getString(1),rows.getInt(2),rows.getString(3),rows.getInt(4))
                    }
                }
            }else{
                checkNotNull(before)
                // Physical additions, changes and explicit removals share
                // the one retained index's delta. Receipt mutations produce
                // a key in the actual producer transaction; repeated stages
                // cannot create extra count rows.
                val pieces=ArrayList<String>()
                val bindings=ArrayList<String>()
                fun refreshIdentity(identity:String){
                    val byId=identity.startsWith("id:")
                    val value=identity.substringAfter(':')
                    source.rawQuery(sql(core,agenda,true,byId,video),args+value).use{row->
                        if(row.moveToFirst())updateFile(upsert,scope,identity,row.getString(1),row.getInt(2),row.getString(3),row.getInt(4))
                        else target.delete("files","scope=? AND identity=?",arrayOf(scope,identity))
                    }
                }
                if(before.revision!=next.revision){
                    // An in-place replacement may never appear in the
                    // removal journal. Reconcile the previous representative
                    // identity of every changed path, as well as its new key.
                    source.rawQuery("SELECT path FROM objects WHERE scope=? AND generation=? AND folder=0 AND intake_revision>? AND intake_revision<=?",
                        args+arrayOf(before.revision.toString(),next.revision.toString())).use{paths->
                        while(paths.moveToNext()){
                            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Activity projection interrupted")
                            val path=paths.getString(0)
                            val prior=target.rawQuery("SELECT identity FROM files WHERE scope=? AND path=?",arrayOf(scope,path))
                                .use{r->if(r.moveToFirst())r.getString(0)else null}
                            if(prior!=null)refreshIdentity(prior)
                        }
                    }
                    pieces+="SELECT CASE WHEN fs_id>0 THEN 'id:'||fs_id ELSE 'path:'||path END AS identity FROM objects WHERE scope=? AND generation=? AND folder=0 AND intake_revision>? AND intake_revision<=?"
                    bindings+=args;bindings+=before.revision.toString();bindings+=next.revision.toString()
                    pieces+="SELECT CASE WHEN fs_id>0 THEN 'id:'||fs_id ELSE 'path:'||path END AS identity FROM removed_objects WHERE scope=? AND generation=? AND kind<>'folder' AND removal_revision>? AND removal_revision<=?"
                    bindings+=args;bindings+=before.revision.toString();bindings+=next.revision.toString()
                }
                fun include(table:String,previous:Long,now:Long){
                    if(previous==now)return
                    pieces+="SELECT 'id:'||remote_id AS identity FROM $table WHERE account=? AND seq>? AND seq<=?"
                    bindings+=scope;bindings+=previous.toString();bindings+=now.toString()
                }
                if(core)include("core.nexus_activity_dirty",before.core,next.core)
                if(agenda)include("agenda.activity_dirty",before.agenda,next.agenda)
                if(video)include("video.activity_dirty",before.video,next.video)
                if(pieces.isNotEmpty()){
                    source.rawQuery(pieces.joinToString(" UNION "),bindings.toTypedArray()).use{keys->
                        while(keys.moveToNext()){
                            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Activity projection interrupted")
                            refreshIdentity(keys.getString(0))
                        }
                    }
                }
            }
            }
            target.execSQL("INSERT OR REPLACE INTO frontier VALUES(?,?,?,?,?,?,?,?)",arrayOf<Any>(scope,next.basis,next.generation,
                next.revision,next.core,next.agenda,next.video,if(next.complete)1 else 0))
            target.setTransactionSuccessful()
        }finally{target.endTransaction()}
        return true
    }
    private fun cachedCounts(db:SQLiteDatabase,scopes:Set<String>):Snapshot?{
        if(scopes.isEmpty())return null
        val args=scopes.toTypedArray();val ph=args.joinToString(","){"?"}
        val present=db.rawQuery("SELECT scope FROM frontier WHERE scope IN ($ph)",args).use{r->
            buildSet{while(r.moveToNext())add(r.getString(0))}}
        if(present.isEmpty())return null
        val counts=db.rawQuery("SELECT kind,SUM(examined),SUM(population),SUM(settled) FROM counts WHERE scope IN ($ph) AND population>0 GROUP BY kind",args).use{r->
            buildMap{while(r.moveToNext())put(r.getString(0),Count(r.getLong(1),r.getLong(2),r.getLong(3)))}}
        val complete=present==scopes&&db.rawQuery("SELECT 1 FROM frontier WHERE scope IN ($ph) AND complete=0 LIMIT 1",args).use{!it.moveToFirst()}
        return Snapshot(counts,complete,scopes)
    }
    fun retained(context:Context):Snapshot?{
        val c=context.applicationContext
        val scopes=FgTeraboxClient.accounts(c).map{it.scope}.filter{FgTeraboxClient.retainedScopeActive(c,it)}.toSet()
        val path=c.getDatabasePath("nexus_automation_progress.sqlite")
        return if(path.isFile)SQLiteDatabase.openDatabase(path.absolutePath,null,SQLiteDatabase.OPEN_READONLY).use{cachedCounts(it,scopes)}
            else null
    }
    @Synchronized fun read(context:Context):Snapshot?{
        val c=context.applicationContext
        val scopes=FgTeraboxClient.accounts(c).map{it.scope}.filter{FgTeraboxClient.retainedScopeActive(c,it)}.toSet()
        if(scopes.isEmpty())return null
        val file=c.getDatabasePath("rounder-terabox-search-v1.db")
        if(!file.isFile)return null
        // The helper performs only the existing forward additive migration,
        // never runs a processing pass or reindexes the catalogue.
        if(c.getDatabasePath("nexus_library_organization_agenda.sqlite").isFile)
            NexusLibraryOrganizationAgenda.prepareActivityProjection(c)
        if(c.getDatabasePath("nexus_e08_video_frame_automation.sqlite").isFile)NexusVideoFrameAutomation.prepareActivityProjection(c)
        return SQLiteDatabase.openDatabase(file.absolutePath,null,SQLiteDatabase.OPEN_READONLY).use{source->
            val core=attach(source,c,"ailm_android.sqlite","core","nexus_activity_dirty")
            val agenda=attach(source,c,"nexus_library_organization_agenda.sqlite","agenda","activity_dirty")
            val video=attach(source,c,"nexus_e08_video_frame_automation.sqlite","video","activity_dirty")
            val epoch=source.rawQuery("SELECT id FROM catalogue_identity",null).use{r->if(r.moveToFirst())r.getString(0)else ""}
            if(epoch.isBlank())return@use null
            Projection(c).use{projection->
                val target=projection.writableDatabase
                val present=scopes.filter{scope->refresh(source,target,scope,core,agenda,video,epoch)}.toSet()
                if(present.isEmpty()||present.any{!FgTeraboxClient.retainedScopeActive(c,it)})return@use null
                cachedCounts(target,present)?.let{it.copy(complete=present==scopes&&it.complete,scopes=scopes)}
            }
        }
    }
}
