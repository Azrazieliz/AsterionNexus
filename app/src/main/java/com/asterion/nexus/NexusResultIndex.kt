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
                      val knowledgeOnly:Boolean=false,val uses:String?=null,val proposal:String?=null,
                      val observedInput:String?=null){
        fun scope():String {
            val old=listOf(project,profile,mediaOnly,query,mime,minimum,maximum,knowledgeOnly,uses,proposal)
                .joinToString(""){value->value?.toString()?.let{it.length.toString()+":"+it}?:"-"}
            return p.digest(old+(observedInput?.let{"observed-input:"+it}.orEmpty()))
        }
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
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_result_original_sha ON result_locators(sha,locator)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_recent_results ON result_locators(created DESC,locator)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_project_results ON result_locators(project,created DESC,locator)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_specialist_results ON result_locators(profile,created DESC,locator)")
            // The empty dependency marks a fully indexed Knowledge receipt,
            // including one with no parents. Migrate existing locators lazily.
            db.execSQL("""CREATE TABLE IF NOT EXISTS result_knowledge_edges(
                child TEXT NOT NULL,parent_sha TEXT NOT NULL,PRIMARY KEY(child,parent_sha))""")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_result_parent ON result_knowledge_edges(parent_sha,child)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS result_observed_inputs(
                child TEXT PRIMARY KEY,original_sha TEXT NOT NULL)""")
            // Presence records the exact K01 receipt's identity projection,
            // even when an older file contains no canonical identity metadata.
            db.execSQL("""CREATE TABLE IF NOT EXISTS result_character_search(
                child TEXT PRIMARY KEY)""")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_observed_original ON result_observed_inputs(original_sha,child)")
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
        val knowledgeRows=refs.filter{it.knowledge}.associate{ref->
            val row=NexusKnowledgeFiles.resolve(c,ref.id,ref.sha)
            require(knowledge(row)==ref)
            ref.key to row
        }
        val dependents=knowledgeRows.mapValues{(_,row)->dependencies(row)}
        val observed=refs.filter{!it.knowledge&&it.profile=="E08"&&it.mime=="application/json"}.associate{ref->
            val media=checkNotNull(resolve(c,ref).media)
            ref.key to NexusIntegratedResults.observedInput(c,media).orEmpty()
        }
        db.beginTransactionNonExclusive()
        try{
            for(r in refs){
                val characterTerms=if(r.knowledge&&r.profile=="K01")NexusCharacterReceipt.terms(knowledgeRows.getValue(r.key)) else null
                val terms=if(characterTerms==null)r.search else r.search+" "+characterTerms
                db.execSQL("""INSERT OR IGNORE INTO result_locators
                    (locator,receipt,owner,asset,profile,title,mime,bytes,created,sha,revision,project,terms)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                    arrayOf(r.key,r.group,r.id,r.asset,r.profile,r.title,r.mime,r.bytes,r.created,
                        r.sha,r.revision,r.project,terms))
                if(characterTerms!=null){
                    // Preserve ordinal, locator and revision for existing pages.
                    // The index is not the original Knowledge or its receipt.
                    db.execSQL("UPDATE result_locators SET terms=? WHERE locator=?",arrayOf(terms,r.key))
                    db.execSQL("INSERT OR IGNORE INTO result_character_search(child) VALUES(?)",arrayOf(r.key))
                }
            }
            for((child,parents) in dependents){
                for(sha in parents+"")db.execSQL(
                    "INSERT OR IGNORE INTO result_knowledge_edges(child,parent_sha) VALUES(?,?)",arrayOf(child,sha))
            }
            for((child,original) in observed)db.execSQL(
                "INSERT OR IGNORE INTO result_observed_inputs(child,original_sha) VALUES(?,?)",arrayOf(child,original))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    /** Commit only after publication. An interrupted or full index is
     * reconstructible from the two existing journals, never the reverse. */
    fun published(c:Context,read:()->List<Ref>){
        try{
            val rows=read()
            open(c){store(c,it,rows)}
            // Issued Knowledge storage is a Nexus-side outbox obligation,
            // not a new learning operation or another content original.
            runCatching{NexusKnowledgeCloudArchive.offer(c,rows.filter{it.knowledge})}
        }catch(_:Exception){generation.incrementAndGet()}
    }

    private fun reconcile(c:Context,db:SQLiteDatabase):Boolean=synchronized(warmLock){
        val version=generation.get()
        if(reconciled==version)return@synchronized true
        var complete=true
        db.compileStatement("""SELECT EXISTS(SELECT 1 FROM result_locators
            WHERE receipt=? AND ((locator LIKE 'm:%' AND (profile!='E08' OR mime!='application/json' OR
                EXISTS(SELECT 1 FROM result_observed_inputs WHERE child=result_locators.locator)))
                OR (EXISTS(SELECT 1 FROM result_knowledge_edges WHERE child=result_locators.locator AND parent_sha='')
                    AND (profile!='K01' OR EXISTS(SELECT 1 FROM result_character_search WHERE child=result_locators.locator)))))""").use{known->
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

    /** Exact generated raster identity, never title similarity. Only
     * media locators whose actual immutable receipt still agrees qualify. */
    fun exactRaster(c:Context,sha:String):NexusIntegratedResults.Saved?=open(c){db->
        require(p.sha.matches(sha));reconcile(c,db)
        db.rawQuery("""SELECT owner,asset,profile FROM result_locators
            WHERE sha=? AND locator LIKE 'm:%' AND mime='image/png' ORDER BY ordinal""",arrayOf(sha)).use{r->
            while(r.moveToNext()){
                val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
                    .appendPath(r.getString(2)).appendPath(r.getString(0)).appendPath(r.getString(1)).build()
                val saved=runCatching{NexusIntegratedResults.resolve(c,uri).first}.getOrNull()
                if(saved?.sha==sha)return@open saved
            }
            null
        }
    }

    fun resolve(c:Context,ref:Ref,readOnlyResults:Boolean=false):Item {
        if(ref.knowledge){
            val row=NexusKnowledgeFiles.resolve(c,ref.id,ref.asset)
            require(knowledge(row)==ref)
            NexusKnowledgeFiles.file(c,NexusKnowledgeFiles.binding(row))
            return Item(ref,null)
        }
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
            .appendPath(ref.profile).appendPath(ref.id).appendPath(ref.asset).build()
        val file=if(readOnlyResults)NexusGeneratedCloudResult.metadata(c,uri) else NexusIntegratedResults.resolve(c,uri).first
        require(media(file)==ref)
        return Item(ref,file)
    }

    internal fun checkedCursors(ceiling:Long,from:Cursor?,first:Cursor?,last:Cursor?,more:Boolean):Pair<Cursor?,Cursor?>{
        require(listOfNotNull(from,first,last).all{it.ceiling==ceiling})
        if(first==null||last==null){
            // The last link can become empty if permissions changed while
            // browsing. Keep the opposite link rather than stranding the UI.
            val reverse=from?.copy(newer=!from.newer)
            return if(from?.newer==true)reverse to null else null to reverse
        }
        return if(from?.newer==true){
            first.copy(newer=false) to last.takeIf{more}?.copy(newer=true)
        }else{
            last.takeIf{more}?.copy(newer=false) to first.takeIf{from!=null}?.copy(newer=true)
        }
    }

    /** Keyset order plus an ordinal fence. Later publications, including
     * those after a wall-clock change, cannot reorder an in-progress page. */
    /** Monotonic receipt frontier for maintenance, independently of
     * display ordering or unrelated stale/unavailable receipts. */
    internal data class CharacterChange(val ordinal:Long,val namespace:String,val sha:String)
    internal fun characterChanges(c:Context,after:Long,limit:Int,reconcileIndex:Boolean):List<CharacterChange> = open(c){db->
        require(after>=0&&limit>0)
        if(reconcileIndex)reconcile(c,db) // a failed individual receipt does not discard already indexed receipts
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_character_ordinal ON result_locators(profile,ordinal)")
        db.rawQuery("""SELECT ordinal,owner,sha FROM result_locators WHERE profile='K01' AND ordinal>? ORDER BY ordinal LIMIT ?""",
            arrayOf(after.toString(),limit.toString())).use{r->buildList{while(r.moveToNext())add(CharacterChange(r.getLong(0),r.getString(1),r.getString(2)))}}
    }
    /** Independent Creator teaching intake uses the monotonic retained
     * Knowledge publication frontier, not a repeatedly sorted Gallery page. */
    internal data class TeachingChange(val ordinal:Long,val namespace:String,val sha:String,val profile:String)
    internal fun teachingChanges(c:Context,after:Long,limit:Int,reconcileIndex:Boolean):List<TeachingChange> = open(c){db->
        require(after>=0&&limit>0)
        if(reconcileIndex)reconcile(c,db)
        db.rawQuery("""SELECT ordinal,owner,sha,profile FROM result_locators
            WHERE ordinal>? AND profile IN ('K01','K02','K03','K04','K05','K06') AND locator LIKE 'k:%'
            ORDER BY ordinal LIMIT ?""",arrayOf(after.toString(),limit.toString())).use{r->
            buildList{while(r.moveToNext())add(TeachingChange(r.getLong(0),r.getString(1),r.getString(2),r.getString(3)))}}
    }
    fun page(c:Context,filter:Filter,after:Cursor?=null,limit:Int=16,readOnlyResults:Boolean=false):Page=open(c){db->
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
        filter.observedInput?.let{original->
            require(p.sha.matches(original)&&filter.mediaOnly&&filter.profile=="E08")
            where("locator IN (SELECT child FROM result_observed_inputs WHERE original_sha=?)",original)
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
        val order=if(newer)"created ASC,locator DESC" else "created DESC,locator ASC"
        val boundary=if(newer)"(created>? OR (created=? AND locator<?))" else "(created<? OR (created=? AND locator>?))"
        val select="SELECT locator,receipt,owner,asset,profile,title,mime,bytes,created,sha,revision,project "+
            "FROM result_locators WHERE "+conditions.joinToString(" AND ")
        val results=ArrayList<Item>(limit)
        var first:Ref?=null
        var last:Ref?=null
        var boundaryCursor=after
        var more=false
        var scanned=0
        val scanLimit=512
        // Index rows can briefly outlive exact underlying receipts. They
        // must not use a display slot or terminate the search. Keep a
        // bounded cursor so another page can resume after an inaccessible run.
        while(scanned<scanLimit&&results.size<limit){
            if(Thread.currentThread().isInterrupted)throw InterruptedIOException()
            val window=minOf(scanLimit-scanned,maxOf(32,limit))
            val batch=ArrayList<Ref>(window+1)
            val pivot=boundaryCursor
            val bind=if(pivot==null)args else args+listOf(pivot.created.toString(),pivot.created.toString(),pivot.key)
            val sql=select+(if(pivot==null)"" else " AND "+boundary)+" ORDER BY "+order+" LIMIT "+(window+1)
            db.rawQuery(sql,bind.toTypedArray()).use{r->
                while(r.moveToNext())batch.add(Ref(r.getString(0),r.getString(1),r.getString(2),r.getString(3),
                    r.getString(4),r.getString(5),r.getString(6),r.getLong(7),r.getLong(8),r.getString(9),r.getString(10),
                    if(r.isNull(11))null else r.getString(11)))
            }
            more=batch.size>window
            if(batch.isEmpty())break
            for((position,ref) in batch.take(window).withIndex()){
                if(Thread.currentThread().isInterrupted)throw InterruptedIOException()
                scanned++
                if(first==null)first=ref
                last=ref
                boundaryCursor=Cursor(ceiling,ref.created,ref.key,newer)
                val resolved=try{
                    val item=resolve(c,ref,readOnlyResults)
                    if(ref.knowledge&&ref.profile=="K01"&&filter.query.isNotBlank()){
                        val actual=NexusKnowledgeFiles.resolve(c,ref.id,ref.sha)
                        val terms=ref.search+" "+NexusCharacterReceipt.terms(actual)
                        require(filter.query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).all{it.isEmpty()||terms.contains(it)})
                    }
                    filter.uses?.let{parent->require(ref.knowledge&&parent in dependencies(NexusKnowledgeFiles.resolve(c,ref.id,ref.sha)))}
                    filter.proposal?.let{fingerprint->
                        require(ref.knowledge&&NexusProposal.origin(NexusKnowledgeFiles.resolve(c,ref.id,ref.sha))==fingerprint)
                    }
                    filter.observedInput?.let{original->
                        require(NexusIntegratedResults.observedInput(c,checkNotNull(item.media))==original)
                    }
                    item
                }catch(stop:InterruptedIOException){throw stop}
                catch(_:Exception){incomplete=true;null}
                if(resolved!=null)results.add(resolved)
                if(results.size==limit){more=position+1<batch.size;break}
            }
            if(!more)break
        }
        val visible=if(newer)results.asReversed() else results
        fun Ref.anchor()=Cursor(ceiling,created,key,newer)
        val (next,previous)=checkedCursors(ceiling,after,first?.anchor(),last?.anchor(),more)
        Page(visible,next,incomplete,previous)
    }
}
