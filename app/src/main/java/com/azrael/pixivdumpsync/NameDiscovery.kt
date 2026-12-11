package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.WebDiscovery
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLEncoder

data class NameWatch(val id:Long,val name:String,val source:String,val enabled:Boolean,
    val lastCheck:Long,val lastError:String?)
class NameWatchDb(context:Context):SQLiteOpenHelper(context,"asterion_name_watches.sqlite",null,1){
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
    }
    override fun onUpgrade(db:SQLiteDatabase,a:Int,b:Int){}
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
        val db=writableDatabase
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
            val id=if(prior!=null){
                val values=ContentValues().apply{
                    put("source",profileUrl);put("enabled",1)
                    putNull("last_error")
                }
                db.update("name_watches",values,"id=?",arrayOf(prior.toString()))
                prior
            }else{
                val values=ContentValues().apply{
                    put("name",name.trim());put("source",profileUrl);put("enabled",1)
                }
                db.insertOrThrow("name_watches",null,values)
            }
            db.setTransactionSuccessful()
            return id
        }finally{db.endTransaction()}
    }
    fun list():List<NameWatch>{
        val out=ArrayList<NameWatch>()
        readableDatabase.rawQuery("""SELECT id,name,source,enabled,last_check,last_error
            FROM name_watches ORDER BY name COLLATE NOCASE""",null).use{c->
            while(c.moveToNext())out.add(NameWatch(c.getLong(0),c.getString(1),
                c.getString(2),c.getInt(3)==1,c.getLong(4),c.getString(5)))}
        return out
    }
    private fun key(watch:NameWatch)=arrayOf(watch.id.toString(),watch.name,watch.source)

    internal fun row(id:Long):NameWatch?=readableDatabase.rawQuery(
        "SELECT id,name,source,enabled,last_check,last_error FROM name_watches WHERE id=?",
        arrayOf(id.toString())).use{c->if(c.moveToFirst())NameWatch(c.getLong(0),
            c.getString(1),c.getString(2),c.getInt(3)==1,c.getLong(4),c.getString(5))else null}

    internal fun current(watch:NameWatch,active:Boolean=false):Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM name_watches WHERE id=? AND name=? AND source=?"+
            (if(active)" AND enabled=1" else ""),key(watch)).use{it.moveToFirst()}

    internal fun change(watch:NameWatch,enabled:Boolean?):Boolean {
        val where="id=? AND name=? AND source=? AND enabled=?"
        val args=key(watch)+(if(watch.enabled)"1" else "0")
        return if(enabled==null)writableDatabase.delete("name_watches",where,args)==1
        else writableDatabase.update("name_watches",ContentValues().apply{put("enabled",if(enabled)1 else 0)},
            where,args)==1
    }

    internal fun report(watch:NameWatch,problem:String?):Boolean {
        val values=ContentValues().apply{
            put("last_check",System.currentTimeMillis())
            if(problem==null)putNull("last_error") else put("last_error",problem.take(300))
        }
        return writableDatabase.update("name_watches",values,
            "id=? AND name=? AND source=? AND enabled=1",key(watch))==1
    }

    // Projection only: keep the original ids, spelling, history and switches.
    // Never combine a blank search, a publisher article or another profile.
    private val projected="""WITH watches AS (
        SELECT id,name,source,enabled,last_check,last_error,
            ROW_NUMBER() OVER(PARTITION BY nexus_watch_key(name),source ORDER BY enabled DESC,id) AS chosen,
            COUNT(*) OVER(PARTITION BY nexus_watch_key(name),source) AS spellings
        FROM name_watches) """
    internal data class Page(val rows:List<NameWatch>,val total:Int,val active:Int,val index:Int,
                             val variants:Set<Long>)
    internal fun page(index:Int,size:Int=12):Page {
        val limit=size.coerceIn(1,40)
        val (total,active)=readableDatabase.rawQuery(projected+
            "SELECT COUNT(*),COALESCE(SUM(enabled),0) FROM watches WHERE chosen=1",null)
            .use{it.moveToFirst();it.getInt(0) to it.getInt(1)}
        val actual=index.coerceIn(0,(total-1).coerceAtLeast(0)/limit)
        val rows=ArrayList<NameWatch>()
        val variants=HashSet<Long>()
        readableDatabase.rawQuery(projected+"""SELECT id,name,source,enabled,last_check,last_error,spellings
            FROM watches WHERE chosen=1 ORDER BY nexus_watch_key(name),id LIMIT ? OFFSET ?""",
            arrayOf(limit.toString(),(actual*limit).toString())).use{c->
            while(c.moveToNext()){
                rows.add(NameWatch(c.getLong(0),c.getString(1),c.getString(2),
                    c.getInt(3)==1,c.getLong(4),c.getString(5)))
                if(c.getInt(6)>1)variants.add(c.getLong(0))
            }
        }
        return Page(rows,total,active,actual,variants)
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
        readableDatabase.rawQuery("""SELECT id,name,source,enabled,last_check,last_error
            FROM name_watches WHERE nexus_watch_key(name)=? AND source=? ORDER BY id""",
            arrayOf(searchQueryKey(watch.name),watch.source)).use{c->
            while(c.moveToNext())out.add(NameWatch(c.getLong(0),c.getString(1),
                c.getString(2),c.getInt(3)==1,c.getLong(4),c.getString(5)))}
        return out
    }

    internal fun activeIds():List<Long> {
        val out=ArrayList<Long>()
        readableDatabase.rawQuery(projected+"SELECT id FROM watches WHERE chosen=1 AND enabled=1",null)
            .use{c->while(c.moveToNext())out.add(c.getLong(0))}
        return out
    }

    fun setEnabled(id:Long,value:Boolean){
        writableDatabase.execSQL("UPDATE name_watches SET enabled=? WHERE id=?",
            arrayOf(if(value)1 else 0,id))
    }
    fun setResult(id:Long,error:String?){
        val v=ContentValues().apply{put("last_check",System.currentTimeMillis())
            if(error==null)putNull("last_error") else put("last_error",error.take(300))}
        writableDatabase.update("name_watches",v,"id=?",arrayOf("$id"))
    }
    fun delete(id:Long){writableDatabase.delete("name_watches","id=?",arrayOf("$id"))}
}
/** Searches explicit source pages and public metadata; dedupe is enforced by VideoDb. */
object NameCrawler {
    /** Each performer owns an independent background discovery agent.
     * Slow providers never block downloads or unrelated performers.
     */
    fun scan(context:Context,onStatus:(String)->Unit={}){
        val ids=NameWatchDb(context).use{it.activeIds()}
        for(id in ids)scanCreator(context,id,onStatus)
    }
    /** Live, federated search of the currently enabled provider sites.
     * The local SourceIndex is only a cache; absence from it must not hide
     * results published online. Results are candidates, not identity proof.
     */
    private fun liveCandidates(context:Context,name:String):List<RankedHit> {
        val result=KeywordSources.searchDetailed(context,name,VideoSearchArea.PORN)
        return result.hits.asSequence()
            .filter{SearchExactness.matchesPhrase(name,it.title) &&
                SearchRanking.isDiscoverablePage(it.url) &&
                PerformerFollowPolicy.eligibleVideo(it.title,it.url)}
            .distinctBy{SearchRanking.canonicalKey(it.url)}
            .map{it.copy(source="Name match · "+it.source)}
            .toList()
    }
    fun scanCreator(context:Context,id:Long,
                    onStatus:(String)->Unit={}):Boolean =
        startCreator(context,id,null,onStatus)!=null

    /** An explicit refresh joins the real per-source work; submission
     * alone is never reported as a completed source check. */
    internal fun startCreator(context:Context,id:Long,expected:NameWatch?=null,
                    onStatus:(String)->Unit={}):java.util.concurrent.Future<*>? {
        val watch=NameWatchDb(context).use{it.row(id)}?:return null
        if(!watch.enabled || !AppPower.enabled(context) ||
            (expected!=null && (expected.id!=id || expected.name!=watch.name ||
                expected.source!=watch.source)))return null
        if(!PerformerFollowPolicy.permittedName(watch.name) ||
            ProviderRetirement.isRetired(watch.source)){
            NameWatchDb(context).use{it.report(watch,"Check the saved name or source.")}
            onStatus("Creator source unavailable")
            return null
        }
        if(!PerformerIdentity.isProfileUrl(watch.name,watch.source)){
            // Do not silently upgrade gibberish or generic one-word searches
            // into a performer watch. Real stage names remain supported once
            // their first-party profile identity is actually verified.
            if(!PerformerFollowPolicy.canTrackUnverified(watch.name) &&
                !PublicCreatorEvidence.isPublisherPage(watch.source)){
                NameWatchDb(context).use{it.report(watch,
                    "No verified performer profile. Name-only tracking requires a distinctive multi-word name.")}
                onStatus("Unverified name: "+watch.name)
                return null
            }
            // Explicitly user-selected names are valid watch queries, not proof
            // that any particular provider page belongs to that performer.
            // Search only real indexed first-party video pages. No automated
            // download is permitted without a verified performer profile.
            return BackfillAgents.submit(context,"performer:"+id+":name"){
                NameWatchDb(context).use{watches->
                    if(!watches.current(watch,true))return@submit
                    try{
                        val indexed=SourceIndex.items(context,"ADULT",5000)
                            .asSequence()
                            .filter { it.kind=="video" &&
                                SearchExactness.matchesPhrase(watch.name,it.title) &&
                                PerformerFollowPolicy.eligibleVideo(it.title,it.url) &&
                                SourceIndexParser.sameSite(it.source,it.url) }
                            .map{RankedHit(it.title,it.url,
                                "Name match · "+it.source,score=110,
                                thumbnail=it.preview)}.toList()
                        // Live discovery queries the actual provider websites;
                        // old indexed results remain visible even if offline.
                        val live=runCatching{liveCandidates(context,watch.name)}
                        val matches=(live.getOrDefault(emptyList())+indexed)
                            .distinctBy{SearchRanking.canonicalKey(it.url)}
                        if(!AppPower.enabled(context) || !watches.current(watch,true))return@submit
                        SearchResultsDb(context).use{it.save(watch.name,matches)}
                        watches.report(watch,if(live.isFailure)
                            "Provider search unavailable. Saved matches remain available." else null)
                        onStatus(watch.name+": "+matches.size+" matches for manual review")
                    }catch(t:Exception){
                        watches.report(watch,"Could not refresh title matches.")
                    }
                }
            }
        }
        return BackfillAgents.submit(context,"performer:"+id+":profile"){
            NameWatchDb(context).use{watches->
                if(!watches.current(watch,true))return@submit
                try{
                    // A URL shaped like /model/name is not proof that the
                    // page still belongs to this person. Revalidate the live
                    // heading/canonical identity before scanning its videos.
                    val personDocument=com.asterion.videoflow.WebDiscovery
                        .selectedDocument(watch.source,context)
                    check(PerformerIdentity.matchesEvidence(
                        watch.name,watch.source,personDocument)){
                        "Performer identity could not be confirmed on the first-party profile"
                    }
                    // The verified FIRST-PARTY media grid is independently
                    // sufficient evidence for its links. The generic page
                    // discovery parser often misses profile-owned videos and
                    // previously erased those real links from the search.
                    val media=PerformerMediaAttribution.attributableMedia(
                        watch.name,watch.source,personDocument)
                    val hits=media.filter{PerformerFollowPolicy.eligibleVideo(it.title,it.url)}.map{source->
                        RankedHit(source.title,source.url,
                            "Verified profile: "+watch.source,score=350,
                            thumbnail=source.thumbnail)
                    }
                    // Do not limit a verified performer search to the
                    // visible first page of a profile. Search all supported
                    // live provider catalogs for additional candidates, but
                    // queue only profile-attributable originals automatically.
                    if(!AppPower.enabled(context) || !watches.current(watch,true))return@submit
                    // A slow catalog or offline name search must not delay
                    // verified profile media. Never iterate candidates here.
                    SearchResultsDb(context).use{results->
                        results.save(watch.name,hits)
                        VideoDb(context).use{videos->
                            for(hit in hits){
                                if(!AppPower.enabled(context) || !watches.current(watch,true))return@submit
                                if(SiteControls.sync(context,watch.source,default=true) &&
                                    !results.wasQueued(watch.name,hit.url) &&
                                    videos.addVideo(hit.url,hit.title,0L,"performer")){
                                    results.markQueued(watch.name,hit.url)
                                }
                            }
                        }
                    }
                    if(!AppPower.enabled(context) || !watches.current(watch,true))return@submit
                    val live=runCatching{liveCandidates(context,watch.name)}
                    if(!AppPower.enabled(context) || !watches.current(watch,true))return@submit
                    SearchResultsDb(context).use{it.save(watch.name,live.getOrDefault(emptyList()))}
                    watches.report(watch,if(live.isFailure)
                        "Profile checked. Title search unavailable." else null)
                    onStatus("Verified profile "+watch.name+": "+hits.size+" attributable videos")
                }catch(t:Exception){
                    watches.report(watch,"Could not check this profile. Saved evidence is unchanged.")
                    onStatus("Performer lookup failed: "+watch.name)
                }
            }
            if(AppPower.enabled(context))
                com.asterion.videoflow.VideoEngine.launch(context,false)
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
