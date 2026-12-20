package com.asterion.videoflow

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Read model of WorkManager, not a second transfer queue. An offered UUID
 * never displaces the prior attempt until WorkManager confirms the binding.
 * No raw request, file data, authorization or ciphertext goes into this DB.
 * The only replay input stays in DirectTransferControl's sealed receipt.
 */
internal class DirectTransferIndex(context:Context):SQLiteOpenHelper(context.applicationContext,
    "nexus-direct-history.sqlite",null,6){
    private val app=context.applicationContext
    private val worker=NexusDirectAcquisitionWorker
    init{setWriteAheadLoggingEnabled(true)}
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE attempts(
            seq INTEGER PRIMARY KEY AUTOINCREMENT, job TEXT NOT NULL UNIQUE,
            root TEXT NOT NULL, stamp INTEGER NOT NULL, offered INTEGER NOT NULL,
            name TEXT NOT NULL, listed INTEGER NOT NULL DEFAULT 0,
            rev INTEGER NOT NULL DEFAULT 0, checked INTEGER NOT NULL DEFAULT 0,
            phase TEXT NOT NULL DEFAULT 'HELD', finished INTEGER NOT NULL DEFAULT 0,
            problem TEXT, blocked INTEGER NOT NULL DEFAULT 0, retry INTEGER NOT NULL DEFAULT 0,
            uri TEXT, mime TEXT, bytes INTEGER NOT NULL DEFAULT -1, receiving INTEGER NOT NULL DEFAULT 0,
            expected INTEGER NOT NULL DEFAULT -1, percent INTEGER NOT NULL DEFAULT -1,
            publication INTEGER, selection_unit TEXT,
            seen_bytes INTEGER NOT NULL DEFAULT -1, seen_total INTEGER NOT NULL DEFAULT -1, seen_unit TEXT,
            shared_owner INTEGER NOT NULL DEFAULT 0,
            UNIQUE(root,listed))""")
        db.execSQL("CREATE INDEX direct_phase ON attempts(listed,phase,stamp DESC,root DESC)")
        db.execSQL("CREATE INDEX direct_order ON attempts(listed,stamp DESC,root DESC)")
        db.execSQL("CREATE INDEX direct_dirty ON attempts(seq) WHERE finished=0")
        db.execSQL("CREATE TABLE imported(version INTEGER PRIMARY KEY)")
        createMembers(db)
        createFrozenSelections(db)
    }

    // Frozen order is owned by the logical selection, not an individual
    // WorkRequest. Never persist URLs, source names, grants or retry data.
    private fun createMembers(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE selected_members(
            root TEXT NOT NULL, ordinal INTEGER NOT NULL, expected INTEGER NOT NULL,
            witness TEXT NOT NULL, origin TEXT NOT NULL, uri TEXT, bytes INTEGER,
            PRIMARY KEY(root,ordinal), UNIQUE(root,origin),
            CHECK(ordinal BETWEEN 1 AND expected AND expected BETWEEN 2 AND 160),
            CHECK((uri IS NULL AND bytes IS NULL) OR (uri IS NOT NULL AND bytes IS NOT NULL AND bytes>0)))""")
        db.execSQL("""CREATE TRIGGER forget_selected_members AFTER DELETE ON attempts
            WHEN NOT EXISTS (SELECT 1 FROM attempts WHERE root=OLD.root)
            BEGIN DELETE FROM selected_members WHERE root=OLD.root; END""")
    }
    // A one-output selection (including a derived comic ZIP) needs the
    // same durable proof that its encrypted plan may not be rediscovered.
    // These are view-independent, opaque witnesses, not original URLs.
    private fun createFrozenSelections(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE selected_frozen(
            root TEXT PRIMARY KEY NOT NULL,witness TEXT NOT NULL)""")
        db.execSQL("""CREATE TRIGGER forget_selected_frozen AFTER DELETE ON attempts
            WHEN NOT EXISTS (SELECT 1 FROM attempts WHERE root=OLD.root)
            BEGIN DELETE FROM selected_frozen WHERE root=OLD.root; END""")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        if(oldVersion<2){
            // Unknown pre-upgrade destinations are never reconstructed
            // from today's account or inferred from a saved item.
            db.execSQL("ALTER TABLE attempts ADD COLUMN publication INTEGER")
            db.execSQL("ALTER TABLE attempts ADD COLUMN selection_unit TEXT")
        }
        if(oldVersion<3){
            db.execSQL("ALTER TABLE attempts ADD COLUMN seen_bytes INTEGER NOT NULL DEFAULT -1")
            db.execSQL("ALTER TABLE attempts ADD COLUMN seen_total INTEGER NOT NULL DEFAULT -1")
            db.execSQL("ALTER TABLE attempts ADD COLUMN seen_unit TEXT")
        }
        if(oldVersion<4)createMembers(db)
        if(oldVersion<5)createFrozenSelections(db)
        if(oldVersion<6)db.execSQL("ALTER TABLE attempts ADD COLUMN shared_owner INTEGER NOT NULL DEFAULT 0")
    }

    /** A last observation, never a resumable extent, live rate or receipt.
     * WorkManager clears progress on interruption even if no UI was open. */
    internal data class Seen(val bytes:Long,val total:Long,val unit:String?)
    internal data class Record(
        val id:UUID,val root:UUID,val stamp:Long,val name:String,val phase:String,val finished:Boolean,
        val detail:String?,val blocked:Boolean,val retry:Boolean,val uri:String?,val mime:String?,
        val received:Long,val expected:Long,val percent:Int?,val receiving:Boolean,val canPause:Boolean,
        val publication:Boolean?=null,val unit:String?=null,val seen:Seen?=null
    )
    data class Edge(val stamp:Long,val root:String,val newer:Boolean)
    data class Selection(val count:Int,val saved:Int)
    data class Member(val ordinal:Int,val origin:String,val uri:String?,val bytes:Long)
    data class Page(val rows:List<Record>,val before:Edge?,val after:Edge?,
                    val selections:Map<UUID,Selection> = emptyMap())
    private data class Ticket(val seq:Long,val job:UUID,val root:UUID,val stamp:Long,
                              val offered:Long,val rev:Long,val listed:Boolean,val shared:Boolean)
    private val columns="""job,root,stamp,name,phase,finished,problem,blocked,retry,uri,mime,bytes,
        expected,percent,receiving,publication,selection_unit,seen_bytes,seen_total,seen_unit"""
    private fun row(c:Cursor)=Record(UUID.fromString(c.getString(0)),UUID.fromString(c.getString(1)),
        c.getLong(2),c.getString(3),c.getString(4),c.getInt(5)!=0,c.getString(6),c.getInt(7)!=0,
        c.getInt(8)!=0,c.getString(9),c.getString(10),c.getLong(11),c.getLong(12),
        c.getInt(13).takeIf{it in 0..100},c.getInt(14)!=0,
        c.getInt(5)==0&&DirectTransferControl.supportsPause(app,UUID.fromString(c.getString(0))),
        if(c.isNull(15))null else c.getInt(15)==1,c.getString(16),
        if(c.getString(4) in listOf("HELD","PAUSED","FAILED","QUEUED")&&(c.getLong(17)>0L||!c.isNull(19)))
            Seen(c.getLong(17),c.getLong(18),c.getString(19)) else null)
    private inline fun <R> write(block:(SQLiteDatabase)->R):R{
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{return block(db).also{db.setTransactionSuccessful()}}finally{db.endTransaction()}
    }

    private fun fields(job:UUID,root:UUID,stamp:Long,name:String)=ContentValues().apply{
        put("job",job.toString());put("root",root.toString());put("stamp",stamp)
        put("name",name.take(150));put("offered",System.currentTimeMillis())
    }
    /** Reserve before the scheduler IPC. The unique pending slot also
     * protects concurrent Retry taps from different Android processes. */
    fun offer(job:UUID,root:UUID,stamp:Long,name:String,previous:UUID?,publication:Boolean?=null,
              sharedOwner:Boolean=false){
        write{db->
            check(!DirectTransferControl.hidden(app,root))
            val prior=db.rawQuery("SELECT job FROM attempts WHERE root=? AND listed=1",
                arrayOf(root.toString())).use{if(it.moveToFirst())it.getString(0)else null}
            check(prior==previous?.toString()){"Direct selection changed"}
            db.insertOrThrow("attempts",null,fields(job,root,stamp,name).apply{
                publication?.let{put("publication",it)}
                if(sharedOwner)put("shared_owner",1)
            })
        }
    }
    /** Android DownloadManager has released its private temporary ID.
     * Project the acknowledged Library copy, not that disappearing OS row,
     * alongside other direct selections. Never manufacture a WorkInfo. */
    fun libraryHandoff(root:UUID,item:com.asterion.nexus.NexusRegistry.Item){
        if(DirectTransferControl.hidden(app,root))return
        val uri=com.asterion.nexus.NexusLibraryProvider.uriForItem(app,item).toString()
        val values=fields(root,root,System.currentTimeMillis(),item.displayName).apply{
            put("listed",1);put("phase","DONE");put("finished",1)
            put("checked",System.currentTimeMillis());put("uri",uri);put("mime",item.mime)
            put("bytes",item.length);put("expected",item.length);put("percent",100)
            put("publication",true)
            put("problem","Original verified in Library · TeraBox publication is tracked separately")
        }
        writableDatabase.insertWithOnConflict("attempts",null,values,SQLiteDatabase.CONFLICT_IGNORE)
        val retained=exact(root)
        check(DirectTransferControl.hidden(app,root)||retained!=null&&retained.phase=="DONE"&&
            retained.root==root&&retained.uri==uri&&retained.received==item.length)
    }
    fun abandon(job:UUID){
        writableDatabase.delete("attempts","job=? AND listed=0",arrayOf(job.toString()))
    }
    fun changed(job:UUID){
        writableDatabase.execSQL("UPDATE attempts SET checked=0,rev=rev+1 WHERE job=? AND finished=0",
            arrayOf(job.toString()))
    }
    /** No state transition, successor update or row creation. A late stop
     * may land after Android has recorded a hold on this same attempt. */
    fun lastObservation(job:UUID,root:UUID,seen:Seen){
        if(DirectTransferControl.hidden(app,root))return
        writableDatabase.update("attempts",ContentValues().apply{
            put("seen_bytes",seen.bytes.takeIf{it>=0L}?:-1L)
            put("seen_total",seen.total.takeIf{it>0L&&seen.bytes in 0L..it}?:-1L)
            put("seen_unit",seen.unit?.take(48))
        },"""job=? AND root=? AND phase<>'DONE' AND NOT EXISTS
            (SELECT 1 FROM attempts WHERE root=? AND listed=0 AND job<>?)""",
            arrayOf(job.toString(),root.toString(),root.toString(),job.toString()))
    }
    fun forget(root:UUID){
        writableDatabase.delete("attempts","root=?",arrayOf(root.toString()))
    }
    fun pending(root:UUID)=DatabaseUtils.longForQuery(readableDatabase,
        "SELECT COUNT(*) FROM attempts WHERE root=? AND listed=0",arrayOf(root.toString()))!=0L

    internal fun hasMembers(root:UUID)=DatabaseUtils.longForQuery(readableDatabase,
        "SELECT EXISTS(SELECT 1 FROM selected_members WHERE root=?)",arrayOf(root.toString()))!=0L

    private fun requireWriter(db:SQLiteDatabase,job:UUID,root:UUID){
        check(!DirectTransferControl.hidden(app,root)&&!DirectTransferControl.stopped(app,job))
        check(DatabaseUtils.longForQuery(db,"""SELECT COUNT(*) FROM attempts
            WHERE job=? AND root=? AND finished=0 AND NOT EXISTS
            (SELECT 1 FROM attempts WHERE root=? AND listed=0 AND job<>?)""",
            arrayOf(job.toString(),root.toString(),root.toString(),job.toString()))==1L)
    }

    internal fun hasFrozenSelection(root:UUID):Boolean=DatabaseUtils.longForQuery(readableDatabase,
        "SELECT EXISTS(SELECT 1 FROM selected_frozen WHERE root=? UNION ALL SELECT 1 FROM selected_members WHERE root=?)",
        arrayOf(root.toString(),root.toString()))!=0L

    internal fun pinFrozenSelection(job:UUID,root:UUID,witness:String){
        require(witness.matches(DIGEST))
        write<Unit>{db->
            requireWriter(db,job,root)
            val key=root.toString()
            // Older multi-output jobs already have an authoritative plan.
            // Compare before adding the new witness, never displace it.
            val conflict=db.rawQuery("SELECT 1 FROM selected_members WHERE root=? AND witness<>? LIMIT 1",
                arrayOf(key,witness)).use{it.moveToFirst()}
            val retained=db.rawQuery("SELECT witness FROM selected_frozen WHERE root=?",arrayOf(key)).use{
                if(it.moveToFirst())it.getString(0)else null
            }
            if(conflict||retained!=null&&retained!=witness)
                throw com.azrael.galleryflow.SelectedPageTransfer.SelectionChanged()
            if(retained==null)db.insertOrThrow("selected_frozen",null,ContentValues().apply{
                put("root",key);put("witness",witness)
            })
        }
    }

    /** A rediscovered page cannot displace a partial selection. On retry
     * compare every slot, including original entries that never completed. */
    internal fun pinMembers(job:UUID,root:UUID,witness:String,origins:List<String>){
        require(origins.size in 2..160&&origins.distinct().size==origins.size&&witness.matches(DIGEST)&&
            origins.all{it.matches(DIGEST)})
        write<Unit>{db->
            requireWriter(db,job,root)
            val key=root.toString()
            val count=db.rawQuery("""SELECT ordinal,expected,witness,origin FROM selected_members
                WHERE root=? ORDER BY ordinal""",arrayOf(key)).use{c->
                var index=0
                while(c.moveToNext()){
                    if(c.getInt(0)!=index+1||c.getInt(1)!=origins.size||c.getString(2)!=witness||
                        c.getString(3)!=origins.getOrNull(index))throw com.azrael.galleryflow.SelectedPageTransfer.SelectionChanged()
                    index++
                }
                index
            }
            if(count!=0&&count!=origins.size)throw com.azrael.galleryflow.SelectedPageTransfer.SelectionChanged()
            if(count==0)origins.forEachIndexed{index,origin->
                db.insertOrThrow("selected_members",null,ContentValues().apply{
                    put("root",key);put("ordinal",index+1);put("expected",origins.size)
                    put("witness",witness);put("origin",origin)
                })
            }
        }
    }

    /** Only the verified Gallery receipt may fill its own planned slot.
     * Replaying the same slot is harmless; a replacement is not a retry. */
    internal fun retainMember(job:UUID,root:UUID,witness:String,ordinal:Int,source:String,
                              result:com.azrael.galleryflow.DownloadResult){
        require(result.bytes>0)
        val origin=com.asterion.nexus.NexusOriginalStore.sourceKey(source)
        val item=com.asterion.nexus.NexusDirectOriginal.selected(app,origin,result.contentUri,result.bytes)
        check(item.sha256==result.sha256&&item.displayName==result.filename&&item.mime==result.mimeType)
        write<Unit>{db->
            requireWriter(db,job,root)
            val changed=db.update("selected_members",ContentValues().apply{
                put("uri",result.contentUri);put("bytes",result.bytes)
            },"""root=? AND ordinal=? AND witness=? AND origin=?
                AND (uri IS NULL OR (uri=? AND bytes=?))""",
                arrayOf(root.toString(),ordinal.toString(),witness,origin,result.contentUri,result.bytes.toString()))
            if(changed!=1)throw com.azrael.galleryflow.SelectedPageTransfer.SelectionChanged()
        }
    }

    internal fun selections(records:List<Record>):Map<UUID,Selection>{
        if(records.isEmpty())return emptyMap()
        // Board: <=601 records; paged history: <=40. Keep the query
        // below Android's bind parameter budget even if sampling grows.
        if(records.size>700)return records.chunked(700).flatMap{selections(it).toList()}.toMap()
        val args=records.map{it.root.toString()}.toTypedArray()
        val keys=args.joinToString(","){"?"}
        return readableDatabase.rawQuery("""SELECT root,MAX(expected),COUNT(uri) FROM selected_members
            WHERE root IN ($keys) GROUP BY root""",args).use{c->
            buildMap{while(c.moveToNext())put(UUID.fromString(c.getString(0)),Selection(c.getInt(1),c.getInt(2)))}
        }
    }

    internal fun members(record:Record):List<Member>{
        val key=record.root.toString()
        check(!DirectTransferControl.hidden(app,record.root))
        return readableDatabase.rawQuery("""SELECT ordinal,expected,origin,uri,bytes,witness FROM selected_members
            WHERE root=? AND EXISTS (SELECT 1 FROM attempts WHERE root=? AND job=? AND listed=1)
            AND NOT EXISTS (SELECT 1 FROM attempts WHERE root=? AND listed=0)
            ORDER BY ordinal""",arrayOf(key,key,record.id.toString(),key)).use{c->
            check(c.moveToFirst())
            val count=c.getInt(1)
            val witness=c.getString(5)
            check(count in 2..160&&c.count==count&&witness.matches(DIGEST))
            buildList<Member>{
                do{
                    check(c.getInt(0)==size+1&&c.getInt(1)==count&&c.getString(5)==witness)
                    add(Member(c.getInt(0),c.getString(2),c.getString(3),c.getLong(4)))
                }while(c.moveToNext())
                if(record.phase=="DONE")check(first().uri==record.uri&&all{it.uri!=null}&&
                    fold(0L){total,member->Math.addExact(total,member.bytes)}==record.received)
            }
        }
    }

    /** Bounded candidate reads only. The caller must consult WorkManager
     * and current grants; this projection is not a scheduling authority. */
    internal fun wakeCandidates(allowed:()->Boolean,visit:(Record)->Unit){
        val tail=DatabaseUtils.longForQuery(readableDatabase,"SELECT COALESCE(MAX(seq),0) FROM attempts",null)
        var after=0L
        while(after<tail&&allowed()){
            val page=readableDatabase.rawQuery("""SELECT $columns,seq FROM attempts a
                WHERE listed=1 AND finished=0 AND phase IN ('ACTIVE','QUEUED') AND seq>? AND seq<=?
                AND NOT EXISTS (SELECT 1 FROM attempts b WHERE b.root=a.root AND b.listed=0)
                ORDER BY seq LIMIT 32""",arrayOf(after.toString(),tail.toString())).use{c->
                buildList{while(c.moveToNext()){
                    after=c.getLong(c.columnCount-1)
                    add(row(c))
                }}
            }
            if(page.isEmpty())return
            for(item in page){
                if(!allowed())return
                if(item.canPause&&!DirectTransferControl.hidden(app,item.root)&&
                    !DirectTransferControl.stopped(app,item.id)&&!DirectTransferControl.waitingForSource(app,item.id))
                    visit(item)
            }
        }
    }
    fun exact(job:UUID):Record?=readableDatabase.rawQuery(
        "SELECT $columns FROM attempts WHERE job=? AND listed=1",arrayOf(job.toString())).use{
        if(it.moveToFirst())row(it).takeUnless{r->DirectTransferControl.hidden(app,r.root)}else null
    }
    internal fun currentShared(root:UUID):Record?{
        if(DirectTransferControl.hidden(app,root)||pending(root))return null
        return readableDatabase.rawQuery("SELECT $columns FROM attempts WHERE root=? AND listed=1 AND shared_owner=1",
            arrayOf(root.toString())).use{if(it.moveToFirst())row(it)else null}
    }
    internal fun sharedRoot(root:UUID):Boolean=DatabaseUtils.longForQuery(readableDatabase,
        "SELECT EXISTS(SELECT 1 FROM attempts WHERE root=? AND shared_owner=1)",arrayOf(root.toString()))!=0L

    internal fun pendingSharedFirst(root:UUID,stamp:Long):Boolean{
        val uuid=root.toString()
        return DatabaseUtils.longForQuery(readableDatabase,
            """SELECT COUNT(*) FROM attempts WHERE job=? AND root=? AND stamp=? AND shared_owner=1
               AND listed=0 AND finished=0 AND NOT EXISTS (SELECT 1 FROM attempts WHERE root=? AND listed=1)""",
            arrayOf(uuid,uuid,stamp.toString(),uuid))==1L
    }
    private fun ticket(c:Cursor)=Ticket(c.getLong(0),UUID.fromString(c.getString(1)),UUID.fromString(c.getString(2)),
        c.getLong(3),c.getLong(4),c.getLong(5),c.getInt(6)!=0,c.getInt(7)!=0)
    private val identity="seq,job,root,stamp,offered,rev,listed,shared_owner"

    private fun observe(info:WorkInfo):ContentValues{
        val phase=worker.phase(app,info)
        val out=info.outputData
        val progress=info.progress
        val receipt=out.getString("retrySealedAddress")
        val offered=info.state==WorkInfo.State.FAILED&&phase!="PAUSED"&&!receipt.isNullOrBlank()
        val retry=offered&&(worker.LEGACY_TAG in info.tags||runCatching{
            val retained=DirectTransferControl.read(app,info.id,worker.logicalId(info))
            worker.retryable(info.state,receipt,retained)
        }.getOrDefault(false))
        val active=phase=="ACTIVE"
        val bytes=if(active)progress.getLong("receivedBytes",-1L) else out.getLong("bytes",-1L)
        return ContentValues().apply{
            put("listed",1);put("phase",phase);put("finished",info.state.isFinished)
            put("checked",System.currentTimeMillis())
            put("problem",(if(phase=="DONE")out.getString("publication") else out.getString("problem"))?.take(300))
            if(offered&&!retry)put("problem","Retry permission unavailable. Choose the exact original again.")
            put("blocked",out.getBoolean("routeBlocked",false));put("retry",retry)
            put("uri",out.getString("uri"));put("mime",out.getString("mime"))
            put("bytes",bytes);put("expected",if(active)progress.getLong("expectedBytes",-1L)else bytes)
            put("percent",if(phase=="DONE")100 else progress.getInt("percent",-1))
            put("receiving",active&&progress.getBoolean("receiving",false))
            put("selection_unit",progress.getString("selectionUnit")?.takeIf{active}?.take(48))
        }
    }

    /** WorkInfo is read outside any SQLite transaction. A worker state
     * edge during that read invalidates the observation, never a newer job. */
    private fun reconcile(t:Ticket,info:WorkInfo?){
        val root=t.root.toString()
        val id=t.job.toString()
        if(DirectTransferControl.hidden(app,t.root)){forget(t.root);return}
        if(info!=null){
            check(info.id==t.job&&worker.belongs(info)&&worker.logicalId(info)==t.root&&
                worker.order(info)==t.stamp){"Direct scheduler identity changed"}
            if(t.shared){
                val registry=com.asterion.nexus.NexusRegistry(app)
                val owned=checkNotNull(registry.sharedPublicVideo(root))
                check(worker.matchesSharedInfo(info,owned,t.stamp)){"Shared direct input changed"}
                registry.advanceSharedPublicVideo(owned.key(),root,1)
            }
        }
        // Only the stable first UUID has an exact shared IPC replay.
        // Named Retry/Resume successors keep the existing aged-empty
        // recovery; a failed WorkInfo query never reaches this method.
        if(info==null&&!t.listed&&(t.shared&&t.job==t.root||
                System.currentTimeMillis()-t.offered<2*60*60*1000L))return
        val state=info?.let(::observe)
        val retired=write{db->
            val changed=DatabaseUtils.longForQuery(db,
                "SELECT COUNT(*) FROM attempts WHERE seq=? AND job=? AND rev=? AND listed=? AND finished=0",
                arrayOf(t.seq.toString(),id,t.rev.toString(),if(t.listed)"1" else "0"))!=1L
            if(changed)return@write null
            val prior=if(!t.listed)db.rawQuery("SELECT job FROM attempts WHERE root=? AND listed=1",
                arrayOf(root)).use{if(it.moveToFirst())UUID.fromString(it.getString(0))else null}else null
            if(state==null&&prior!=null){
                // An unconfirmed retried attempt did not acquire a worker.
                // Never displace the last known receipt or its replay choice.
                db.delete("attempts","job=? AND listed=0",arrayOf(id))
                return@write t.job
            }
            if(prior!=null)db.delete("attempts","job=? AND listed=1",arrayOf(prior.toString()))
            val values=state?:ContentValues().apply{
                put("listed",1);put("phase","HELD");put("finished",1)
                put("problem","Scheduler receipt unavailable. Check Library before choosing this original again.")
                put("receiving",0);put("retry",0);put("blocked",0)
            }
            values.put("rev",t.rev+1)
            check(db.update("attempts",values,"job=?",arrayOf(id))==1)
            prior
        }
        if(retired!=null)DirectTransferControl.release(app,retired)
        if(state!=null&&info?.state?.isFinished==true&&state.getAsString("phase")!="PAUSED"&&
            info.outputData.getString("retrySealedAddress").isNullOrBlank()&&exact(t.job)?.finished==true){
            DirectTransferControl.release(app,t.job)
            if(info.state==WorkInfo.State.SUCCEEDED)
                runCatching{com.azrael.galleryflow.SelectedPageTransfer.releaseSelection(app,t.root)}
        }
    }

    fun confirm(job:UUID,info:WorkInfo){
        val t=readableDatabase.rawQuery("SELECT $identity FROM attempts WHERE job=? AND finished=0",
            arrayOf(job.toString())).use{if(it.moveToFirst())ticket(it)else return}
        reconcile(t,info)
        // The scheduler read may have preceded a worker lifecycle edge.
        // Reobserve unfinished work on the next snapshot, regardless of age.
        if(!info.state.isFinished)changed(job)
    }

    /** The old installation has no UUID index. Only the pre-upgrade tag
     * uses this one-time import. New requests never join that result set. */
    private fun importLegacy(work:WorkManager){
        if(DatabaseUtils.longForQuery(readableDatabase,"SELECT COUNT(*) FROM imported",null)>0L)return
        val previous=work.getWorkInfosByTag(worker.LEGACY_TAG).get(15,TimeUnit.SECONDS)
            .sortedByDescending(worker::order).distinctBy(worker::logicalId)
        for(info in previous){
            val root=worker.logicalId(info)
            if(DirectTransferControl.hidden(app,root))continue
            val values=fields(info.id,root,worker.order(info),worker.title(info)).apply{putAll(observe(info))}
            if(values.getAsBoolean("retry")){
                val sealed=checkNotNull(info.outputData.getString("retrySealedAddress"))
                try{DirectTransferControl.keepRetry(app,info.id,root,sealed)}
                catch(_:Exception){
                    values.put("retry",false)
                    values.put("problem","Retry permission unavailable. Choose the exact original again.")
                }
            }
            writableDatabase.insertWithOnConflict("attempts",null,values,SQLiteDatabase.CONFLICT_IGNORE)
        }
        writableDatabase.execSQL("INSERT OR IGNORE INTO imported VALUES(1)")
    }
    private fun refresh(){
        val work=WorkManager.getInstance(app)
        importLegacy(work)
        // Capture the tail once; a busy creator cannot starve the reader.
        val last=DatabaseUtils.longForQuery(readableDatabase,"SELECT COALESCE(MAX(seq),0) FROM attempts",null)
        val now=System.currentTimeMillis()
        var after=0L
        while(after<last){
            val batch=readableDatabase.rawQuery("""SELECT $identity FROM attempts WHERE finished=0 AND seq>? AND seq<=?
                AND (checked=0 OR listed=0 OR phase='ACTIVE' OR checked>? OR checked<?)
                ORDER BY seq LIMIT 64""",
                arrayOf(after.toString(),last.toString(),now.toString(),(now-60_000L).toString())).use{c->
                buildList{while(c.moveToNext())add(ticket(c))}
            }
            if(batch.isEmpty())break
            val query=WorkQuery.Builder.fromIds(batch.map{it.job}).build()
            val infos=work.getWorkInfos(query).get(10,TimeUnit.SECONDS).associateBy{it.id}
            for(t in batch)reconcile(t,infos[t.job])
            after=batch.last().seq
        }
    }
    fun totals():Map<String,Int>{
        refresh()
        return readableDatabase.rawQuery("SELECT phase,COUNT(*) FROM attempts WHERE listed=1 GROUP BY phase",null)
            .use{c->buildMap{while(c.moveToNext())put(c.getString(0),c.getInt(1))}}
    }
    fun sample(pinned:String?):List<Record>{
        refresh()
        val selected=pinned?.let{runCatching{UUID.fromString(it)}.getOrNull()}?.let(::exact)
        return buildList{
            selected?.let{add(it)}
            for(phase in PHASES){
                readableDatabase.rawQuery("""SELECT $columns FROM attempts WHERE listed=1 AND phase=?
                    ORDER BY stamp DESC,root DESC LIMIT 100""",arrayOf(phase)).use{c->
                    while(c.moveToNext())row(c).takeUnless{it.id==selected?.id}?.let{add(it)}
                }
            }
        }
    }
    fun page(phase:String?,edge:Edge?):Page{
        require(phase==null||phase in PHASES)
        refresh()
        return retainedPage(phase,edge)
    }

    internal fun retainedPage(phase:String?,edge:Edge?):Page{
        require(phase==null||phase in PHASES)
        val args=mutableListOf<String>()
        val where=buildString{
            append("listed=1")
            if(phase!=null){append(" AND phase=?");args.add(phase)}
            if(edge!=null){
                val op=if(edge.newer)">" else "<"
                append(" AND (stamp$op? OR (stamp=? AND root$op?))")
                args+=listOf(edge.stamp.toString(),edge.stamp.toString(),edge.root)
            }
        }
        val order=if(edge?.newer==true)"ASC" else "DESC"
        val rows=readableDatabase.rawQuery("SELECT $columns FROM attempts WHERE $where ORDER BY stamp $order,root $order LIMIT 41",
            args.toTypedArray()).use{c->buildList{while(c.moveToNext())add(row(c))}}
        val newer=edge?.newer==true
        val displayed=rows.take(40).let{if(newer)it.reversed()else it}
        val more=rows.size>40
        return Page(displayed,
            displayed.firstOrNull()?.takeIf{if(newer)more else edge!=null}?.let{Edge(it.stamp,it.root.toString(),true)},
            displayed.lastOrNull()?.takeIf{if(newer)true else more}?.let{Edge(it.stamp,it.root.toString(),false)},
            selections(displayed))
    }
    companion object{
        private val DIGEST=Regex("[0-9a-f]{64}")
        val PHASES=listOf("ACTIVE","FAILED","HELD","QUEUED","PAUSED","DONE")
    }
}
