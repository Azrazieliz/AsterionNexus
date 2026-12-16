package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.azrael.pixivdumpsync.PerformerQueueGrant.Lane
import com.asterion.videoflow.WebDiscovery
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLEncoder

data class NameWatch(val id:Long,val name:String,val source:String,val enabled:Boolean,
    val lastCheck:Long,val lastError:String?,val revision:Long=0L,val live:Boolean=false,
    val history:Boolean=false,val cursor:String?=null,val pages:Long=0L,val exhausted:Boolean=false,
    val historyError:String?=null,val due:Long=0L)
class NameWatchDb(context:Context):SQLiteOpenHelper(context,"asterion_name_watches.sqlite",null,2){
    private val app=context.applicationContext
    private val fields="id,name,source,enabled,last_check,last_error,revision,live,history,cursor,pages,exhausted,history_error,due"
    private fun android.database.Cursor.watch()=NameWatch(getLong(0),getString(1),getString(2),getInt(3)==1,
        getLong(4),getString(5),getLong(6),getInt(7)==1,getInt(8)==1,getString(9),getLong(10),
        getInt(11)==1,getString(12),getLong(13))
    private fun addLanes(db:SQLiteDatabase){
        // Old saved searches did not have independent recurring grants.
        // Keep every row, spelling and enabled flag, but require an explicit
        // choice before starting any newly introduced automatic checks.
        for(field in listOf("revision","live","history","pages","exhausted","due"))
            db.execSQL("ALTER TABLE name_watches ADD COLUMN $field INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE name_watches ADD COLUMN cursor TEXT")
        db.execSQL("ALTER TABLE name_watches ADD COLUMN history_error TEXT")
        db.execSQL("""CREATE TABLE performer_pages(
            watch INTEGER NOT NULL, page TEXT NOT NULL, payload TEXT NOT NULL,
            PRIMARY KEY(watch,page), UNIQUE(watch,payload)) WITHOUT ROWID""")
        db.execSQL("""CREATE TRIGGER retire_performer_pages AFTER DELETE ON name_watches
            BEGIN DELETE FROM performer_pages WHERE watch=OLD.id; END""")
    }

    override fun onConfigure(db:SQLiteDatabase){
        super.onConfigure(db)
        // SQLite LOWER/NOCASE alone does not normalize non-ASCII names.
        db.setCustomScalarFunction("nexus_watch_key"){searchQueryKey(it.orEmpty())}
    }

    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE name_watches(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            name TEXT NOT NULL, source TEXT NOT NULL DEFAULT '',
            enabled INTEGER NOT NULL DEFAULT 1, last_check INTEGER NOT NULL DEFAULT 0,
            last_error TEXT, UNIQUE(name,source))""")
        addLanes(db)
    }
    override fun onUpgrade(db:SQLiteDatabase,a:Int,b:Int){if(a<2)addLanes(db)}
    fun add(name:String,source:String=""):Boolean {
        if(name.trim().length<2)return false
        val db=writableDatabase
        db.beginTransaction()
        try{
            val normalized=searchQueryKey(name)
            val existing=db.rawQuery("SELECT name FROM name_watches WHERE source=?",
                arrayOf(source.trim())).use{c->
                var matched=false
                while(c.moveToNext()&&!matched)matched=searchQueryKey(c.getString(0))==normalized
                matched
            }
            if(existing){db.setTransactionSuccessful();return false}
            val v=ContentValues().apply{put("name",name.trim());put("source",source.trim())}
            val inserted=db.insertWithOnConflict("name_watches",null,v,SQLiteDatabase.CONFLICT_IGNORE)>0L
            db.setTransactionSuccessful()
            return inserted
        }finally{db.endTransaction()}
    }
    /** Retain the existing watch identity when it was previously saved
     * without evidence. Verified follow never creates a fake person record.
     */
    fun addVerified(name:String,profileUrl:String):Long{
        require(PerformerIdentity.isProfileUrl(name,profileUrl) ||
            PublicCreatorEvidence.isPublisherPage(profileUrl)){
            "A verified public creator or first-party performer source is required"
        }
        val followVideo=PerformerIdentity.isProfileUrl(name,profileUrl)
        val db=writableDatabase
        val id:Long
        db.beginTransaction()
        try{
            val normalized=searchQueryKey(name)
            val prior=db.rawQuery(
                "SELECT id,name FROM name_watches WHERE source=? OR source='' "+
                    "ORDER BY CASE WHEN source=? THEN 0 ELSE 1 END,id",
                arrayOf(profileUrl,profileUrl)).use{q->
                var matched:Long?=null
                while(q.moveToNext()&&matched==null)
                    if(searchQueryKey(q.getString(1))==normalized)matched=q.getLong(0)
                matched
            }
            id=if(prior!=null){
                val values=ContentValues().apply{
                    put("source",profileUrl);put("enabled",1);if(followVideo)put("live",1)
                    put("revision",Math.addExact(checkNotNull(row(prior)).revision,1L))
                    putNull("last_error")
                }
                db.update("name_watches",values,"id=?",arrayOf(prior.toString()))
                prior
            }else{
                val values=ContentValues().apply{
                    put("name",name.trim());put("source",profileUrl);put("enabled",1);if(followVideo)put("live",1)
                }
                db.insertOrThrow("name_watches",null,values)
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        PerformerQueueGrant.reconcile(app,id)
        return id
    }
    internal fun visitDirectory(visit:(NameWatch)->Unit){
        readableDatabase.rawQuery("""SELECT $fields FROM name_watches
            WHERE id IN (SELECT MIN(id) FROM name_watches GROUP BY nexus_watch_key(name),source)""",null).use{c->
            while(c.moveToNext())visit(c.watch())
        }
    }
    fun list():List<NameWatch>{
        val out=ArrayList<NameWatch>()
        readableDatabase.rawQuery("""SELECT $fields
            FROM name_watches ORDER BY name COLLATE NOCASE""",null).use{c->
            while(c.moveToNext())out.add(c.watch())}
        return out
    }
    private fun key(watch:NameWatch)=arrayOf(watch.id.toString(),watch.name,watch.source,watch.revision.toString())

    internal fun row(id:Long):NameWatch?=readableDatabase.rawQuery(
        "SELECT $fields FROM name_watches WHERE id=?",
        arrayOf(id.toString())).use{c->if(c.moveToFirst())c.watch() else null}

    internal fun current(watch:NameWatch,active:Boolean=false):Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM name_watches WHERE id=? AND name=? AND source=? AND revision=?"+
            (if(active)" AND enabled=1" else ""),key(watch)).use{it.moveToFirst()}

    internal fun change(watch:NameWatch,enabled:Boolean?):Boolean {
        val where="id=? AND name=? AND source=? AND revision=? AND enabled=?"
        val args=key(watch)+(if(watch.enabled)"1" else "0")
        val changed=if(enabled==null)writableDatabase.delete("name_watches",where,args)==1
        else writableDatabase.update("name_watches",ContentValues().apply{
            put("enabled",if(enabled)1 else 0);put("revision",Math.addExact(watch.revision,1L))
        },where,args)==1
        if(changed)PerformerQueueGrant.reconcile(app,watch.id)
        return changed
    }

    internal fun lanes(watch:NameWatch,live:Boolean?=null,history:Boolean?=null):Boolean{
        require(live!=null||history!=null)
        if(history==true)require(PerformerIdentity.isProfileUrl(watch.name,watch.source))
        val values=ContentValues().apply{
            if(live!=null){
                put("live",if(live)1 else 0)
            }
            if(history!=null){
                put("history",if(history)1 else 0)
                if(history){put("due",0L);putNull("history_error")}
            }
            put("revision",Math.addExact(watch.revision,1L))
        }
        val changed=writableDatabase.update("name_watches",values,
            "id=? AND name=? AND source=? AND revision=? AND enabled=1",key(watch))==1
        if(changed)PerformerQueueGrant.reconcile(app,watch.id)
        return changed
    }

    internal fun historyStep(watch:NameWatch,next:String?,payload:String?,problem:String?):Boolean{
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val actual=row(watch.id)
            if(actual==null||actual.revision!=watch.revision||actual.source!=watch.source||
                actual.name!=watch.name||actual.pages!=watch.pages||actual.cursor!=watch.cursor||
                !actual.enabled||!actual.history||actual.exhausted)return false
            val current=com.asterion.videoflow.DirectRangeJournal.digest(watch.cursor?:watch.source)
            fun repeated(url:String)=db.rawQuery(
                "SELECT 1 FROM performer_pages WHERE watch=? AND page=?",
                arrayOf(watch.id.toString(),com.asterion.videoflow.DirectRangeJournal.digest(url))
            ).use{it.moveToFirst()}
            val reason=when{
                problem!=null->problem
                payload.isNullOrBlank()->"The profile grid did not establish an attributable result."
                next!=null&&!com.asterion.videoflow.VideoCatalogContinuation.advances(
                    watch.source,watch.cursor?:watch.source,next)->
                    "The next profile page could not be confirmed."
                next!=null&&(next==watch.cursor||next==watch.source||repeated(next))->
                    "This profile repeated an earlier history page."
                db.rawQuery("SELECT 1 FROM performer_pages WHERE watch=? AND (page=? OR payload=?)",
                    arrayOf(watch.id.toString(),current,payload)).use{it.moveToFirst()}->
                    "The profile repeated an earlier page of results."
                else->{
                    db.insertOrThrow("performer_pages",null,ContentValues().apply{
                        put("watch",watch.id);put("page",current);put("payload",payload)
                    })
                    null
                }
            }
            val values=ContentValues().apply{
                if(reason==null){
                    if(next==null)putNull("cursor") else put("cursor",next)
                    put("pages",Math.addExact(watch.pages,1L));put("exhausted",if(next==null)1 else 0)
                    putNull("history_error")
                }else put("history_error",reason.take(240))
                put("due",System.currentTimeMillis()+if(reason==null)30_000L else 60L*60_000L)
            }
            check(db.update("name_watches",values,"id=? AND name=? AND source=? AND revision=?",key(watch))==1)
            db.setTransactionSuccessful()
            return reason==null
        }finally{db.endTransaction()}
    }

    internal fun report(watch:NameWatch,problem:String?):Boolean {
        val values=ContentValues().apply{
            put("last_check",System.currentTimeMillis())
            if(problem==null)putNull("last_error") else put("last_error",problem.take(300))
        }
        return writableDatabase.update("name_watches",values,
            "id=? AND name=? AND source=? AND revision=? AND enabled=1",key(watch))==1
    }

    // Projection only: keep the original ids, spelling, history and switches.
    // Never combine a blank search, a publisher article or another profile.
    private val projected="""WITH watches AS (
        SELECT $fields,
            ROW_NUMBER() OVER(PARTITION BY nexus_watch_key(name),source ORDER BY enabled DESC,id) AS chosen,
            COUNT(*) OVER(PARTITION BY nexus_watch_key(name),source) AS spellings
        FROM name_watches) """
    // "active" is the legacy directory availability count, NOT a recurring
    // grant. A migrated, saved name can be available for one-off review only.
    internal data class Page(val rows:List<NameWatch>,val total:Int,val active:Int,val index:Int,
                             val variants:Set<Long>,val liveSelected:Int)
    internal fun page(index:Int,size:Int=12):Page {
        val limit=size.coerceIn(1,40)
        val (total,active,liveSelected)=readableDatabase.rawQuery(projected+
            """SELECT COUNT(*),COALESCE(SUM(enabled),0),
                COALESCE(SUM(CASE WHEN enabled=1 AND live=1 THEN 1 ELSE 0 END),0)
                FROM watches WHERE chosen=1""",null)
            .use{it.moveToFirst();Triple(it.getInt(0),it.getInt(1),it.getInt(2))}
        val actual=index.coerceIn(0,(total-1).coerceAtLeast(0)/limit)
        val rows=ArrayList<NameWatch>()
        val variants=HashSet<Long>()
        readableDatabase.rawQuery(projected+"""SELECT $fields,spellings
            FROM watches WHERE chosen=1 ORDER BY nexus_watch_key(name),id LIMIT ? OFFSET ?""",
            arrayOf(limit.toString(),(actual*limit).toString())).use{c->
            while(c.moveToNext()){
                rows.add(c.watch())
                if(c.getInt(14)>1)variants.add(c.getLong(0))
            }
        }
        return Page(rows,total,active,actual,variants,liveSelected)
    }

    internal fun pageFor(watch:NameWatch,size:Int):Int=readableDatabase.rawQuery(projected+
        """SELECT position FROM (SELECT name,source,
            ROW_NUMBER() OVER(ORDER BY nexus_watch_key(name),id)-1 AS position
            FROM watches WHERE chosen=1) WHERE nexus_watch_key(name)=? AND source=?""",
        arrayOf(searchQueryKey(watch.name),watch.source)).use{c->
            if(c.moveToFirst())c.getInt(0)/size.coerceIn(1,40) else 0
        }

    internal fun spellings(watch:NameWatch):List<NameWatch> {
        val out=ArrayList<NameWatch>()
        readableDatabase.rawQuery("""SELECT $fields
            FROM name_watches WHERE nexus_watch_key(name)=? AND source=? ORDER BY id""",
            arrayOf(searchQueryKey(watch.name),watch.source)).use{c->
            while(c.moveToNext())out.add(c.watch())}
        return out
    }

    internal fun activeIds():List<Long> {
        val out=ArrayList<Long>()
        readableDatabase.rawQuery(projected+"SELECT id FROM watches WHERE chosen=1 AND enabled=1",null)
            .use{c->while(c.moveToNext())out.add(c.getLong(0))}
        return out
    }

    fun setEnabled(id:Long,value:Boolean){
        row(id)?.let{change(it,value)}
    }
    fun setResult(id:Long,error:String?){
        val v=ContentValues().apply{put("last_check",System.currentTimeMillis())
            if(error==null)putNull("last_error") else put("last_error",error.take(300))}
        writableDatabase.update("name_watches",v,"id=?",arrayOf("$id"))
    }
    fun delete(id:Long){row(id)?.let{change(it,null)}}
    private val dueSql="""SELECT $fields,
        CASE WHEN live=1 AND history=1 AND exhausted=0 THEN MIN(last_check+21600000,due)
             WHEN live=1 THEN last_check+21600000 ELSE due END AS due_at
        FROM watches WHERE chosen=1 AND enabled=1 AND (live=1 OR (history=1 AND exhausted=0))
        ORDER BY due_at ASC,id ASC LIMIT 1"""
    internal fun nextScheduled():Pair<NameWatch,Long>?=
        readableDatabase.rawQuery(projected+dueSql,null).use{
            if(it.moveToFirst())it.watch() to it.getLong(14) else null
        }
}
/** Searches explicit source pages and public metadata; dedupe is enforced by VideoDb. */
object NameCrawler {
    /** One due owner per bounded source-index turn. A job stop does not
     * advance cursors or leave a detached discovery agent behind. */
    internal fun due(context:Context,stop:()->Boolean,onStatus:(String)->Unit={}){
        if(stop()||!AppPower.enabled(context))return
        val (watch,stamp)=NameWatchDb(context).use{it.nextScheduled()}?:return
        val now=System.currentTimeMillis()
        if(stamp>now)return
        val lane=ProfileDiscovery.dueLane(watch,now)?:return
        ProfileDiscovery.run(context,watch,lane,stop,status=onStatus)
    }

    fun scan(context:Context,onStatus:(String)->Unit={}){
        val app=context.applicationContext
        BackfillAgents.submit(app,"performer:scheduled"){due(app,{false},onStatus)}
    }
    fun scanCreator(context:Context,id:Long,
                    onStatus:(String)->Unit={}):Boolean =
        startCreator(context,id,null,onStatus)!=null

    /** A request can join only the same spelling, grant revision and mode. */
    internal fun startCreator(context:Context,id:Long,expected:NameWatch?=null,
                    onStatus:(String)->Unit={},titlesOnly:Boolean=false,follow:Boolean=false):java.util.concurrent.Future<*>? {
        val app=context.applicationContext
        val watch=NameWatchDb(app).use{it.row(id)}?:return null
        if(!watch.enabled || !AppPower.enabled(app) ||
            (expected!=null && (expected.id!=id || expected.name!=watch.name ||
                expected.source!=watch.source || expected.revision!=watch.revision)))return null
        if(follow&&(!watch.live||titlesOnly))return null
        val lane=if(follow)Lane.LIVE else Lane.CHECK
        val mode=if(titlesOnly)"titles" else lane.name
        return BackfillAgents.submit(app,"performer:"+id+":"+watch.revision+":"+mode){
            ProfileDiscovery.run(app,watch,lane,{false},titlesOnly,onStatus)
        }
    }
    fun publicArchive(name:String):List<Pair<String,String>> {
        val q=URLEncoder.encode("mediatype:movies AND title:(\"$name\")","UTF-8")
        val api="https://archive.org/advancedsearch.php?q=$q&fl%5B%5D=identifier&fl%5B%5D=title&rows=100&page=1&output=json"
        val doc=Jsoup.connect(api).ignoreContentType(true).timeout(30000)
            .maxBodySize(3500000).execute().body()
        val hits=JSONObject(doc).getJSONObject("response").getJSONArray("docs")
        val out=ArrayList<Pair<String,String>>()
        for(i in 0 until hits.length()){
            val item=hits.getJSONObject(i)
            val id=item.optString("identifier")
            val title=item.optString("title",id)
            if(id.isNotBlank()&&title.contains(name,true))
                out.add(title to "https://archive.org/details/$id")
        }
        return out
    }
    fun namedSource(name:String,template:String):List<Pair<String,String>> {
        val link=if(template.contains("{name}"))
            template.replace("{name}",URLEncoder.encode(name,"UTF-8")) else template
        require(WebDiscovery.isUrl(link)){"Invalid source search address"}
        // Source-page monitoring preserves source locality; it never pretends to search the entire web.
        return WebDiscovery.findOnPage(link,50)
            .filter{it.title.contains(name,true)||it.url.contains(name,true)}
            .map{it.title to it.url}
    }
}
