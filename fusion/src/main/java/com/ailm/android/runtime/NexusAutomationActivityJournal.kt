package com.ailm.android.runtime

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import java.util.UUID

/**
 * Read-only presentation receipts from actual Automation producers. This
 * journal has no scheduling, inference, file mutation, or preference
 * authority. Each concurrent operation owns its own immutable token and
 * exact source; updates cannot replace another producer's live item.
 *
 * The current count belongs to the underlying catalogue/processing
 * receipts, not to this history: retries and stages are deliberately never
 * used as file counts. Persisted incomplete work is displayed as interrupted
 * after process restart, rather than as an active phantom.
 */
object NexusAutomationActivityJournal {
    data class Source(
        val uri:String,
        val path:String,
        val kind:String,
        val account:String="",
        val objectId:Long=0,
        val bytes:Long=-1,
        val modified:Long=0,
        val checksum:String=""
    )
    data class Detail(
        val identity:String?=null,
        val tags:List<String>?=null,
        val addedTags:List<String>?=null,
        /** Destination is the actual verified path, never a planned target. */
        val destination:String?=null,
        val note:String?=null
    )
    data class Entry(
        val id:String,val source:Source,val operation:String,val stage:String,
        val state:String,val started:Long,val updated:Long,
        val identity:String,val tags:List<String>,val addedTags:List<String>,
        val destination:String,val note:String
    )
    private val lock=Any()
    private val session=UUID.randomUUID().toString()
    private var helper:Store?=null
    private val changed=MutableStateFlow(0L)
    val version:StateFlow<Long> = changed
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus_automation_activity.sqlite",null,1) {
        init {setWriteAheadLoggingEnabled(true)}
        override fun onConfigure(db:SQLiteDatabase){super.onConfigure(db)}
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE operation(id TEXT PRIMARY KEY,session TEXT NOT NULL,uri TEXT NOT NULL,
                path TEXT NOT NULL,kind TEXT NOT NULL,account TEXT NOT NULL,object_id INTEGER NOT NULL,
                bytes INTEGER NOT NULL,modified INTEGER NOT NULL,checksum TEXT NOT NULL,operation TEXT NOT NULL,
                stage TEXT NOT NULL,state TEXT NOT NULL,started INTEGER NOT NULL,updated INTEGER NOT NULL,
                identity TEXT NOT NULL DEFAULT '',tags TEXT NOT NULL DEFAULT '[]',added_tags TEXT NOT NULL DEFAULT '[]',
                destination TEXT NOT NULL DEFAULT '',note TEXT NOT NULL DEFAULT '')""")
            db.execSQL("CREATE INDEX operation_live ON operation(state,updated DESC)")
            db.execSQL("CREATE INDEX operation_recent ON operation(updated DESC,id)")
            db.execSQL("CREATE INDEX operation_category ON operation(kind,updated DESC,id)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){error("Unknown activity journal schema")}
    }
    private fun db(c:Context):SQLiteDatabase=synchronized(lock){
        helper?.writableDatabase?:Store(c.applicationContext).let{h->
            val db=h.writableDatabase
            db.execSQL("""UPDATE operation SET state='interrupted',note='Processing interrupted; saved work remains available for retry'
                WHERE state='running' AND session<>?""",arrayOf(session))
            helper=h
            db
        }
    }
    private fun notifyChange(){synchronized(lock){changed.value=changed.value+1L}}
    fun begin(c:Context,source:Source,operation:String,stage:String,detail:Detail=Detail()):Handle?=runCatching{
        val id=UUID.randomUUID().toString()
        val now=System.currentTimeMillis()
        db(c).execSQL("""INSERT INTO operation(id,session,uri,path,kind,account,object_id,bytes,modified,checksum,
            operation,stage,state,started,updated,identity,tags,added_tags,destination,note)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
            arrayOf<Any>(id,session,source.uri,source.path,source.kind,source.account,source.objectId,source.bytes,
                source.modified,source.checksum,operation,stage,"running",now,now,detail.identity.orEmpty(),
                json(detail.tags.orEmpty()),json(detail.addedTags.orEmpty()),detail.destination.orEmpty(),detail.note.orEmpty()))
        notifyChange()
        Handle(c.applicationContext,id)
    }.getOrNull()
    private fun json(values:List<String>)=JSONArray(values.distinct()).toString()
    private fun strings(raw:String)=runCatching{val values=JSONArray(raw);buildList{for(i in 0 until values.length())add(values.getString(i))}}.getOrDefault(emptyList())
    class Handle internal constructor(private val context:Context,val id:String):AutoCloseable {
        private var closed=false
        @Synchronized private fun update(stage:String,state:String,detail:Detail){
            if(closed)return
            if(state!="running")closed=true
            // Presentation storage failure must never cancel actual work or
            // alter any existing Automation authority or checkpoint.
            runCatching{
                db(context).execSQL("""UPDATE operation SET stage=?,state=?,updated=?,identity=COALESCE(?,identity),
                    tags=COALESCE(?,tags),added_tags=COALESCE(?,added_tags),
                    destination=COALESCE(?,destination),note=COALESCE(?,note)
                    WHERE id=? AND session=? AND state='running'""",
                    arrayOf<Any?>(stage,state,System.currentTimeMillis(),detail.identity,detail.tags?.let(::json),
                        detail.addedTags?.let(::json),detail.destination,detail.note,id,session))
                notifyChange()
            }
        }
        fun stage(stage:String,detail:Detail=Detail())=update(stage,"running",detail)
        fun finish(stage:String,state:String="complete",detail:Detail=Detail()){
            require(state in setOf("complete","review","unresolved","failed","interrupted","removed"))
            update(stage,state,detail)
        }
        override fun close(){update("Processing interrupted","interrupted",Detail())}
    }
    private fun row(r:Cursor)=Entry(r.getString(0),
        Source(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getLong(5),r.getLong(6),r.getLong(7),r.getString(8)),
        r.getString(9),r.getString(10),r.getString(11),r.getLong(12),r.getLong(13),
        r.getString(14),strings(r.getString(15)),strings(r.getString(16)),r.getString(17),r.getString(18))
    private const val PROJECTION="id,uri,path,kind,account,object_id,bytes,modified,checksum,operation,stage,state,started,updated,identity,tags,added_tags,destination,note"
    /** All actual concurrently active operations; no fixed per-stage slot. */
    fun active(c:Context):List<Entry> = db(c).rawQuery("SELECT $PROJECTION FROM operation WHERE state='running' ORDER BY updated DESC,id",null)
        .use{r->buildList{while(r.moveToNext())add(row(r))}}
    /** The caller's bounded UI page is not a storage/processing ceiling. */
    fun history(c:Context,before:Pair<Long,String>?=null,kind:String?=null,limit:Int=32):List<Entry>{
        require(limit>0)
        val clauses=mutableListOf("state<>'running'")
        val args=mutableListOf<String>()
        if(kind!=null){clauses+="kind=?";args+=kind}
        if(before!=null){clauses+="(updated<? OR (updated=? AND id>?))";args+=before.first.toString();args+=before.first.toString();args+=before.second}
        args+=limit.toString()
        return db(c).rawQuery("SELECT $PROJECTION FROM operation WHERE "+clauses.joinToString(" AND ")+
            " ORDER BY updated DESC,id LIMIT ?",args.toTypedArray()).use{r->buildList{while(r.moveToNext())add(row(r))}}
    }
    fun get(c:Context,id:String):Entry?=db(c).rawQuery("SELECT $PROJECTION FROM operation WHERE id=?",arrayOf(id))
        .use{r->if(r.moveToFirst())row(r)else null}
}
