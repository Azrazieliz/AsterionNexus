package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import com.asterion.nexus.NexusDownloadV11Contract.Source
import com.asterion.nexus.NexusDownloadV11Contract.Work
import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Page
import com.asterion.nexus.NexusDownloadV11Contract.Scope
import com.asterion.nexus.NexusDownloadV11Contract.Receipt

/** Catalogue, immutable verified-object evidence, logical membership and
 * short claim transactions shared by all agents. No network or file transfer
 * belongs inside a transaction. Expired tokens never authorize a commit. */
internal class NexusDownloadV11Store(context: Context): SQLiteOpenHelper(
    context.applicationContext,"nexus-download-revision11.db",null,2) {

    data class Position(val cursor:String?,val complete:Boolean,val updated:Long=0,val generation:Long=0)
    data class Status(val state:String,val total:Int,val verified:Int,val error:String?=null,
                      val retryAt:Long=0,val stagedBytes:Long=0,val inventoryComplete:Boolean=false)
    data class Claim(val work:Work,val source:Source,val token:String,val expires:Long)
    data class Objective(val id:String,val module:String,val subject:String,val aliases:List<String>,
                         val scope:String,val action:String,val metadata:String="{}",val enabled:Boolean=true)
    data class Stage(val path:String,val bytes:Long,val sha256:String)
    data class Published(val memberIds:List<String>,val receipt:Receipt,val metadata:String="{}")
    data class EntryModule(val name:String,val description:String,val policy:String)

    init { setWriteAheadLoggingEnabled(true) }
    override fun onConfigure(db:SQLiteDatabase){db.setForeignKeyConstraintsEnabled(true)}
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE modules(name TEXT PRIMARY KEY,description TEXT NOT NULL DEFAULT '',policy TEXT NOT NULL DEFAULT 'selection')""")
        db.execSQL("""CREATE TABLE sources(id TEXT NOT NULL,module TEXT NOT NULL,url TEXT NOT NULL,title TEXT NOT NULL,
            method TEXT NOT NULL,metadata TEXT NOT NULL,enabled INTEGER NOT NULL,PRIMARY KEY(id,module))""")
        db.execSQL("""CREATE TABLE positions(source_id TEXT NOT NULL,module TEXT NOT NULL,scope TEXT NOT NULL,query TEXT NOT NULL,
            cursor TEXT,complete INTEGER NOT NULL,updated INTEGER NOT NULL,PRIMARY KEY(source_id,module,scope,query))""")
        db.execSQL("""CREATE TABLE works(id TEXT PRIMARY KEY,source_id TEXT NOT NULL,module TEXT NOT NULL,title TEXT NOT NULL,
            identity TEXT NOT NULL,edition TEXT NOT NULL,inventory INTEGER NOT NULL,metadata TEXT NOT NULL,kind TEXT NOT NULL,
            score INTEGER,explicit INTEGER NOT NULL,followed INTEGER NOT NULL,required INTEGER NOT NULL,
            revision TEXT NOT NULL,changed INTEGER NOT NULL,retry_at INTEGER NOT NULL DEFAULT 0,error TEXT,
            removed INTEGER NOT NULL DEFAULT 0,auto_allowed INTEGER NOT NULL DEFAULT 1)""")
        db.execSQL("""CREATE INDEX works_catalog ON works(module,source_id,changed DESC,id)""")
        db.execSQL("""CREATE INDEX works_selection ON works(module,removed,retry_at,explicit DESC,changed,id)""")
        db.execSQL("""CREATE INDEX works_identity ON works(identity,edition,module)""")
        db.execSQL("""CREATE TABLE members(work_id TEXT NOT NULL,id TEXT NOT NULL,url TEXT NOT NULL,name TEXT NOT NULL,
            mime TEXT NOT NULL,bytes INTEGER,sha TEXT,method TEXT NOT NULL,metadata TEXT NOT NULL,relative_path TEXT NOT NULL,
            destination TEXT,ordinal INTEGER NOT NULL,version TEXT NOT NULL,active INTEGER NOT NULL DEFAULT 1,
            explicit INTEGER NOT NULL DEFAULT 0,removed INTEGER NOT NULL DEFAULT 0,eligible_auto INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(work_id,id),FOREIGN KEY(work_id) REFERENCES works(id))""")
        db.execSQL("""CREATE INDEX members_hash ON members(sha,bytes,active)""")
        db.execSQL("""CREATE INDEX members_claim ON members(work_id,active,removed,eligible_auto,explicit)""")
        db.execSQL("""CREATE TABLE objects(id INTEGER PRIMARY KEY,account TEXT NOT NULL,path TEXT NOT NULL,remote_id INTEGER NOT NULL,
            bytes INTEGER NOT NULL,sha TEXT NOT NULL,checksum TEXT NOT NULL,module TEXT NOT NULL,verified_at INTEGER NOT NULL,
            valid INTEGER NOT NULL DEFAULT 1,UNIQUE(account,remote_id,sha,bytes))""")
        db.execSQL("""CREATE INDEX objects_exact ON objects(sha,bytes,module,valid)""")
        db.execSQL("""CREATE TABLE object_modules(object_id INTEGER NOT NULL,module TEXT NOT NULL,
            PRIMARY KEY(object_id,module),FOREIGN KEY(object_id) REFERENCES objects(id))""")
        db.execSQL("""CREATE TABLE bindings(work_id TEXT NOT NULL,member_id TEXT NOT NULL,version TEXT NOT NULL,
            object_id INTEGER NOT NULL,verified_at INTEGER NOT NULL,metadata TEXT NOT NULL DEFAULT '{}',
            PRIMARY KEY(work_id,member_id,version,object_id),FOREIGN KEY(object_id) REFERENCES objects(id))""")
        db.execSQL("""CREATE TABLE stages(work_id TEXT NOT NULL,member_id TEXT NOT NULL,version TEXT NOT NULL,
            path TEXT NOT NULL,bytes INTEGER NOT NULL,sha TEXT NOT NULL,PRIMARY KEY(work_id,member_id,version))""")
        db.execSQL("""CREATE TABLE observed_originals(work_id TEXT NOT NULL,member_id TEXT NOT NULL,version TEXT NOT NULL,
            sha TEXT NOT NULL,bytes INTEGER NOT NULL,PRIMARY KEY(work_id,member_id,version))""")
        db.execSQL("""CREATE TABLE claims(work_id TEXT PRIMARY KEY,token TEXT NOT NULL UNIQUE,worker TEXT NOT NULL,module TEXT NOT NULL,
            revision TEXT NOT NULL,expires INTEGER NOT NULL,identity TEXT NOT NULL,edition TEXT NOT NULL)""")
        db.execSQL("""CREATE INDEX claims_identity ON claims(identity,edition,expires)""")
        db.execSQL("""CREATE TABLE claim_members(token TEXT NOT NULL,member_id TEXT NOT NULL,version TEXT NOT NULL,sha TEXT,bytes INTEGER,
            PRIMARY KEY(token,member_id),FOREIGN KEY(token) REFERENCES claims(token) ON DELETE CASCADE)""")
        db.execSQL("""CREATE INDEX claim_hash ON claim_members(sha,bytes)""")
        db.execSQL("""CREATE TABLE objectives(id TEXT PRIMARY KEY,module TEXT NOT NULL,subject TEXT NOT NULL,aliases TEXT NOT NULL,
            scope TEXT NOT NULL,action TEXT NOT NULL,metadata TEXT NOT NULL,enabled INTEGER NOT NULL,updated INTEGER NOT NULL)""")
        db.execSQL("""CREATE INDEX objectives_module ON objectives(module,enabled)""")
        db.execSQL("""CREATE TABLE removed_originals(sha TEXT NOT NULL,bytes INTEGER NOT NULL,created INTEGER NOT NULL,
            PRIMARY KEY(sha,bytes))""")
        db.execSQL("""CREATE TABLE source_markers(source_id TEXT NOT NULL,work_id TEXT NOT NULL,observed TEXT,attempted TEXT,updated INTEGER NOT NULL,
            PRIMARY KEY(source_id,work_id))""")
        db.execSQL("""CREATE TABLE completed_markers(source_id TEXT NOT NULL,work_id TEXT NOT NULL,revision TEXT NOT NULL,
            updated INTEGER NOT NULL,PRIMARY KEY(source_id,work_id,revision))""")
        db.execSQL("""CREATE TABLE migration_records(origin TEXT NOT NULL,record_id TEXT NOT NULL,metadata TEXT NOT NULL,
            PRIMARY KEY(origin,record_id))""")
        db.execSQL("""CREATE TABLE destination_bindings(module TEXT NOT NULL,scope TEXT NOT NULL,account TEXT NOT NULL,path TEXT NOT NULL,
            remote_id INTEGER NOT NULL,PRIMARY KEY(module,scope))""")
        upgradeV2(db)
    }
    private fun upgradeV2(db:SQLiteDatabase){
        db.execSQL("ALTER TABLE positions ADD COLUMN generation INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE works ADD COLUMN staged_bytes INTEGER NOT NULL DEFAULT 0")
        db.execSQL("""UPDATE works SET staged_bytes=COALESCE((SELECT SUM(s.bytes) FROM stages s JOIN members m
            ON m.work_id=s.work_id AND m.id=s.member_id AND m.version=s.version
            WHERE s.work_id=works.id AND m.active=1),0)""")
        db.execSQL("""CREATE INDEX works_ready_priority ON works(module,removed,explicit DESC,staged_bytes DESC,required DESC,changed,id)""")
        // FTS4 unicode61 is supported by Android SQLite; index the real
        // catalogue text rather than scanning metadata for each typed term.
        db.execSQL("""CREATE VIRTUAL TABLE works_search USING fts4(title,identity,metadata,id,tokenize=unicode61)""")
        db.execSQL("""INSERT INTO works_search(docid,title,identity,metadata,id) SELECT rowid,title,identity,metadata,id FROM works""")
        db.execSQL("""CREATE TRIGGER works_search_insert AFTER INSERT ON works BEGIN
            INSERT INTO works_search(docid,title,identity,metadata,id) VALUES(new.rowid,new.title,new.identity,new.metadata,new.id); END""")
        db.execSQL("""CREATE TRIGGER works_search_update AFTER UPDATE OF title,identity,metadata,id ON works
            WHEN old.title<>new.title OR old.identity<>new.identity OR old.metadata<>new.metadata OR old.id<>new.id BEGIN
            DELETE FROM works_search WHERE docid=old.rowid;
            INSERT INTO works_search(docid,title,identity,metadata,id) VALUES(new.rowid,new.title,new.identity,new.metadata,new.id); END""")
        db.execSQL("""CREATE TRIGGER works_search_delete AFTER DELETE ON works BEGIN
            DELETE FROM works_search WHERE docid=old.rowid; END""")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        require(oldVersion==1&&newVersion==2){"Unsupported download store schema migration $oldVersion to $newVersion"}
        upgradeV2(db)
    }
    private inline fun <T> tx(block:(SQLiteDatabase)->T):T {
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try { val value=block(db);db.setTransactionSuccessful();return value }finally{db.endTransaction()}
    }
    private fun values(vararg fields:Pair<String,Any?>)=ContentValues().apply{
        fields.forEach{(key,value)->when(value){
            null->putNull(key);is String->put(key,value);is Int->put(key,value);is Long->put(key,value)
            is Boolean->put(key,if(value)1 else 0);else->error("Unsupported database field $key")
        }}
    }
    private fun Cursor.s(name:String)=getString(getColumnIndexOrThrow(name))
    private fun Cursor.n(name:String)=getLong(getColumnIndexOrThrow(name))
    private fun Cursor.optional(name:String)=getColumnIndexOrThrow(name).let{if(isNull(it))null else getString(it)}
    private fun Cursor.number(name:String)=getColumnIndexOrThrow(name).let{if(isNull(it))null else getLong(it)}
    private fun Cursor.b(name:String)=n(name)!=0L
    private fun <T> query(db:SQLiteDatabase,sql:String,args:List<String> = emptyList(),read:(Cursor)->T):List<T> =
        db.rawQuery(sql,args.toTypedArray()).use{c->buildList{while(c.moveToNext())add(read(c))}}
    private fun digest(vararg parts:Any?):String=MessageDigest.getInstance("SHA-256")
        .digest(JSONArray(parts.map{it?:JSONObject.NULL}).toString().toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
    private fun json(raw:String)=runCatching{JSONObject(raw)}.getOrDefault(JSONObject())
    private fun sha(value:String?)=value?.lowercase()?.takeIf{it.matches(Regex("[0-9a-f]{64}"))}
    private fun memberVersion(m:Member):String {
        val metadata=json(m.metadata)
        val torrent=m.method.startsWith("torrent",true)
        val sourceRevision=metadata.optString("sourceRevision")
        val version=metadata.optString("version")
        return digest(m.id,if(torrent)null else m.sha256?.lowercase(),m.bytes,sourceRevision,version,
            m.relativePath,m.mime,m.destinationModule,if(!torrent&&m.sha256==null&&sourceRevision.isBlank()&&version.isBlank())m.url else null)
    }
    private fun source(c:Cursor)=Source(c.s("id"),c.s("url"),c.s("title"),c.s("module"),c.s("method"),c.s("metadata"),c.b("enabled"))
    private fun member(c:Cursor)=Member(c.s("id"),c.s("url"),c.s("name"),c.s("mime"),c.number("bytes"),c.optional("sha"),
        c.s("method"),c.s("metadata"),c.s("relative_path"),c.optional("destination"))
    private fun receipt(c:Cursor)=Receipt(c.s("account"),c.s("path"),c.n("remote_id"),c.n("bytes"),c.s("sha"),c.s("checksum"))
    private fun work(db:SQLiteDatabase,c:Cursor):Work {
        val id=c.s("id")
        return Work(id,c.s("source_id"),c.s("module"),c.s("title"),c.s("identity"),c.s("edition"),
            query(db,"SELECT * FROM members WHERE work_id=? AND active=1 ORDER BY ordinal,id",listOf(id),::member),
            c.b("inventory"),c.s("metadata"),c.s("kind"),c.number("score")?.toInt(),c.b("explicit"),
            c.b("followed"),c.b("required"))
    }

    fun modules():List<String> = NexusDownloadV11Contract.modules+
        query(readableDatabase,"SELECT name FROM modules ORDER BY name"){it.s("name")}.filterNot{it in NexusDownloadV11Contract.modules}
    fun putModule(name:String,description:String,policy:String="selection"){
        require(name.isNotBlank()&&name !in NexusDownloadV11Contract.modules)
        require(policy in setOf("selection","exhaustive","preference","storage-aware"))
        writableDatabase.insertWithOnConflict("modules",null,values("name" to name,"description" to description,"policy" to policy),
            SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun customModules()=query(readableDatabase,"SELECT * FROM modules ORDER BY name"){EntryModule(it.s("name"),it.s("description"),it.s("policy"))}
    private fun putSource(db:SQLiteDatabase,source:Source){
        require(source.id.isNotBlank()&&source.module.isNotBlank()&&source.url.isNotBlank())
        db.insertWithOnConflict("sources",null,values("id" to source.id,"module" to source.module,"url" to source.url,
            "title" to source.title,"method" to source.method,"metadata" to source.metadata,"enabled" to source.enabled),SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun putSource(source:Source)=tx{putSource(it,source)}
    fun sources(module:String?=null):List<Source> = query(readableDatabase,
        "SELECT * FROM sources"+(if(module==null)""else " WHERE module=?")+" ORDER BY title,id",
        listOfNotNull(module),::source).filterNot{json(it.metadata).optBoolean("transient")}
    fun source(id:String,module:String):Source?=query(readableDatabase,"SELECT * FROM sources WHERE id=? AND module=?",
        listOf(id,module),::source).singleOrNull()
    private fun position(db:SQLiteDatabase,sourceId:String,module:String,scope:Scope,term:String?):Position=
        query(db,"SELECT cursor,complete,updated,generation FROM positions WHERE source_id=? AND module=? AND scope=? AND query=?",
            listOf(sourceId,module,scope.name,term.orEmpty())){
            Position(it.optional("cursor"),it.b("complete"),it.n("updated"),it.n("generation"))
        }.singleOrNull()?:Position(null,false)
    fun position(sourceId:String,module:String,scope:Scope,query:String?=null):Position=
        position(readableDatabase,sourceId,module,scope,query)
    /** Reopen exactly one discovery frontier, preserving catalogue, owned
     * membership, other scopes and all acquisition progress. */
    fun resetPosition(sourceId:String,module:String,scope:Scope,query:String?=null):Position=tx{db->
        val old=position(db,sourceId,module,scope,query)
        val next=Position(null,false,System.currentTimeMillis(),Math.addExact(old.generation,1))
        db.insertWithOnConflict("positions",null,values("source_id" to sourceId,"module" to module,"scope" to scope.name,
            "query" to query.orEmpty(),"cursor" to next.cursor,"complete" to next.complete,"updated" to next.updated,
            "generation" to next.generation),SQLiteDatabase.CONFLICT_REPLACE)
        next
    }
    /** A page may contain a large history. Commit small catalogue batches
     * independently, and advance the cursor only once the final batch is
     * durable. A stopped/restarted page is idempotent and never skips data.
     * Each accepted page advances generation, not merely explicit reset. */
    fun recordPage(source:Source,scope:Scope,query:String?,page:Page,expectedGeneration:Long?=null){
        val generation=expectedGeneration?:position(source.id,source.module,scope,query).generation
        fun current(db:SQLiteDatabase){
            require(position(db,source.id,source.module,scope,query).generation==generation){
                "Discovery frontier changed; reopen the source position"
            }
        }
        tx{db->
            current(db)
            // Discovery may finish after the owner paused, edited or registered
            // the website. Never overwrite newer persistent entry choices.
            if(this.query(db,"SELECT id FROM sources WHERE id=? AND module=?",listOf(source.id,source.module)){it.s("id")}.isEmpty())
                putSource(db,source)
        }
        val flags=json(source.metadata)
        val automatic=scope!=Scope.SEARCH&&(!flags.optBoolean("transient")||scope==Scope.OBJECTIVE&&flags.optBoolean("autonomous"))
        for(batch in page.works.chunked(32))tx{db->
            current(db)
            batch.forEach{require(it.sourceId==source.id);putWork(db,it,automatic)}
        }
        tx{db->
            current(db)
            db.insertWithOnConflict("positions",null,values("source_id" to source.id,"module" to source.module,"scope" to scope.name,
                "query" to query.orEmpty(),"cursor" to page.nextCursor,"complete" to page.complete,"updated" to System.currentTimeMillis(),
                "generation" to Math.addExact(generation,1)),SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    private fun refreshStaging(db:SQLiteDatabase,workId:String){
        db.execSQL("""UPDATE works SET staged_bytes=COALESCE((SELECT SUM(s.bytes) FROM stages s JOIN members m
            ON m.work_id=s.work_id AND m.id=s.member_id AND m.version=s.version
            WHERE s.work_id=works.id AND m.active=1),0) WHERE id=?""",arrayOf(workId))
    }
    fun putWork(work:Work)=tx{putWork(it,work,true)}
    private fun putWork(db:SQLiteDatabase,w:Work,autoAllowed:Boolean){
        require(w.id.isNotBlank()&&w.sourceId.isNotBlank()&&w.identity.isNotBlank()&&w.edition.isNotBlank())
        require(w.members.map{it.id}.distinct().size==w.members.size)
        val old=query(db,"SELECT * FROM works WHERE id=?",listOf(w.id)){c->work(db,c)}.singleOrNull()
        require(old==null||old.sourceId==w.sourceId&&old.module==w.module&&old.identity==w.identity&&old.edition==w.edition){
            "A discovery attempted to replace another exact work identity"
        }
        val prior=old?.members.orEmpty().associateBy{it.id}
        // A partial page only adds known members. Only completed source
        // coverage may declare an exact current membership set.
        val next=if(w.completeInventory)w.members else (prior+w.members.associateBy{it.id}).values.toList()
        // Do not downgrade previously proved total coverage just because
        // a search or feed returned a subset of the same exact members.
        val inventoryComplete=w.completeInventory||old?.completeInventory==true&&
            next.size==prior.size&&next.all{m->prior[m.id]?.let{memberVersion(it)==memberVersion(m)}==true}
        val revision=digest(w.identity,w.edition,inventoryComplete,
            JSONArray(next.map{memberVersion(it)}))
        val now=System.currentTimeMillis()
        val previousRevision=query(db,"SELECT revision FROM works WHERE id=?",listOf(w.id)){it.s("revision")}.singleOrNull()
        val previousAutomatic=query(db,"SELECT auto_allowed FROM works WHERE id=?",listOf(w.id)){it.b("auto_allowed")}.singleOrNull()==true
        // One-off lookup cannot revoke observed following or an existing
        // maintained objective. A later autonomous pass may update those facts.
        val followed=if(autoAllowed)w.followed else w.followed||old?.followed==true
        val required=if(autoAllowed)w.required else w.required||old?.required==true
        val effective=w.copy(explicit=false,score=w.score?:old?.score,followed=followed,required=required)
        val automatic=autoAllowed||previousAutomatic
        val row=values("auto_allowed" to automatic,"id" to w.id,"source_id" to w.sourceId,"module" to w.module,"title" to w.title,
            "identity" to w.identity,"edition" to w.edition,"inventory" to inventoryComplete,
            "metadata" to w.metadata,"kind" to w.kind,"score" to (w.score?:old?.score),"explicit" to (w.explicit||old?.explicit==true),
            "followed" to followed,"required" to required,"revision" to revision)
        if(old==null){
            row.put("changed",now);db.insertOrThrow("works",null,row)
        }else{
            if(previousRevision!=revision)row.put("changed",now)
            db.update("works",row,"id=?",arrayOf(w.id))
        }
        if(w.completeInventory)db.update("members",values("active" to false),"work_id=?",arrayOf(w.id))
        next.forEachIndexed{ordinal,m->
            require(m.id.isNotBlank()&&(m.bytes==null||m.bytes>=0))
            require(m.sha256==null||sha(m.sha256)!=null)
            val mv=values("url" to m.url,"name" to m.name,"mime" to m.mime,"bytes" to m.bytes,"sha" to sha(m.sha256),
                "method" to m.method,"metadata" to m.metadata,"relative_path" to m.relativePath,"destination" to m.destinationModule,
                "ordinal" to ordinal,"version" to memberVersion(m),"active" to true,"eligible_auto" to (automatic&&eligible(db,effective,m,false)))
            if(db.update("members",mv,"work_id=? AND id=?",arrayOf(w.id,m.id))==0){
                mv.put("work_id",w.id);mv.put("id",m.id);db.insertOrThrow("members",null,mv)
            }
        }
        // A claim's revision is immutable while retrieving; changed discovery
        // cannot commit over a new source revision. Same-version writes remain.
        if(previousRevision!=null&&previousRevision!=revision){
            db.delete("claims","work_id=?",arrayOf(w.id));refreshStaging(db,w.id)
        }
    }
    fun works(module:String?=null,sourceId:String?=null,query:String?=null,limit:Int=100,offset:Int=0):List<Work> {
        require(limit>0&&offset>=0)
        val where=ArrayList<String>();val args=ArrayList<String>()
        if(module!=null){where.add("w.module=?");args.add(module)}
        if(sourceId!=null){where.add("w.source_id=?");args.add(sourceId)}
        val hasQuery=!query.isNullOrBlank()
        if(hasQuery){
            // Treat syntax and punctuation as user text, never raw MATCH
            // operators; prefix search on each actual Unicode token.
            val tokens=Regex("[\\p{L}\\p{N}\\p{M}]+").findAll(query.orEmpty()).map{it.value}.toList()
            if(tokens.isEmpty())return emptyList()
            where.add("works_search MATCH ?")
            args.add(tokens.joinToString(" "){ "\"${it}*\"" })
        }
        val db=readableDatabase
        return this.query(db,"SELECT w.* FROM works w"+(if(hasQuery)" JOIN works_search ON works_search.docid=w.rowid" else "")+
            (if(where.isEmpty())"" else " WHERE "+where.joinToString(" AND "))+
            " ORDER BY w.changed DESC,w.id LIMIT ? OFFSET ?",args+listOf(limit.toString(),offset.toString())){work(db,it)}
    }
    fun hasIdentity(identity:String,edition:String,module:String):Boolean=query(readableDatabase,
        "SELECT id FROM works WHERE identity=? AND edition=? AND module=? LIMIT 1",listOf(identity,edition,module)){it.s("id")}.isNotEmpty()
    fun identityWorks(identity:String,edition:String,module:String):List<Work>{
        val db=readableDatabase
        return query(db,"SELECT * FROM works WHERE identity=? AND edition=? AND module=? ORDER BY changed DESC,id",
            listOf(identity,edition,module)){work(db,it)}
    }
    fun work(workId:String):Work? = query(readableDatabase,"SELECT * FROM works WHERE id=?",listOf(workId)){work(readableDatabase,it)}.singleOrNull()
    fun select(workId:String,memberIds:List<String>?=null)=tx{db->
        val w=query(db,"SELECT * FROM works WHERE id=?",listOf(workId)){work(db,it)}.single()
        if(memberIds==null){
            db.update("works",values("explicit" to true,"removed" to false,"retry_at" to 0L),"id=?",arrayOf(workId))
            // A direct selection can override a previous work removal, but
            // an independent removed original requires deliberate restore.
            db.update("members",values("explicit" to true),"work_id=? AND active=1",arrayOf(workId))
            if(w.module in setOf("Books","Games")){
                val related=query(db,"SELECT * FROM works WHERE identity=? AND module=? AND id<>? AND auto_allowed=1",
                    listOf(w.identity,w.module,w.id)){work(db,it)}
                for(candidate in related)for(m in candidate.members)
                    db.update("members",values("eligible_auto" to eligible(db,candidate.copy(explicit=false),m,false)),
                        "work_id=? AND id=?",arrayOf(candidate.id,m.id))
            }
        }else{
            require(memberIds.isNotEmpty()&&memberIds.all{id->w.members.any{it.id==id}})
            memberIds.forEach{id->db.update("members",values("explicit" to true),"work_id=? AND id=?",arrayOf(workId,id))}
            db.update("works",values("removed" to false,"retry_at" to 0L),"id=?",arrayOf(workId))
        }
        Unit
    }
    /** Maintenance must be evidence-bound to the same exact previously
     * selected title and a verified compatible subsequent variant. */
    private fun maintained(db:SQLiteDatabase,w:Work):Boolean{
        val meta=json(w.metadata)
        if(!meta.optBoolean("compatibleUpdate")&&w.module=="Games")return false
        return query(db,"SELECT id FROM works WHERE identity=? AND module=? AND explicit=1 AND removed=0 LIMIT 1",
            listOf(w.identity,w.module)){it.s("id")}.isNotEmpty()
    }
    private fun preference(w:Work)= json(w.metadata).let{m->
        // The adapter may provide a decision from actual preference evidence.
        // No automatic acquisition or external likes manufacture this evidence.
        if(m.has("preferenceEligible"))m.optBoolean("preferenceEligible")
        else w.score?.let{it>=70}==true
    }
    private fun eligible(db:SQLiteDatabase,w:Work,m:Member,explicit:Boolean):Boolean{
        val module=m.destinationModule?:w.module
        if(explicit||w.explicit)return true
        if(module=="Games")return w.module=="Games"&&maintained(db,w)
        return when(module){
            "Artworks"-> w.followed||w.required||json(w.metadata).optBoolean("platformRecommendation")
            "Cosplays"->true
            "Porn","Hentai"->w.required||preference(w)
            "Books"->w.required||maintained(db,w)||preference(w)
            "Audio"->!w.kind.equals("audiobook",true)&&preference(w)
            "3D Assets"->json(w.metadata).optBoolean("marginalStorageAcceptable")||preference(w)
            "Torrents"->false
            else->when(query(db,"SELECT policy FROM modules WHERE name=?",listOf(module)){it.s("policy")}.singleOrNull()){
                "exhaustive"->true;"preference"->preference(w);"storage-aware"->json(w.metadata).optBoolean("marginalStorageAcceptable")||preference(w)
                else->false
            }
        }
    }

    private data class MemberState(val id:String,val version:String,val explicit:Boolean,val removed:Boolean,val verified:Boolean)
    private fun states(db:SQLiteDatabase,id:String):Map<String,MemberState> = query(db,
        """SELECT m.id,m.version,m.explicit,m.removed,
            CASE WHEN EXISTS(SELECT 1 FROM bindings b WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version)
                AND NOT EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id
                    WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version AND o.valid=0)
                THEN 1 ELSE 0 END AS verified,
            CASE WHEN r.sha IS NOT NULL THEN 1 ELSE 0 END AS removed_exact
            FROM members m LEFT JOIN observed_originals a ON a.work_id=m.work_id AND a.member_id=m.id AND a.version=m.version
            LEFT JOIN removed_originals r ON r.sha=COALESCE(m.sha,a.sha) AND r.bytes=COALESCE(m.bytes,a.bytes)
            WHERE m.work_id=? AND m.active=1""",listOf(id)){
        MemberState(it.s("id"),it.s("version"),it.b("explicit"),it.b("removed")||it.b("removed_exact"),it.b("verified"))
    }.associateBy{it.id}
    private data class WorkStatus(val removed:Boolean,val complete:Boolean,val error:String?,val retryAt:Long,val staged:Long)
    fun status(workId:String):Status{
        val db=readableDatabase
        val w=query(db,"SELECT removed,inventory,error,retry_at,staged_bytes FROM works WHERE id=?",listOf(workId)){
            WorkStatus(it.b("removed"),it.b("inventory"),it.optional("error"),it.n("retry_at"),it.n("staged_bytes"))
        }.singleOrNull()?:return Status("unknown",0,0)
        val states=states(db,workId)
        val verified=states.values.count{it.verified&&!it.removed}
        val live=query(db,"SELECT token FROM claims WHERE work_id=? AND expires>? ",listOf(workId,System.currentTimeMillis().toString())){it.s("token")}.isNotEmpty()
        val state=when{
            w.removed->"removed"
            live->"in-progress"
            w.complete&&states.isNotEmpty()&&verified==states.size->"complete"
            verified>0->"partial"
            states.values.any{it.removed}->"removed"
            else->"missing"
        }
        return Status(state,states.size,verified,w.error,w.retryAt,w.staged,w.complete)
    }

    private fun expire(db:SQLiteDatabase,now:Long){db.delete("claims","expires<=?",arrayOf(now.toString()))}
    fun claim(module:String,worker:String,leaseMs:Long):Claim?{
        require(worker.isNotBlank()&&leaseMs>0)
        val now=System.currentTimeMillis()
        tx{db->expire(db,now)}
        // Discover candidate IDs outside the shared write transaction.
        // Each candidate is then rechecked and claimed by one short CAS.
        val sql="""SELECT w.id FROM works w JOIN sources s ON s.id=w.source_id AND s.module=w.module
            LEFT JOIN claims c ON c.work_id=w.id WHERE w.module=? AND w.removed=0 AND w.retry_at<=? AND c.token IS NULL
            AND NOT EXISTS(SELECT 1 FROM claims cc WHERE cc.identity=w.identity AND cc.edition=w.edition)
            AND EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1 AND m.removed=0
                AND (w.explicit=1 OR m.explicit=1 OR (s.enabled=1 AND w.auto_allowed=1 AND m.eligible_auto=1))
                AND NOT EXISTS(SELECT 1 FROM removed_originals r WHERE
                    (r.sha=m.sha AND r.bytes=m.bytes) OR EXISTS(SELECT 1 FROM observed_originals a
                      WHERE a.work_id=m.work_id AND a.member_id=m.id AND a.version=m.version AND a.sha=r.sha AND a.bytes=r.bytes))
                AND (NOT EXISTS(SELECT 1 FROM bindings b WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version)
                    OR EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id
                        WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version AND o.valid=0)))
            ORDER BY CASE WHEN w.explicit=1 OR EXISTS(SELECT 1 FROM members chosen
                WHERE chosen.work_id=w.id AND chosen.active=1 AND chosen.explicit=1 AND chosen.removed=0)
                THEN 1 ELSE 0 END DESC,w.staged_bytes DESC,w.required DESC,w.changed,w.id LIMIT ? OFFSET ?"""
        var offset=0
        while(true){
            val candidates=query(readableDatabase,sql,listOf(module,now.toString(),"32",offset.toString())){it.s("id")}
            if(candidates.isEmpty())return null
            for(id in candidates){
                val claim=tryClaim(module,worker,leaseMs,id)
                if(claim!=null)return claim
            }
            if(candidates.size<32)return null
            offset=Math.addExact(offset,candidates.size)
        }
    }
    private fun tryClaim(module:String,worker:String,leaseMs:Long,id:String):Claim?=tx{db->
            val now=System.currentTimeMillis()
            expire(db,now)
            val (w,revision)=query(db,"""SELECT w.* FROM works w LEFT JOIN claims c ON c.work_id=w.id
                WHERE w.id=? AND w.module=? AND w.removed=0 AND w.retry_at<=? AND c.token IS NULL""",
                listOf(id,module,now.toString())){work(db,it) to it.s("revision")}.singleOrNull()?:return@tx null
            val current=states(db,w.id)
            val src=query(db,"SELECT * FROM sources WHERE id=? AND module=?",listOf(w.sourceId,w.module),::source).single()
            val flags=json(src.metadata)
            val auto=src.enabled&&(!flags.optBoolean("transient")||flags.optBoolean("autonomous"))&&
                query(db,"SELECT auto_allowed FROM works WHERE id=?",listOf(w.id)){it.b("auto_allowed")}.single()
            val allowed=w.members.filter{m->current[m.id]?.let{!it.removed&&(it.explicit||w.explicit||auto&&eligible(db,w,m,false))}==true}
            val missing=allowed.filter{current.getValue(it.id).verified.not()}
            if(missing.isEmpty())return@tx null
            val joined=query(db,"SELECT token FROM claims WHERE identity=? AND edition=?",listOf(w.identity,w.edition)){it.s("token")}
            if(joined.isNotEmpty())return@tx null
            val busy=missing.filter{m->val hash=sha(m.sha256)
                hash!=null&&m.bytes!=null&&query(db,"SELECT token FROM claim_members WHERE sha=? AND bytes=? LIMIT 1",listOf(hash,m.bytes.toString())){it.s("token")}.isNotEmpty()}.map{it.id}.toSet()
            val independent=w.module in setOf("Artworks","Cosplays")&&allowed.all{it.method=="direct"}&&
                !json(w.metadata).optBoolean("requiresCompleteAssembly")
            val claimable=if(busy.isEmpty())allowed else if(independent)allowed.filter{it.id !in busy} else emptyList()
            if(claimable.none{current.getValue(it.id).verified.not()})return@tx null
            val token=UUID.randomUUID().toString();val expiry=Math.addExact(now,leaseMs)
            db.insertOrThrow("claims",null,values("work_id" to w.id,"token" to token,"worker" to worker,
                "module" to module,"revision" to revision,"expires" to expiry,"identity" to w.identity,"edition" to w.edition))
            for(m in claimable){
                db.insertOrThrow("claim_members",null,values("token" to token,"member_id" to m.id,
                    "version" to current.getValue(m.id).version,"sha" to sha(m.sha256),"bytes" to m.bytes))
            }
            Claim(w.copy(members=claimable,completeInventory=w.completeInventory&&claimable.size==w.members.size),src,token,expiry)
    }
    private fun isCurrent(db:SQLiteDatabase,c:Claim):Boolean=
        query(db,"""SELECT c.token FROM claims c JOIN works w ON w.id=c.work_id
            WHERE c.work_id=? AND c.token=? AND c.expires>? AND c.revision=w.revision AND w.removed=0""",
            listOf(c.work.id,c.token,System.currentTimeMillis().toString())){it.s("token")}.isNotEmpty()
    fun isCurrent(claim:Claim)=isCurrent(readableDatabase,claim)
    fun renew(claim:Claim,leaseMs:Long):Boolean=tx{db->
        require(leaseMs>0);if(!isCurrent(db,claim))false else
            db.update("claims",values("expires" to Math.addExact(System.currentTimeMillis(),leaseMs)),"token=?",arrayOf(claim.token))==1
    }
    fun release(claim:Claim,retryAt:Long=0,error:String?=null)=tx{db->
        if(isCurrent(db,claim)){
            db.update("works",values("retry_at" to retryAt,"error" to error),"id=?",arrayOf(claim.work.id))
            db.delete("claims","token=?",arrayOf(claim.token))
        }
        Unit
    }
    fun memberReceipt(workId:String,memberId:String):Receipt?=memberReceipts(workId,memberId).singleOrNull()
    fun memberReceipts(workId:String,memberId:String):List<Receipt> {
        val db=readableDatabase
        if(states(db,workId)[memberId]?.let{it.verified&&!it.removed}!=true)return emptyList()
        return query(db,"""SELECT o.* FROM members m JOIN bindings b ON b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version
            JOIN objects o ON o.id=b.object_id WHERE m.work_id=? AND m.id=? AND m.active=1 AND m.removed=0 AND o.valid=1
            ORDER BY o.id""",listOf(workId,memberId),::receipt)
    }
    fun memberReceiptMetadata(workId:String,memberId:String):String?=query(readableDatabase,
        """SELECT b.metadata FROM members m JOIN bindings b ON b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version
            JOIN objects o ON o.id=b.object_id WHERE m.work_id=? AND m.id=? AND m.active=1 AND m.removed=0 AND o.valid=1""",
        listOf(workId,memberId)){it.s("metadata")}.singleOrNull()
    fun previousMemberReceipt(workId:String,memberId:String):Receipt?=query(readableDatabase,
        """SELECT o.* FROM bindings b JOIN objects o ON o.id=b.object_id
            WHERE b.work_id=? AND b.member_id=? AND o.valid=1 ORDER BY b.verified_at DESC LIMIT 1""",
        listOf(workId,memberId),::receipt).singleOrNull()
    fun previousMemberReceiptMetadata(workId:String,memberId:String):String?=query(readableDatabase,
        """SELECT b.metadata FROM bindings b JOIN objects o ON o.id=b.object_id
            WHERE b.work_id=? AND b.member_id=? AND o.valid=1 ORDER BY b.verified_at DESC LIMIT 1""",
        listOf(workId,memberId)){it.s("metadata")}.singleOrNull()
    fun lookupReceipt(sha256:String,bytes:Long,module:String):Receipt? {
        val hash=sha(sha256)?:return null
        if(isRemovedOriginal(hash,bytes))return null
        return query(readableDatabase,"SELECT o.* FROM objects o JOIN object_modules om ON om.object_id=o.id WHERE o.sha=? AND o.bytes=? AND om.module=? AND o.valid=1 ORDER BY o.verified_at DESC LIMIT 1",
            listOf(hash,bytes.toString(),module),::receipt).singleOrNull()
    }
    fun stage(claim:Claim,memberId:String,path:String,sha:String,bytes:Long)=stage(claim,memberId,Stage(path,bytes,sha))
    fun stage(claim:Claim,memberId:String,stage:Stage)=tx{db->
        require(isCurrent(db,claim)&&stage.bytes>0&&sha(stage.sha256)!=null&&stage.path.isNotBlank())
        val member=claim.work.members.single{it.id==memberId}
        require(member.bytes==null||member.bytes==stage.bytes)
        require(member.sha256==null||member.sha256.equals(stage.sha256,true))
        val version=query(db,"SELECT version FROM claim_members WHERE token=? AND member_id=?",listOf(claim.token,memberId)){it.s("version")}.single()
        val observed=values("work_id" to claim.work.id,"member_id" to memberId,"version" to version,
            "sha" to stage.sha256.lowercase(),"bytes" to stage.bytes)
        val old=query(db,"SELECT sha,bytes FROM observed_originals WHERE work_id=? AND member_id=? AND version=?",
            listOf(claim.work.id,memberId,version)){it.s("sha") to it.n("bytes")}.singleOrNull()
        require(old==null||old==(stage.sha256.lowercase() to stage.bytes)){
            "Original bytes changed without a new source revision; reconcile the source inventory first"
        }
        db.insertWithOnConflict("observed_originals",null,observed,SQLiteDatabase.CONFLICT_IGNORE)
        db.update("claim_members",values("sha" to stage.sha256.lowercase(),"bytes" to stage.bytes),
            "token=? AND member_id=?",arrayOf(claim.token,memberId))
        db.insertWithOnConflict("stages",null,values("work_id" to claim.work.id,"member_id" to memberId,"version" to version,
            "path" to stage.path,"bytes" to stage.bytes,"sha" to stage.sha256.lowercase()),SQLiteDatabase.CONFLICT_REPLACE)
        refreshStaging(db,claim.work.id)
        Unit
    }
    fun staged(workId:String,memberId:String):Stage? = query(readableDatabase,
        """SELECT s.* FROM stages s JOIN members m ON m.work_id=s.work_id AND m.id=s.member_id AND m.version=s.version
            WHERE m.work_id=? AND m.id=? AND m.active=1""",listOf(workId,memberId)){Stage(it.s("path"),it.n("bytes"),it.s("sha"))}.singleOrNull()
    fun clearStage(claim:Claim,memberId:String)=tx{db->
        require(isCurrent(db,claim))
        db.delete("stages","work_id=? AND member_id=?",arrayOf(claim.work.id,memberId))
        refreshStaging(db,claim.work.id)
        Unit
    }
    /** Caller must verify the exact remote object and Library admission before
     * invoking. Multiple members may belong to one verified complete package. */
    fun recordReceipt(claim:Claim,memberIds:List<String>,receipt:Receipt,metadata:String="{}")=
        recordOutputs(claim,listOf(Published(memberIds,receipt,metadata)))
    /** Atomically attach every verified output of each represented member.
     * An archive that expands into many outputs is never partially admitted. */
    fun recordOutputs(claim:Claim,outputs:List<Published>)=tx{db->
        require(isCurrent(db,claim)&&outputs.isNotEmpty())
        val current=states(db,claim.work.id)
        val allIds=outputs.flatMap{it.memberIds}.toSet()
        require(allIds.isNotEmpty())
        val versions=allIds.associateWith{id->
            val version=query(db,"SELECT version FROM claim_members WHERE token=? AND member_id=?",listOf(claim.token,id)){it.s("version")}.single()
            require(current[id]?.let{!it.removed&&it.version==version}==true)
            version
        }
        // Replace the previous mapping only after every output has actually
        // been verified by the publication caller. SQL rollback preserves it
        // if any validation or insert fails.
        versions.forEach{(id,version)->db.delete("bindings","work_id=? AND member_id=? AND version=?",arrayOf(claim.work.id,id,version))}
        for(output in outputs){
            val receipt=output.receipt;val memberIds=output.memberIds
            require(memberIds.isNotEmpty()&&memberIds.distinct().size==memberIds.size)
            require(receipt.account.isNotBlank()&&receipt.remoteId>0&&receipt.path.isNotBlank()&&receipt.bytes>0&&
                sha(receipt.sha256)!=null&&receipt.checksum.isNotBlank())
            val selected=memberIds.map{id->claim.work.members.single{it.id==id}}
            val module=selected.map{it.destinationModule?:claim.work.module}.distinct().single()
            val hash=receipt.sha256.lowercase();val now=System.currentTimeMillis()
            val key=listOf(receipt.account,receipt.remoteId.toString(),hash,receipt.bytes.toString())
            val found=query(db,"SELECT id FROM objects WHERE account=? AND remote_id=? AND sha=? AND bytes=?",key){it.n("id")}.singleOrNull()
            val v=values("account" to receipt.account,"path" to receipt.path,"remote_id" to receipt.remoteId,"bytes" to receipt.bytes,
                "sha" to hash,"checksum" to receipt.checksum,"module" to module,"verified_at" to now,"valid" to true)
            val objectId=if(found==null)db.insertOrThrow("objects",null,v)else{db.update("objects",v,"id=?",arrayOf(found.toString()));found}
            db.insertWithOnConflict("object_modules",null,values("object_id" to objectId,"module" to module),SQLiteDatabase.CONFLICT_IGNORE)
            for(m in selected){
                db.insertWithOnConflict("bindings",null,values("work_id" to claim.work.id,"member_id" to m.id,"version" to versions.getValue(m.id),
                    "object_id" to objectId,"verified_at" to now,"metadata" to output.metadata),SQLiteDatabase.CONFLICT_IGNORE)
            }
        }
        Unit
    }
    fun finish(claim:Claim):Boolean=tx{db->
        if(!isCurrent(db,claim))return@tx false
        val current=states(db,claim.work.id)
        val all=claim.work.members.all{current[it.id]?.let{s->s.verified&&!s.removed}==true}
        if(all){
            db.update("works",values("error" to null,"retry_at" to 0L),"id=?",arrayOf(claim.work.id))
            db.delete("claims","token=?",arrayOf(claim.token))
        }
        all&&claim.work.completeInventory&&current.values.all{it.verified&&!it.removed}
    }
    fun forgetReceipt(receipt:Receipt)=tx{db->
        // Failed re-verification marks evidence uncertain/missing, not a
        // deliberate owner removal. Never create a reacquisition prohibition.
        db.update("objects",values("valid" to false),"account=? AND remote_id=? AND sha=? AND bytes=?",
            arrayOf(receipt.account,receipt.remoteId.toString(),receipt.sha256.lowercase(),receipt.bytes.toString()))
        Unit
    }
    fun isRemovedOriginal(sha256:String,bytes:Long):Boolean{
        val hash=sha(sha256)?:return false
        return query(readableDatabase,"SELECT sha FROM removed_originals WHERE sha=? AND bytes=?",
            listOf(hash,bytes.toString())){it.s("sha")}.isNotEmpty()
    }
    fun markRemoved(workId:String,memberId:String?=null)=tx{db->
        if(memberId==null)db.update("works",values("removed" to true),"id=?",arrayOf(workId))
        val filter="work_id=?"+if(memberId==null)""else " AND id=?"
        val args=listOfNotNull(workId,memberId)
        val members=query(db,"""SELECT COALESCE(m.sha,a.sha) AS sha,COALESCE(m.bytes,a.bytes) AS bytes
            FROM members m LEFT JOIN observed_originals a ON a.work_id=m.work_id AND a.member_id=m.id AND a.version=m.version
            WHERE m.$filter""".replace(" AND id="," AND m.id="),args){it.optional("sha") to it.number("bytes")}
        db.update("members",values("removed" to true),filter,args.toTypedArray())
        for((hash,bytes) in members)if(hash!=null&&bytes!=null)
            db.insertWithOnConflict("removed_originals",null,values("sha" to hash,"bytes" to bytes,"created" to System.currentTimeMillis()),SQLiteDatabase.CONFLICT_IGNORE)
        db.delete("claims","work_id=?",arrayOf(workId))
        Unit
    }
    fun restoreRemoved(workId:String,memberId:String?=null)=tx{db->
        val filter="work_id=?"+if(memberId==null)""else " AND id=?"
        val args=listOfNotNull(workId,memberId)
        val removed=query(db,"""SELECT COALESCE(m.sha,a.sha) AS sha,COALESCE(m.bytes,a.bytes) AS bytes
            FROM members m LEFT JOIN observed_originals a ON a.work_id=m.work_id AND a.member_id=m.id AND a.version=m.version
            WHERE m.$filter""".replace(" AND id="," AND m.id="),args){it.optional("sha") to it.number("bytes")}
        for((hash,bytes) in removed)if(hash!=null&&bytes!=null)
            db.delete("removed_originals","sha=? AND bytes=?",arrayOf(hash,bytes.toString()))
        db.update("members",values("removed" to false,"explicit" to true),filter,args.toTypedArray())
        db.update("works",values("removed" to false,"retry_at" to 0L),"id=?",arrayOf(workId))
        Unit
    }
    /** Apply only after a deliberate remote removal has been confirmed.
     * Preserve every old binding for provenance, but exclude the deleted
     * object and remember the associated logical original(s). */
    fun markRemovedRemote(account:String,remoteId:Long,sha256:String?=null,bytes:Long?=null)=tx{db->
        require(account.isNotBlank()&&remoteId>0&&(sha256==null||sha(sha256)!=null))
        val filter="account=? AND remote_id=? AND valid=1"+(if(sha256!=null)" AND sha=?" else "")+
            (if(bytes!=null)" AND bytes=?" else "")
        val args=listOfNotNull(account,remoteId.toString(),sha(sha256),bytes?.toString())
        val ids=query(db,"SELECT id FROM objects WHERE $filter",args){it.n("id")}
        for(objectId in ids){
            val affected=query(db,"""SELECT DISTINCT m.work_id,m.id,COALESCE(m.sha,a.sha) AS sha,COALESCE(m.bytes,a.bytes) AS bytes FROM bindings b JOIN members m
                ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
                LEFT JOIN observed_originals a ON a.work_id=m.work_id AND a.member_id=m.id AND a.version=m.version
                WHERE b.object_id=? AND m.active=1""",listOf(objectId.toString())){
                listOf(it.s("work_id"),it.s("id"),it.optional("sha"),it.number("bytes")?.toString())
            }
            db.update("objects",values("valid" to false),"id=?",arrayOf(objectId.toString()))
            for(row in affected){
                val workId=checkNotNull(row[0]);val id=checkNotNull(row[1])
                db.update("members",values("removed" to true),"work_id=? AND id=?",arrayOf(workId,id))
                val hash=row[2];val size=row[3]?.toLongOrNull()
                if(hash!=null&&size!=null)db.insertWithOnConflict("removed_originals",null,
                    values("sha" to hash,"bytes" to size,"created" to System.currentTimeMillis()),SQLiteDatabase.CONFLICT_IGNORE)
                db.delete("claims","work_id=?",arrayOf(workId))
            }
        }
        Unit
    }
    /** Exact remote identity remains stable across Library rename and move. */
    fun moved(account:String,remoteId:Long,sha256:String,bytes:Long,path:String)=tx{db->
        require(path.isNotBlank()&&sha(sha256)!=null)
        db.update("objects",values("path" to path),"account=? AND remote_id=? AND sha=? AND bytes=?",
            arrayOf(account,remoteId.toString(),sha256.lowercase(),bytes.toString()))
        Unit
    }
    fun putObjective(objective:Objective){
        require(objective.id.isNotBlank()&&objective.subject.isNotBlank()&&objective.module.isNotBlank())
        writableDatabase.insertWithOnConflict("objectives",null,values("id" to objective.id,"module" to objective.module,
            "subject" to objective.subject,"aliases" to JSONArray(objective.aliases).toString(),"scope" to objective.scope,
            "action" to objective.action,"metadata" to objective.metadata,"enabled" to objective.enabled,"updated" to System.currentTimeMillis()),
            SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun objectives(module:String?=null):List<Objective> = query(readableDatabase,"SELECT * FROM objectives"+
        (if(module==null)""else " WHERE module=?")+" ORDER BY updated DESC",listOfNotNull(module)){
        val a=JSONArray(it.s("aliases"))
        Objective(it.s("id"),it.s("module"),it.s("subject"),(0 until a.length()).map(a::getString),it.s("scope"),it.s("action"),it.s("metadata"),it.b("enabled"))
    }
    fun recordMarker(sourceId:String,workId:String,observed:String?,attempted:String?)=tx{db->
        if(db.update("source_markers",values("observed" to observed,"attempted" to attempted,"updated" to System.currentTimeMillis()),
                "source_id=? AND work_id=?",arrayOf(sourceId,workId))==0)
            db.insertOrThrow("source_markers",null,values("source_id" to sourceId,"work_id" to workId,"observed" to observed,
                "attempted" to attempted,"updated" to System.currentTimeMillis()))
        Unit
    }
    fun completedMarker(sourceId:String,workId:String):Boolean=query(readableDatabase,
        """SELECT c.work_id FROM completed_markers c JOIN works w ON w.id=c.work_id AND w.revision=c.revision
            WHERE c.source_id=? AND c.work_id=?""",listOf(sourceId,workId)){it.s("work_id")}.singleOrNull()!=null
    /** Call on observed successful external reconciliation, not merely when
     * the local work is complete. A changed inventory has another revision. */
    fun markCompletedMarker(sourceId:String,workId:String)=tx{db->
        val revision=query(db,"SELECT revision FROM works WHERE id=? AND source_id=? AND module='Artworks' AND inventory=1 AND removed=0",
            listOf(workId,sourceId)){it.s("revision")}.single()
        val current=states(db,workId)
        require(current.isNotEmpty()&&current.values.all{it.verified&&!it.removed})
        db.insertWithOnConflict("completed_markers",null,values("source_id" to sourceId,"work_id" to workId,
            "revision" to revision,"updated" to System.currentTimeMillis()),SQLiteDatabase.CONFLICT_IGNORE)
        Unit
    }
    fun completeArtworkMarkers(limit:Int):List<Work>{
        require(limit>0)
        val db=readableDatabase
        return query(db,"""SELECT w.* FROM works w
            WHERE w.module='Artworks' AND w.inventory=1 AND w.removed=0
            AND NOT EXISTS(SELECT 1 FROM completed_markers c WHERE c.work_id=w.id AND c.source_id=w.source_id AND c.revision=w.revision)
            AND EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1)
            AND NOT EXISTS(SELECT 1 FROM members m WHERE m.work_id=w.id AND m.active=1 AND
                (m.removed=1 OR EXISTS(SELECT 1 FROM removed_originals r WHERE
                    (r.sha=m.sha AND r.bytes=m.bytes) OR EXISTS(SELECT 1 FROM observed_originals a
                      WHERE a.work_id=m.work_id AND a.member_id=m.id AND a.version=m.version AND a.sha=r.sha AND a.bytes=r.bytes)) OR
                 NOT EXISTS(SELECT 1 FROM bindings b WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version) OR
                 EXISTS(SELECT 1 FROM bindings b JOIN objects o ON o.id=b.object_id
                    WHERE b.work_id=m.work_id AND b.member_id=m.id AND b.version=m.version AND o.valid=0)))
            ORDER BY w.changed,w.id LIMIT ?""",listOf(limit.toString())){work(db,it)}
    }
    /** Retain legacy records as migration evidence, not proof of owned bytes. */
    fun rememberMigration(origin:String,recordId:String,metadata:String):Boolean =
        writableDatabase.insertWithOnConflict("migration_records",null,values("origin" to origin,"record_id" to recordId,
            "metadata" to metadata),SQLiteDatabase.CONFLICT_IGNORE)!=-1L
    fun migrationRecord(origin:String,recordId:String):String?=query(readableDatabase,
        "SELECT metadata FROM migration_records WHERE origin=? AND record_id=?",listOf(origin,recordId)){it.s("metadata")}.singleOrNull()
    data class Destination(val account:String,val path:String,val remoteId:Long)
    fun putDestination(module:String,scope:String,destination:Destination){
        require(destination.account.isNotBlank()&&destination.path.isNotBlank()&&destination.remoteId>0)
        writableDatabase.insertWithOnConflict("destination_bindings",null,values("module" to module,"scope" to scope,
            "account" to destination.account,"path" to destination.path,"remote_id" to destination.remoteId),SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun destination(module:String,scope:String):Destination?=query(readableDatabase,
        "SELECT * FROM destination_bindings WHERE module=? AND scope=?",listOf(module,scope)){Destination(it.s("account"),it.s("path"),it.n("remote_id"))}.singleOrNull()
}
