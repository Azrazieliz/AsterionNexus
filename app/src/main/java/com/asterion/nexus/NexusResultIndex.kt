package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import java.io.InterruptedIOException
import java.util.Locale
import org.json.JSONObject

/**
 * Library projection of immutable result receipts. Only locators and literal
 * search metadata: never register a second original, stage private model or
 * training bytes, or convert an observation to an issued Knowledge file.
 * Every visible hit is rejoined to the current receipt and file extent.
 */
internal object NexusResultIndex {
    private val p = NexusCorpusProtocol
    private val generation = java.util.concurrent.atomic.AtomicLong(0)
    @Volatile private var reconciled = -1L
    private val warmLock = Any()

    data class Ref(
        val key:String,val group:String,val id:String,val asset:String,val profile:String,
        val title:String,val mime:String,val bytes:Long,val created:Long,val sha:String,
        val revision:String,val project:String?
    ){
        val knowledge:Boolean get()=key.startsWith("k:")
        val producer:String get()=if(knowledge)"E09" else profile
        val search:String get()=listOf(title,profile,NexusInitialBaselines.profiles[profile].orEmpty(),
            mime,revision,sha).joinToString(" ").lowercase(Locale.ROOT)
    }
    /** One keyset anchor is sufficient in both directions. Never retain a
     * page stack proportional to browsing depth in Android's state bundle. */
    data class Cursor(val ceiling:Long,val created:Long,val key:String,val newer:Boolean=false){
        fun encode(scope:String)=listOf(scope,ceiling,created,if(newer)1 else 0,key).joinToString("|")
        companion object{
            fun decode(scope:String,value:String):Cursor?{
                val pieces=value.split('|',limit=5)
                if(pieces.size!=5||pieces[0]!=scope||pieces[3] !in setOf("0","1"))return null
                val key=pieces[4]
                if(!(key.startsWith("m:")||key.startsWith("k:")))return null
                val ceiling=pieces[1].toLongOrNull()?.takeIf{it>=0L}?:return null
                val created=pieces[2].toLongOrNull()?:return null
                return Cursor(ceiling,created,key,pieces[3]=="1")
            }
        }
    }
    data class Item(val ref:Ref,val media:NexusIntegratedResults.Saved?)
    data class Page(val items:List<Item>,val next:Cursor?,val incomplete:Boolean,val previous:Cursor?=null)
    data class Filter(val project:String?=null,val profile:String?=null,val mediaOnly:Boolean=false,
                      val query:String="",val mime:String="",val minimum:Long?=null,val maximum:Long?=null,
                      val knowledgeOnly:Boolean=false,val uses:String?=null,val proposal:String?=null){
        fun scope():String=p.digest(listOf(project,profile,mediaOnly,query,mime,minimum,maximum,knowledgeOnly,uses,proposal)
            .joinToString(""){value->value?.toString()?.let{it.length.toString()+":"+it}?:"-"})
    }

    fun media(f:NexusIntegratedResults.Saved)=Ref("m:"+f.locator,"m:"+f.id,f.id,f.file,f.profile,
        f.name,f.mime,f.bytes,f.created,f.sha,f.revision,f.project)

    fun knowledge(row:JSONObject):Ref {
        val pin=NexusKnowledgeFiles.binding(row)
        require(pin.profile in NexusInitialBaselines.profiles&&pin.profile.startsWith("K")&&
            pin.bytes>0&&p.sha.matches(pin.sha)&&p.sha.matches(pin.revision))
        val key="k:"+p.digest(pin.namespace)+"/"+pin.sha
        val name=row.optString("title").ifBlank{NexusInitialBaselines.profiles.getValue(pin.profile)+" Knowledge"}
        return Ref(key,key,pin.namespace,pin.sha,pin.profile,name,"application/octet-stream",pin.bytes,
            row.optLong("created"),pin.sha,pin.revision,row.opt("project") as? String)
    }

    private inline fun <T> open(c:Context,action:(SQLiteDatabase)->T):T =
        NexusRegistry(c.applicationContext).retainedResultIndex().use{helper->
            val db=helper.writableDatabase
            db.execSQL("""CREATE TABLE IF NOT EXISTS result_locators(
                ordinal INTEGER PRIMARY KEY AUTOINCREMENT, locator TEXT NOT NULL UNIQUE,
                receipt TEXT NOT NULL, owner TEXT NOT NULL, asset TEXT NOT NULL, profile TEXT NOT NULL,
                title TEXT NOT NULL, mime TEXT NOT NULL, bytes INTEGER NOT NULL CHECK(bytes>0), created INTEGER NOT NULL,
                sha TEXT NOT NULL, revision TEXT NOT NULL, project TEXT, terms TEXT NOT NULL)""")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_result_receipts ON result_locators(receipt)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_recent_results ON result_locators(created DESC,locator)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_project_results ON result_locators(project,created DESC,locator)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_specialist_results ON result_locators(profile,created DESC,locator)")
            // The empty dependency marks a fully indexed Knowledge receipt,
            // including one with no parents. Migrate existing locators lazily.
            db.execSQL("""CREATE TABLE IF NOT EXISTS result_knowledge_edges(
                child TEXT NOT NULL,parent_sha TEXT NOT NULL,PRIMARY KEY(child,parent_sha))""")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_result_parent ON result_knowledge_edges(parent_sha,child)")
            action(db)
        }

    private fun dependencies(row:JSONObject):Set<String>{
        return buildSet{
            // A prefixed key cannot collide with a native parent's bare SHA.
            NexusProposal.origin(row)?.let{add("proposal:"+it)}
            val pins=row.optJSONArray("pins")?:return@buildSet
            for(i in 0 until pins.length()){
                val digest=pins.getJSONObject(i).getString("sha256")
                require(p.sha.matches(digest));add(digest)
            }
        }
    }
    private fun store(c:Context,db:SQLiteDatabase,refs:List<Ref>){
        val dependents=refs.filter{it.knowledge}.associate{ref->
            val row=NexusKnowledgeFiles.resolve(c,ref.id,ref.sha)
            require(knowledge(row)==ref)
            ref.key to dependencies(row)
        }
        db.beginTransactionNonExclusive()
        try{
            for(r in refs){
                db.execSQL("""INSERT OR IGNORE INTO result_locators
                    (locator,receipt,owner,asset,profile,title,mime,bytes,created,sha,revision,project,terms)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                    arrayOf(r.key,r.group,r.id,r.asset,r.profile,r.title,r.mime,r.bytes,r.created,
                        r.sha,r.revision,r.project,r.search))
            }
            for((child,parents) in dependents){
                for(sha in parents+"")db.execSQL(
                    "INSERT OR IGNORE INTO result_knowledge_edges(child,parent_sha) VALUES(?,?)",arrayOf(child,sha))
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    /** Commit only after publication. An interrupted or full index is
     * reconstructible from the two existing journals, never the reverse. */
    fun published(c:Context,read:()->List<Ref>){
        try{
            val rows=read()
            open(c){store(c,it,rows)}
        }catch(_:Exception){generation.incrementAndGet()}
    }

    private fun reconcile(c:Context,db:SQLiteDatabase):Boolean=synchronized(warmLock){
        val version=generation.get()
        if(reconciled==version)return@synchronized true
        var complete=true
        db.compileStatement("""SELECT EXISTS(SELECT 1 FROM result_locators
            WHERE receipt=? AND (locator LIKE 'm:%' OR EXISTS(SELECT 1 FROM result_knowledge_edges
            WHERE child=result_locators.locator AND parent_sha='')))""").use{known->
            fun add(key:String,read:()->List<Ref>){
                known.bindString(1,key)
                if(known.simpleQueryForLong()>0)return
                val refs=try{read()}catch(stop:InterruptedIOException){throw stop}
                catch(_:Exception){complete=false;return}
                require(refs.isNotEmpty()&&refs.all{it.group==key})
                try{store(c,db,refs)}catch(stop:InterruptedIOException){throw stop}
                catch(_:org.json.JSONException){complete=false}
                catch(_:IllegalArgumentException){complete=false}
            }
            NexusIntegratedResults.visitReceipts(c){directory->
                add("m:"+directory.name){NexusIntegratedResults.receiptRows(directory).map(::media)}
            }
            NexusKnowledgeFiles.visitReceipts(c){key,read->add("k:"+key){listOf(knowledge(read()))}}
        }
        if(complete)reconciled=version
        complete
    }

    fun resolve(c:Context,ref:Ref):Item {
        if(ref.knowledge){
            val row=NexusKnowledgeFiles.resolve(c,ref.id,ref.asset)
            require(knowledge(row)==ref)
            NexusKnowledgeFiles.file(c,NexusKnowledgeFiles.binding(row))
            return Item(ref,null)
        }
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
            .appendPath(ref.profile).appendPath(ref.id).appendPath(ref.asset).build()
        val file=NexusIntegratedResults.resolve(c,uri).first
        require(media(file)==ref)
        return Item(ref,file)
    }

    /** Keyset order plus an ordinal fence. Later publications, including
     * those after a wall-clock change, cannot reorder an in-progress page. */
    fun page(c:Context,filter:Filter,after:Cursor?=null,limit:Int=16):Page=open(c){db->
        require(limit in 1..64)
        var incomplete=!reconcile(c,db)
        val ceiling=after?.ceiling?:db.compileStatement("SELECT coalesce(max(ordinal),0) FROM result_locators")
            .use{it.simpleQueryForLong()}
        val conditions=mutableListOf("ordinal<=?")
        val args=mutableListOf(ceiling.toString())
        fun where(clause:String,value:String){conditions.add(clause);args.add(value)}
        require(!filter.mediaOnly||(!filter.knowledgeOnly&&filter.uses==null))
        if(filter.mediaOnly)conditions.add("locator LIKE 'm:%'")
        if(filter.knowledgeOnly)conditions.add("locator LIKE 'k:%'")
        filter.uses?.let{parent->
            require(p.sha.matches(parent))
            where("locator IN (SELECT child FROM result_knowledge_edges WHERE parent_sha=?)",parent)
        }
        filter.proposal?.let{fingerprint->
            require(filter.knowledgeOnly&&p.sha.matches(fingerprint))
            where("locator IN (SELECT child FROM result_knowledge_edges WHERE parent_sha=?)","proposal:"+fingerprint)
        }
        filter.profile?.let{where("profile=?",it)}
        filter.project?.let{where("project=?",it)}
        if(filter.mime.isNotEmpty())where("instr(mime,?)=1",filter.mime)
        filter.minimum?.let{where("bytes>=?",it.toString())}
        filter.maximum?.let{where("bytes<=?",it.toString())}
        for(word in filter.query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).distinct()){
            if(word.isNotEmpty())where("instr(terms,?)>0",word)
        }
        val newer=after?.newer==true
        if(after!=null){
            conditions.add(if(newer)"(created>? OR (created=? AND locator<?))" else "(created<? OR (created=? AND locator>?))")
            args.add(after.created.toString());args.add(after.created.toString());args.add(after.key)
        }
        val hits=mutableListOf<Ref>()
        val order=if(newer)"created ASC,locator DESC" else "created DESC,locator ASC"
        val sql="SELECT locator,receipt,owner,asset,profile,title,mime,bytes,created,sha,revision,project "+
            "FROM result_locators WHERE "+conditions.joinToString(" AND ")+
            " ORDER BY $order LIMIT "+(limit+1)
        db.rawQuery(sql,args.toTypedArray()).use{r->
            while(r.moveToNext())hits.add(Ref(r.getString(0),r.getString(1),r.getString(2),r.getString(3),
                r.getString(4),r.getString(5),r.getString(6),r.getLong(7),r.getLong(8),r.getString(9),r.getString(10),
                if(r.isNull(11))null else r.getString(11)))
        }
        val within=hits.take(limit).let{if(newer)it.asReversed() else it}
        val next=if(!newer&&hits.size<=limit)null else within.lastOrNull()?.let{Cursor(ceiling,it.created,it.key)}
        val previous=if(after==null||newer&&hits.size<=limit)null else within.firstOrNull()?.let{Cursor(ceiling,it.created,it.key,true)}
        val results=within.mapNotNull{ref->
            if(Thread.currentThread().isInterrupted)throw InterruptedIOException()
            try{
                val item=resolve(c,ref)
                filter.uses?.let{parent->require(ref.knowledge&&parent in dependencies(NexusKnowledgeFiles.resolve(c,ref.id,ref.sha)))}
                filter.proposal?.let{fingerprint->
                    require(ref.knowledge&&NexusProposal.origin(NexusKnowledgeFiles.resolve(c,ref.id,ref.sha))==fingerprint)
                }
                item
            }catch(stop:InterruptedIOException){throw stop}
            catch(_:Exception){incomplete=true;null}
        }
        Page(results,next,incomplete,previous)
    }
}
