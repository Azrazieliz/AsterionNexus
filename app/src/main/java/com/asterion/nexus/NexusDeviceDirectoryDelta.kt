package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.InterruptedIOException
import java.util.UUID

/** Durable shallow-directory observations for providers without a reliable
 * global change token. Each activation reads bounded metadata pages, never
 * original bytes. Changed directories retain their unchanged descendants. */
internal object NexusDeviceDirectoryDelta {
    private val P=NexusCorpusProtocol
    private const val PAGE=100
    internal data class Probe(val collection:String,val baseline:String,val after:String,val target:String,
        val page:Int,val boundary:String,val key:String,val state:String,val cycle:Long)
    internal data class Ready(val baseline:String,val target:String,val key:String)
    fun install(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE device_probe(collection TEXT PRIMARY KEY,baseline TEXT NOT NULL REFERENCES inventory(id),after_path TEXT NOT NULL DEFAULT '',target TEXT NOT NULL DEFAULT '',page INTEGER NOT NULL DEFAULT 1,boundary TEXT NOT NULL DEFAULT '',probe_key TEXT NOT NULL DEFAULT '',state TEXT NOT NULL DEFAULT 'IDLE',cycle INTEGER NOT NULL DEFAULT 0,checked_folders INTEGER NOT NULL DEFAULT 0,last_issue TEXT NOT NULL DEFAULT '',updated INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE device_probe_rows(collection TEXT NOT NULL REFERENCES device_probe(collection) ON DELETE CASCADE,child TEXT NOT NULL,directory INTEGER NOT NULL CHECK(directory IN (0,1)),asset_id TEXT NOT NULL,bytes INTEGER NOT NULL,mime TEXT NOT NULL,revision TEXT NOT NULL,display_name TEXT NOT NULL,modified INTEGER NOT NULL,PRIMARY KEY(collection,child))")
        db.execSQL("CREATE TABLE device_direct_refresh(inventory_id TEXT PRIMARY KEY REFERENCES inventory(id) ON DELETE CASCADE,baseline TEXT NOT NULL,target TEXT NOT NULL,probe_key TEXT NOT NULL,observed_at INTEGER NOT NULL)")
    }
    private fun transaction(db:SQLiteDatabase,action:()->Unit){
        db.beginTransactionNonExclusive()
        try{action();db.setTransactionSuccessful()}finally{db.endTransaction()}
    }
    private fun read(db:SQLiteDatabase,collection:String):Probe?=
        db.rawQuery("SELECT collection,baseline,after_path,target,page,boundary,probe_key,state,cycle FROM device_probe WHERE collection=?",arrayOf(collection)).use{
            if(it.moveToFirst())Probe(it.getString(0),it.getString(1),it.getString(2),it.getString(3),it.getInt(4),it.getString(5),it.getString(6),it.getString(7),it.getLong(8))else null
        }
    private fun boundary(page:NexusCorpusDevice.Page)=P.digest(P.canonical(JSONArray()
        .put(page.more).put(JSONArray(page.entries.map{JSONArray().put(it.id).put(it.name).put(it.mime).put(it.bytes).put(it.modified)}))))
    private fun now()=System.currentTimeMillis()
    private fun finishDirectory(db:SQLiteDatabase,probe:Probe,issue:String=""){
        db.delete("device_probe_rows","collection=?",arrayOf(probe.collection))
        db.execSQL("UPDATE device_probe SET after_path=?,target='',page=1,boundary='',probe_key='',state='IDLE',checked_folders=checked_folders+1,last_issue=CASE WHEN ?='' THEN last_issue ELSE ? END,updated=? WHERE collection=?",
            arrayOf(probe.target,issue,issue,now(),probe.collection))
    }
    private fun reset(db:SQLiteDatabase,collection:String,baseline:String){
        val old=read(db,collection)
        if(old?.baseline==baseline)return
        val continuation=old!=null&&db.rawQuery("SELECT 1 FROM device_direct_refresh WHERE inventory_id=? AND baseline=? AND probe_key=?",arrayOf(baseline,old.baseline,old.key)).use{it.moveToFirst()}
        db.delete("device_probe","collection=?",arrayOf(collection))
        db.execSQL("INSERT INTO device_probe(collection,baseline,after_path,cycle,updated) VALUES(?,?,?,?,?)",
            arrayOf(collection,baseline,if(continuation)old!!.target else "",if(continuation)old!!.cycle else 0L,now()))
    }
    internal fun stage(db:SQLiteDatabase,collection:String,tree:String,entry:NexusCorpusDevice.Entry){
        P.require(db.rawQuery("SELECT 1 FROM device_probe_rows WHERE collection=? AND child=?",arrayOf(collection,entry.id)).use{!it.moveToFirst()},
            "STALE","Provider repeated or multiply linked a child during directory observation")
        db.execSQL("INSERT INTO device_probe_rows VALUES(?,?,?,?,?,?,?,?,?)",arrayOf(collection,entry.id,if(entry.directory)1 else 0,
            NexusCorpusDevice.assetId(tree,entry.id),entry.bytes,entry.mime,NexusCorpusDevice.revision(tree,entry),entry.name,entry.modified))
    }
    internal fun changed(db:SQLiteDatabase,collection:String,baseline:String,target:String):Boolean{
        val changed=db.rawQuery("""SELECT 1 FROM device_probe_rows n
            LEFT JOIN device_members m ON m.inventory_id=? AND m.child=n.child AND m.parent=?
            LEFT JOIN inventory_entries o ON o.inventory_id=m.inventory_id AND o.path=m.child
            WHERE n.collection=? AND (m.child IS NULL OR m.directory<>n.directory OR
            (n.directory=0 AND (o.path IS NULL OR o.asset_id<>n.asset_id OR o.bytes<>n.bytes OR o.mime<>n.mime OR
                o.revision<>n.revision OR o.display_name<>n.display_name OR o.modified<>n.modified))) LIMIT 1""",
            arrayOf(baseline,target,collection)).use{it.moveToFirst()}
        return changed||db.rawQuery("""SELECT 1 FROM device_members m WHERE m.inventory_id=? AND m.parent=?
            AND NOT EXISTS(SELECT 1 FROM device_probe_rows n WHERE n.collection=? AND n.child=m.child) LIMIT 1""",
            arrayOf(baseline,target,collection)).use{it.moveToFirst()}
    }
    private fun relocationConflict(db:SQLiteDatabase,collection:String,baseline:String,target:String,root:String):Boolean=
        db.rawQuery("""SELECT 1 FROM device_probe_rows n LEFT JOIN device_members m ON m.inventory_id=? AND m.child=n.child
            WHERE n.collection=? AND (n.child=? OR n.child=? OR (m.child IS NOT NULL AND m.parent<>?)) LIMIT 1""",
            arrayOf(baseline,collection,root,target,target)).use{it.moveToFirst()}
    /** Failed listings never become inferred removals. A cross-parent move
     * is deferred until its previous parent is observed, not collapsed. */
    fun probe(c:Context,db:SQLiteDatabase,collection:String,tree:String,baseline:String,
              maxPages:Int,stop:()->Boolean,live:()->Unit):Ready?{
        val root=NexusDeviceInventoryDelta.root(db,baseline)?:return null
        transaction(db){reset(db,collection,baseline)}
        repeat(maxPages.coerceIn(1,16)){
            if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Device discovery interrupted")
            live()
            var cursor=checkNotNull(read(db,collection))
            if(cursor.state=="READY")return Ready(baseline,cursor.target,cursor.key)
            if(cursor.target.isEmpty()){
                val next=db.rawQuery("SELECT path FROM folders WHERE inventory_id=? AND complete=1 AND path>? ORDER BY path COLLATE BINARY LIMIT 1",
                    arrayOf(baseline,cursor.after)).use{if(it.moveToFirst())it.getString(0)else null}
                if(next==null){
                    db.execSQL("UPDATE device_probe SET after_path='',cycle=cycle+1,checked_folders=0,updated=? WHERE collection=?",arrayOf(now(),collection))
                    return null
                }
                transaction(db){
                    db.delete("device_probe_rows","collection=?",arrayOf(collection))
                    db.execSQL("UPDATE device_probe SET target=?,page=1,boundary='',probe_key=?,state='SCANNING',updated=? WHERE collection=?",
                        arrayOf(next,UUID.randomUUID().toString(),now(),collection))
                }
                cursor=checkNotNull(read(db,collection))
            }
            val page=try{
                if(cursor.page>1){
                    val previous=NexusCorpusDevice.children(c,tree,cursor.target,cursor.page-1,PAGE,stop)
                    P.require(boundary(previous)==cursor.boundary,"STALE","Device directory changed during its probe")
                }
                NexusCorpusDevice.children(c,tree,cursor.target,cursor.page,PAGE,stop)
            }catch(e:Exception){
                if(stop()||Thread.currentThread().isInterrupted||e is InterruptedIOException)throw e
                live()
                transaction(db){finishDirectory(db,cursor,if(e is NexusCorpusProtocol.Denied)e.code else "UNAVAILABLE")}
                return@repeat
            }
            live()
            try{
                transaction(db){
                    P.require(read(db,collection)==cursor,"STALE","Device probe frontier changed")
                    val existing=db.rawQuery("SELECT COUNT(*) FROM device_probe_rows WHERE collection=?",arrayOf(collection)).use{it.moveToFirst();it.getLong(0)}
                    P.require(existing+page.entries.size<=1_000_000L&&c.filesDir.usableSpace>64L*1024*1024,
                        "RESOURCE","Device directory probe budget exhausted")
                    for(e in page.entries){
                        if(stop())throw InterruptedIOException("Device discovery interrupted")
                        stage(db,collection,tree,e)
                    }
                    if(page.more){
                        P.require(page.entries.isNotEmpty(),"INTEGRITY","Device provider made no directory progress")
                        db.execSQL("UPDATE device_probe SET page=?,boundary=?,updated=? WHERE collection=?",
                            arrayOf(cursor.page+1,boundary(page),now(),collection))
                    }else if(!changed(db,collection,baseline,cursor.target))finishDirectory(db,cursor)
                    else if(relocationConflict(db,collection,baseline,cursor.target,root))
                        finishDirectory(db,cursor,"RELOCATION_REQUIRES_PREVIOUS_PARENT")
                    else db.execSQL("UPDATE device_probe SET state='READY',updated=? WHERE collection=?",arrayOf(now(),collection))
                }
            }catch(e:NexusCorpusProtocol.Denied){
                if(e.code!="STALE")throw e
                transaction(db){finishDirectory(db,cursor,e.code)}
            }
            val current=checkNotNull(read(db,collection))
            if(current.state=="READY")return Ready(baseline,current.target,current.key)
        }
        return null
    }
    fun matchesRequest(db:SQLiteDatabase,id:String,baseline:String,target:String,key:String)=
        db.rawQuery("SELECT 1 FROM device_direct_refresh WHERE inventory_id=? AND baseline=? AND target=? AND probe_key=?",arrayOf(id,baseline,target,key)).use{it.moveToFirst()}
    fun abandon(db:SQLiteDatabase,collection:String,baseline:String,key:String){
        val cursor=read(db,collection)?:return
        if(cursor.baseline==baseline&&cursor.key==key)transaction(db){finishDirectory(db,cursor,"DIRECT_REFRESH_FAILED")}
    }
    /** Copy unaffected metadata; remove absent directory descendants and
     * replace only immediate child membership. Queue only new directories. */
    fun seed(db:SQLiteDatabase,id:String,collection:String,baseline:String,target:String,key:String,
             priorCount:Long,maxEntries:Long,maxFolders:Long):Long{
        val cursor=read(db,collection)
        val root=NexusDeviceInventoryDelta.root(db,baseline)?:throw NexusCorpusProtocol.Denied("STALE","Device baseline unavailable")
        P.require(cursor!=null&&cursor.baseline==baseline&&cursor.target==target&&cursor.key==key&&cursor.state=="READY",
            "STALE","Exact completed device directory probe required")
        P.require(NexusDeviceInventoryDelta.targetKnown(db,baseline,target,root)&&
            !relocationConflict(db,collection,baseline,target,root),"STALE","Device membership or relocation changed")
        db.execSQL("CREATE TEMP TABLE direct_removed(child TEXT PRIMARY KEY)")
        try{
            db.execSQL("""INSERT INTO direct_removed
                WITH RECURSIVE removed(child) AS (
                    SELECT m.child FROM device_members m WHERE m.inventory_id=? AND m.parent=? AND m.directory=1
                    AND NOT EXISTS(SELECT 1 FROM device_probe_rows n WHERE n.collection=? AND n.child=m.child AND n.directory=1)
                    UNION SELECT m.child FROM device_members m JOIN removed r ON r.child=m.parent WHERE m.inventory_id=?
                ) SELECT child FROM removed""",arrayOf(baseline,target,collection,baseline))
            db.execSQL("INSERT INTO device_layout(inventory_id,root,baseline,target,baseline_count) VALUES(?,?,?,?,?)",
                arrayOf(id,root,baseline,target,priorCount))
            db.execSQL("INSERT INTO device_direct_refresh VALUES(?,?,?,?,?)",arrayOf(id,baseline,target,key,now()))
            val columns=NexusDeviceInventoryDelta.COLUMNS
            db.execSQL("""INSERT INTO inventory_entries(inventory_id,ordinal,$columns)
                SELECT ?,row_number() OVER (ORDER BY path COLLATE BINARY)-1,$columns FROM (
                    SELECT $columns FROM inventory_entries o WHERE o.inventory_id=?
                    AND NOT EXISTS(SELECT 1 FROM direct_removed r WHERE r.child=o.path)
                    AND NOT EXISTS(SELECT 1 FROM device_members m WHERE m.inventory_id=o.inventory_id AND m.child=o.path AND m.parent=?)
                    UNION ALL SELECT asset_id,0 AS fs_id,child AS path,bytes,'' AS md5,mime,revision,display_name,modified,'' AS registered_donor
                        FROM device_probe_rows WHERE collection=? AND directory=0
                )""",arrayOf(id,baseline,target,collection))
            db.execSQL("""INSERT INTO device_members(inventory_id,child,parent,directory)
                SELECT ?,child,parent,directory FROM device_members m WHERE m.inventory_id=? AND m.parent<>?
                AND NOT EXISTS(SELECT 1 FROM direct_removed r WHERE r.child=m.child)
                UNION ALL SELECT ?,child,?,directory FROM device_probe_rows WHERE collection=?""",
                arrayOf(id,baseline,target,id,target,collection))
            db.execSQL("""INSERT INTO folders(inventory_id,path,page,complete,boundary)
                SELECT ?,path,page,1,boundary FROM folders f WHERE f.inventory_id=?
                AND NOT EXISTS(SELECT 1 FROM direct_removed r WHERE r.child=f.path)""",arrayOf(id,baseline))
            db.execSQL("""INSERT INTO folders(inventory_id,path)
                SELECT ?,child FROM device_probe_rows n WHERE n.collection=? AND n.directory=1
                AND NOT EXISTS(SELECT 1 FROM folders f WHERE f.inventory_id=? AND f.path=n.child)""",arrayOf(id,collection,id))
            val count=db.rawQuery("SELECT COUNT(*) FROM inventory_entries WHERE inventory_id=?",arrayOf(id)).use{it.moveToFirst();it.getLong(0)}
            val members=db.rawQuery("SELECT COUNT(*) FROM device_members WHERE inventory_id=? AND directory=0",arrayOf(id)).use{it.moveToFirst();it.getLong(0)}
            val folders=db.rawQuery("SELECT COUNT(*) FROM folders WHERE inventory_id=?",arrayOf(id)).use{it.moveToFirst();it.getLong(0)}
            P.require(count==members&&count<=maxEntries&&folders<=maxFolders,"RESOURCE","Device direct delta exceeds its retained population budget")
            return count
        }finally{db.execSQL("DROP TABLE IF EXISTS temp.direct_removed")}
    }
    fun report(db:SQLiteDatabase,id:String):JSONObject?{
        if(!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='device_direct_refresh'",null).use{it.moveToFirst()})return null
        return db.rawQuery("SELECT target,probe_key,observed_at FROM device_direct_refresh WHERE inventory_id=?",arrayOf(id)).use{
            if(!it.moveToFirst())null else JSONObject().put("target",it.getString(0)).put("probeKey",it.getString(1))
                .put("observedAtEpochMs",it.getLong(2)).put("unchangedDescendantsReobserved",false)
        }
    }
    fun progress(db:SQLiteDatabase,collection:String):JSONObject?=
        db.rawQuery("SELECT baseline,target,state,cycle,checked_folders,last_issue,updated FROM device_probe WHERE collection=?",arrayOf(collection)).use{
            if(!it.moveToFirst())null else JSONObject().put("baselineInventoryId",it.getString(0)).put("target",it.getString(1))
                .put("state",it.getString(2)).put("completedCycles",it.getLong(3)).put("directoriesVisitedInCycle",it.getLong(4))
                .put("lastIssue",it.getString(5)).put("updatedAtEpochMs",it.getLong(6)).put("providerAtomicRevision",false)
        }
}
