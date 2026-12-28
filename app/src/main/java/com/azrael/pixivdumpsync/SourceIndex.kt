package com.azrael.pixivdumpsync

import com.asterion.videoflow.NetworkRoute
import android.app.DownloadManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.azrael.galleryflow.SiteSession
import com.azrael.galleryflow.HttpClient
import com.azrael.galleryflow.GalleryAccessGate
import com.azrael.galleryflow.AdaptiveProviderEngine
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.GalleryListing
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

data class IndexedSource(val url:String,val name:String,val area:String,val enabled:Boolean,
    val cursor:String?,val lastCheck:Long,val error:String?,val discovered:Int,
    val adapter:String,val historyComplete:Boolean=false,val historyEpoch:Long=0L,
    val moduleArea:String=area)
/** Only a current registered detail can offer a ZIP/EPUB at an opaque URL.
 * The name is a routing hint, never a permission or payload receipt. */
data class PublisherBookOffer(val name:String,val epoch:Long,val discoveredAt:Long,val post:String?=null)
data class IndexedItem(val url:String,val title:String,val preview:String?,val source:String,
    val area:String,val kind:String,val discoveredAt:Long,val queued:Boolean,
    val filename:String?=null,val referer:String?=null,val providerName:String?=null,
    val discoveryQuery:String?=null,val creators:List<String> = emptyList(),
    val publisherBook:PublisherBookOffer?=null,val reviewCurrentPost:Boolean=false)

class SourceIndexDb(context:Context):
    SQLiteOpenHelper(context.applicationContext,"asterion_source_index.sqlite",null,20) {
    private val signalContext=context.applicationContext
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE sources(
            url TEXT PRIMARY KEY,name TEXT NOT NULL,area TEXT NOT NULL,
            enabled INTEGER NOT NULL DEFAULT 1,cursor TEXT,last_check INTEGER NOT NULL DEFAULT 0,
            error TEXT,discovered INTEGER NOT NULL DEFAULT 0,
            adapter TEXT NOT NULL DEFAULT 'generic',
            history_complete INTEGER NOT NULL DEFAULT 0,
            history_epoch INTEGER NOT NULL DEFAULT 0,module_area TEXT)""")
        db.execSQL("""CREATE TABLE entries(
            url TEXT PRIMARY KEY,source TEXT NOT NULL,title TEXT NOT NULL,preview TEXT,
            area TEXT NOT NULL,kind TEXT NOT NULL,discovered_at INTEGER NOT NULL,
            queued INTEGER NOT NULL DEFAULT 0,
            attempts INTEGER NOT NULL DEFAULT 0,
            retry_after INTEGER NOT NULL DEFAULT 0,
            dispatch_until INTEGER NOT NULL DEFAULT 0,dispatch_claim TEXT,
            detail_checked INTEGER NOT NULL DEFAULT 0,
            detail_attempts INTEGER NOT NULL DEFAULT 0,
            detail_retry_after INTEGER NOT NULL DEFAULT 0,
            detail_error TEXT,
            discovery_only INTEGER NOT NULL DEFAULT 0,
            discovery_filename TEXT,discovery_referer TEXT,discovery_provider TEXT,
            discovery_query TEXT,discovery_creators TEXT,
            adaptive_recipe TEXT,adaptive_recipe_epoch INTEGER,publisher_file TEXT,publisher_post TEXT,
            continuation_key TEXT)""")
        createDiscoverySeeds(db)
        createAdaptiveHistory(db)
        createAdaptiveAcquisition(db)
        createDispatchIndexes(db)
        createContinuationIndexes(db)
        db.execSQL("CREATE INDEX entries_source ON entries(source,discovered_at)")
        db.execSQL("CREATE INDEX entries_area ON entries(area,discovered_at)")
        db.execSQL("CREATE INDEX entries_detail_queue ON entries(detail_checked,detail_retry_after,discovered_at)")
        db.execSQL("CREATE INDEX entries_original_queue ON entries(queued,retry_after,discovered_at)")
    }
    override fun onUpgrade(db:SQLiteDatabase,a:Int,b:Int){
        if(a<2){
            db.execSQL("ALTER TABLE entries ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE entries ADD COLUMN retry_after INTEGER NOT NULL DEFAULT 0")
        }
        if(a<3){
            db.execSQL("ALTER TABLE entries ADD COLUMN detail_checked INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE entries ADD COLUMN detail_attempts INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE entries ADD COLUMN detail_retry_after INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE entries ADD COLUMN detail_error TEXT")
        }
        if(a<4){
            db.execSQL("CREATE INDEX IF NOT EXISTS entries_detail_queue ON entries(detail_checked,detail_retry_after,discovered_at)")
            db.execSQL("CREATE INDEX IF NOT EXISTS entries_original_queue ON entries(queued,retry_after,discovered_at)")
        }
        if(a<5)db.execSQL("ALTER TABLE sources ADD COLUMN history_complete INTEGER NOT NULL DEFAULT 0")
        if(a<6)db.execSQL(
            "ALTER TABLE entries ADD COLUMN dispatch_until INTEGER NOT NULL DEFAULT 0")
        if(a<7){
            db.execSQL("ALTER TABLE entries ADD COLUMN discovery_only INTEGER NOT NULL DEFAULT 0")
            for(column in listOf("discovery_filename","discovery_referer","discovery_provider","discovery_query","discovery_creators"))
                db.execSQL("ALTER TABLE entries ADD COLUMN "+column+" TEXT")
            createDiscoverySeeds(db)
        }
        if(a<8){
            db.execSQL("ALTER TABLE sources ADD COLUMN history_epoch INTEGER NOT NULL DEFAULT 0")
            createAdaptiveHistory(db)
            // Preserve all existing checkpoints. A non-root saved cursor
            // proves the initial page was already passed; earlier unseen
            // intermediate cursors will be learned on subsequent slices.
            db.execSQL("""INSERT OR IGNORE INTO adaptive_history_pages(source,page)
                SELECT url,url FROM sources
                WHERE adapter='adaptive' AND history_complete=0
                  AND cursor IS NOT NULL AND cursor<>url""")
        }
        if(a<9){
            createAdaptiveAcquisition(db)
            // An old positional offset cannot prove which URLs were already
            // attempted when publisher pagination has changed. Reconcile
            // the registered URLs once, using existing GalleryFlow receipts
            // rather than guessing that the first N belong to that offset.
            db.execSQL("""INSERT OR IGNORE INTO adaptive_acquisition(source,url)
                SELECT e.source,e.url FROM entries e JOIN sources s ON s.url=e.source
                WHERE s.adapter='adaptive' AND e.discovery_only=0
                  AND e.kind IN ('provider_album','provider_video','provider_file')
                ORDER BY e.discovered_at,e.url""")
        }
        if(a<10)db.execSQL("ALTER TABLE sources ADD COLUMN module_area TEXT")
        if(a<11){
            // Older catalogue rows are retained as provisional hints, not
            // retrospectively certified as individually verified originals.
            db.execSQL("ALTER TABLE entries ADD COLUMN adaptive_recipe TEXT")
            db.execSQL("ALTER TABLE entries ADD COLUMN adaptive_recipe_epoch INTEGER")
        }
        if(a<12){
            // Prior null next could mean unsupported continuation. Recheck
            // previously exhausted adaptive pages only, on the next authorized
            // pass. Keep every item, exact recipe, queue position and receipt.
            db.execSQL("""DELETE FROM adaptive_history_pages WHERE source IN
                (SELECT url FROM sources WHERE adapter='adaptive' AND history_complete=1)""")
            db.execSQL("""UPDATE sources SET history_complete=0,cursor=NULL
                WHERE adapter='adaptive' AND history_complete=1""")
        }
        if(a<13)SiteControls.migrateExisting(signalContext,db)
        if(a in 7..13){
            // A prior ordinary search was not explicit permission to repeat it.
            // Retain legacy rows, but never schedule them without an opt-in.
            db.execSQL("ALTER TABLE discovery_seeds ADD COLUMN watch_id TEXT")
            db.execSQL("ALTER TABLE discovery_seeds ADD COLUMN external_only INTEGER NOT NULL DEFAULT 0")
            createWatchMatches(db)
        }
        if(a<15){
            db.execSQL("ALTER TABLE entries ADD COLUMN dispatch_claim TEXT")
            createDispatchIndexes(db)
        }
        // Earlier upgrades create the current table via createWatchMatches.
        if(a in 14..15)db.execSQL("ALTER TABLE discovery_matches ADD COLUMN watch_route TEXT")
        if(a in 8..16){
            // We cannot reconstruct past page membership from today's
            // merged catalogue. Retain exact old cursor evidence as-is.
            db.execSQL("ALTER TABLE adaptive_history_pages ADD COLUMN membership TEXT")
            createAdaptiveHistory(db)
        }
        // A title, guessed suffix or earlier discovery watch is not
        // evidence of a publisher's explicit download control.
        if(a<18)db.execSQL("ALTER TABLE entries ADD COLUMN publisher_file TEXT")
        // The post and registration are different. Never invent a post
        // from an earlier display title or watch referrer.
        if(a<19)db.execSQL("ALTER TABLE entries ADD COLUMN publisher_post TEXT")
        if(a<20){
            db.execSQL("ALTER TABLE entries ADD COLUMN continuation_key TEXT")
            createContinuationIndexes(db)
        }
    }
    private fun createContinuationIndexes(db:SQLiteDatabase){
        db.execSQL("CREATE INDEX IF NOT EXISTS continuation_claim ON entries(continuation_key,queued,dispatch_until) WHERE continuation_key IS NOT NULL")
        db.execSQL("""CREATE INDEX IF NOT EXISTS eligible_library_continuation ON entries(source,retry_after,dispatch_until,discovered_at,url)
            WHERE discovery_only=0 AND queued=0 AND detail_checked<>2""")
    }
    private fun createDispatchIndexes(db:SQLiteDatabase){
        db.execSQL("""CREATE INDEX IF NOT EXISTS eligible_detail ON entries(source,detail_retry_after,discovered_at,url)
            WHERE discovery_only=0 AND detail_checked=0""")
        db.execSQL("""CREATE INDEX IF NOT EXISTS eligible_original ON entries(source,retry_after,dispatch_until,discovered_at,url)
            WHERE discovery_only=0 AND queued=0 AND kind='original' AND area='ARTWORK'""")
    }

    private fun createAdaptiveAcquisition(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS adaptive_acquisition(
            position INTEGER PRIMARY KEY AUTOINCREMENT,source TEXT NOT NULL,url TEXT NOT NULL,
            attempted INTEGER NOT NULL DEFAULT 0,UNIQUE(source,url))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS adaptive_acquisition_pending ON adaptive_acquisition(source,attempted,position)")
        db.execSQL("""CREATE INDEX IF NOT EXISTS entries_adaptive_membership ON entries(source,area)
            WHERE discovery_only=0 AND kind IN ('provider_album','provider_video','provider_file')""")
    }

    private fun createAdaptiveHistory(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS adaptive_history_pages(
            source TEXT NOT NULL,page TEXT NOT NULL,membership TEXT,PRIMARY KEY(source,page))""")
        db.execSQL("""CREATE INDEX IF NOT EXISTS history_membership ON adaptive_history_pages(source,membership)
            WHERE membership IS NOT NULL""")
    }

    /** A generated cursor may keep changing while the publisher returns
     * the same set of items, even reordered or retitled. Only a consumed
     * history page is a witness: live refreshes and blocked pages must
     * not suppress a later successful retry. The caller owns the same
     * transaction as the source cursor and accepted catalogue entries. */
    private fun rememberPage(db:SQLiteDatabase,source:String,page:String,items:List<IndexedItem>,
                             step:AdaptiveHistoryStep?){
        // Specialist APIs supply their own typed cursor and raw item count.
        // Their filtered subset can legitimately match a different page.
        val membership=if(items.isEmpty()||step?.verifiedJson==true)null
            else GalleryListing.membership(items.asSequence().map{it.url})
        if(membership!=null&&step?.explicitEnd!=true)check(!db.rawQuery("""SELECT 1 FROM adaptive_history_pages
            WHERE source=? AND membership=? LIMIT 1""",arrayOf(source,membership)).use{it.moveToFirst()}){
            "Provider pagination repeated an earlier page. Previous coverage retained."
        }
        db.insertOrThrow("adaptive_history_pages",null,ContentValues().apply{
            put("source",source);put("page",page);membership?.let{put("membership",it)}
        })
    }

    private fun createDiscoverySeeds(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS discovery_seeds(
            mode INTEGER NOT NULL,term TEXT NOT NULL,due INTEGER NOT NULL,
            failures INTEGER NOT NULL DEFAULT 0,last_checked INTEGER NOT NULL DEFAULT 0,
            watch_id TEXT,external_only INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(mode,term))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS discovery_seed_due ON discovery_seeds(due)")
        createWatchMatches(db)
    }
    private fun createWatchMatches(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS discovery_matches(
            watch_id TEXT NOT NULL,item_url TEXT NOT NULL,first_seen INTEGER NOT NULL,
            watch_route TEXT,PRIMARY KEY(watch_id,item_url))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS watched_order ON discovery_matches(watch_id,first_seen DESC,item_url)")
    }
    internal data class DiscoverySeed(val mode:Int,val term:String,val failures:Int,val watchId:String,
                                      val externalOnly:Boolean,val checked:Long)
    private fun readWatches(where:String,args:Array<String>,eligibleLimit:Int?=null):List<DiscoverySeed> =
        readableDatabase.rawQuery("SELECT mode,term,failures,watch_id,external_only,last_checked FROM discovery_seeds WHERE watch_id IS NOT NULL AND "+where,args)
            .use{c->buildList{
                while(c.moveToNext()){
                    if(eligibleLimit!=null&&!AsterionSearchHub.watchable(c.getString(1)))continue
                    add(DiscoverySeed(c.getInt(0),c.getString(1),c.getInt(2),c.getString(3),c.getInt(4)==1,c.getLong(5)))
                    if(eligibleLimit!=null&&size>=eligibleLimit)break
                }
            }}

    internal fun watches(term:String)=readWatches("term=? ORDER BY mode",arrayOf(term))
    internal fun watchPage(offset:Int)=readWatches("1 ORDER BY term COLLATE NOCASE,term,mode LIMIT 25 OFFSET ?",
        arrayOf(offset.coerceAtLeast(0).toString()))
    private fun watchArgs(seed:DiscoverySeed)=arrayOf(seed.watchId,seed.term,seed.mode.toString(),
        if(seed.externalOnly)"1" else "0")
    internal fun currentWatch(seed:DiscoverySeed)=readWatches(
        "watch_id=? AND term=? AND mode=? AND external_only=?",watchArgs(seed)).singleOrNull()
    internal fun stillWatching(seed:DiscoverySeed):Boolean=currentWatch(seed)!=null

    /** One transaction for a deliberate, exact set of public categories.
     * An already active watch keeps its due time and its immutable grant. */
    internal fun watchSearch(term:String,modes:Set<Int>,externalOnly:Boolean=false,
        initial:(Int)->Sequence<AsterionSearchHub.Found> = {emptySequence()}){
        require(AsterionSearchHub.watchable(term)&&modes.isNotEmpty()&&modes.all{it in 0..6})
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val active=watches(term).mapTo(hashSetOf()){it.mode}
            val now=System.currentTimeMillis()
            val due=now+6L*60*60*1000L
            for(mode in modes-active){
                val watch=DiscoverySeed(mode,term,0,java.util.UUID.randomUUID().toString(),externalOnly,0L)
                val values=ContentValues().apply{
                    put("mode",mode);put("term",term);put("due",due)
                    put("last_checked",0L);put("failures",0)
                    put("watch_id",watch.watchId);put("external_only",if(externalOnly)1 else 0)
                }
                check(db.insertWithOnConflict("discovery_seeds",null,values,SQLiteDatabase.CONFLICT_REPLACE)!=-1L)
                // Preserve the public response that prompted this opt-in. It
                // is not a new check, and grants no acquisition authority.
                val items=initial(mode).mapNotNull{AsterionSearchHub.savedMatch(it,term,mode,now)}
                writeDiscoveryRows(db,items,watch)
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        DownloadStateSignals.catalogChanged(signalContext)
    }

    /** Revocation must not remove a replacement watch with the same spelling. */
    internal fun unwatch(seeds:List<DiscoverySeed>){
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            for(seed in seeds){
                check(db.delete("discovery_seeds","mode=? AND term=? AND watch_id=?",
                    arrayOf(seed.mode.toString(),seed.term,seed.watchId))==1){"Search watch changed; refresh"}
                db.delete("discovery_matches","watch_id=?",arrayOf(seed.watchId))
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        DownloadStateSignals.catalogChanged(signalContext)
    }

    // Older builds accepted some captions with escaped locators. Keep
    // them available for Stop, never send them, and do not let one such
    // row spin a wake every 30 seconds or starve an eligible watch.
    internal fun watchDelay(now:Long):Long?=readableDatabase.rawQuery(
        "SELECT term,due FROM discovery_seeds WHERE watch_id IS NOT NULL AND mode BETWEEN 0 AND 6 ORDER BY due",null
    ).use{c->
        while(c.moveToNext())if(AsterionSearchHub.watchable(c.getString(0)))
            return@use (c.getLong(1)-now).coerceAtLeast(30_000L)
        null
    }

    internal fun dueDiscoverySeeds(modes:List<Int>,limit:Int,force:Boolean=false):List<DiscoverySeed>{
        if(modes.isEmpty())return emptyList()
        val now=System.currentTimeMillis()
        val where=if(force)"last_checked<=?" else "due<=?"
        val args=listOf((if(force)now-60_000L else now).toString())+modes.map{it.toString()}
        return readWatches(where+" AND mode IN ("+modes.joinToString(","){"?"}+
            ") ORDER BY due,mode,term",args.toTypedArray(),limit.coerceIn(1,8))
    }
    internal fun finishDiscoverySeed(seed:DiscoverySeed,successful:Boolean){
        val now=System.currentTimeMillis()
        val delay=if(successful)6L*60*60*1000 else
            (15L*60*1000L shl seed.failures.coerceIn(0,5)).coerceAtMost(6L*60*60*1000L)
        val cv=ContentValues().apply{
            put("last_checked",now);put("due",now+delay)
            put("failures",if(successful)0 else (seed.failures+1).coerceAtMost(20))
        }
        writableDatabase.update("discovery_seeds",cv,"mode=? AND term=? AND watch_id=?",
            arrayOf(seed.mode.toString(),seed.term,seed.watchId))
    }

    /** Search results share the canonical index but are not source subscriptions.
     * A native source may later independently admit the same exact URL. */
    internal fun upsertDiscovery(items:List<IndexedItem>,watch:DiscoverySeed?=null):Int{
        val db=writableDatabase
        val fresh:Int
        db.beginTransaction()
        try{
            if(watch!=null&&!stillWatching(watch))return 0
            fresh=writeDiscoveryRows(db,items.asSequence(),watch)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        if(items.isNotEmpty())DownloadStateSignals.catalogChanged(signalContext)
        return fresh
    }

    /**
     * "Keep for Suggestions" is local and one-shot. The input is the public
     * result snapshot the owner saw, not catalogue cards, a private filter or
     * authority to repeat this search. Reuse the watch route sanitizer but
     * never insert a seed, touch an existing watch or wake a worker.
     */
    internal fun keepForSuggestions(term:String,results:Map<Int,Sequence<AsterionSearchHub.Found>>):Int{
        require(AsterionSearchHub.watchable(term)&&results.isNotEmpty())
        require(results.keys.all{it in 0..AsterionSearchHub.MODELS})
        val db=writableDatabase
        val fresh:Int
        db.beginTransactionNonExclusive()
        try{
            val now=System.currentTimeMillis()
            val registered=NexusSourceScope.registeredHosts(this)
            val items=results.asSequence().flatMap{(mode,hits)->
                hits.mapNotNull{hit->
                    if(Thread.currentThread().isInterrupted)throw InterruptedException()
                    if(mode<=2&&RegistrationMedia.pictureResult(hit.url,hit.kind,hit.referer))return@mapNotNull null
                    AsterionSearchHub.savedMatch(hit,term,mode,now)?.takeUnless{
                        NexusSourceScope.covered(registered,it.url,it.source,it.referer)
                    }
                }
            }
            fresh=writeDiscoveryRows(db,items,null)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        DownloadStateSignals.catalogChanged(signalContext)
        return fresh
    }

    private fun writeDiscoveryRows(db:SQLiteDatabase,items:Sequence<IndexedItem>,watch:DiscoverySeed?):Int{
        check(db.inTransaction())
        val hosts=if(watch?.externalOnly==true)NexusSourceScope.registeredHosts(this) else emptySet()
        var fresh=0
        for(item in items){
            if(watch!=null){
                check(item.discoveryQuery==watch.term&&item.area==AsterionSearchHub.modeArea(watch.mode))
                if(watch.externalOnly&&NexusSourceScope.covered(hosts,item.url,item.source,item.referer))continue
                // A shared entry can be observed through many watches. Store the
                // exact path, filename and referer that belong to this watch;
                // another query must not retarget it by updating entries.
                val route=AsterionSearchHub.storeResult(AsterionSearchHub.Found(
                    item.title,item.url,item.providerName.orEmpty(),item.preview.orEmpty(),
                    item.filename.orEmpty(),kind=item.kind,referer=item.referer.orEmpty(),creators=item.creators))
                db.execSQL("INSERT OR IGNORE INTO discovery_matches(watch_id,item_url,first_seen) VALUES(?,?,?)",
                    arrayOf<Any>(watch.watchId,item.url,item.discoveredAt))
                db.execSQL("UPDATE discovery_matches SET watch_route=? WHERE watch_id=? AND item_url=?",
                    arrayOf<Any>(route.toString(),watch.watchId,item.url))
            }
            val details=ContentValues().apply{
                item.filename?.takeIf{it.isNotBlank()}?.let{put("discovery_filename",it)}
                item.referer?.takeIf{it.isNotBlank()}?.let{put("discovery_referer",it)}
                item.providerName?.takeIf{it.isNotBlank()}?.let{put("discovery_provider",it)}
                item.discoveryQuery?.takeIf{it.isNotBlank()}?.let{put("discovery_query",it)}
                if(item.creators.isNotEmpty())put("discovery_creators",org.json.JSONArray(item.creators).toString())
            }
            val record=ContentValues(details).apply{
                put("url",item.url);put("title",item.title.take(220));put("source",item.source)
                put("area",item.area);put("kind",item.kind);put("discovered_at",item.discoveredAt)
                put("discovery_only",1);item.preview?.let{put("preview",it)}
            }
            if(db.insertWithOnConflict("entries",null,record,SQLiteDatabase.CONFLICT_IGNORE)!=-1L)fresh++
            else{
                // Refresh only the matching discovery route. In particular
                // a model search cannot attach a filename to a video or
                // retarget a queued, native or different referer's entry.
                val display=ContentValues(details).apply{
                    put("title",item.title.take(220))
                    put("preview",item.preview)
                    for(field in listOf("discovery_filename","discovery_referer","discovery_provider",
                        "discovery_query","discovery_creators"))if(!containsKey(field))putNull(field)
                }
                db.update("entries",display,"url=? AND source=? AND area=? AND kind=? AND discovery_only=1 AND queued=0",
                    arrayOf(item.url,item.source,item.area,item.kind))
            }
        }
        return fresh
    }
    internal data class WatchEdge(val time:Long,val url:String,val backwards:Boolean=false)
    internal data class WatchWindow(val rows:List<IndexedItem>,val previous:WatchEdge?,val next:WatchEdge?)
    private val watchSelect get()="SELECT "+discoveryColumns+",m.first_seen,entries.discovery_only,m.watch_route "+
        "FROM discovery_matches m JOIN entries ON entries.url=m.item_url "+
        "WHERE m.watch_id=? AND EXISTS (SELECT 1 FROM discovery_seeds s WHERE s.watch_id=m.watch_id "+
        "AND s.term=? AND s.mode=? AND s.external_only=?) "

    private fun watchedItem(c:android.database.Cursor,seed:DiscoverySeed):IndexedItem?{
        val indexed=discoveryItem(c)
        if(seed.mode<=2&&(RegistrationMedia.pictureResult(indexed.url,indexed.kind,indexed.source)||
            RegistrationMedia.pictureOnlyPublisher(indexed.referer)))return null
        // A registered publisher supersedes public guesses, not vice versa.
        if(c.getInt(14)==0)return indexed
        val mode=seed.mode
        val hit=if(c.isNull(15)){
            // v14/v15: no resolver snapshot. Only reuse compatible evidence from
            // this very query; otherwise wait for another authorized observation.
            if(indexed.discoveryQuery!=seed.term||indexed.area!=AsterionSearchHub.modeArea(mode)&&
                !(mode in 1..2&&indexed.area=="VIDEOS"&&indexed.kind=="video"))return null
            AsterionSearchHub.Found(indexed.title,indexed.url,indexed.providerName.orEmpty(),
                indexed.preview.orEmpty(),indexed.filename.orEmpty(),kind=indexed.kind,
                referer=indexed.referer.orEmpty(),creators=indexed.creators)
        }else runCatching{AsterionSearchHub.restoreResult(org.json.JSONObject(c.getString(15)))}.getOrNull()?:return null
        if(hit.url!=indexed.url)return null
        return AsterionSearchHub.savedMatch(hit,seed.term,mode,c.getLong(13))?.copy(queued=indexed.queued)
    }

    internal fun watchedMatch(seed:DiscoverySeed,url:String):IndexedItem?=
        readableDatabase.rawQuery(watchSelect+"AND m.item_url=?",watchArgs(seed)+url)
            .use{c->if(c.moveToFirst())watchedItem(c,seed) else null}

    /** Page eligible observations, not the first 24 raw rows. Exact tie-breaks
     * let a background refresh add new matches without moving the next page. */
    internal fun watchedWindow(seed:DiscoverySeed,edge:WatchEdge?,accept:(IndexedItem)->Boolean):WatchWindow{
        val back=edge?.backwards==true
        val order=if(back)" ORDER BY m.first_seen ASC,m.item_url DESC" else " ORDER BY m.first_seen DESC,m.item_url"
        val seek=if(back)" AND m.first_seen>=? AND (m.first_seen>? OR m.item_url<?)"
            else " AND m.first_seen<=? AND (m.first_seen<? OR m.item_url>?)"
        val accepted=ArrayList<Pair<WatchEdge,IndexedItem>>(25)
        var after=edge
        while(accepted.size<25){
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            val anchor=after
            val args=watchArgs(seed)+if(anchor==null)emptyArray<String>() else
                arrayOf(anchor.time.toString(),anchor.time.toString(),anchor.url)
            val sql=watchSelect+(if(anchor==null)"" else seek)+order+" LIMIT 64"
            var scanned=0
            readableDatabase.rawQuery(sql,args).use{c->
                while(accepted.size<25&&c.moveToNext()){
                    scanned++
                    val key=WatchEdge(c.getLong(13),c.getString(0))
                    after=key
                    val item=watchedItem(c,seed)?:continue
                    if(accept(item))accepted.add(key to item)
                }
            }
            if(scanned<64)break
        }
        val page=accepted.take(24).let{if(back)it.asReversed() else it}
        val more=accepted.size>24
        val hasPrevious=if(back)more else edge!=null
        val hasNext=if(back)edge!=null else more
        return WatchWindow(page.map{it.second},
            if(hasPrevious)page.firstOrNull()?.first?.copy(backwards=true) else null,
            if(hasNext)page.lastOrNull()?.first else null)
    }

    private fun discoveryItem(c:android.database.Cursor):IndexedItem{
        val creators=runCatching{
            val rows=org.json.JSONArray(c.getString(12)?:"[]")
            (0 until rows.length()).map{rows.optString(it)}.filter{it.isNotBlank()}
        }.getOrDefault(emptyList())
        return IndexedItem(c.getString(0),c.getString(1),c.getString(2),c.getString(3),
            c.getString(4),c.getString(5),c.getLong(6),c.getInt(7)==1,
            c.getString(8),c.getString(9),c.getString(10),c.getString(11),creators)
    }
    private val discoveryColumns="url,title,preview,source,area,kind,discovered_at,queued,"+
        "discovery_filename,discovery_referer,discovery_provider,discovery_query,discovery_creators"

    fun add(url:String,name:String,area:String,adapter:String="generic"){
        if(ProviderRetirement.isRetired(url)||RegistrationMedia.removedGallerySource(url))return
        val v=ContentValues().apply{
            put("url",url);put("name",name);put("area",area);put("adapter",adapter)
        }
        writableDatabase.insertWithOnConflict("sources",null,v,SQLiteDatabase.CONFLICT_IGNORE)
    }
    /** Preserve the selected module and identity even if the first network
     * inspection never returns. Pending rows have no acquisition authority. */
    internal fun registerPendingAdaptive(url:String,name:String,area:String):IndexedSource{
        require(area in AdaptiveProviderRouting.areas)
        require(RegistrationMedia.mayRegisterWebsite(url,area)){RegistrationMedia.PICTURE_WEBSITE}
        require(!ProviderRetirement.isRetired(url)&&AdaptiveProviderActions.websiteAddress(url)?.toString()==url)
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        val site:IndexedSource
        try{
            val inserted=db.insertWithOnConflict("sources",null,ContentValues().apply{
                put("url",url);put("name",name);put("area",area);put("module_area",area)
                put("adapter",AdaptiveProviderActions.PENDING);put("enabled",0)
                put("error","Adaptation pending")
            },SQLiteDatabase.CONFLICT_IGNORE)
            if(inserted!=-1L)SiteControls.startDisabled(signalContext,url)
            site=checkNotNull(exactSource(url))
            check(site.adapter==AdaptiveProviderActions.PENDING&&site.area==area){
                "Website already registered; existing provider and module retained"
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        DownloadStateSignals.catalogChanged(signalContext)
        return site
    }

    /** Stop and Retry each invalidate the prior admission proof. The
     * per-registration epoch and hold change atomically, independent of
     * in-memory workers and the recoverable catch-up journal. */
    internal fun changePendingHold(site:IndexedSource,stop:Boolean):IndexedSource{
        require(site.adapter==AdaptiveProviderActions.PENDING && PendingAdaptation.stopped(site)!=stop)
        val epoch=Math.addExact(site.historyEpoch,1L)
        val phase=if(stop)PendingAdaptation.STOPPED else "Adaptation pending"
        val updated=writableDatabase.compileStatement(
            "UPDATE sources SET error=?,history_epoch=? WHERE url=? AND adapter='adaptive_pending' AND area=? AND history_epoch=? AND (COALESCE(error,'')=?)=?"
        ).use{stmt->
            stmt.bindString(1,phase)
            stmt.bindLong(2,epoch)
            stmt.bindString(3,site.url)
            stmt.bindString(4,site.area)
            stmt.bindLong(5,site.historyEpoch)
            stmt.bindString(6,PendingAdaptation.STOPPED)
            stmt.bindLong(7,if(stop)0L else 1L)
            stmt.executeUpdateDelete()
        }
        check(updated==1){"Website registration changed; reopen its controls"}
        DownloadStateSignals.catalogChanged(signalContext)
        return site.copy(historyEpoch=epoch,error=phase)
    }

    internal fun recordPendingAdaptation(site:IndexedSource,message:String):Boolean{
        if(PendingAdaptation.stopped(site)||message==PendingAdaptation.STOPPED)return false
        val changed=writableDatabase.update("sources",ContentValues().apply{
            put("error",message.take(280));put("last_check",System.currentTimeMillis())
        },"url=? AND adapter=? AND area=? AND history_epoch=? AND COALESCE(error,'')<>?",arrayOf(site.url,
            AdaptiveProviderActions.PENDING,site.area,site.historyEpoch.toString(),PendingAdaptation.STOPPED))==1
        if(changed)DownloadStateSignals.catalogChanged(signalContext)
        return changed
    }

    /** Move only the known gallery registration and its native cards. The
     * per-source cursor, selection flags, receipts and any adaptive recipes
     * survive. An old explicit Video placement must not override this repair. */
    internal fun retainPhotoCatalogue(url:String){
        require(AdultGalleryActions.owns(url))
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            db.execSQL("""UPDATE sources SET module_area='ARTWORK'
                WHERE url=? AND module_area IN ('ADULT','HENTAI','VIDEOS')""",arrayOf(url))
            db.execSQL("""UPDATE sources SET area='ARTWORK',adapter='adult_gallery'
                WHERE url=? AND adapter NOT IN ('adaptive','adaptive_pending')
                AND (area<>'ARTWORK' OR adapter<>'adult_gallery')""",arrayOf(url))
            db.execSQL("""UPDATE entries SET area='ARTWORK' WHERE source=?
                AND area IN ('ADULT','HENTAI','VIDEOS') AND kind='gallery'
                AND EXISTS (SELECT 1 FROM sources s WHERE s.url=entries.source AND s.adapter='adult_gallery')""",arrayOf(url))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    /** Reclassify an owner-designated video source without deleting downloads,
     * indexed entries, selection flags, progress or saved pagination cursors.
     */
    fun migrateArea(url:String,area:String){
        require(area in setOf("ADULT","HENTAI","COSPLAY","VIDEOS","GAMES","TORRENTS"))
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            db.execSQL("UPDATE sources SET area=? WHERE url=? AND area<>? AND adapter NOT IN ('adaptive','adaptive_pending')",arrayOf(area,url,area))
            db.execSQL("""UPDATE entries SET area=? WHERE source=? AND area<>?
                AND EXISTS (SELECT 1 FROM sources s WHERE s.url=entries.source AND s.adapter NOT IN ('adaptive','adaptive_pending'))""",
                arrayOf(area,url,area))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    /** Promote supported torrent feeds into their own history engine without
     * resetting user's include/exclude preference or saved source metadata.
     */
    /** Preserve subscribed source identity and every discovered media row when
     * a provider officially migrates its domain (OMG.xxx -> OMG.porn).
     * Never auto-migrate to an unrelated redirect destination.
     */
    fun migrateOfficialSource(oldUrl:String,newUrl:String){
        if(oldUrl==newUrl || !SourceIndexParser.safe(oldUrl) ||
            !SourceIndexParser.safe(newUrl))return
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val old=db.rawQuery(
                "SELECT name,area,enabled,cursor,last_check,error,discovered,"+
                    "adapter,history_complete,module_area FROM sources WHERE url=?",
                arrayOf(oldUrl)).use{q->
                if(q.moveToFirst())List(10){n->
                    if(q.isNull(n))null else q.getString(n)
                }else null
            }?:run{db.setTransactionSuccessful();return}
            val newExists=db.rawQuery(
                "SELECT 1 FROM sources WHERE url=?",arrayOf(newUrl))
                .use{it.moveToFirst()}
            if(!newExists){
                db.execSQL("UPDATE sources SET url=? WHERE url=?",
                    arrayOf(newUrl,oldUrl))
            }else{
                db.execSQL(
                    "UPDATE sources SET enabled=?,cursor=COALESCE(cursor,?),"+
                    "last_check=MAX(last_check,?),"+
                    "discovered=MAX(discovered,?),"+
                    "history_complete=MAX(history_complete,?),module_area=COALESCE(module_area,?) WHERE url=?",
                    arrayOf(old[2]?: "1",old[3],old[4]?: "0",
                        old[6]?: "0",old[8]?: "0",old[9],newUrl))
                db.delete("sources","url=?",arrayOf(oldUrl))
            }
            db.execSQL("UPDATE entries SET source=? WHERE source=?",
                arrayOf(newUrl,oldUrl))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    /** Move only verified first-party torrent identities out of Adult/Video
     * presentation. Preserve every original row, retry, status and date.
     * The native TorrentFeedDb remains the actual torrent catalog owner. */
    fun migrateNativeTorrentPlacement(){
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            db.execSQL(
                "UPDATE entries SET area='TORRENTS' " +
                "WHERE kind='torrent' AND area<>'TORRENTS' AND (" +
                "url LIKE 'https://xxxclub.to/torrents/%' OR " +
                "url LIKE 'https://www.xxxclub.to/torrents/%' OR " +
                "url LIKE 'https://onejav.com/torrent/%' OR " +
                "url LIKE 'https://www.onejav.com/torrent/%')")
            db.execSQL(
                "UPDATE sources SET area='TORRENTS',adapter='native' " +
                "WHERE url IN ('https://xxxclub.to/'," +
                "'https://xxxclub.to/torrents/browse/all/'," +
                "'https://onejav.com/','https://www.onejav.com/')")
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    /** Enrollment is allowed to promote only generic or already adaptive sources.
     * Never touch the download ledger, receipt, selection or history state. */
    internal fun classifyAdaptiveProvider(url:String,area:String){
        require(area in AdaptiveProviderRouting.areas)
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val changed=db.update("sources",ContentValues().apply{
                put("area",area)
                put("adapter",AdaptiveProviderActions.ADAPTER)
            },"url=? AND adapter IN ('generic','adaptive')",arrayOf(url))
            check(changed==1){"A native source already owns this provider"}
            // Old adaptive entries were all labelled COSPLAY. Preserve their
            // actual media kind and queued state while repairing the UI module.
            db.execSQL("""UPDATE entries SET area=CASE kind
                WHEN 'provider_video' THEN 'VIDEOS' ELSE ? END
                WHERE source=? AND kind IN ('provider_album','provider_video','provider_file')""",arrayOf(area,url))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    fun setAdapter(url:String,adapter:String){
        require(adapter in setOf("native","generic",AdultGalleryActions.INDEX_ADAPTER))
        writableDatabase.update("sources",ContentValues().apply{
            put("adapter",adapter)
        },"url=? AND adapter NOT IN ('adaptive','adaptive_pending')",arrayOf(url))
    }
    fun enable(url:String,value:Boolean){
        val v=ContentValues().apply{put("enabled",if(value)1 else 0)}
        writableDatabase.update("sources",v,"url=?",arrayOf(url))
    }
    fun reset(url:String){
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            db.execSQL("""UPDATE sources SET cursor=NULL,error=NULL,history_complete=0,
                history_epoch=history_epoch+1 WHERE url=? AND adapter<>'adaptive_pending'""",arrayOf(url))
            db.delete("adaptive_history_pages","source=?",arrayOf(url))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        DownloadStateSignals.catalogChanged(signalContext)
    }

    internal data class AdaptiveHistoryStep(val epoch:Long,val current:String,val next:String?,
                                           val explicitEnd:Boolean=false,val verifiedJson:Boolean=false){
        init{require(!explicitEnd||next==null)}
    }

    /** All accepted rows, the durable visited-page ledger and the cursor
     * commit together. A killed worker cannot advance over unsaved entries;
     * a reset or concurrent worker invalidates an in-flight history slice. */
    internal fun commitAdaptivePage(
        url:String,name:String,area:String,items:List<IndexedItem>,
        register:Boolean=false,history:AdaptiveHistoryStep?=null,
        rootObserved:Boolean=false,firstNext:String?=null,
        allowAdditionalAreas:Boolean=false,allowDisabledHistory:Boolean=false,
        repairExpected:IndexedSource?=null,
        verifiedRoutes:Map<String,com.azrael.galleryflow.AdaptiveRecipe> = emptyMap(),
        continuationBlocked:Boolean=false,refreshHead:IndexedSource?=null,
        expected:IndexedSource?=null,active:()->Boolean={true}
    ):Boolean{
        require(area in AdaptiveProviderRouting.areas)
        require(history?.verifiedJson!=true)
        val byUrl=items.associateBy{it.url}
        require(verifiedRoutes.all{(address,recipe)->byUrl[address]?.let{item->
            AdaptiveProviderRouting.accepts(item.area,recipe.kind,recipe.fileArea)&&
                item.kind==AdaptiveProviderRouting.itemKind(recipe.kind)
        }==true})
        require(repairExpected==null||register&&rootObserved&&history==null&&
            repairExpected.url==url&&repairExpected.area==area&&items.isNotEmpty())
        require(!rootObserved||register&&history==null)
        require(refreshHead==null||!register&&history==null&&refreshHead.historyComplete&&
            refreshHead.url==url&&refreshHead.area==area)
        require(!continuationBlocked||firstNext==null&&history?.next==null)
        require(firstNext==null||(rootObserved||refreshHead!=null)&&firstNext!=url)
        require(listOfNotNull(url,firstNext,history?.current,history?.next).all{
            com.azrael.galleryflow.GalleryListing.retainable(it)&&
                com.azrael.galleryflow.AdaptiveProviderUrl.samePublisher(url,it)
        })
        require(items.all{it.source==url&&it.area in AdaptiveProviderRouting.areas&&
            com.azrael.galleryflow.GalleryListing.retainable(it.url)&&
            it.preview?.let(com.azrael.galleryflow.GalleryListing::retainable)!=false&&
            (allowAdditionalAreas||it.area==area)&&
            it.kind in setOf("provider_album","provider_video","provider_file")})
        if(ProviderRetirement.isRetired(url))return false
        if(repairExpected!=null && PendingAdaptation.stopped(repairExpected))return false
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            if(register&&repairExpected==null){
                db.insertWithOnConflict("sources",null,ContentValues().apply{
                    put("url",url);put("name",name);put("area",area)
                    put("adapter",AdaptiveProviderActions.ADAPTER)
                },SQLiteDatabase.CONFLICT_IGNORE)
            }
            data class State(val adapter:String,val area:String,val cursor:String?,
                val complete:Boolean,val epoch:Long,val enabled:Boolean)
            val state=db.rawQuery("""SELECT adapter,area,cursor,history_complete,history_epoch,enabled
                FROM sources WHERE url=? AND NOT (adapter='adaptive_pending' AND COALESCE(error,'')=?)""",
                arrayOf(url,PendingAdaptation.STOPPED)).use{c->
                if(c.moveToFirst())State(c.getString(0),c.getString(1),c.getString(2),
                    c.getInt(3)==1,c.getLong(4),c.getInt(5)==1)else null
            }?:return false
            if(!active())return false
            if(expected!=null && (expected.url!=url || expected.adapter!=state.adapter ||
                    expected.area!=state.area || expected.historyEpoch!=state.epoch ||
                    !state.enabled&&!allowDisabledHistory))return false
            if(refreshHead!=null && (!state.complete || state.epoch!=refreshHead.historyEpoch ||
                state.adapter!=AdaptiveProviderActions.ADAPTER || state.area!=refreshHead.area ||
                (!state.enabled&&!allowDisabledHistory)))return false
            if(repairExpected!=null && (state.adapter!=repairExpected.adapter||
                state.area!=repairExpected.area||state.epoch!=repairExpected.historyEpoch))return false
            if(state.adapter!=AdaptiveProviderActions.ADAPTER){
                check(register && (state.adapter=="generic"||repairExpected!=null)){
                    "A native source already owns this provider; use explicit adaptation"
                }
            }
            if(!register&&!allowAdditionalAreas&&state.area!=area)
                throw IllegalStateException("Provider page belongs to a different content module; retained ownership unchanged")
            // Existing adaptive registrations have one physical identity and
            // history cursor. The primary area is not a blanket item label.
            val promotedProvider=state.adapter!="adaptive"||(register&&state.area!=area)||repairExpected!=null
            if(promotedProvider){
                // Old generic offsets or differently classified history
                // cannot be resumed as the verified provider's page cursor.
                db.execSQL("UPDATE sources SET cursor=NULL,history_complete=0,history_epoch=history_epoch+1 WHERE url=?",arrayOf(url))
                db.delete("adaptive_history_pages","source=?",arrayOf(url))
            }
            if(history!=null){
                if((!state.enabled&&!allowDisabledHistory) || state.complete || state.epoch!=history.epoch ||
                    (state.cursor?:url)!=history.current)return false
                fun visited(page:String):Boolean=db.rawQuery(
                    "SELECT 1 FROM adaptive_history_pages WHERE source=? AND page=?",
                    arrayOf(url,page)).use{it.moveToFirst()}
                check(!visited(history.current) && (history.next==null ||
                    history.next!=history.current && !visited(history.next))){
                    "Provider catalogue repeated a previously committed pagination cursor"
                }
            }
            if(promotedProvider){
                db.execSQL("UPDATE sources SET area=?,adapter='adaptive' WHERE url=?",arrayOf(area,url))
                if(state.adapter==AdaptiveProviderActions.PENDING)
                    db.execSQL("UPDATE sources SET name=?,module_area=? WHERE url=?",arrayOf(name,area,url))
            }
            val evidenceEpoch=if(promotedProvider)Math.addExact(state.epoch,1L) else state.epoch
            var fresh=0
            var admittedRepair=0
            for((position,item) in items.withIndex()){
                if(position%32==0 && !active())return false
                val verified=verifiedRoutes[item.url]
                val row=ContentValues().apply{
                    put("url",item.url);put("source",url);put("title",item.title.take(220))
                    put("area",item.area);put("kind",item.kind);put("discovered_at",item.discoveredAt)
                    item.preview?.takeIf{it.isNotBlank()}?.let{put("preview",it)}
                }
                if(db.insertWithOnConflict("entries",null,row,SQLiteDatabase.CONFLICT_IGNORE)!=-1L){
                    fresh++
                }else{
                    val route=ContentValues().apply{
                        put("source",url);put("area",item.area);put("kind",item.kind)
                        put("title",item.title.take(220));put("discovery_only",0)
                        item.preview?.takeIf{it.isNotBlank()}?.let{put("preview",it)}
                    }
                    val promoted=db.update("entries",route,"url=? AND discovery_only=1",arrayOf(item.url))
                    if(promoted>0)fresh+=promoted
                    else{
                        // Never steal an existing native or other source's
                        // canonical route. Retain its queued/retry receipts.
                        route.remove("source");route.remove("discovery_only")
                        val existingFilter=if(state.adapter=="generic"||repairExpected!=null)
                            "url=? AND source=?" else
                            "url=? AND source=? AND kind IN ('provider_album','provider_video','provider_file')"
                        // A later unsampled listing may refresh the title or
                        // preview but cannot rewrite a selection's exact kind.
                        if(verified==null&&db.rawQuery(
                                "SELECT 1 FROM entries WHERE url=? AND source=? AND area=? AND adaptive_recipe IS NOT NULL AND adaptive_recipe_epoch=?",
                                arrayOf(item.url,url,item.area,evidenceEpoch.toString())).use{it.moveToFirst()})
                            route.remove("kind")
                        db.update("entries",route,existingFilter,arrayOf(item.url,url))
                    }
                }
                if(verified!=null){
                    val bound=db.update("entries",ContentValues().apply{
                        put("adaptive_recipe",com.azrael.galleryflow.AdaptiveRecipeHistory.encode(verified).toString())
                        put("adaptive_recipe_epoch",evidenceEpoch)
                    },"url=? AND source=? AND area=? AND discovery_only=0 AND kind=?",
                        arrayOf(item.url,url,item.area,item.kind))
                    // An unsampled card is only a provisional hint. If all
                    // verified routes belong to a different registration,
                    // roll back promotion, ledger changes and cursor too.
                    if(repairExpected!=null && item.area==area && bound==1)admittedRepair++
                }
                // A stable insertion sequence is independent of publisher
                // sort order, page count, new head records and DB rowid.
                // Only admit canonical adaptive ownership, never a conflicting
                // native entry. History and acquisition work commit together.
                db.execSQL("""INSERT OR IGNORE INTO adaptive_acquisition(source,url)
                    SELECT source,url FROM entries WHERE source=? AND url=? AND discovery_only=0
                      AND kind IN ('provider_album','provider_video','provider_file')""",arrayOf(url,item.url))
            }
            check(repairExpected==null||admittedRepair>0){
                "No verified selection belongs to this provider; existing route retained"
            }
            db.execSQL("UPDATE sources SET discovered=discovered+?,last_check=? WHERE url=?",
                arrayOf(fresh,System.currentTimeMillis(),url))
            // Enrollment has already verified the first page. Commit it
            // exactly once instead of refetching it on the next history pass.
            val initial=rootObserved&&(promotedProvider||state.cursor==null&&!state.complete&&
                !db.rawQuery("SELECT 1 FROM adaptive_history_pages WHERE source=? AND page=?",arrayOf(url,url)).use{it.moveToFirst()})
            // A refresh may expose a previously absent history tail. Never
            // disturb an unrelated cursor or promote preview-only coverage.
            val reopened=refreshHead!=null && (continuationBlocked || firstNext!=null &&
                !db.rawQuery("SELECT 1 FROM adaptive_history_pages WHERE source=? AND page=?",
                    arrayOf(url,firstNext)).use{it.moveToFirst()})
            if(reopened)db.delete("adaptive_history_pages","source=?",arrayOf(url))
            if(initial||reopened||history!=null){
                val page=history?.current?:url
                val next=if(history!=null)history.next else firstNext
                if(!continuationBlocked)rememberPage(db,url,page,items,history)
                db.update("sources",ContentValues().apply{
                    when{
                        continuationBlocked->put("cursor",page)
                        next!=null->put("cursor",next)
                        else->putNull("cursor")
                    }
                    put("history_complete",if(!continuationBlocked&&next==null)1 else 0)
                    if(continuationBlocked)put("error",AdaptiveProviderActions.CONTINUATION_BLOCKED)
                    else putNull("error")
                },"url=?",arrayOf(url))
            }else if(refreshHead!=null)db.execSQL("UPDATE sources SET error=NULL WHERE url=?",arrayOf(url))
            if(!active())return false
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        DownloadStateSignals.changed(signalContext)
        DownloadStateSignals.catalogChanged(signalContext)
        return true
    }
    /** Return only exact registered items, never a conflicting native
     * source's row or a merely discovered suggestion. Chunk SQL bindings
     * below SQLite's variable limit even for large catalogue pages. */
    internal fun admittedAdaptiveItems(source:String,urls:List<String>):List<IndexedItem>{
        val byUrl=hashMapOf<String,IndexedItem>()
        for(chunk in urls.distinct().chunked(400)){
            val args=(listOf(source)+chunk).toTypedArray()
            readableDatabase.rawQuery("SELECT "+discoveryColumns+" FROM entries WHERE source=? AND "+
                "discovery_only=0 AND kind IN ('provider_album','provider_video','provider_file') AND url IN ("+
                chunk.joinToString(","){"?"}+")",args).use{c->
                    while(c.moveToNext()){val item=discoveryItem(c);byUrl[item.url]=item}
                }
        }
        return urls.distinct().mapNotNull{byUrl[it]}
    }
    /** A recipe is scoped to the exact selected URL and registration epoch,
     * and does not attest that the publisher's bytes are unchanged. */
    internal fun adaptiveSelectionRecipe(source:IndexedSource,address:String):com.azrael.galleryflow.AdaptiveRecipe?=
        readableDatabase.rawQuery("""SELECT e.adaptive_recipe FROM entries e
            JOIN sources s ON s.url=e.source WHERE e.source=? AND e.url=? AND e.area=?
              AND e.discovery_only=0 AND e.adaptive_recipe_epoch=s.history_epoch
              AND s.history_epoch=? AND s.adapter='adaptive' AND s.area=?""",
            arrayOf(source.url,address,source.area,source.historyEpoch.toString(),source.area)).use{c->
                if(!c.moveToFirst()||c.isNull(0))null else
                    com.azrael.galleryflow.AdaptiveRecipeHistory.decode(org.json.JSONObject(c.getString(0)))
            }

    /** Commit actual selected-original routing after complete verification.
     * Preserve the canonical entry, acquisition position, queued state and
     * historical original receipts. A reset/reassignment rejects stale work. */
    internal fun reconcileAdaptiveSelection(source:IndexedSource,address:String,
        recipe:com.azrael.galleryflow.AdaptiveRecipe):Boolean{
        require(AdaptiveProviderRouting.accepts(source.area,recipe.kind,recipe.fileArea))
        val db=writableDatabase
        var changed=false
        db.beginTransactionNonExclusive()
        try{
            val valid=db.rawQuery("""SELECT 1 FROM sources WHERE url=? AND area=?
                AND adapter='adaptive' AND history_epoch=?""",
                arrayOf(source.url,source.area,source.historyEpoch.toString())).use{it.moveToFirst()}
            if(!valid||ProviderRetirement.isRetired(source.url))return false
            // Enumeration can supply an as-yet unindexed card. Do not claim
            // its ownership here or steal a conflicting registered entry.
            val owned=db.rawQuery("SELECT source,area,discovery_only FROM entries WHERE url=?",
                arrayOf(address)).use{c->
                    if(!c.moveToFirst()||c.getInt(2)==1)null else c.getString(0)==source.url&&c.getString(1)==source.area
                }
            if(owned==false)return false
            if(owned==true)changed=db.update("entries",ContentValues().apply{
                put("kind",AdaptiveProviderRouting.itemKind(recipe.kind))
                put("adaptive_recipe",com.azrael.galleryflow.AdaptiveRecipeHistory.encode(recipe).toString())
                put("adaptive_recipe_epoch",source.historyEpoch)
            },"url=? AND source=? AND area=? AND discovery_only=0 AND kind IN ('provider_album','provider_video','provider_file')",
                arrayOf(address,source.url,source.area))==1
            if(owned==true&&!changed)return false
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        if(changed)DownloadStateSignals.catalogChanged(signalContext)
        return true
    }

    internal fun adaptiveBrowsePage(source:String,area:String,offset:Int,limit:Int,query:String=""):List<IndexedItem>{
        val rows=mutableListOf<IndexedItem>()
        val literal=query.trim().take(240).replace("!","!!").replace("%","!%").replace("_","!_")
        val where=if(literal.isEmpty())"" else "AND title LIKE ? ESCAPE '!' "
        val args=mutableListOf(source,area)
        if(literal.isNotEmpty())args.add("%"+literal+"%")
        args.add(limit.coerceIn(1,100).toString())
        args.add(offset.coerceAtLeast(0).toString())
        readableDatabase.rawQuery("SELECT "+discoveryColumns+" FROM entries WHERE source=? AND area=? "+
            "AND discovery_only=0 AND kind IN ('provider_album','provider_video','provider_file') "+where+
            "ORDER BY discovered_at DESC,url ASC LIMIT ? OFFSET ?",args.toTypedArray()).use{c->
            while(c.moveToNext())rows+=discoveryItem(c)
        }
        return rows
    }
    internal data class AdaptiveAcquisitionRow(val position:Long,val url:String,val title:String)
    internal fun pendingAdaptiveAcquisition(source:String,limit:Int):List<AdaptiveAcquisitionRow>{
        val rows=mutableListOf<AdaptiveAcquisitionRow>()
        readableDatabase.rawQuery("""SELECT q.position,e.url,e.title FROM adaptive_acquisition q
            JOIN entries e ON e.source=q.source AND e.url=q.url
            JOIN sources s ON s.url=q.source AND s.adapter='adaptive'
            WHERE q.source=? AND q.attempted=0 AND e.area=s.area AND e.discovery_only=0
              AND e.kind IN ('provider_album','provider_video','provider_file')
            ORDER BY q.position LIMIT ?""",arrayOf(source,limit.coerceIn(1,100).toString())).use{c->
            while(c.moveToNext())rows+=AdaptiveAcquisitionRow(c.getLong(0),c.getString(1),c.getString(2))
        }
        return rows
    }

    /** Advance only after the native gallery ledger has either committed
     * verified receipts or saved a durable retry. If the process dies before
     * this write, replaying the same URL is safe and receipt-deduplicated. */
    internal fun acknowledgeAdaptiveAcquisition(source:String,row:AdaptiveAcquisitionRow):Boolean=
        writableDatabase.update("adaptive_acquisition",ContentValues().apply{put("attempted",1)},
            "source=? AND url=? AND position=? AND attempted=0",
            arrayOf(source,row.url,row.position.toString()))==1

    /** A provider may have multiple verified module memberships, but
     * scheduling always consumes one physical source and one cursor. */
    internal fun adaptiveModuleCounts():Map<String,Map<String,Int>>{
        val result=linkedMapOf<String,MutableMap<String,Int>>()
        readableDatabase.rawQuery("""SELECT e.source,e.area,COUNT(*) FROM entries e
            JOIN sources s ON s.url=e.source AND s.adapter='adaptive'
            WHERE e.discovery_only=0 AND e.kind IN ('provider_album','provider_video','provider_file')
            GROUP BY e.source,e.area""",null).use{c->
            while(c.moveToNext())result.getOrPut(c.getString(0)){linkedMapOf()}[c.getString(1)]=c.getInt(2)
        }
        return result
    }

    internal fun sourcesForArea(area:String?):List<IndexedSource>{
        val all=sources()
        if(area==null||area=="ALL")return all
        return all.filter{it.area==area&&RegistrationMedia.mayUseModule(it.url,area)}
    }

    fun update(url:String,cursor:String?,error:String?,count:Int,
               historyComplete:Boolean?=null){
        val v=ContentValues().apply{
            if(cursor==null)putNull("cursor") else put("cursor",cursor)
            if(error==null)putNull("error") else put("error",error.take(280))
            put("last_check",System.currentTimeMillis())
            put("discovered",count)
            if(historyComplete!=null)put("history_complete",if(historyComplete)1 else 0)
        }
        writableDatabase.update("sources",v,"url=? AND adapter<>'adaptive_pending'",arrayOf(url))
        DownloadStateSignals.changed(signalContext)
        DownloadStateSignals.catalogChanged(signalContext)
    }
    /** Preview-only publication must not write a stale history cursor or completion flag. */
    fun recordPreview(url:String,fresh:Int){
        writableDatabase.execSQL("UPDATE sources SET discovered=discovered+?,last_check=? WHERE url=?",
            arrayOf(fresh.coerceAtLeast(0),System.currentTimeMillis(),url))
        DownloadStateSignals.changed(signalContext)
        DownloadStateSignals.catalogChanged(signalContext)
    }
    /** A failed page must never roll back the last successful backfill cursor/count. */
    /** Remove only a disproven *generic parser* warning on a provider with
     * actual independently indexed native-gallery covers. Never clear HTTP
     * 401/403, authorization, transfer or original-file errors.
     */
    fun clearStaleNativePreviewError(url:String){
        writableDatabase.execSQL(
            """UPDATE sources SET error=NULL
               WHERE url=? AND area='COSPLAY' AND adapter='native'
                 AND error LIKE 'No supported public media%'""",
            arrayOf(url))
    }
    fun failure(url:String,reason:String,expected:IndexedSource?=null){
        if(expected!=null&&expected.url!=url)return
        val v=ContentValues().apply{
            put("error",reason.replace(Regex("""(?i)https?://\S+"""),"[address]").take(280))
            put("last_check",System.currentTimeMillis())
        }
        val scope=if(expected==null)"" else " AND adapter=? AND area=? AND history_epoch=? AND enabled=?"
        val args=if(expected==null)arrayOf(url)else arrayOf(url,expected.adapter,expected.area,
            expected.historyEpoch.toString(),if(expected.enabled)"1" else "0")
        if(writableDatabase.update("sources",v,"url=? AND adapter<>'adaptive_pending'"+scope,args)!=1)return
        DownloadStateSignals.changed(signalContext)
        DownloadStateSignals.catalogChanged(signalContext)
    }
    // A module is the owner's catalogue placement, not a transfer recipe.
    // Keep original adapter, media kind, receipts, cursors and storage routing.
    private fun moduleExpression(table:String)="COALESCE($table.module_area,CASE WHEN $table.adapter='"+
        AdultGalleryActions.INDEX_ADAPTER+"' THEN 'ARTWORK' ELSE $table.area END)"
    /** Move the exact selected registration, not its same-host neighbors.
     * A pending source changes recipe area and invalidates older discovery;
     * a verified source retains its recipe, cursor and transfer authority. */
    internal fun moveRegisteredWebsite(address:String,module:String):Int{
        require(module in AdaptiveProviderRouting.areas || module in setOf("X","KOIKATSU","TORRENTS"))
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            val site=exactSource(address)?.takeUnless{ProviderRetirement.isRetired(it.url)}
                ?:error("The selected registration changed. Open Sources and choose it again.")
            val pending=site.adapter==AdaptiveProviderActions.PENDING
            if(pending)require(module in AdaptiveProviderRouting.areas)
            require(RegistrationMedia.mayPlace(site,module)){RegistrationMedia.PICTURE_WEBSITE}
            val changeRecipe=pending&&site.area!=module
            val epoch=if(changeRecipe)Math.addExact(site.historyEpoch,1L) else site.historyEpoch
            val nextArea=if(changeRecipe)module else site.area
            val count=db.compileStatement(
                "UPDATE sources SET module_area=?,area=?,history_epoch=?,error=CASE WHEN ?=1 THEN 'Adaptation pending' ELSE error END WHERE url=? AND adapter=? AND area=? AND history_epoch=?"
            ).use{stmt->
                stmt.bindString(1,module)
                stmt.bindString(2,nextArea)
                stmt.bindLong(3,epoch)
                stmt.bindLong(4,if(changeRecipe&&!PendingAdaptation.stopped(site))1L else 0L)
                stmt.bindString(5,site.url)
                stmt.bindString(6,site.adapter)
                stmt.bindString(7,site.area)
                stmt.bindLong(8,site.historyEpoch)
                stmt.executeUpdateDelete()
            }
            check(count==1){"The selected registration changed. Open Sources and choose it again."}
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        DownloadStateSignals.catalogChanged(signalContext)
        return 1
    }
    fun sources():List<IndexedSource> = readSources(null)
    internal fun exactSource(address:String):IndexedSource?=readSources(address).singleOrNull()
    internal fun hasRegisteredVideoPublisher(address:String):Boolean {
        val key=SiteControls.key(address)
        require(key.isNotBlank())
        return readableDatabase.rawQuery("SELECT url FROM sources",null).use{rows->
            while(rows.moveToNext()){
                if(Thread.currentThread().isInterrupted)throw InterruptedException()
                if(SiteControls.key(rows.getString(0))==key)return@use true
            }
            false
        }
    }
    /** Exact URLs use the primary index. The fallback covers only legacy
     * URL spellings and approved native aliases, never another feed on the
     * same host. Two matches suffice to report ambiguity without choosing. */
    internal fun matchingRegistrations(address:String):List<IndexedSource>{
        exactSource(address)?.let{return listOf(it)}
        val host=SiteControls.key(address)
        val key=SiteControls.registrationKey(address)
        if(host.isBlank()||key.isBlank())return emptyList()
        val matches=ArrayList<String>(2)
        readableDatabase.rawQuery("SELECT url FROM sources",null).use{c->
            while(matches.size<2&&c.moveToNext()){
                if(Thread.currentThread().isInterrupted)throw InterruptedException()
                val url=c.getString(0)
                if(SiteControls.key(url)==host&&!ProviderRetirement.isRetired(url)&&
                    SiteControls.registrationKey(url)==key)matches.add(url)
            }
        }
        return matches.mapNotNull(::exactSource)
    }
    private fun readSources(address:String?):List<IndexedSource>{
        val out=ArrayList<IndexedSource>()
        readableDatabase.rawQuery("SELECT url,name,area,enabled,cursor,last_check,error,"+
                "discovered,adapter,history_complete,history_epoch,"+moduleExpression("sources")+
                " FROM sources "+(if(address==null)"ORDER BY name COLLATE NOCASE" else "WHERE url=?"),
                address?.let{arrayOf(it)}).use{c->
            while(c.moveToNext()){
                val url=c.getString(0);val area=c.getString(2);val adapter=c.getString(8)
                out+=IndexedSource(url,c.getString(1),area,c.getInt(3)==1,c.getString(4),c.getLong(5),
                    c.getString(6),c.getInt(7),adapter,c.getInt(9)==1,c.getLong(10),
                    RegistrationMedia.module(url,area,adapter,c.getString(11)))
            }
        }
        return out
    }
    internal fun retainGallerySource(url:String,name:String):IndexedSource{
        require(SourceIndexParser.safe(url)&&!ProviderRetirement.isRetired(url))
        writableDatabase.insertWithOnConflict("sources",null,ContentValues().apply{
            put("url",url);put("name",name.take(160));put("area","COSPLAY")
            put("adapter","native");put("enabled",0)
        },SQLiteDatabase.CONFLICT_IGNORE)
        return checkNotNull(exactSource(url)){"Gallery source could not be retained"}
    }
    internal fun retainVideoWatch(url:String,name:String,area:String,enabled:Boolean):IndexedSource{
        require(area in setOf("ADULT","HENTAI","VIDEOS","CREATORS") &&
            SourceIndexParser.safe(url)&&!ProviderRetirement.isRetired(url)&&RegistrationMedia.videoWatchAddress(url))
        writableDatabase.insertWithOnConflict("sources",null,ContentValues().apply{
            put("url",url);put("name",name);put("area",area);put("adapter","native")
            put("enabled",if(enabled)1 else 0)
        },SQLiteDatabase.CONFLICT_IGNORE)
        return checkNotNull(exactSource(url)){"Video registration could not be retained"}
    }
    internal fun videoPageFailure(source:IndexedSource,reason:String){
        val changed=writableDatabase.update("sources",ContentValues().apply{
            put("last_check",System.currentTimeMillis());put("error",reason.take(280))
        },"url=? AND area=? AND adapter=? AND history_epoch=? AND COALESCE(cursor,'')=? AND history_complete=?",
            arrayOf(source.url,source.area,source.adapter,source.historyEpoch.toString(),
                source.cursor.orEmpty(),if(source.historyComplete)"1" else "0"))
        if(changed==1)DownloadStateSignals.catalogChanged(signalContext)
    }
    fun upsert(item:IndexedItem):Boolean {
        val inserted=upsertRow(writableDatabase,item)
        if(inserted||!item.preview.isNullOrBlank())DownloadStateSignals.changed(signalContext)
        DownloadStateSignals.catalogChanged(signalContext)
        return inserted
    }
    private fun upsertRow(db:SQLiteDatabase,item:IndexedItem):Boolean {
        val v=ContentValues().apply{
            put("url",item.url);put("title",item.title.take(220))
            put("source",item.source);put("area",item.area);put("kind",item.kind)
            if(item.preview!=null)put("preview",item.preview)
            put("discovered_at",item.discoveredAt)
        }
        val inserted=db.insertWithOnConflict("entries",null,v,
            SQLiteDatabase.CONFLICT_IGNORE)!=-1L
        if(!inserted){
            // Existing cards can gain a real preview on later scans; retain original
            // queue state and discovery order instead of incorrectly resetting them.
            val refreshed=ContentValues().apply{
                put("title",item.title.take(220))
                if(!item.preview.isNullOrBlank())put("preview",item.preview)
            }
            db.update("entries",refreshed,"url=? AND (source=? OR discovery_only=1)",arrayOf(item.url,item.source))
            // A genuine source scan can promote an external suggestion to
            // that source's established policy without resetting queue state.
            val native=ContentValues().apply{
                put("source",item.source);put("area",item.area);put("kind",item.kind);put("discovery_only",0)
            }
            db.update("entries",native,"url=? AND discovery_only=1",arrayOf(item.url))
            // A previously indexed PDF was stored as a page. An exact new
            // publisher file control may repair that card after refresh,
            // not reassign the source, age, publication or dispatch.
            if(SourceIndexParser.selectablePublisherPdf(item)){
                db.update("entries",ContentValues().apply{
                    put("kind","pdf");put("detail_checked",1);put("detail_attempts",0)
                    put("detail_retry_after",0L);putNull("detail_error")
                },"url=? AND source=? AND area=? AND kind=? AND discovery_only=0 AND queued=0 "+
                    "AND publisher_file IS NULL AND dispatch_claim IS NULL AND EXISTS (SELECT 1 FROM sources s "+
                    "WHERE s.url=entries.source AND s.area=entries.area AND s.adapter='generic')",
                    arrayOf(item.url,item.source,item.area,item.area.lowercase(Locale.ROOT)))
            }
        }
        return inserted
    }

    internal fun retainedPublisherPdf(item:IndexedItem):Boolean{
        if(!SourceIndexParser.selectablePublisherPdf(item))return false
        return readableDatabase.rawQuery(
            "SELECT 1 FROM entries WHERE url=? AND source=? AND area=? AND kind='pdf' AND discovered_at=? "+
                "AND discovery_only=0 AND queued=0 AND detail_checked<>2 AND publisher_file IS NULL "+
                "AND EXISTS (SELECT 1 FROM sources s "+
                "WHERE s.url=entries.source AND s.area=entries.area AND s.adapter='generic')",
            arrayOf(item.url,item.source,item.area,item.discoveredAt.toString())).use{it.moveToFirst()}
    }

    internal fun visitedListing(source:String,page:String):Boolean=readableDatabase.rawQuery(
        "SELECT 1 FROM adaptive_history_pages WHERE source=? AND page=?",arrayOf(source,page)
    ).use{it.moveToFirst()}

    /** Classify outside the write transaction. Large catalogue responses
     * must remain interruptible during URL and nested-caption checks too. */
    private fun publicEntries(items:List<IndexedItem>,active:()->Boolean):List<IndexedItem>?{
        val retained=ArrayList<IndexedItem>(items.size)
        for((position,item) in items.withIndex()){
            if(position%32==0&&!active())return null
            SourceIndexParser.publicCard(item)?.let{retained.add(it)}
        }
        return retained
    }

    /** Commit catalogue rows and the exact next history cursor together.
     * A stale fetch following a reset or another worker cannot advance it. */
    internal fun commitListingPage(source:IndexedSource,items:List<IndexedItem>,
        step:AdaptiveHistoryStep?,allowDisabled:Boolean,blocked:Boolean=false,active:()->Boolean):Boolean{
        require(!AdaptiveProviderActions.isRegistration(source.adapter))
        require(!blocked||step!=null&&step.next==null)
        require(items.all{it.source==source.url&&it.area==source.area})
        val retained=if(source.adapter=="generic"){publicEntries(items,active)?:return false}else items
        val withheld=retained.size!=items.size||source.adapter=="generic"&&step!=null&&
            (!AsterionSearchHub.stablePublicLink(step.current)||step.next?.let{!AsterionSearchHub.stablePublicLink(it)}==true)
        if(step!=null){
            require(step.epoch==source.historyEpoch&&SourceIndexParser.safe(step.current)&&
                SourceIndexParser.sameSite(source.url,step.current))
            require(step.next==null||SourceIndexParser.safe(step.next)&&
                SourceIndexParser.sameSite(source.url,step.next))
        }
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            if(!active()||ProviderRetirement.isRetired(source.url))return false
            data class Current(val area:String,val adapter:String,val epoch:Long,val cursor:String?,val complete:Boolean,val enabled:Boolean)
            val actual=db.rawQuery("SELECT area,adapter,history_epoch,cursor,history_complete,enabled FROM sources WHERE url=?",
                arrayOf(source.url)).use{c->if(c.moveToFirst())Current(c.getString(0),c.getString(1),c.getLong(2),
                    c.getString(3),c.getInt(4)==1,c.getInt(5)==1)else null}?:return false
            if(actual.area!=source.area||actual.adapter!=source.adapter||actual.epoch!=source.historyEpoch||
                !actual.enabled&&!allowDisabled)return false
            if(step!=null){
                if(actual.complete||(actual.cursor?:source.url)!=step.current)return false
                fun visited(address:String)=db.rawQuery("SELECT 1 FROM adaptive_history_pages WHERE source=? AND page=?",
                    arrayOf(source.url,address)).use{it.moveToFirst()}
                check(!visited(step.current)&&step.next!=step.current&&(step.next==null||!visited(step.next))){
                    "Repeated provider history cursor; previous coverage retained"
                }
            }
            var fresh=0
            for((position,item) in retained.withIndex()){
                if(position%32==0&&!active())return false
                if(upsertRow(db,item))fresh++
            }
            db.execSQL("UPDATE sources SET discovered=discovered+?,last_check=? WHERE url=?",
                arrayOf(fresh,System.currentTimeMillis(),source.url))
            if(withheld){
                // A signed listing row has no stable post to re-open.
                // Keep the safe siblings but not a cursor past that row.
                db.execSQL("UPDATE sources SET error=? WHERE url=?",
                    arrayOf(SourceIndexParser.TEMPORARY_LISTING,source.url))
            }else if(blocked){
                // Keep useful cards, but do not consume the page, advance
                // its cursor, or report exhaustion on an unknown control.
                db.execSQL("UPDATE sources SET error=? WHERE url=?",
                    arrayOf(SourceIndexParser.UNVERIFIED_CONTINUATION,source.url))
            }else if(step!=null){
                rememberPage(db,source.url,step.current,retained,step)
                db.update("sources",ContentValues().apply{
                    if(step.next==null)putNull("cursor")else put("cursor",step.next)
                    put("history_complete",if(step.next==null)1 else 0);putNull("error")
                },"url=?",arrayOf(source.url))
            }else if(actual.complete){
                // Only a complete fresh head can supersede a temporary
                // head warning. Do not clear a hold at an older cursor.
                db.execSQL("UPDATE sources SET error=NULL WHERE url=? AND error=?",
                    arrayOf(source.url,SourceIndexParser.TEMPORARY_LISTING))
            }
            if(!active())return false
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        DownloadStateSignals.changed(signalContext);DownloadStateSignals.catalogChanged(signalContext)
        if(withheld&&step!=null)throw IllegalStateException(SourceIndexParser.TEMPORARY_LISTING)
        return true
    }

    internal fun commitResolvedDetails(item:IndexedItem,files:List<IndexedItem>,source:IndexedSource,
                                      selectedVideo:Boolean,active:()->Boolean):Boolean{
        require(item.source==source.url&&item.area==source.area&&source.adapter=="generic")
        require(files.all{it.source==item.source&&it.area==item.area})
        require(!selectedVideo||files.isEmpty()&&item.area in setOf("VIDEOS","ADULT","HENTAI","CREATORS"))
        val retained=publicEntries(files,active)?:return false
        val review=retained.size!=files.size
        val db=writableDatabase
        db.beginTransactionNonExclusive()
        try{
            if(!active())return false
            val args=arrayOf(item.url,item.source,item.area,item.kind,item.discoveredAt.toString(),
                source.historyEpoch.toString())
            val changed=db.update("entries",ContentValues().apply{
                // 0 = uninspected/retry, 1 = durable results, 2 = selected
                // post requires owner review. Do not poll for signed links.
                put("detail_checked",if(review)2 else 1);put("detail_retry_after",0L)
                if(review)put("detail_error",SourceIndexParser.TEMPORARY_ORIGINAL)else putNull("detail_error")
                // Recognize a selectable provider page without applying
                // ambient website permission as an individual file request.
                if(selectedVideo)put("kind","video")
            },"""url=? AND source=? AND area=? AND kind=? AND discovered_at=? AND discovery_only=0
                AND detail_checked=0 AND EXISTS(SELECT 1 FROM sources s WHERE s.url=entries.source
                AND s.area=entries.area AND s.adapter='generic' AND s.history_epoch=?)""",args)
            if(changed!=1)return false
            for((position,file) in retained.withIndex()){
                if(position%32==0&&!active())return false
                upsertRow(db,file)
                val name=SourceIndexParser.publisherBookName(file)?:continue
                // Do not adopt another registration's canonical row or
                // alter an active dispatch, queued file or prior receipt.
                if(!AsterionSearchHub.stablePublicLink(item.url)||!SourceIndexParser.sameSite(source.url,item.url))
                    continue
                db.update("entries",ContentValues().apply{
                    put("publisher_file",name);put("publisher_post",item.url)
                },
                    """url=? AND source=? AND area=? AND kind=? AND discovery_only=0
                       AND queued=0 AND dispatch_until<=?""",
                    arrayOf(file.url,source.url,file.area,file.kind,System.currentTimeMillis().toString()))
            }
            if(!active())return false
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        DownloadStateSignals.changed(signalContext);DownloadStateSignals.catalogChanged(signalContext)
        return true
    }
    fun markQueued(url:String){
        val v=ContentValues().apply{
            put("queued",1);put("attempts",0);put("retry_after",0)
        }
        writableDatabase.update("entries",v,"url=?",arrayOf(url))
    }
    /** Permission is per source, not per result. Apply it before taking
     * the queue window. An arbitrarily long disabled/live-off history
     * cannot starve a later registration or keep catch-up awake. */
    private val detailEligible="""discovery_only=0 AND detail_checked=0
        AND area IN ('BOOKS','COMICS','GAMES','ASSETS','VIDEOS','ADULT','HENTAI','CREATORS',
            'COSPLAY','ARTWORK','STUDIO','MMD','LIVE2D','ANIMATION','MODS','VOICE')
        AND kind NOT IN ('epub','archive','apk','model','video','image','torrent','original','creative','mod','audio','pdf')"""
    // Ordinary selected-only media remain selected-only. A separate
    // narrowly authorized continuation can acquire a missing numbered
    // original when an earlier compatible release is already in Library.
    // The agents reconcile each candidate, then defer unowned series.
    private val continuationAreas="'BOOKS','COMICS','GAMES','ASSETS','STUDIO','MMD','LIVE2D','ANIMATION','MODS','VOICE','VIDEOS'"
    private val directEligible="""discovery_only=0 AND queued=0 AND detail_checked<>2 AND
        ((area='ARTWORK' AND kind='original') OR (area IN ($continuationAreas)
        AND publisher_file IS NULL AND kind IN ('epub','archive','apk','model','creative','mod','audio','original','video')))"""
    private fun sourceWindows(details:Boolean,area:String?,visit:(List<String>)->Unit){
        val query="SELECT url,area FROM sources WHERE enabled=1 AND "+
            (if(details)"adapter='generic'" else "area IN ('ARTWORK',"+continuationAreas+") AND adapter IN ('generic','native')")+
            (if(area!=null)" AND area=?" else "")+" ORDER BY url"
        val batch=ArrayList<String>(48)
        readableDatabase.rawQuery(query,area?.let{arrayOf(it)}).use{c->
            while(c.moveToNext()){
                if(Thread.currentThread().isInterrupted)throw InterruptedException("Queue read interrupted")
                val source=c.getString(0)
                if(!RegistrationMedia.mayUseModule(source,c.getString(1)))continue
                if(!SiteControls.explicitlyEnabled(signalContext,source)&&
                    !(details&&SiteControls.backfill(signalContext,source)))continue
                batch.add(source)
                if(batch.size==48){visit(batch);batch.clear()}
            }
        }
        if(batch.isNotEmpty())visit(batch)
    }
    private fun pendingWindow(details:Boolean,area:String?,limit:Int):List<IndexedItem>{
        val bound=limit.coerceIn(1,120)
        val best=ArrayList<IndexedItem>(bound*2)
        val now=System.currentTimeMillis().toString()
        val due=if(details)"detail_retry_after" else "MAX(retry_after,dispatch_until)"
        val eligible=if(details)detailEligible else directEligible
        val order=compareBy<IndexedItem>{it.discoveredAt}.thenBy{it.url}
        sourceWindows(details,area){batch->
            val sql="""SELECT url,title,preview,source,area,kind,discovered_at,queued
                FROM entries WHERE $eligible AND $due<=CAST(? AS INTEGER)
                AND EXISTS(SELECT 1 FROM sources s WHERE s.url=entries.source AND s.area=entries.area)
                AND source IN (${batch.joinToString(","){"?"}})
                ORDER BY discovered_at,url LIMIT ?"""
            val args=(listOf(now)+batch+bound.toString()).toTypedArray()
            readableDatabase.rawQuery(sql,args).use{c->
                while(c.moveToNext())best.add(IndexedItem(c.getString(0),c.getString(1),c.getString(2),
                    c.getString(3),c.getString(4),c.getString(5),c.getLong(6),c.getInt(7)==1))
            }
            best.sortWith(order)
            if(best.size>bound)best.subList(bound,best.size).clear()
        }
        return best
    }
    fun pendingDetails(limit:Int=12,area:String?=null):List<IndexedItem> = pendingWindow(true,area,limit)
    fun pendingDirect(limit:Int=30,area:String?=null):List<IndexedItem> = pendingWindow(false,area,limit)
    fun hasPendingDetails()=pendingDetails(1).isNotEmpty()
    fun hasPendingDirect()=pendingDirect(1).isNotEmpty()
    private fun later(details:Boolean):Long?{
        val now=System.currentTimeMillis()
        val due=if(details)"detail_retry_after" else "MAX(retry_after,dispatch_until)"
        val eligible=if(details)detailEligible else directEligible
        var next:Long?=null
        sourceWindows(details,null){batch->
            val sql="SELECT MIN($due) FROM entries WHERE $eligible AND $due>CAST(? AS INTEGER) "+
                "AND EXISTS(SELECT 1 FROM sources s WHERE s.url=entries.source AND s.area=entries.area) AND source IN ("+
                batch.joinToString(","){"?"}+")"
            readableDatabase.rawQuery(sql,(listOf(now.toString())+batch).toTypedArray()).use{c->
                if(c.moveToFirst()&&!c.isNull(0))next=minOf(next?:Long.MAX_VALUE,c.getLong(0))
            }
        }
        return next?.let{(it-now).coerceAtLeast(1_000L)}
    }
    fun nextDetailRetryMs():Long?=later(true)
    fun nextDirectRetryMs():Long?=later(false)

    fun detailsFailed(item:IndexedItem,reason:String){
        val where="url=? AND source=? AND area=? AND kind=? AND discovered_at=? AND detail_checked=0"
        val args=arrayOf(item.url,item.source,item.area,item.kind,item.discoveredAt.toString())
        readableDatabase.rawQuery("SELECT detail_attempts FROM entries WHERE "+where,args).use{c->
            if(!c.moveToFirst())return
            val n=c.getInt(0).coerceIn(0,12)
            val wait=(60_000L shl n.coerceAtMost(8)).coerceAtMost(12L*60L*60_000L)
            writableDatabase.update("entries",ContentValues().apply{
                put("detail_attempts",n+1);put("detail_retry_after",System.currentTimeMillis()+wait)
                put("detail_error",reason.take(280))
            },where,args)
        }
    }

    /** Two module agents may race a one-shot manual pass. A stale
     * callback can neither release a newer lease nor mark a replacement
     * source, item, or discovery as queued after a process interruption. */
    internal data class Dispatch(val item:IndexedItem,val token:String)
    private fun identity(item:IndexedItem)=arrayOf(item.url,item.source,item.area,item.kind,item.discoveredAt.toString(),
        item.publisherBook?.name.orEmpty(),item.publisherBook?.post.orEmpty(),(item.publisherBook?.epoch?:-1L).toString())
    private val directIdentity="""url=? AND source=? AND area=? AND kind=? AND discovered_at=? AND discovery_only=0 AND detail_checked<>2
        AND COALESCE(publisher_file,'')=? AND COALESCE(publisher_post,'')=?
        AND (publisher_file IS NULL OR EXISTS (SELECT 1 FROM sources s
            WHERE s.url=entries.source AND s.area=entries.area AND s.adapter='generic' AND s.history_epoch=?))"""
    internal fun claimDirect(item:IndexedItem):Dispatch?{
        item.publisherBook?.let{
            if(item.discoveredAt!=it.discoveredAt||SourceIndexParser.publisherBookName(item)!=it.name)return null
        }
        val now=System.currentTimeMillis()
        val claim=Dispatch(item,java.util.UUID.randomUUID().toString())
        val row=ContentValues().apply{
            put("dispatch_until",now+120_000L);put("dispatch_claim",claim.token)
        }
        val changed=writableDatabase.update("entries",row,
            "$directIdentity AND queued=0 AND retry_after<=? AND dispatch_until<=?",
            identity(item)+arrayOf(now.toString(),now.toString()))
        return claim.takeIf{changed==1}
    }
    internal fun owns(claim:Dispatch,manual:Boolean,continuation:Boolean=false):Boolean{
        if(!manual&&!SourceIndex.originalRequested(signalContext,claim.item)&&
            !(continuation&&SourceIndex.continuationCandidate(signalContext,claim.item)))return false
        val check=if(manual)"" else " AND s.enabled=1"
        return readableDatabase.rawQuery("""SELECT 1 FROM entries WHERE $directIdentity AND dispatch_claim=?
            AND queued=0 AND dispatch_until>? AND EXISTS (SELECT 1 FROM sources s
                WHERE s.url=entries.source AND s.area=entries.area $check)""",
            identity(claim.item)+arrayOf(claim.token,System.currentTimeMillis().toString())).use{it.moveToFirst()}
    }
    /** One admitted continuation per exact series/part. Other URLs must
     * not start a parallel acquisition merely because the first original
     * has not reached Library yet. Preserve uncertain scheduler handoffs. */
    internal fun reserveContinuation(claim:Dispatch,key:String):Boolean{
        require(key.matches(Regex("[a-f0-9]{64}")))
        val db=writableDatabase
        val other=db.rawQuery("SELECT url FROM entries WHERE continuation_key=? AND url<>?",
            arrayOf(key,claim.item.url)).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
        if(other.isNotEmpty()&&CrossSourceDedup(signalContext).use{history->
                other.any{url->runCatching{history.alreadyHandled(url)}.getOrDefault(true)}})return false
        db.beginTransactionNonExclusive()
        try{
            val now=System.currentTimeMillis()
            if(db.rawQuery("SELECT 1 FROM entries WHERE continuation_key=? AND url<>? AND (queued=1 OR dispatch_until>?) LIMIT 1",
                    arrayOf(key,claim.item.url,now.toString())).use{it.moveToFirst()})return false
            val accepted=db.update("entries",ContentValues().apply{put("continuation_key",key)},
                "$directIdentity AND dispatch_claim=? AND queued=0 AND dispatch_until>?",
                identity(claim.item)+arrayOf(claim.token,now.toString()))==1
            if(accepted)db.setTransactionSuccessful()
            return accepted
        }finally{db.endTransaction()}
    }
    private fun finish(claim:Dispatch,values:ContentValues):Boolean{
        values.put("dispatch_until",0L);values.putNull("dispatch_claim")
        return writableDatabase.update("entries",values,"$directIdentity AND dispatch_claim=? AND queued=0",
            identity(claim.item)+claim.token)==1
    }
    internal fun markQueued(claim:Dispatch)=finish(claim,ContentValues().apply{
        put("queued",1);put("attempts",0);put("retry_after",0L)
    })
    internal fun releaseDirect(claim:Dispatch)=finish(claim,ContentValues())
    internal fun deferLibraryOwnership(claim:Dispatch,owned:Boolean)=finish(claim,ContentValues().apply{
        // Already-owned or not-yet-indexed is not a failed download.
        put("retry_after",System.currentTimeMillis()+if(owned)3_600_000L else 300_000L)
    })
    internal fun defer(claim:Dispatch){
        readableDatabase.rawQuery("SELECT attempts FROM entries WHERE $directIdentity AND dispatch_claim=?",
            identity(claim.item)+claim.token).use{c->
            if(!c.moveToFirst())return
            val n=c.getInt(0).coerceIn(0,10)
            val backoff=(60_000L shl n.coerceAtMost(7)).coerceAtMost(6L*60*60_000L)
            finish(claim,ContentValues().apply{
                put("attempts",n+1);put("retry_after",System.currentTimeMillis()+backoff)
            })
        }
    }
    fun forSource(source:String,limit:Int=48):List<IndexedItem>{
        val out=ArrayList<IndexedItem>()
        readableDatabase.rawQuery(
            "SELECT url,title,preview,source,area,kind,discovered_at,queued,$bookColumns "+
              "FROM entries WHERE source=? ORDER BY discovered_at DESC LIMIT ?",
            arrayOf(source,limit.coerceIn(1,300).toString())
        ).use{c->
            while(c.moveToNext())out+=bookProjection(c,8,IndexedItem(c.getString(0),c.getString(1),
                c.getString(2),c.getString(3),c.getString(4),c.getString(5),
                c.getLong(6),c.getInt(7)==1))
        }
        return out
    }
    /** Manual dispatch uses the same original-admission rules as the
     * existing engine. Ineligible catalogue cards cannot occupy the first
     * bounded batch forever, or make unresolved eligible rows disappear. */
    private fun manualDirect(item:IndexedItem):Boolean=
        item.kind!="video"&&SourceIndexParser.autoOriginal(item)
    private val bookColumns="""publisher_file,CASE WHEN publisher_file IS NOT NULL OR detail_checked=2 THEN
        (SELECT s.history_epoch FROM sources s WHERE s.url=entries.source AND s.area=entries.area
         AND s.adapter='generic' AND entries.discovery_only=0) END AS publisher_epoch,detail_checked,publisher_post"""
    private fun bookProjection(c:android.database.Cursor,index:Int,item:IndexedItem):IndexedItem{
        if(c.isNull(index+1))return item
        if(c.getInt(index+2)==2)return item.copy(filename=null,referer=item.source,providerName=null,
            discoveryQuery=null,reviewCurrentPost=true)
        if(c.isNull(index))return item
        val name=c.getString(index)
        val offer=PublisherBookOffer(name,c.getLong(index+1),item.discoveredAt,c.getString(index+3))
        val row=item.copy(title=name,filename=name,referer=item.source,providerName=null,discoveryQuery=null,publisherBook=offer)
        if(SourceIndexParser.publisherBookName(row)!=name)return item.copy(filename=null,referer=item.source,
            providerName=null,discoveryQuery=null,reviewCurrentPost=true)
        return row
    }
    private fun manualRows(source:String,details:Boolean,limit:Int,dueOnly:Boolean):List<Pair<IndexedItem,Long>>{
        val due=if(details)"detail_retry_after" else "MAX(retry_after,dispatch_until)"
        val condition=if(details)
            "detail_checked=0 AND kind NOT IN ('epub','archive','apk','model','video','image','torrent','original','creative','mod','audio','pdf')"
        else "queued=0 AND kind IN ('epub','archive','apk','model','torrent','original','creative','mod','audio','books','comics')"
        val where="source=? AND discovery_only=0 AND "+condition+(if(dueOnly)" AND $due<=CAST(? AS INTEGER)" else "")
        val args=if(dueOnly)arrayOf(source,System.currentTimeMillis().toString())else arrayOf(source)
        val out=ArrayList<Pair<IndexedItem,Long>>()
        readableDatabase.rawQuery("SELECT url,title,preview,source,area,kind,discovered_at,queued,$due,$bookColumns FROM entries WHERE $where "+
            "ORDER BY $due,discovered_at,url",args).use{c->
            while(out.size<limit&&c.moveToNext()){
                val item=bookProjection(c,9,IndexedItem(c.getString(0),c.getString(1),c.getString(2),c.getString(3),
                    c.getString(4),c.getString(5),c.getLong(6),c.getInt(7)==1))
                if(item.reviewCurrentPost||!c.isNull(9)&&item.publisherBook==null)continue
                if(if(details)!manualDirect(item) else manualDirect(item))out.add(item to c.getLong(8))
            }
        }
        return out
    }
    fun pendingForSource(source:String,details:Boolean,limit:Int=30):List<IndexedItem> =
        manualRows(source,details,limit.coerceIn(1,60),true).map{it.first}
    internal data class ManualPending(val detailDue:Long?,val originalDue:Long?){
        val complete get()=detailDue==null&&originalDue==null
        val earliest get()=listOfNotNull(detailDue,originalDue).minOrNull()
    }
    internal fun manualPending(source:String):ManualPending=ManualPending(
        manualRows(source,true,1,false).firstOrNull()?.second,
        manualRows(source,false,1,false).firstOrNull()?.second)
    /** Filter the actual index before paging; never search only the newest N rows. */
    fun nexusPage(term:String,area:String?,source:String?,offset:Int,limit:Int,unqueuedOnly:Boolean):List<IndexedItem>{
        val out=ArrayList<IndexedItem>()
        val where=ArrayList<String>()
        val args=ArrayList<String>()
        if(term.isNotBlank()){where.add("(instr(lower(title),lower(?))>0 OR instr(lower(COALESCE(discovery_creators,'')),lower(?))>0)");args.add(term);args.add(term)}
        if(area!=null){where.add("area=?");args.add(area)}
        // The user selected one URL, not a host.
        if(source!=null){where.add("source=?");args.add(source)}
        if(unqueuedOnly)where.add("queued=0")
        args.add(limit.coerceIn(1,250).toString());args.add(offset.coerceAtLeast(0).toString())
        val sql="SELECT "+discoveryColumns+","+bookColumns+" FROM entries "+
            (if(where.isEmpty())"" else "WHERE "+where.joinToString(" AND ")+" ")+
            "ORDER BY discovered_at DESC,url ASC LIMIT ? OFFSET ?"
        readableDatabase.rawQuery(sql,args.toTypedArray()).use{c->
            while(c.moveToNext())out+=bookProjection(c,13,discoveryItem(c))
        }
        return out
    }
    /** Walk the registered catalogue in a stable order, independent of how
     * many rows match a query. The cursor is the last inspected row, not an
     * offset into a changing list. Even a sparse slice can be continued.
     * No publisher access or acquisition is performed by this local query. */
    internal fun nexusCatalogueSlice(term:String,modules:Set<String>?,source:String?,
            after:SourceIndex.NexusCatalogueCursor?,limit:Int,
            videoOnly:Boolean=false,signal:android.os.CancellationSignal?=null):SourceIndex.NexusCatalogueSlice{
        signal?.throwIfCanceled()
        val pageSize=limit.coerceIn(1,250)
        val scanLimit=2048
        val out=ArrayList<IndexedItem>(pageSize)
        val where=ArrayList<String>()
        val args=ArrayList<String>()
        where.add("entries.discovery_only=0")
        if(modules!=null){
            require(modules.isNotEmpty())
            // Include legacy video-module assignments that could relocate to
            // this module, then check the exact registered row before paging.
            val placements=RegistrationMedia.cataloguePlacements(modules)
            where.add(moduleExpression("s")+" IN ("+placements.joinToString(","){"?"}+")")
            args.addAll(placements)
        }
        // Never reinterpret a removed exact URL as its still-registered siblings.
        if(source!=null){where.add("entries.source=?");args.add(source)}
        if(after!=null){
            where.add("(entries.discovered_at<? OR (entries.discovered_at=? AND entries.url>?))")
            args.add(after.discoveredAt.toString());args.add(after.discoveredAt.toString());args.add(after.url)
        }
        args.add((scanLimit+1).toString())
        val columns=discoveryColumns.split(',').joinToString(","){"entries."+it}
        val sql="SELECT "+columns+",s.area,s.adapter,"+moduleExpression("s")+","+
            "entries.publisher_file,CASE WHEN s.adapter='generic' AND s.area=entries.area THEN s.history_epoch END,"+
            "entries.detail_checked,entries.publisher_post FROM entries JOIN sources s ON s.url=entries.source WHERE "+where.joinToString(" AND ")+
            " ORDER BY entries.discovered_at DESC,entries.url ASC LIMIT ?"
        val placement=HashMap<String,String>()
        var inspected=0
        var last:SourceIndex.NexusCatalogueCursor?=null
        var more=false
        readableDatabase.rawQuery(sql,args.toTypedArray(),signal).use{c->
            while(c.moveToNext()){
                signal?.throwIfCanceled()
                if(Thread.currentThread().isInterrupted)throw InterruptedException("Catalogue query cancelled")
                if(inspected>=scanLimit||out.size>=pageSize){more=true;break}
                val row=bookProjection(c,16,discoveryItem(c))
                inspected++
                last=SourceIndex.NexusCatalogueCursor(row.discoveredAt,row.url)
                if(ProviderRetirement.isRetired(row.url)||ProviderRetirement.isRetired(row.source))continue
                val module=placement.getOrPut(row.source){
                    RegistrationMedia.module(row.source,c.getString(13),c.getString(14),c.getString(15))
                }
                if(modules!=null&&module !in modules)continue
                if(!RegistrationMedia.catalogueResult(row.source,module.takeIf{modules!=null},
                    row.url,row.kind,row.referer,videoOnly))continue
                if(SearchExactness.catalogueMatches(term,row.title,row.filename,row.creators))out.add(row)
            }
        }
        return SourceIndex.NexusCatalogueSlice(out,if(more)last else null,inspected)
    }

    internal data class DiscoveryPosition(val rank:Int,val discovered:Long,val url:String)
    internal data class DiscoveryRow(val item:IndexedItem,val position:DiscoveryPosition)

    /** Locate the exclusive lower edge using the rowid B-tree, not a count
     * or subtraction: deleted rows can leave arbitrarily large gaps. This
     * applies only to the foreground Suggestions feed, not exact admission. */
    internal fun discoveryFloor(through:Long,signal:android.os.CancellationSignal?):Long {
        require(through>=0)
        return readableDatabase.rawQuery("SELECT rowid FROM entries NOT INDEXED "+
            "WHERE rowid<=? AND rowid>0 ORDER BY rowid DESC LIMIT 1 OFFSET 2048",
            arrayOf(through.toString()),signal).use{if(it.moveToFirst())it.getLong(0) else 0L}
    }

    /** Preserve the selected ranking boundary under insertion or consumption.
     * The cursor is the last checked row, not a count of currently eligible
     * rows. Registered/retired/acquired exclusions are additionally joined
     * to their existing live stores before publication to the UI. */
    internal fun discoveryRows(areas:List<String>,through:Long,asOf:Long,
                              after:DiscoveryPosition?,limit:Int,
                              preferences:List<Pair<String,Int>>,
                              includeConnected:Boolean=false,selected:String?=null,
                              floor:Long?=null,signal:android.os.CancellationSignal?=null):List<DiscoveryRow>{
        require(floor==null||selected==null&&floor in 0L..through)
        require(through>=0&&asOf>=0&&limit in 1..250)
        val placeholders=areas.joinToString(","){"?"}
        val areaFilter=if(areas.isEmpty()) "" else " AND area IN ($placeholders)"
        // A public discovery card never confers access to a registered
        // publisher. Only a separate, unqueued native row from the exact
        // active source is eligible for private preference matching.
        val public="(discovery_only=1 AND length(trim(discovery_query))>0"+areaFilter+")"
        val placements=if(includeConnected)RegistrationMedia.cataloguePlacements(areas.toSet()).toList() else emptyList()
        val connected=if(!includeConnected)"" else {
            val module=if(areas.isEmpty())"" else " AND "+moduleExpression("s")+
                " IN ("+placements.joinToString(","){"?"}+")"
            " OR (discovery_only=0 AND EXISTS (SELECT 1 FROM sources s WHERE s.url=entries.source"+
                " AND s.enabled=1 AND s.adapter<>'adaptive_pending'"+module+"))"
        }
        val terms=preferences.filter{it.first.length in 2..120&&it.second in 1..100}
            .distinctBy{it.first.lowercase(java.util.Locale.ROOT)}.take(12)
        val rankArgs=terms.flatMap{listOf(it.first,it.first,it.second.toString())}
        val rank=if(terms.isEmpty())"0" else terms.joinToString("+"){
            "(CASE WHEN instr(lower(title),lower(?))>0 OR instr(lower(COALESCE(discovery_creators,'')),lower(?))>0 THEN CAST(? AS INTEGER) ELSE 0 END)"
        }
        // rawQuery binds strings. A computed CASE (including the no-terms
        // literal 0) has no numeric affinity: integer < TEXT admits the same
        // page forever unless these keyset bounds are explicitly numeric.
        val remaining=if(after==null)"" else " WHERE find_rank<CAST(? AS INTEGER) OR "+
            "(find_rank=CAST(? AS INTEGER) AND (discovered_at<CAST(? AS INTEGER) OR "+
            "(discovered_at=CAST(? AS INTEGER) AND url>?)))"
        // A computed preference ORDER BY precedes LIMIT. Without a physical
        // lower edge, every 128-candidate discovery read sorts the entire index.
        val entries=if(floor==null)"entries WHERE rowid<=?"
            else "entries NOT INDEXED WHERE rowid<=? AND rowid>?"
        val args=(rankArgs+listOf(through.toString())+listOfNotNull(floor?.toString())+
            listOf(asOf.toString())+listOfNotNull(selected)+areas+
            placements+
            (after?.let{listOf(it.rank.toString(),it.rank.toString(),it.discovered.toString(),it.discovered.toString(),it.url)}
                ?:emptyList())+listOf(limit.toString())).toTypedArray()
        val sql="SELECT "+discoveryColumns+",find_rank,discovery_only,publisher_file,publisher_epoch,"+
            "detail_checked,publisher_post FROM (SELECT "+discoveryColumns+
            ",discovery_only,"+rank+" AS find_rank,"+bookColumns+" FROM "+entries+" AND discovered_at<=? AND queued=0"+
            (if(selected!=null)" AND url=?" else "")+" AND ("+public+connected+"))"+remaining+
            " ORDER BY find_rank DESC,discovered_at DESC,url ASC LIMIT ?"
        return readableDatabase.rawQuery(sql,args,signal).use{c->
            buildList{
                while(c.moveToNext()){
                    signal?.throwIfCanceled()
                    if(Thread.currentThread().isInterrupted)throw InterruptedException("Recommendation lookup stopped")
                    val raw=discoveryItem(c)
                    // A promoted search hit may have stale public resolver
                    // fields. Never reuse them in place of its native route.
                    val item=if(c.getInt(14)==1)raw else bookProjection(c,15,raw.copy(filename=null,referer=null,
                        providerName=null,discoveryQuery=null,creators=emptyList()))
                    add(DiscoveryRow(item,DiscoveryPosition(c.getInt(13),item.discoveredAt,item.url)))
                }
            }
        }
    }
    /** Keyset instead of a newest-N cutoff: new pages discovered while the
     * creator search is active are seen on the next refresh. Do not keep
     * posters, title arrays or a read transaction alive between batches. */
    internal fun titleCandidateEnd():Long=android.database.DatabaseUtils.longForQuery(
        readableDatabase,"SELECT COALESCE(MAX(rowid),0) FROM entries",null)
    internal fun titleCandidates(after:Long,through:Long):List<Pair<Long,IndexedItem>> =
        readableDatabase.rawQuery("SELECT "+discoveryColumns+",rowid FROM entries "+
            "WHERE rowid>? AND rowid<=? AND area IN ('ADULT','VIDEOS') "+
            "ORDER BY rowid LIMIT 160",arrayOf(after.toString(),through.toString())).use{c->
            buildList{while(c.moveToNext())add(c.getLong(13) to discoveryItem(c))}
        }

    fun items(area:String?=null,limit:Int=60):List<IndexedItem>{
        val out=ArrayList<IndexedItem>()
        val sql="SELECT "+discoveryColumns+","+bookColumns+" FROM entries "+(if(area==null)"" else "WHERE area=? ")+
            "ORDER BY discovered_at DESC LIMIT ?"
        val args=if(area==null)arrayOf(limit.toString()) else arrayOf(area,limit.toString())
        readableDatabase.rawQuery(sql,args).use{c->
            while(c.moveToNext())out+=bookProjection(c,13,discoveryItem(c))
        }
        return out
    }
}

internal object SourceIndexParser {
    const val TEMPORARY_ORIGINAL="Temporary links. Review this publisher page to choose current files."
    const val TEMPORARY_LISTING="Temporary file links were not saved. Open the publisher for current access; catalogue history held."

    /** Generic catalogue rows persist in clear local SQLite. A temporary
     * link may be resolved in memory but never becomes a durable entry,
     * thumbnail, automatic grant or cause to substitute a stripped URL. */
    internal fun publicCard(item:IndexedItem):IndexedItem?{
        if(!AsterionSearchHub.stablePublicLink(item.source)||!AsterionSearchHub.stablePublicLink(item.url))return null
        if(item.filename!=null&&item.area in setOf("BOOKS","COMICS")&&publisherBookName(item)==null)return null
        val title=item.title.takeIf(AsterionSearchHub::publicText)?:checkNotNull(URI(item.url).host)
        val preview=item.preview?.takeIf(AsterionSearchHub::stablePublicLink)
        return if(item.title==title&&item.preview==preview)item else item.copy(title=title,preview=preview)
    }

    const val UNVERIFIED_CONTINUATION="Visible items indexed. Next page unverified; retry this catalogue page."
    internal fun sameCataloguePage(requested:String,landing:String)=
        safe(landing)&&GalleryListing.retainable(landing)&&
            (AdaptiveProviderUrl.sameSelection(requested,landing)||SiteControls.sameRegistration(requested,landing))

    /** Use the same membership and advancing-cursor checks as adaptive
     * sources. Native video/forum cursors keep their dedicated grammars. */
    internal fun catalogueContinuation(doc:Document,base:String,current:String):AdaptiveProviderEngine.Continuation{
        check(sameCataloguePage(current,doc.location())){"Publisher changed the selected catalogue page"}
        val result=try{
            AdaptiveProviderEngine.continuation(doc,true,{safe(it)&&sameSite(base,it)&&GalleryListing.retainable(it)})
        }catch(_:com.azrael.galleryflow.AdapterException){
            return AdaptiveProviderEngine.Continuation(blocked=true)
        }
        val next=result.address?:return result
        if(!AdaptiveProviderEngine.paginationSibling(base,next))
            return AdaptiveProviderEngine.Continuation(blocked=true)
        return result
    }
    private val junk=Regex("(?i)(?:/login|/signup|/register|/privacy|/terms|/contact|/tag/|/tags/|/category/|/account|/settings|/advert|/report)")
    private val media=Regex("(?i)\\.(?:mp4|m4v|webm|mkv|mov|epub|zip|7z|rar|blend|fbx|obj|glb|gltf|stl|apk|torrent|png|jpg|jpeg|webp|gif|avif|pmx|pmd|vmd|vpd|vrm|moc3|psd|kra|clip|unitypackage|pak|xp3|rpa|rpy|mp3|flac|m4a|wav|ogg|opus|model3\\.json|motion3\\.json|physics3\\.json)(?:[?#]|$)")
    internal fun safe(url:String):Boolean=runCatching{
        val uri=URI(url)
        uri.scheme=="https" && SearchRanking.validUrl(url) &&
            !uri.host.isNullOrBlank() && !uri.host.contains(":") &&
            !uri.host.endsWith(".internal",true) && uri.userInfo==null
    }.getOrDefault(false)
    /** Allow common www/mobile/locale redirects without sending cookies to a foreign site. */
    // Keep source admission consistent with every approved provider alias.
    // Includes verified javideo.si and dsav.app while preserving strict URI host checks.
    private fun host(url:String):String=SiteControls.key(url)
    internal fun sameSite(a:String,b:String):Boolean{
        val x=host(a)
        val y=host(b)
        return x.isNotBlank() && y.isNotBlank() &&
            (x==y || x.endsWith("."+y) || y.endsWith("."+x))
    }
    internal fun kind(url:String,area:String):String {
        val path=runCatching{URI(url).path.lowercase(Locale.ROOT)}.getOrDefault("")
        return pathKind(path,area)
    }
    private fun pathKind(path:String,area:String):String{
        return when{
            path.endsWith(".epub")->"epub"
            (area=="BOOKS"||area=="COMICS")&&path.endsWith(".pdf")->"pdf"
            path.endsWith(".torrent")->"torrent"
            path.endsWith(".apk")->"apk"
            listOf(".blend",".fbx",".obj",".glb",".gltf",".stl",
                ".pmx",".pmd",".vmd",".vpd",".vrm").any{path.endsWith(it)}->"model"
            listOf(".psd",".kra",".clip",".moc3",".model3.json",".motion3.json",
                ".physics3.json").any{path.endsWith(it)}->"creative"
            listOf(".unitypackage",".pak",".xp3",".rpa",".rpy").any{path.endsWith(it)}->"mod"
            listOf(".mp3",".flac",".m4a",".wav",".ogg",".opus").any{path.endsWith(it)}->"audio"
            listOf(".mp4",".m4v",".webm",".mkv",".mov").any{path.endsWith(it)}->"video"
            listOf(".png",".jpg",".jpeg",".webp",".gif",".avif").any{path.endsWith(it)}->"image"
            (area=="COMICS"||area.isEmpty())&&path.endsWith(".cbz")->"archive"
            listOf(".zip",".7z",".rar").any{path.endsWith(it)}->"archive"
            else->area.lowercase(Locale.ROOT)
        }
    }

    private fun comicArchiveName(path:String):Boolean=
        path.endsWith(".zip",true)||path.endsWith(".cbz",true)

    private val bookPreviewName=Regex("(?i)(?:^|[-_.])(preview|sample|teaser|thumb|thumbnail)(?:[-_.]|$)")
    private const val BOOK_SIDE_CONTENT=
        "nav,header,footer,aside,.related,.recommendations,.ads,.advertisement,[data-ad],"+
            ".preview,.trailer,.teaser,[hidden],[disabled],[aria-disabled=true],.disabled"
    /** A PDF discovered in a book module is only an individually selectable
     * conversion input. A description page, excerpt or foreign host is not
     * proof of a first-party download and never becomes an automatic job. */
    private fun exactPublisherPdf(url:String,base:String):Boolean=
        sameSite(base,url)&&!ProviderRetirement.isRetired(url)&&
            SelectedOriginalDestination.exactFilename(url)?.let{
                it.endsWith(".pdf",true)&&!bookPreviewName.containsMatchIn(it.replace(' ','-'))
            }==true

    internal fun selectablePublisherPdf(item:IndexedItem):Boolean=
        item.kind=="pdf"&&item.area in setOf("BOOKS","COMICS")&&exactPublisherPdf(item.url,item.source)

    private fun explicitAttachment(link:Element):Boolean=link.hasAttr("download")||
        link.hasClass("download")||link.closest(".attachments,.attachment,.downloads,.download")!=null

    private fun plainName(name:String)=name.length in 3..180&&name==name.trim()&&
        !name.startsWith('.')&&".." !in name&&name.none{it in "/\\:*?\"<>|#"}&&AsterionSearchHub.publicDraft(name)

    /** Only extensionless, stable, explicitly named controls qualify.
     * An archive of another type, transient token, title or watch cannot
     * turn a series page into a ZIP download. */
    private fun offeredBookName(item:IndexedItem,selectedPost:String?):String?{
        val suffix=when{
            item.area=="COMICS"&&item.kind=="archive"->".zip"
            item.area=="BOOKS"&&item.kind=="epub"->".epub"
            else->return null
        }
        val name=item.filename?.takeIf{plainName(it)&&it.endsWith(suffix,true)}?:return null
        val address=AdaptiveProviderUrl.parse(item.url)?:return null
        val target=address.pathSegments.lastOrNull()?:return null
        if(target.isBlank()||target.any{it=='.'||it=='\\'||it.isISOControl()}||
            target.split('/').any{it.isBlank()})return null
        if('/' in target){
            // A query-only control may replace the query on the exact
            // selected post, including an escaped slash in its raw slug.
            // That evidence never admits a second encoded-slash endpoint.
            val post=selectedPost?.let(AdaptiveProviderUrl::parse)?:return null
            if(post.host!=address.host||post.encodedPath!=address.encodedPath||
                post.encodedQuery==address.encodedQuery||address.encodedQuery.isNullOrBlank())return null
        }
        return name
    }
    internal fun publisherBookName(item:IndexedItem):String?{
        val post=item.publisherBook?.post?:item.referer
        if(post!=null&&(!sameSite(item.source,post)||!AsterionSearchHub.stablePublicLink(post)||
                ProviderRetirement.isRetired(post)))return null
        val name=offeredBookName(item,post)?:return null
        if(!listOf(item.source,item.url).all{safe(it)&&!ProviderRetirement.isRetired(it)&&GalleryListing.retainable(it)&&
                AsterionSearchHub.publicDraft(it.substringAfter('?',""))})return null
        return name
    }

    /** Preserve the publisher's actual extension, including compound
     * Live2D suffixes, when the phone's staging name must be shortened. */
    internal fun stagingFilename(item:IndexedItem):String{
        val raw=URI(item.url).path.orEmpty().substringAfterLast('/')
        val concrete=pathKind(raw.lowercase(Locale.ROOT),"")
        val selected=if(item.publisherBook!=null){
            checkNotNull(publisherBookName(item)?.takeIf{it==item.publisherBook.name})
        }else item.title.takeIf{
            if(!plainName(it))return@takeIf false
            val type=pathKind(it.lowercase(Locale.ROOT),"")
            type.isNotEmpty()&&type!="torrent"&&(type==item.kind||item.kind=="original")&&
                (concrete.isEmpty()||raw.substringAfterLast('.').equals(it.substringAfterLast('.'),true))
        }?:raw
        if(selected.isBlank()){
            val suffix=when(item.kind){"epub"->".epub";"apk"->".apk";"archive"->".zip";else->".bin"}
            return "original_"+item.discoveredAt+suffix
        }
        val compound=listOf(".model3.json",".motion3.json",".physics3.json").firstOrNull{selected.endsWith(it,true)}
        val clean=if(compound==null)AuthorizedEndpointInspector.safeName(selected)
            else AuthorizedEndpointInspector.safeName(selected.dropLast(compound.length)).take(100-compound.length)+selected.takeLast(compound.length)
        val suffix=compound?.let{clean.takeLast(it.length)}?:clean.substringAfterLast('.',"")
            .takeIf{it.length in 1..16}?.let{"."+it}.orEmpty()
        var stem=clean.dropLast(suffix.length)
        val budget=180-suffix.toByteArray(Charsets.UTF_8).size
        while(stem.toByteArray(Charsets.UTF_8).size>budget)
            stem=stem.substring(0,Character.offsetByCodePoints(stem,stem.length,-1))
        return stem+suffix
    }
    /** Exact original formats for queue admission. Never pass page metadata or
     * thumbnails to a generic download: native provider adapters resolve those.
     * Books remain EPUB-only; comics use ZIP/CBZ; videos use VideoFlow.
     */
    internal fun autoOriginal(item:IndexedItem):Boolean=!item.reviewCurrentPost&&
        !RegistrationMedia.removedGallerySource(item.source,item.url,item.referer)&&when(item.area){
        "BOOKS"->(item.kind=="epub"&&
            (runCatching{URI(item.url).path.endsWith(".epub",true)}.getOrDefault(false)||
                item.publisherBook?.let{it.name==publisherBookName(item)}==true)) ||
            (item.kind=="books" && NovelEpubParser.supportedSeries(item.url))
        "COMICS"->(item.kind=="archive" &&
            (runCatching{comicArchiveName(URI(item.url).path.orEmpty())}.getOrDefault(false)||
                item.publisherBook?.let{it.name==publisherBookName(item)}==true)) ||
            (item.kind=="comics" && (NhentaiChapters.isGallery(item.url) ||
                MangaDexChapters.isSeries(item.url)))
        "GAMES"->item.kind in setOf("apk","archive")
        "ASSETS"->item.kind in setOf("model","archive")
        "STUDIO","MMD","LIVE2D","ANIMATION"->item.kind in
            setOf("model","creative","archive","original")
        "MODS"->item.kind in setOf("mod","archive","apk","original")
        "VOICE"->item.kind in setOf("audio","archive","original")
        "CREATORS"->item.kind in setOf("video","original")
        "COSPLAY","ARTWORK"->item.kind=="original"
        "VIDEOS","ADULT","HENTAI"->item.kind=="video"
        else->false
    }
    /** Reuse proven first-party thumbnail cards when provider HTML differs
     * from the generic parser. Only actual native-recognized video pages
     * can be admitted; categories, search pages and redirects cannot.
     */
    internal fun authenticVideoPreviews(doc:Document,base:String,area:String,stamp:Long):List<IndexedItem>{
        if(area !in setOf("ADULT","HENTAI","VIDEOS"))return emptyList()
        // The selected-card parser already reconciles title and image anchors
        // by post ID. A broad cover fallback can reintroduce unrelated cards.
        if(com.asterion.videoflow.VideoSiteProfiles.selectedPublisher(base)!=null)return emptyList()
        return KyoraCreatorPreviews.parse(doc.outerHtml(),doc.location())
            .asSequence().filter{safe(it.url) && sameSite(base,it.url) &&
                com.asterion.videoflow.VideoSiteProfiles.isVideoPage(it.url) &&
                safe(it.cover) && !IndexedMediaQuality.navigationTitle(it.title)}
            .map{IndexedItem(it.url,it.title,it.cover,base,area,"video",stamp,false)}
            .distinctBy{SearchRanking.canonicalKey(it.url)}.take(80).toList()
    }
    private fun preview(link:Element):String?{
        // WordPress headlines often use a separate sibling image anchor.
        // Restrict fallback to the same media article/post; never a sidebar.
        val image=link.selectFirst("img")
            ?:link.closest("article,.post,.gallery-item,.media-item,.video-card,"+
                    ".movie-card,.hots-card,.uk-card-media-top")
                ?.selectFirst("img")
            ?:return null
        return SitePreviewImage.best(image)
    }
    /** DSYSAV is a Next.js catalog; its watch links include a query v ID.
     * Do not treat a 200/empty SSR shell as indexed or mistake arbitrary
     * links/navigation as video originals. */
    internal fun dsysavEntries(doc:Document,base:String,area:String,
                               clock:Long):List<IndexedItem>? {
        if(com.asterion.videoflow.VideoSiteProfiles.selectedPublisher(base)!="dsysav.com" ||
            area !in setOf("ADULT","HENTAI","VIDEOS"))return null
        return AdultProviderListings.entries(doc,base,area,clock)
    }

    /** Validate BOTH browser routes, including the exception fallback.
     * An empty JS shell must not clear source errors or advance its cursor. */
    internal fun requireRenderedCatalog(address:String,base:String,area:String,doc:Document){
        check(!com.asterion.videoflow.WebDiscovery.dsysavCatalogNeedsBrowser(address,doc)){
            "DSYSAV browser exposed no publisher watch cards"
        }
        if(SiteControls.key(base)=="4kgirl.com" && area=="COSPLAY" &&
            !SiteBackfillProfiles.recognizesGalleryPage(base,address)){
            check(!SiteBackfillProfiles.entries(
                doc,base,area,System.currentTimeMillis()).isNullOrEmpty()){
                "4KGirl browser exposed no first-party gallery cards; verify publisher access"
            }
        }
    }

    internal fun entries(doc:Document,base:String,area:String,clock:Long):List<IndexedItem>{
        // The generic path filters video cards by a path-depth heuristic.
        // DSYSAV's /en/watch?v=ID must instead be exact and same-publisher.
        dsysavEntries(doc,base,area,clock)?.let{return it}
        // Providers with known, constrained watch URLs must not fall through
        // to generic menus when an access gate returns an empty listing.
        if(AdultProviderListings.owns(base,area))
            return AdultProviderListings.entries(doc,base,area,clock)
        // Prefer a validated source-specific listing path over arbitrary
        // navigation links. Generic indexing remains for other providers.
        val dedicated=SiteBackfillProfiles.entries(doc,base,area,clock)
        // A known photographic publisher with zero recognized album cards
        // must never silently fall through to menus, models or site adverts.
        if(AdultGalleryActions.owns(base) &&
            dedicated.isNullOrEmpty())return emptyList()
        // For PimpBunny, /models/ contains profile portraits, not proven
        // photo albums. An empty first-party photo listing must NEVER fall
        // through to a permissive generic model/thumbnail scraper.
        if(area=="COSPLAY" && SiteControls.key(base)=="pimpbunny.com" &&
            dedicated!=null && dedicated.isEmpty())return emptyList()
        if(!dedicated.isNullOrEmpty())return dedicated.filter{
            // The dedicated adapter has already validated its host, HTML
            // selector and provider-specific media URL shape. Applying the
            // generic >=2-path-segment heuristic again silently deletes real
            // single-slug CosplayTele galleries and numeric Kiutaku albums.
            SourceIndexParser.safe(it.url) &&
                SourceIndexParser.sameSite(base,it.url) &&
                !IndexedMediaQuality.navigationTitle(it.title) &&
                !ProviderRetirement.isRetired(it.url)
        }
        val creatorPosts=CreatorSiteBackfill.entries(doc,base,area,clock)
        if(!creatorPosts.isNullOrEmpty())return creatorPosts.filter{
            IndexedMediaQuality.isMedia(it.url,it.title,it.preview,area)
        }
        val out=LinkedHashMap<String,IndexedItem>()
        val scoped=doc.select("article a[href],main a[href],.post a[href],.posts a[href],"+
            ".gallery a[href],.entry a[href],.item a[href],.content a[href],"+
            ".video a[href],.thumb a[href],.video-preview-item a[href],"+
            ".card__cover a[href],.card__content a[href],.card__title a[href],"+
            "a[href*='/post/'],a[href*='/view/']")
        val candidates=if(scoped.isEmpty())doc.select("a[href]") else scoped
        for(link in candidates.take(8000)){
            val target=link.absUrl("href")
            val url=target.substringBefore('#')
            if(!safe(url)||!sameSite(base,url)||junk.containsMatchIn(url))continue
            val path=URI(url).path.orEmpty()
            val pdf=(area=="BOOKS"||area=="COMICS")&&path.endsWith(".pdf",true)
            if(pdf&&('#' in target||!explicitAttachment(link)||
                    link.closest(BOOK_SIDE_CONTENT)!=null||!exactPublisherPdf(url,base)))continue
            val direct=pdf||media.containsMatchIn(url)||area=="COMICS"&&path.endsWith(".cbz",true)
            val knownVideo=area in setOf("ADULT","HENTAI","VIDEOS","CREATORS") &&
                com.asterion.videoflow.VideoSiteProfiles.isVideoPage(url)
            val detail=path.count{it=='/'}>=2 || path.endsWith(".html") ||
                path.contains("/view")||path.contains("/post")||path.contains("/watch") ||
                path.contains("/video")||path.contains("/product")||path.contains("/gallery")
            if(!direct && !detail && !knownVideo)continue
            val type=if(knownVideo)"video" else kind(url,area)
            if(area=="BOOKS" && type !in setOf("epub","pdf") && !(path.contains("novel")||path.contains("book")))continue
            if(area=="GAMES" && type !in listOf("torrent","apk","archive") &&
                !(path.contains("game")||path.contains("view")))continue
            val title=link.attr("title").ifBlank{link.text()}.ifBlank{
                link.selectFirst("img")?.attr("alt").orEmpty()
            }.trim().take(180)
            if(title.length<3 || IndexedMediaQuality.navigationTitle(title))continue
            val image=preview(link)?:link.closest(".card,.video-preview-item")
                ?.selectFirst("img")?.let{SitePreviewImage.best(it)}
            // Exact native video-page recognition is stronger evidence than
            // the generic multi-segment/thumbnail heuristic. JAVIDEO uses
            // localized /en/fc2ppv-... links and HentaiBros uses one slug.
            if(!IndexedMediaQuality.isMedia(url,title,image,area) &&
                !knownVideo&&!pdf)continue
            out.putIfAbsent(url,IndexedItem(url,title,image,base,area,type,clock,false))
            require(out.size<5000){
                "Provider page exceeds 5000 discovered originals; cursor is not advanced"
            }
        }
        // Some providers expose legitimate direct MP4/WebM originals in <video>
        // rather than <a>. Do not harvest arbitrary image thumbnails or trackers.
        if(area in setOf("ADULT","HENTAI","VIDEOS","CREATORS")){
            for(node in doc.select("article video[src],article video source[src],"+
                "main video[src],main video source[src],"+
                ".post video[src],.post video source[src]")){
                val url=node.absUrl("src").substringBefore('#')
                if(!safe(url) || kind(url,area)!="video" || url in out)continue
                val container=node.closest("article")?:node.closest(".post")
                val heading=container?.selectFirst("h1,h2,h3")?.text()
                val title=heading?.takeIf{it.length>=3}?:doc.title().takeIf{it.length>=3}
                    ?:URI(url).path.substringAfterLast('/')
                if(title.length<3)continue
                val cover=(node.closest("video")?:node).absUrl("poster")
                    .takeIf{safe(it)}
                out[url]=IndexedItem(url,title.take(180),cover,base,area,"video",
                    clock,false)
                require(out.size<5000){
                "Provider page exceeds 5000 discovered originals; cursor is not advanced"
            }
            }
        }
        require(candidates.size<=8000){
            "Provider listing has over 8000 links; requires paginated native adapter"
        }
        return out.values.toList()
    }
    /** Extract only files linked in the actual post content. A thumbnail, a meta
     * preview, or an arbitrary sidebar image is not an original download.
     * This is the conservative fallback for providers without a native API;
     * the native Pixiv/Kyora/VideoFlow/EPUB/ZIP engines retain ownership.
     */
    internal fun detailOriginals(doc:Document,source:IndexedItem,clock:Long):
            List<IndexedItem>{
        val content=doc.select("main a[href],article a[href],.post a[href],"+
            ".entry a[href],.attachments a[href],.download a[href],"+
            "a[download][href]")
        val results=LinkedHashMap<String,IndexedItem>()
        // Large gallery pages may contain hundreds of originals. Hitting the
        // bounded cap must be visible, not silently reported as full backfill.
        val maxOriginals=5000
        val book=source.area=="BOOKS"||source.area=="COMICS"
        fun usableControl(node:Element)=!book||node.closest(BOOK_SIDE_CONTENT)==null
        /** Creator image links can be thumbnails: accept non-video files only from
         * explicit attachments or download controls, never preview listings.
         */
        fun record(url:String,caption:String,explicitAttachment:Boolean,
                   filenameHint:String=""){
            if(!safe(url) || url==source.url)return
            val path=runCatching{URI(url).path.orEmpty().lowercase(Locale.ROOT)}
                .getOrDefault("")
            val basename=path.substringAfterLast('/')
            if(bookPreviewName.containsMatchIn(basename))return
            // Signed CDN endpoints often have no extension. Only an explicit
            // provider-supplied download filename may identify the file type.
            val pathType=kind(url,source.area)
            val named=filenameHint.takeIf{explicitAttachment&&plainName(it)}
            val opaque=named!=null&&pathType==source.area.lowercase(Locale.ROOT)
            val type=if(opaque)pathKind(checkNotNull(named).lowercase(Locale.ROOT),source.area) else pathType
            val creatorOriginal=source.area=="CREATORS" && explicitAttachment &&
                type in setOf("image","archive","model","epub")
            val galleryOriginal=source.area in setOf("COSPLAY","ARTWORK") &&
                explicitAttachment && type in setOf("image","archive")
            val verticalOriginal=source.area in setOf(
                "STUDIO","MMD","LIVE2D","ANIMATION","MODS","VOICE") &&
                explicitAttachment && type in setOf(
                    "image","model","creative","mod","audio","archive","apk")
            val exactPdf=book&&pathType=="pdf"&&explicitAttachment&&exactPublisherPdf(url,source.source)
            val allowed=when(source.area){
                "BOOKS"->type=="epub"||exactPdf
                "COMICS"->exactPdf||type=="archive" &&
                    (comicArchiveName(path)||opaque&&named.orEmpty().endsWith(".zip",ignoreCase=true))
                "GAMES"->type in setOf("apk","archive")
                "ASSETS"->type in setOf("model","archive")
                "STUDIO","MMD","LIVE2D","ANIMATION"->type in
                    setOf("model","creative","archive") || verticalOriginal
                "MODS"->type in setOf("mod","archive","apk") || verticalOriginal
                "VOICE"->type in setOf("audio","archive") || verticalOriginal
                "CREATORS"->type=="video"||creatorOriginal
                "COSPLAY","ARTWORK"->galleryOriginal
                "VIDEOS","ADULT","HENTAI"->type=="video"
                else->false
            }
            if(!allowed || results.size>=maxOriginals)return
            val name=named?:caption.ifBlank{source.title}.take(180)
            val candidate=IndexedItem(url,name,source.preview,
                source.source,source.area,
                if(creatorOriginal || galleryOriginal ||
                    (verticalOriginal && type=="image"))"original" else type,
                clock,false,filename=named.takeIf{opaque&&book},
                referer=source.url.takeIf{opaque&&book})
            if(candidate.filename!=null&&(!AdaptiveProviderUrl.sameSelection(source.url,doc.location())||
                    offeredBookName(candidate,source.url)==null))return
            val previous=results.putIfAbsent(url,candidate)
            require(previous==null||previous.filename==candidate.filename){
                "Conflicting publisher download names on the same original"
            }
        }
        fun bounded(nodes:org.jsoup.select.Elements):org.jsoup.select.Elements{
            require(nodes.size<=10_000){"Original controls exceed the generic page limit"}
            return nodes
        }
        for(link in bounded(content)){
            if(!usableControl(link))continue
            val explicit=explicitAttachment(link)
            val nameHint=link.attr("download").ifBlank{link.attr("data-filename")}
            val target=link.attr("href").trim()
            if(book&&'#' in target)continue
            val selected=if(target.startsWith('?'))AdaptiveProviderUrl.resolve(doc.location(),target)?:continue
                else link.absUrl("href").substringBefore('#')
            record(selected,
                nameHint.ifBlank{link.attr("title")}.ifBlank{link.text()},
                explicit,nameHint)
            if(results.size>=maxOriginals)break
        }
        // Publicly exposed file URLs on a post may be stored in button
        // attributes rather than href. A page preview alone is not an original.
        for(node in bounded(doc.select("main [data-download-url],main [data-file-url],"+
                "article [data-download-url],article [data-file-url],"+
                ".post [data-download-url],.post [data-file-url],"+
                ".attachments [data-download-url],.attachments [data-file-url],"+
                ".download [data-download-url],.download [data-file-url]"))){
            if(!usableControl(node))continue
            for(attr in listOf("data-download-url","data-file-url")){
                val raw=node.attr(attr)
                if(raw.isBlank()||book&&'#' in raw)continue
                val resolved=AdaptiveProviderUrl.resolve(doc.location(),raw.trim())?:continue
                val hint=node.attr("data-filename").ifBlank{node.attr("download")}
                record(resolved.substringBefore('#'),
                    hint.ifBlank{node.attr("title")}.ifBlank{node.text()},
                    true,hint)
            }
            if(results.size>=maxOriginals)break
        }
        // Gallery detail pages often store their full-resolution image links in
        // explicit data attributes. Never treat the ordinary img[src] thumbnail
        // or social meta preview as an original to acquire.
        if(source.area in setOf("COSPLAY","ARTWORK","CREATORS",
            "STUDIO","MMD","LIVE2D","ANIMATION")){
            val selectors="main img[data-original],main img[data-full],"+
                "main img[data-full-src],main img[data-highres],"+
                "article img[data-original],article img[data-full],"+
                "article img[data-full-src],article img[data-highres],"+
                ".gallery img[data-original],.gallery img[data-full],"+
                ".gallery img[data-full-src],.gallery img[data-highres],"+
                ".post img[data-original],.post img[data-full]"
            for(image in bounded(doc.select(selectors))){
                for(attr in listOf("data-original","data-full","data-full-src","data-highres")){
                    val raw=image.attr(attr)
                    if(raw.isBlank())continue
                    val url=AdaptiveProviderUrl.resolve(doc.location(),raw.trim())?:continue
                    record(url.substringBefore('#'),image.attr("alt"),true)
                }
                if(results.size>=maxOriginals)break
            }
        }
        if(source.area in setOf("VIDEOS","ADULT","HENTAI","CREATORS")){
            for(video in doc.select("main video[src],main video source[src],"+
                "article video[src],article video source[src],"+
                ".post video[src],.post video source[src]")){
                val url=video.absUrl("src").substringBefore('#')
                if(!safe(url)||kind(url,source.area)!="video")continue
                results.putIfAbsent(url,IndexedItem(url,source.title,source.preview,
                    source.source,source.area,"video",clock,false))
            }
        }
        require(results.size<maxOriginals){
            "Album reached the generic original-file limit; use a dedicated gallery adapter"
        }
        return results.values.toList()
    }

    /** Pagination is recognized only inside navigation controls. Numeric post IDs are
     * never treated as pages, even when their anchor text happens to be a number.
     */
    private fun pageNumber(url:String):Int? {
        val uri=runCatching{URI(url)}.getOrNull()?:return null
        for(pair in uri.rawQuery.orEmpty().split('&')){
            val key=pair.substringBefore('=').lowercase(Locale.ROOT)
            if(key in setOf("page","paged","pagenum","page_num")){
                val value=pair.substringAfter('=',"").toIntOrNull()
                if(value!=null && value>0)return value
            }
        }
        val path=uri.path.orEmpty()
        return Regex("(?i)(?:^|/)(?:page|paged)/([0-9]+)(?:/|$)")
            .find(path)?.groupValues?.get(1)?.toIntOrNull()
    }
    internal fun next(doc:Document,base:String,current:String=doc.location(),strict:Boolean=false):String? {
        SiteBackfillProfiles.next(doc,base,current)?.let{next->
            if(strict)check(safe(next)&&sameSite(base,next)&&next!=current){"Invalid provider continuation"}
            return next
        }
        val explicit=doc.select("a[rel=next][href],link[rel=next][href],"+
            "a.next[href],.pagination a.next[href],"+
            "a[aria-label=Next][href],a[aria-label='Next page'][href]")
        for(anchor in explicit){
            val link=anchor.absUrl("href").substringBefore('#')
            if(safe(link)&&sameSite(link,base)&&link!=current)return link
        }
        if(strict&&explicit.isNotEmpty())error("Provider next-page link did not identify an advancing same-site cursor")
        val expected=(pageNumber(current)?:1)+1
        val controls=doc.select(".pagination a[href],.pager a[href],"+
            "nav[aria-label*=Pagination] a[href],a.page-numbers[href]")
        for(anchor in controls){
            val link=anchor.absUrl("href").substringBefore('#')
            if(safe(link) && sameSite(link,base) && link!=current &&
                pageNumber(link)==expected)return link
        }
        if(strict&&controls.any{anchor->
            val link=anchor.absUrl("href").substringBefore('#')
            safe(link)&&sameSite(base,link)&&(pageNumber(link)?:0)>expected
        })error("Provider pagination skipped the next expected page")
        return null
    }
}

object SourceIndex {
    internal val catalogAdapters = setOf("generic", AdaptiveProviderActions.ADAPTER, AdultGalleryActions.INDEX_ADAPTER)
    private const val RECURRING_ID=48531
    internal const val CATCHUP_ID=48532
    // Alternate the *same* persisted wake so scheduling a continuation
    // cannot ask Android to replace a worker still finishing its page.
    private const val CONTINUE_ID=48533
    private const val DUE_AT="catalogue-wake-at"
    private val wakes=SavingWakeOrder()
    private const val STATE="asterion_source_index_cursor"
    private val busy=AtomicBoolean(false)
    private val previewBusy=AtomicBoolean(false)
    // Manual index requests survive an occupied worker and process restarts.
    // These are catalogue requests, not grants to acquire additional media.
    private const val REQUESTS="nexus_pending_source_checks_v1"
    private fun requests(context:Context)=context.getSharedPreferences(REQUESTS,Context.MODE_PRIVATE)
    internal fun catalogueRequest(context:Context,address:String):Long?=
        requests(context).getLong(address,-1L).takeIf{it>0L}
    internal fun stopCatalogue(context:Context,address:String,stamp:Long):Boolean{
        if(stamp<=0L)return false
        val prefs=requests(context)
        // Serialize the stop with the last page commit. A completed page
        // remains, while a later transaction sees a revoked request.
        return SourceIndexDb(context).use{index->
            val db=index.writableDatabase
            db.beginTransactionNonExclusive()
            try{
                val site=index.exactSource(address)?:return@use false
                if(site.adapter==AdaptiveProviderActions.PENDING)return@use false
                synchronized(prefs){
                    if(prefs.getLong(address,-1L)!=stamp)return@synchronized false
                    finishCheck(context,address,stamp)
                    db.setTransactionSuccessful()
                    true
                }
            }finally{db.endTransaction()}
        }
    }
    private fun checkDue(context:Context,address:String,stamp:Long):Long{
        val prefs=requests(context)
        return if(prefs.getLong("stamp:"+address,-1L)==stamp)
            prefs.getLong("due:"+address,0L) else 0L
    }
    internal fun retainAdaptationRequest(context:Context,address:String){
        val prefs=requests(context)
        synchronized(prefs){
            if(!prefs.contains(address)){
                val stamp=System.currentTimeMillis()
                check(prefs.edit().putLong(address,stamp).putLong("adaptation:"+address,stamp).commit()){
                "Website registration retained; catalogue scheduling unavailable"
                }
            }
        }
        if(AppPower.enabled(context))scheduleCatchup(context)
    }
    private fun pendingChecks(context:Context,dueOnly:Boolean=true):List<Pair<String,Long>> {
        val prefs=requests(context)
        val now=System.currentTimeMillis()
        // Recover an interrupted first enrollment even if it never reached
        // the request journal. Do not reset a retained retry due time.
        val sources=SourceIndexDb(context).use{it.sources()}
        val held=sources.filterNot(RegistrationMedia::catalogueRecipe).mapTo(HashSet()){it.url}
        val registrations=sources.filter{
            it.adapter==AdaptiveProviderActions.PENDING&&it.url !in held&&!ProviderRetirement.isRetired(it.url)
        }
        val stopped=registrations.filter(PendingAdaptation::stopped).map{it.url}.toSet()
        return synchronized(prefs){
            val missing=registrations.map{it.url}.filterNot{it in stopped||prefs.contains(it)}
            if(missing.isNotEmpty()){
                val edit=prefs.edit()
                missing.forEach{edit.putLong(it,now).putLong("adaptation:"+it,now)}
                check(edit.commit()){"Unable to retain adaptation continuation"}
            }
            prefs.all.mapNotNull{(address,value)->
                if(address in stopped || address in held || RegistrationMedia.removedGallerySource(address)||
                    (!address.startsWith("https://")&&!address.startsWith("http://")))null
                else (value as? Long)?.let{address to it}
            }.filter{(address,stamp)->!dueOnly||checkDue(context,address,stamp)<=now}
                .sortedWith(compareBy<Pair<String,Long>>{checkDue(context,it.first,it.second)}
                    .thenBy{it.second})
        }
    }
    private fun deferCheck(context:Context,address:String,stamp:Long,failed:Boolean){
        val prefs=requests(context)
        synchronized(prefs){
            if(prefs.getLong(address,-1L)!=stamp)return
            val attempts=if(prefs.getLong("stamp:"+address,-1L)==stamp)
                prefs.getInt("attempts:"+address,0) else 0
            val delay=if(failed)SiteRunControl.retryDelay(attempts)else 30_000L
            check(prefs.edit().putLong("stamp:"+address,stamp)
                .putLong("due:"+address,System.currentTimeMillis()+delay)
                .putInt("attempts:"+address,if(failed)(attempts+1).coerceAtMost(20)else 0)
                .commit()){"Unable to retain catalogue continuation"}
        }
    }
    private fun finishCheck(context:Context,address:String,stamp:Long){
        val prefs=requests(context)
        synchronized(prefs){
            if(prefs.getLong(address,-1L)==stamp)check(prefs.edit().remove(address)
                .remove("stamp:"+address).remove("due:"+address).remove("attempts:"+address)
                .remove("adaptation:"+address).commit()){"Unable to finalize catalogue request"}
        }
    }
    private val extra=listOf(



        Triple("Gumroad","https://gumroad.com/","ASSETS"),


        Triple("KoikatsuCards","https://koikatsucards.com/","ASSETS"),



        Triple("F95Zone","https://f95zone.to/","GAMES"),
        Triple("Shionlib","https://shionlib.com/","BOOKS"),
        Triple("Anna's Archive","https://annas-archive.org/","BOOKS")
    )
    /** Preserve the curated source registry as migration input without
     * scheduling its historical acquisition implementation. */
    internal fun seedCatalogue(context:Context){
        SourceIndexDb(context).use{db->
            db.migrateOfficialSource(
                "https://www.omg.xxx/fr/","https://www.omg.porn/fr/")
            db.migrateOfficialSource(
                "https://pornhub.com/","https://www.pornhub.com/")
            db.migrateOfficialSource(
                "https://roshy.tv/category/decensored/",
                "https://roshy.tv/category/decensored-6/")
            db.migrateOfficialSource(
                "https://m.tnaflix.com/","https://www.tnaflix.com/")
            db.migrateOfficialSource(
                "https://freewebnovel.com/","https://freewebnovel.com/home")
            db.migrateOfficialSource(
                "https://novelbuddy.com/home","https://novelbuddy.me/home")
            for(site in AlohaSources.all){
                val ownsFeed=site.host in setOf("onejav.com","sukebei.nyaa.si","xxxclub.to")
                // Retain the gallery parser/receipt recipe; its catalogue
                // placement is independent and now always defaults to Artwork.
                val photo=AdultGalleryActions.owns(site.url)
                db.add(site.url,site.name,if(photo) "ARTWORK" else site.area.name,when {
                    photo -> AdultGalleryActions.INDEX_ADAPTER
                    ownsFeed || site.host in AlohaSources.alreadyIntegratedHosts -> "native"
                    else -> "generic"
                })
                if(ownsFeed)db.setAdapter(site.url,"native")
                // Preserve old selected torrent records, pagination and
                // include/exclude flags when migrating all three torrent
                // publishers out of Porn, Videos and Games into Torrents.
                if(ownsFeed)db.migrateArea(site.url,"TORRENTS")
                // The Kiutaku homepage is a website-level collection; it is
                // not a /tag/<id> native entity. Keep existing tag entities in
                // GalleryDb but migrate only this root record to generic.
                if(site.host=="kiutaku.com")db.setAdapter(site.url,"generic")
                if(site.host in setOf("archivebate.com","notfans.com"))
                    db.migrateArea(site.url,"ADULT")
            }
            // Historical custom records may use www, mobile or language
            // variants. Keep their identities and progress while assigning
            // every torrent publisher to the same native module.
            for(record in db.sources()) {
                if (!RegistrationMedia.removedGallerySource(record.url)&&AdultGalleryActions.owns(record.url)) {
                    db.retainPhotoCatalogue(record.url)
                }
                if(SiteControls.key(record.url) in setOf(
                        "xxxclub.to","onejav.com","sukebei.nyaa.si")) {
                    db.migrateArea(record.url,"TORRENTS")
                    db.setAdapter(record.url,"native")
                }
            }
            for((name,url,area) in extra)db.add(url,name,area,
                if(name in setOf("KoikatsuCards","Pawchive","Kemono","Coomer"))"native" else "generic")
            val added=context.getSharedPreferences("asterion_custom_site_enrollment",0)
                .getStringSet("sites",emptySet()).orEmpty()
            for(record in added){
                val delim=record.indexOf('|')
                if(delim<1)continue
                val type=record.substring(0,delim)
                val url=record.substring(delim+1)
                if(!SourceIndexParser.safe(url) || ProviderRetirement.isRetired(url)||
                    RegistrationMedia.removedGallerySource(url))continue
                val area=when(type){
                    "PIXIV"->"ARTWORK"
                    "X"->"X"
                    "COSPLAY"->"COSPLAY"
                    "VIDEO"->if(AlohaSources.all.any{
                        SiteControls.key(it.url)==SiteControls.key(url) &&
                            it.area==AlohaArea.HENTAI
                    })"HENTAI" else "ADULT"
                    "BOOKS"->"BOOKS"
                    "COMICS"->"COMICS"
                    "TORRENTS"->"TORRENTS"
                    "ASSETS"->"ASSETS"
                    else->continue // Legacy records are retained, but do not assign unknown content to a catch-all module.
                }
                val publisherHost=SiteControls.key(url)
                val actualArea=if (AdultGalleryActions.owns(url)) "ARTWORK" else if(publisherHost in setOf(
                        "xxxclub.to","onejav.com","sukebei.nyaa.si"))
                    "TORRENTS" else area
                db.add(url,URI(url).host.orEmpty(),actualArea,
                    if (AdultGalleryActions.owns(url)) AdultGalleryActions.INDEX_ADAPTER
                    else if(publisherHost in setOf("xxxclub.to","onejav.com",
                            "sukebei.nyaa.si") ||
                        type in setOf("PIXIV","X","COSPLAY","VIDEO") ||
                        (type=="BOOKS" && NovelEpubParser.supportedSeries(url)))
                        "native" else "generic")
            }
        }
        // Suppress retired hosts after all legacy migrations and custom-site
        // enrollment have finished. Never resurrect an old OMG/Pornhits watch.
        ProviderRetirement.disableExisting(context)
    }
    fun ensure(context:Context){
        seedCatalogue(context)
        // Old UI/API call sites can still request a source wake. Only the
        // new module runtime owns acquisition after the Revision 11 cutover.
        com.asterion.nexus.NexusDownloadV11Migration.restore(context)
    }
    private fun legacyEnsure(context:Context){
        val jobs=context.getSystemService(JobScheduler::class.java)
        if(jobs.allPendingJobs.none{it.id==RECURRING_ID})
            jobs.schedule(JobInfo.Builder(RECURRING_ID,
                ComponentName(context,SourceIndexJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true).setPeriodic(6L*60L*60L*1000L).build())
        if(needsCatchup(context))scheduleCatchup(context)
        else nextRetryMs(context)?.let{scheduleCatchup(context,delayMs=it)}
    }
    fun nextRetryMs(context:Context):Long? {
        val now=System.currentTimeMillis()
        val catalogue=pendingChecks(context,dueOnly=false).minOfOrNull{(address,stamp)->
            (checkDue(context,address,stamp)-now).coerceAtLeast(1000L)
        }
        val detail=SourceIndexDb(context).use{db->
            listOfNotNull(db.nextDetailRetryMs(),db.nextDirectRetryMs(),db.watchDelay(now)).minOrNull()
        }
        val profile=NameWatchDb(context).use{it.nextScheduled()?.second}
            ?.let{(it-now).coerceAtLeast(1000L)}
        return listOfNotNull(catalogue,detail,profile).minOrNull()
    }
    /** A complete provider round is not the same as its historical backfill ending. */
    fun needsCatchup(context:Context):Boolean {
        if(pendingChecks(context).isNotEmpty())return true
        // Discovered pages and old outstanding non-user transfers are not
        // permission to reschedule an infinite catch-up loop.
        return SourceIndexDb(context).use{db->
            val sources=db.sources()
            sources.any{it.enabled&&it.adapter in catalogAdapters&&RegistrationMedia.catalogueRecipe(it) &&
                !it.historyComplete&&!it.cursor.isNullOrBlank() && it.error.isNullOrBlank() &&
                SiteControls.backfill(context,it.url)} ||
                db.hasPendingDetails()||db.hasPendingDirect()
        }
    }
    @Synchronized fun scheduleCatchup(context:Context,force:Boolean=false,delayMs:Long=30_000L){
        if(!AppPower.enabled(context))return
        val due=System.currentTimeMillis()+delayMs.coerceIn(1_000L,6L*60*60_000L)
        if(wakes.offer(due))return
        if(!scheduleWake(context,due,-1,force))
            Log.w("AsterionSourceIndex","Catalogue wake unavailable; pending requests retained")
    }

    private fun scheduleWake(context:Context,due:Long,running:Int,force:Boolean):Boolean{
        val jobs=context.getSystemService(JobScheduler::class.java)
        val ids=listOf(CATCHUP_ID,CONTINUE_ID).filter{it!=running}
        val pending=ids.mapNotNull{jobs.getPendingJob(it)}
        val now=System.currentTimeMillis()
        // A scheduled six-hour watch must not hold up an immediate registration
        // or a ready retry. Conversely, another request never postpones work.
        // An explicitly retried, overdue job may be in Android's own backoff.
        if(pending.any{keepScheduledWake(it.extras.getLong(DUE_AT,0L),due,now,force)})return true
        val id=pending.firstOrNull()?.id?:ids.first()
        return jobs.schedule(JobInfo.Builder(id,ComponentName(context,SourceIndexJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)
            .setExtras(android.os.PersistableBundle().apply{putLong(DUE_AT,due)})
            .setMinimumLatency((due-now).coerceIn(1_000L,6L*60*60_000L))
            .build())==JobScheduler.RESULT_SUCCESS
    }

    internal fun keepScheduledWake(existing:Long,due:Long,now:Long,force:Boolean)=
        existing in 1L..due&&(!force||existing>=now)

    @Synchronized internal fun beginWake(context:Context,id:Int):SavingWakeOrder.Lease?{
        if(!AppPower.enabled(context))return null
        return wakes.start(id,System.currentTimeMillis()+30_000L)
    }
    @Synchronized internal fun endWake(context:Context,lease:SavingWakeOrder.Lease,retry:Boolean):Boolean{
        val due=wakes.finish(lease,if(retry)System.currentTimeMillis()+60_000L else null)
        return due==null||!AppPower.enabled(context)||scheduleWake(context,due,lease.id,false)
    }
    @Synchronized internal fun stopWake(lease:SavingWakeOrder.Lease)=wakes.retire(lease)
    /**
     * Examine every registered provider in this module, not just four per
     * 15-minute interval. These listing checks never enqueue originals or
     * advance a backfill cursor. Four bounded workers isolate slow sites.
     */
    fun refreshPreviews(context:Context,area:String,finished:(Int)->Unit={}) {
        if(area !in setOf("ADULT","HENTAI","COSPLAY")) { finished(0); return }
        thread(name="asterion-all-site-previews-"+area.lowercase(Locale.ROOT)){
            if(!AppPower.enabled(context) || !previewBusy.compareAndSet(false,true)){
                finished(0)
                return@thread
            }
            val executor=java.util.concurrent.Executors.newFixedThreadPool(4)
            var newPreviews=0
            try {
                ensure(context)
                val sites=SourceIndexDb(context).use{db->
                    val all=db.sources().filter{
                        it.area==area && SourceIndexParser.safe(it.url) &&
                             RegistrationMedia.mayUseModule(it.url,area)
                    }.distinctBy{SiteControls.registrationKey(it.url)}
                    if(area=="COSPLAY")for(site in all){
                        if(site.adapter=="native" &&
                            KyoraCreatorPreviews.cached(context,site.url)
                                ?.entries.orEmpty().isNotEmpty())
                            db.clearStaleNativePreviewError(site.url)
                    }
                    all.filterNot{
                        !AdultGalleryActions.automaticCatalogAllowed(it.url) ||
                        (area=="COSPLAY" && it.adapter=="native") ||
                        // OneJAV is a torrent feed, not a video-thumbnail site.
                        // Its native adapter owns authentication and history;
                        // generic preview crawling made a second, misleading
                        // HTTP 403 appear in the adult gallery.
                        (it.adapter=="native" &&
                            SiteControls.key(it.url) in setOf("onejav.com","xxxclub.to"))
                    }
                }
                val before=SourceIndexDb(context).use{db->
                    db.items(area,4000).count{!it.preview.isNullOrBlank()}
                }
                val jobs=sites.map{site->
                    executor.submit(java.util.concurrent.Callable {
                        runCatching{scanOne(context,site,previewOnly=true)}
                            .onFailure{error->
                                SourceIndexDb(context).use{
                                    it.failure(site.url,error.message?:"Preview check failed",site)
                                }
                            }
                    })
                }
                for(job in jobs){
                    if(!AppPower.enabled(context))break
                    runCatching{job.get()}
                }
                newPreviews=(SourceIndexDb(context).use{db->
                    db.items(area,4000).count{!it.preview.isNullOrBlank()}
                }-before).coerceAtLeast(0)
            }finally{
                executor.shutdownNow()
                previewBusy.set(false)
                finished(newPreviews)
            }
        }
    }

    /** Perform a real listing check for one site, never the arbitrary next
     * four sites when the user taps that site's CHECK NEW button.
     */
    fun refreshSitePreview(context:Context,area:String,address:String,
                           finished:(Boolean)->Unit={}) {
        thread(name="asterion-single-site-preview"){
            if(ProviderRetirement.isRetired(address) || !AppPower.enabled(context) ||
                !RegistrationMedia.mayUseModule(address,area)){ finished(false); return@thread }
            ensure(context)
            val source=SourceIndexDb(context).use{db->
                val candidates=db.sources().filter{it.area==area}
                candidates.singleOrNull{it.url==address} ?: candidates.singleOrNull{
                    SiteControls.sameRegistration(it.url,address)
                }
            }
            if(source?.adapter=="native" &&
                SiteControls.key(source.url) in setOf("onejav.com","xxxclub.to")){
                val feed=if(SiteControls.key(source.url)=="xxxclub.to")
                    "XXXCLUB" else "ONEJAV"
                finished(TorrentSourceBackfill.startSite(context,feed))
                return@thread
            }
            if(source?.area=="COSPLAY" && source.adapter=="native"){
                // A native gallery CHECK NEW is handled by the independent
                // Kyora public thumbnail fetch in the existing UI; never
                // run an unsupported generic parser over its homepage.
                val authentic=KyoraCreatorPreviews.cached(context,source.url)
                    ?.entries.orEmpty().isNotEmpty()
                if(authentic)SourceIndexDb(context).use{
                    it.clearStaleNativePreviewError(source.url)
                }
                finished(authentic)
                return@thread
            }
            val result=source!=null && runCatching{
                scanOne(context,source,previewOnly=true)
            }.onFailure{error->
                SourceIndexDb(context).use{
                    it.failure(source!!.url,error.message?:"Preview check failed",source)
                }
            }.isSuccess
            finished(result)
        }
    }

    data class NexusDiscoveryRefresh(val checked:Int,val failed:Int,val alreadyRunning:Boolean=false)

    /** Query the genuine current listing of already enabled generic providers.
     * Local ratings, inferred character terms and private library content are
     * never sent to them. Preview checks cannot queue originals or move history.
     * The caller executes this on an interruptible IO dispatcher. */
    fun refreshNexusDiscovery(context:Context,area:String):NexusDiscoveryRefresh{
        check(AppPower.enabled(context)){"Resume downloads first"}
        if(!previewBusy.compareAndSet(false,true))return NexusDiscoveryRefresh(0,0,true)
        try{
            val externalReport=AsterionSearchHub.refreshPublicDiscovery(context,area,force=true,
                stop={Thread.currentThread().isInterrupted})
            return NexusDiscoveryRefresh(externalReport.first,externalReport.second)
        }finally{previewBusy.set(false)}
    }

    /** The user may backfill one registered site without resetting unrelated
     * cursors or changing other providers' include/live preferences.
     */
    fun scanSourceNow(context:Context,address:String,manual:Boolean=false):Boolean {
        val app=context.applicationContext
        if(ProviderRetirement.isRetired(address) || !AppPower.enabled(app))return false
        val source=SourceIndexDb(app).use{db->db.exactSource(address)}
            ?:return false
        if(source.adapter==AdaptiveProviderActions.PENDING||!RegistrationMedia.catalogueRecipe(source))return false
        if(!manual && (!source.enabled || source.adapter !in catalogAdapters))return false
        if(!manual){
            // Preserve the targeted nature of a live check. A non-manual
            // request must never expand into a scan of all module sources.
            thread(name="asterion-source-specific-live"){
                if(!busy.compareAndSet(false,true)){
                    scheduleCatchup(app,force=true)
                    return@thread
                }
                try{
                    runCatching{scanOne(app,source,manual=false)}.onFailure{error->
                        SourceIndexDb(app).use{it.failure(address,error.message?:"Source check failed",source)}
                    }
                }finally{
                    busy.set(false)
                    if(AppPower.enabled(app))scheduleCatchup(app,force=true)
                }
            }
            return true
        }
        // A catalogue check is not authorization for the original-transfer backfill.
        val prefs=requests(app)
        val stamp=synchronized(prefs){
            val next=maxOf(System.currentTimeMillis(),Math.addExact(prefs.getLong(address,0L),1L),
                Math.addExact(prefs.getLong("last_manual",0L),1L))
            check(prefs.edit().putLong("last_manual",next).putLong(address,next).remove("stamp:"+address)
                .remove("due:"+address).remove("attempts:"+address).remove("adaptation:"+address).commit()){
                "Source request could not be saved"
            }
            next
        }
        // Persist and schedule before attempting immediate execution: an
        // existing worker may own busy, and Android may terminate this process.
        scheduleCatchup(app,force=true)
        thread(name="asterion-source-specific-backfill"){
            if(!busy.compareAndSet(false,true))return@thread
            try{
                BackfillPerformance.backgroundWorker()
                runCatalogueRequest(app,address,stamp){false}
            }catch(_:Exception){
                // Leave the exact durable request with its scheduled wake.
                Log.w("AsterionSourceIndex","Selected catalogue check unavailable")
            }finally{
                busy.set(false)
                DownloadStateSignals.catalogChanged(app)
            }
        }
        return true
    }
    fun scanNow(context:Context,area:String?=null){
        if(!AppPower.enabled(context))return
        thread(name="asterion-source-index"){scan(context,area)}
    }
    fun enroll(context:Context,address:String,area:String,sourceName:String,
               native:Boolean=false){
        if(!SourceIndexParser.safe(address) || ProviderRetirement.isRetired(address)||
            RegistrationMedia.removedGallerySource(address))return
        SourceIndexDb(context).use{it.add(address,sourceName,area,
            if(native)"native" else "generic")}
        if(native||!AppPower.enabled(context))return
        thread(name="asterion-new-source-index"){
            val source=SourceIndexDb(context).use{db->
                db.exactSource(address)
            }?:return@thread
            runCatching{scanOne(context,source,previewOnly=true)}.onFailure{
                SourceIndexDb(context).use{db->
                    db.failure(address,it.message?:"Source unavailable",source)
                }
            }
        }
    }
    /** Process only this saved catalogue request. A newer refresh, a
     * stop command or a power stop fences every subsequent page commit. */
    private fun runCatalogueRequest(context:Context,address:String,stamp:Long,stop:()->Boolean){
        fun stopped()=stop()||Thread.currentThread().isInterrupted||!AppPower.enabled(context)||
            catalogueRequest(context,address)!=stamp
        if(stopped()||checkDue(context,address,stamp)>System.currentTimeMillis())return
        val source=SourceIndexDb(context).use{db->db.exactSource(address)}
        if(source==null||ProviderRetirement.isRetired(address)){
            finishCheck(context,address,stamp);return
        }
        if(PendingAdaptation.stopped(source)||!RegistrationMedia.catalogueRecipe(source))return
        if(source.adapter==AdaptiveProviderActions.ADAPTER&&source.historyComplete&&
            requests(context).getLong("adaptation:"+address,-1L)==stamp){
            finishCheck(context,address,stamp);return
        }
        try{
            scanOne(context,source,stop=::stopped,manual=true)
        }catch(cancelled:InterruptedException){
            Thread.currentThread().interrupt();return
        }catch(error:Exception){
            if(stopped())return
            val competing=error is AdaptiveProviderActions.AdaptationBusyException
            if(!competing)SourceIndexDb(context).use{db->
                if(stopped())return
                if(source.adapter==AdaptiveProviderActions.PENDING)
                    db.recordPendingAdaptation(source,error.message?:"Adaptation unavailable; registration retained")
                else db.failure(address,error.message?:"Source-specific check failed",source)
            }
            deferCheck(context,address,stamp,failed=!competing)
            return
        }
        if(stopped())return
        val current=SourceIndexDb(context).use{db->db.exactSource(address)}
        if(current==null||current.historyComplete)finishCheck(context,address,stamp)
        else deferCheck(context,address,stamp,failed=false)
    }

    fun scan(context:Context,area:String?=null,stop:()->Boolean={false}):Boolean {
        if(stop()||!AppPower.enabled(context))return true
        if(!busy.compareAndSet(false,true))return false
        try {
            BackfillPerformance.backgroundWorker()
            if(area==null){
                for((address,stamp) in pendingChecks(context).take(4)){
                    if(stop()||Thread.currentThread().isInterrupted||!AppPower.enabled(context))return true
                    runCatalogueRequest(context,address,stamp,stop)
                }
                if(stop()||Thread.currentThread().isInterrupted||!AppPower.enabled(context))return true
                NameCrawler.due(context,stop)
            }
            val all=SourceIndexDb(context).use{it.sourcesForArea(area).filter{source->
                source.enabled&&source.adapter in catalogAdapters&&RegistrationMedia.catalogueRecipe(source)&&
                    (SiteControls.sync(context,source.url) ||
                        !source.historyComplete&&SiteControls.backfill(context,source.url))
            }}
            // Pending post details and original enqueue retries must keep
            // running even when no listing provider is currently active.
            // Each enabled website is an independent agent with a durable
            // cursor. No first-five/first-twenty provider truncation.
            val tasks=all.map{source->
                BackfillAgents.submit(context,"source:"+source.url){
                    if(!stop() && AppPower.enabled(context))
                        runCatching{scanOne(context,source,stop)}.onFailure{
                            if(!stop())SourceIndexDb(context).use{db->
                                db.failure(source.url,it.message?:"Source unavailable",source)
                            }
                        }
                }
            }
            // Waiting happens on an existing background worker, never UI.
            for(task in tasks){
                if(stop() || !AppPower.enabled(context))break
                try{task.get()}
                catch(interrupted:InterruptedException){Thread.currentThread().interrupt();return true}
                catch(failed:java.util.concurrent.ExecutionException){
                    Log.w("AsterionSourceIndex","Provider task unavailable",failed.cause)
                }
            }
            if(stop()||!AppPower.enabled(context))return true
            // Persist every discovered original, but bound actual Android
            // DownloadManager submissions in one scheduler pass. The remaining
            // originals keep their durable unqueued state for catch-up.
            // Direct originals are now routed by two asynchronous agents PER
            // module. Discovery must not occupy those download lanes.
            // Visit each discovered detail page independently of listing
            // pagination; retries are persisted and bounded to protect the phone.
            for(item in SourceIndexDb(context).use{it.pendingDetails(50,area)}){
                if(stop() || !AppPower.enabled(context))break
                if(area!=null && item.area!=area)continue
                fun authorized()=!stop()&&AppPower.enabled(context)&&
                    (SiteControls.explicitlyEnabled(context,item.source)||SiteControls.backfill(context,item.source))
                if(!authorized())continue
                runCatching{
                    val source=SourceIndexDb(context).use{db->
                        db.exactSource(item.source)
                    }?:error("Original provider is no longer enrolled")
                    require(source.enabled&&source.adapter=="generic"&&source.area==item.area&&
                        SourceIndexParser.sameSite(source.url,item.url)){
                        "Detail is outside its approved source"
                    }
                    val doc=fetchPage(context,source,item.url)
                    if(stop()||!AppPower.enabled(context))return true
                    val checkedAt=System.currentTimeMillis()
                    val files=(SiteBackfillProfiles.galleryOriginals(doc,item,checkedAt)+
                        SourceIndexParser.detailOriginals(doc,item,checkedAt))
                        .distinctBy{it.url}
                    val videoPage=item.area in setOf("VIDEOS","ADULT","HENTAI","CREATORS") &&
                        com.asterion.videoflow.WebDiscovery.isVideoPage(item.url)
                    // Site discovery is not an individual video request.
                    // Keep the genuine page selectable; never create a
                    // generic VideoFlow job (or an unexplained legacy hold).
                    require(files.isNotEmpty()||videoPage){
                        "No accessible original found in this post; provider-specific adapter needed"
                    }
                    SourceIndexDb(context).use{db->
                        db.commitResolvedDetails(item,files,source,files.isEmpty()&&videoPage,::authorized)
                    }
                }.onFailure{failure->
                    if(authorized())SourceIndexDb(context).use{db->
                        db.detailsFailed(item,detailProblem(failure))
                    }
                }
            }
            // Dispatch up to two asynchronous original queues per module,
            // with atomic per-file claims and persisted due-time retries.
            if(stop()||!AppPower.enabled(context))return true
            ModuleOriginalAgents.startAll(context,area)
            // Use the established six-hour source scheduler for followed
            // creator profile and creator-designated hub discovery as well.
            // This is separate from post/media download identities.
            if(area==null && !stop() && AppPower.enabled(context)){
                AsterionSearchHub.refreshPublicDiscovery(context,"ALL",force=false,stop=stop)
                if(!stop())CreatorLinkDiscovery.scan(context,stop)
            }
            return true
        }finally{
            busy.set(false)
            if(!stop()&&AppPower.enabled(context)){
                if(needsCatchup(context))scheduleCatchup(context)
                else nextRetryMs(context)?.let{scheduleCatchup(context,delayMs=it)}
            }
        }
    }
    /** Follow only validated same-site redirects, re-evaluating the cookie vault for
     * each destination instead of forwarding a manually supplied Cookie off-site.
     */
    private fun fetchPage(context:Context,source:IndexedSource,address:String,
                          catalogue:Boolean=false,active:()->Boolean={AppPower.enabled(context)&&!Thread.currentThread().isInterrupted}):Document {
        var browserAttempted=false
        fun renderedCatalog(current:String):Document {
            check(active()){"Source check interrupted"}
            browserAttempted=true
            val exactBooks=source.adapter=="generic"&&source.area in setOf("BOOKS","COMICS")
            val html=BrowserPageFetch.html(context,current,null,null,exactAdaptivePage=catalogue||exactBooks)
            if(GalleryAccessGate.isMaskedForbidden(current,200,html))
                throw com.azrael.galleryflow.HttpStatusException(403,
                    "4KGirl publisher still forbids this browser session")
            val rendered=Jsoup.parse(html,current)
            SourceIndexParser.requireRenderedCatalog(current,source.url,
                source.area,rendered)
            return rendered
        }
        try{
            var current=address
            repeat(4){
                check(active()){"Source check interrupted"}
                require(SourceIndexParser.safe(current) &&
                    SourceIndexParser.sameSite(source.url,current)&&
                    (!catalogue||SourceIndexParser.sameCataloguePage(address,current))){
                    "Source redirected outside its approved provider domain"
                }
                val response=Jsoup.connect(current).timeout(16000)
                    .maxBodySize(3_000_001)
                    .userAgent(HttpClient.USER_AGENT)
                    .header("Accept","text/html,application/xhtml+xml")
                    .followRedirects(false).ignoreHttpErrors(true)
                    .apply{
                        NetworkRoute.javaProxy(context,current)?.let{proxy(it)}
                        val session=if(SiteControls.key(current) in
                            setOf("dsysav.com","4kgirl.com"))
                            SiteSession.cookie(context,current)
                        else SiteSession.cookie(current)
                        session?.let{header("Cookie",it)}
                    }
                    .execute()
                if(response.statusCode() in 300..399){
                    val location=response.header("Location")
                        ?.takeIf{it.isNotBlank()}
                        ?:error("Redirect omitted its destination")
                    require(!catalogue||'#' !in location){"Provider redirected to an unverified catalogue fragment"}
                    val next=AdaptiveProviderUrl.resolve(current,location)
                        ?:error("Invalid provider redirect")
                    require(SourceIndexParser.safe(next) &&
                        SourceIndexParser.sameSite(source.url,next)){
                        "Provider redirected to an untrusted host"
                    }
                    current=next
                }else{
                    require(response.statusCode() in 200..299){
                        "Provider HTTP "+response.statusCode()+
                            "; account or source unavailable"
                    }
                    DiscoveryPageBody.checked(response,DiscoveryPageBody.INDEX)
                    val body=response.body()
                    // 4KGirl currently returns HTTP 200 with a 403 Forbidden
                    // HTML shell. Treating it as a valid listing indexed zero
                    // covers and suppressed the already-authorized WebView
                    // fallback. The source index and Kyora must agree.
                    if(GalleryAccessGate.isMaskedForbidden(
                            current,response.statusCode(),body))
                        throw com.azrael.galleryflow.HttpStatusException(403,
                            "4KGirl returned masked HTTP 403; "+
                            "publisher browser access required")
                    // checked() already buffered and validated this exact
                    // response. Let Jsoup honor the document's charset when
                    // the HTTP header omitted it; never issue a second GET.
                    val doc=response.parse()
                    val fourKGirlEmpty=SiteControls.key(source.url)=="4kgirl.com" &&
                        source.area=="COSPLAY" &&
                        !SiteBackfillProfiles.recognizesGalleryPage(source.url,current) &&
                        SiteBackfillProfiles.entries(
                            doc,source.url,"COSPLAY",System.currentTimeMillis())
                            .isNullOrEmpty()
                    if(fourKGirlEmpty &&
                        (SiteSession.bound(context,current) ||
                            BrowserPageFetch.publicEligible(current))){
                        // A 4KGirl WordPress listing can return HTTP 200
                        // but expose zero gallery cards before JavaScript.
                        // This is the real SourceIndex worker, not only
                        // Kyora's independent cover-preview cache.
                        return renderedCatalog(current)
                    }
                    if(com.asterion.videoflow.WebDiscovery
                            .dsysavCatalogNeedsBrowser(current,doc)){
                        // SourceIndex is the ACTUAL Home/Backfill scanner.
                        // WebDiscovery's equivalent JS-shell fix did not
                        // affect this path, so it still indexed zero.
                        if(!SiteSession.bound(context,current) &&
                            !BrowserPageFetch.publicEligible(current))
                            error("DSYSAV catalog requires normal browser access")
                        return renderedCatalog(current)
                    }
                    return doc
                }
            }
            error("Provider exceeded safe redirect limit")
        }catch(error:Exception){
            // Some sites deliver provider-authorized content only in their
            // browser session. Use the existing safe WebView content parser
            // after the user has actually connected that account.
            if(!active()||browserAttempted || (!SiteSession.bound(context,address) &&
                !BrowserPageFetch.publicEligible(address)))throw error
            return renderedCatalog(address)
        }
    }
    private fun detailProblem(problem:Throwable):String=when{
        problem is com.azrael.galleryflow.HttpStatusException->
            "Provider detail unavailable (HTTP "+problem.code+"). Check access and retry."
        com.asterion.nexus.NexusDownloadRecovery.requirement(problem)?.needsNetwork==true->"Check Android’s connection and the saved site route, then retry."
        problem.message.orEmpty().contains("No accessible original")->"No accessible original. Check provider access or adapter support."
        else->"Could not verify the original post. Check provider access and retry."
    }
    /** A real synchronous single-site scan, owned by a cancellable site job. */
    fun scanSingle(context:Context,address:String,stop:()->Boolean){
        require(!ProviderRetirement.isRetired(address)){"Retired provider"}
        val source=SourceIndexDb(context).use{db->
            db.exactSource(address)
        }?:error("Site is not registered")
        require(source.adapter in catalogAdapters){"This provider uses a native scanner"}
        require(RegistrationMedia.catalogueRecipe(source)){RegistrationMedia.PICTURE_WEBSITE}
        try{
            scanOne(context,source,stop,true)
            // Dedicated gallery providers are only indexed here. All their
            // originals go through exact GalleryFlow requests.
            if (source.adapter != "generic") return
            if(stop())return
            // Follow the source's actual detail links and queue originals,
            // rather than treating a count of HTML pages as a completed backfill.
            val details=SourceIndexDb(context).use{
                it.pendingForSource(address,true,24)
            }
            for(item in details){
                if(stop() || !AppPower.enabled(context))return
                try{
                    val doc=fetchPage(context,source,item.url)
                    val clock=System.currentTimeMillis()
                    val originals=(SiteBackfillProfiles.galleryOriginals(doc,item,clock)+
                        SourceIndexParser.detailOriginals(doc,item,clock))
                        .distinctBy{it.url}
                        .filter{file->
                            SourceIndexParser.selectablePublisherPdf(file)||
                            file.filename!=null&&file.area in setOf("BOOKS","COMICS")||IndexedMediaQuality.isMedia(
                                file.url,file.title,file.preview,file.area) ||
                            (file.kind in setOf("original","epub","archive",
                                "model","video","image","torrent") &&
                                SourceIndexParser.safe(file.url) &&
                                SourceIndexParser.autoOriginal(file))
                        }
                    var acceptedVideoPage=false
                    if(originals.isEmpty() &&
                        item.area in setOf("ADULT","HENTAI","VIDEOS") &&
                        com.asterion.videoflow.VideoSiteProfiles.isVideoPage(item.url)){
                        // Automated catalog discovery must NEVER claim the
                        // user individually selected this original. Preserve
                        // the full-length provenance policy for backfills.
                        // Recognize a real video page without turning
                        // a provider BACKFILL into a bulk-download command.
                        acceptedVideoPage=true
                    }
                    if(stop()||!AppPower.enabled(context))return
                    SourceIndexDb(context).use{db->
                        if(originals.isNotEmpty()||acceptedVideoPage)
                            db.commitResolvedDetails(item,originals,source,acceptedVideoPage){!stop()&&AppPower.enabled(context)}
                        else db.detailsFailed(item,"No accessible original; provider parser or sign-in required")
                    }
                }catch(t:Exception){
                    if(stop()||Thread.currentThread().isInterrupted)return
                    SourceIndexDb(context).use{it.detailsFailed(item,detailProblem(t))}
                }
            }
            // Direct-file originals do not need another detail fetch.
            val pending=SourceIndexDb(context).use{it.pendingForSource(address,false,40)}
                .filter{SourceIndexParser.autoOriginal(it)&&it.kind!="video"}
            fun libraryRequest(item:IndexedItem)=com.asterion.nexus.NexusLibraryOwnership.Request(item.area,item.url,
                runCatching{SourceIndexParser.stagingFilename(item)}.getOrDefault(""),item.title)
            val library=com.asterion.nexus.NexusLibraryOwnership.states(context,pending.map(::libraryRequest))
            for(item in pending){
                if(stop() || !AppPower.enabled(context))return
                val ownership=library[libraryRequest(item)]
                if(ownership in setOf(com.asterion.nexus.NexusLibraryOwnership.State.OWNED,
                        com.asterion.nexus.NexusLibraryOwnership.State.UNKNOWN)){
                    // Ownership or incomplete evidence is not a download
                    // receipt. Reconsider normally as the Library advances.
                    val owned=SourceIndexDb(context).use{it.claimDirect(item)}?:continue
                    try{SourceIndexDb(context).use{it.deferLibraryOwnership(owned,
                        ownership==com.asterion.nexus.NexusLibraryOwnership.State.OWNED)}}
                    finally{SourceIndexDb(context).use{it.releaseDirect(owned)}}
                    continue
                }
                val claim=SourceIndexDb(context).use{it.claimDirect(item)}?:continue
                try{
                    if(stop()||!AppPower.enabled(context))return
                    if(!SourceIndexDb(context).use{it.owns(claim,manual=true)})continue
                    if(submitOriginal(context,item))SourceIndexDb(context).use{it.markQueued(claim)}
                    else SourceIndexDb(context).use{it.defer(claim)}
                }finally{SourceIndexDb(context).use{it.releaseDirect(claim)}}
            }
        }catch(e:Exception){
            if(!stop())SourceIndexDb(context).use{it.failure(address,
                e.message?:"Site check failed",source)}
            throw e
        }
    }
    private data class Listing(val records:List<IndexedItem>,val next:String?,val verifiedJson:Boolean=false,
                               val blocked:Boolean=false,val explicitEnd:Boolean=false)
    private fun listing(context:Context,source:IndexedSource,address:String,active:()->Boolean,history:Boolean):Listing{
        val specialist=VerifiedSiteCatalogApi.supports(source)
        if(specialist&&(address==source.url||VerifiedSiteCatalogApi.isContinuation(source,address))){
            try{
                val result=checkNotNull(VerifiedSiteCatalogApi.fetch(context,source,address.takeUnless{it==source.url}))
                check(active()){"Source check interrupted"}
                if(result.media.isNotEmpty()||result.rawCount>0||result.next!=null||address!=source.url)
                    return Listing(result.media,result.next,true)
            }catch(e:Exception){
                if(!active()||e is InterruptedException||address!=source.url)throw e
                // Only an initial head request may switch to HTML. A saved
                // API page must never silently become page one.
            }
        }
        if(specialist&&address!=source.url&&VerifiedSiteCatalogApi.looksLikeApi(address))
            error("Recorded provider API cursor is no longer supported")
        check(active()){"Source check interrupted"}
        check(address==source.url||AdaptiveProviderEngine.paginationSibling(source.url,address)){
            "Retained history cursor is outside this catalogue"
        }
        var doc=fetchPage(context,source,address,catalogue=true,active=active)
        check(active()){"Source check interrupted"}
        // A JS-only website may reply HTTP 200 with no actual content.
        // Re-read the authorized browser DOM before treating it as empty.
        if((SiteSession.bound(context,address) ||
            BrowserPageFetch.publicEligible(address)) &&
            SourceIndexParser.entries(doc,source.url,source.area,
                System.currentTimeMillis()).isEmpty()){
            val browser=runCatching{BrowserPageFetch.html(context,address,null,null,exactAdaptivePage=true)}
                .getOrNull()
            if(!browser.isNullOrBlank())doc=Jsoup.parse(browser,address)
        }
        check(active()){"Source check interrupted"}
        val landing=doc.location()
        require(SourceIndexParser.sameCataloguePage(address,landing) &&
            SourceIndexParser.sameSite(source.url,landing)){
            "Source redirected outside its approved provider"
        }
        // Only explicit social links in a real creator profile are candidates;
        // never infer same identity from unrelated names or site listing cards.
        if(source.area in setOf("CREATORS","ARTWORK","COSPLAY","ASSETS")){
            val links=CrossPlatformProfileParser.linkedProfiles(doc,source.url)
            if(links.isNotEmpty())CrossPlatformCreatorDb(context).use{
                it.observe(links)
            }
        }
        val stamp=System.currentTimeMillis()
        // Public Kyora covers from known gallery-post URL formats can
        // repair native-index/parser disagreement without pretending the
        // corresponding original has already downloaded.
        val nativeGalleryCards=if(source.area=="COSPLAY")
            KyoraCreatorPreviews.parse(doc.outerHtml(),doc.location())
                .asSequence()
                .filter{SiteBackfillProfiles.recognizesGalleryPage(
                    source.url,it.url) && SourceIndexParser.safe(it.cover)}
                .map{IndexedItem(it.url,it.title,it.cover,source.url,
                    source.area,"cosplay",stamp,false)}
                .toList() else emptyList()
        val records=(SourceIndexParser.entries(doc,source.url,source.area,stamp)+
            SourceIndexParser.authenticVideoPreviews(
                doc,source.url,source.area,stamp)+nativeGalleryCards)
            .distinctBy{it.url+"|"+(it.preview?:"")}
        if(!history)return Listing(records,null)
        val cursor=SourceIndexParser.catalogueContinuation(doc,source.url,address)
        val repeated=cursor.address?.let{next->SourceIndexDb(context).use{it.visitedListing(source.url,next)}}==true
        return Listing(records,if(repeated)null else cursor.address,blocked=cursor.blocked||repeated,
            explicitEnd=cursor.explicitEnd&&!repeated)
    }
    private fun scanOne(context:Context,source:IndexedSource,
                        stop:()->Boolean={false},manual:Boolean=false,previewOnly:Boolean=false){
        if(ProviderRetirement.isRetired(source.url))return
        require(RegistrationMedia.catalogueRecipe(source)){RegistrationMedia.PICTURE_WEBSITE}
        if(!AdultGalleryActions.automaticCatalogAllowed(source.url))
            throw IllegalStateException(AdultGalleryActions.AUTOMATION_RESTRICTED)
        if(source.adapter==AdaptiveProviderActions.PENDING){
            if(PendingAdaptation.stopped(source))return
            if(!stop()&&!Thread.currentThread().isInterrupted&&AppPower.enabled(context))
                AdaptiveProviderActions.resumePending(context,source,stop=stop)
            return
        }
        if(source.adapter==AdaptiveProviderActions.ADAPTER){
            AdaptiveProviderActions.scan(context,source,stop,manual,previewOnly)
            return
        }
        val plan=CatalogPass.plan(manual,previewOnly,SiteControls.sync(context,source.url),
            SiteControls.backfill(context,source.url),source.historyComplete,source.cursor)
        var history=false
        fun active()=!stop()&&!Thread.currentThread().isInterrupted&&AppPower.enabled(context)&&
            (manual||previewOnly||if(history)SiteControls.backfill(context,source.url)
                else SiteControls.sync(context,source.url))
        // Only a positively fetched but unrecognizable generic catalogue
        // triggers structural adaptation. Authentication, connectivity,
        // provider availability, explicit cancellation and native account
        // workflows continue through their existing error paths.
        fun repairEmpty(page:Listing):Boolean{
            if(page.records.isNotEmpty()||page.verifiedJson||previewOnly||source.adapter!="generic"||
                !AdaptiveProviderActions.canRepair(source)||!active())return false
            AdaptiveProviderActions.repairExisting(context,source,checkpoint=::active)
            return true
        }
        fun commit(page:Listing,step:SourceIndexDb.AdaptiveHistoryStep?){
            check(active()){"Source check interrupted"}
            check(page.records.isNotEmpty()||page.verifiedJson){
                "No supported catalogue entries; access or provider parser requires review"
            }
            check(SourceIndexDb(context).use{it.commitListingPage(source,page.records,step,manual||previewOnly,page.blocked,::active)}){
                "Source registration or history cursor changed; reopen the source"
            }
            check(!page.blocked){SourceIndexParser.UNVERIFIED_CONTINUATION}
        }
        // Live head discovery cannot overwrite the historical cursor.
        // Manual history starts at its retained cursor and, once indexed,
        // retries details/transfers without replaying the whole catalogue.
        if(plan.head&&active()){
            val head=listing(context,source,source.url,::active,false)
            if(repairEmpty(head))return
            commit(head,null)
        }
        if(!plan.history)return
        history=true
        var address=source.cursor?:source.url
        val pageBudget=if(manual)8 else 5
        repeat(pageBudget){
            if(!active())return
            check(SourceIndexParser.safe(address)&&SourceIndexParser.sameSite(source.url,address)){
                "Retained history cursor is outside the registered provider"
            }
            val page=listing(context,source,address,::active,true)
            if(repairEmpty(page))return
            commit(page,SourceIndexDb.AdaptiveHistoryStep(source.historyEpoch,address,page.next,
                explicitEnd=page.explicitEnd,verifiedJson=page.verifiedJson))
            address=page.next?:return
        }
    }
    /** Discover and index all sources, but never enqueue unrequested
     * books, comics, games or media from an auto-seeded provider.
     */
    internal fun originalRequested(context:Context,item:IndexedItem):Boolean =
        item.area!="COSPLAY" && item.publisherBook==null &&
        DownloadConsentPolicy.automaticAllowed(item.area,
            SiteControls.explicitlyEnabled(context,item.source)) &&
        SourceIndexParser.autoOriginal(item)

    /** Registering a site is not permission to download its catalogue.
     * Only explicitly enabled sources and independently named direct file
     * originals can be considered for the owner's existing release series.
     * The agent must establish matching prior Library ownership separately. */
    internal fun continuationCandidate(context:Context,item:IndexedItem):Boolean=
        item.area in setOf("BOOKS","COMICS","GAMES","ASSETS","STUDIO","MMD","LIVE2D","ANIMATION","MODS","VOICE","VIDEOS")&&
            item.publisherBook==null&&SiteControls.explicitlyEnabled(context,item.source)&&
            SourceIndexParser.autoOriginal(item)&&TeraBoxRemoteOriginals.verifiedPublicFileLink(item.url)

    /** A tap on a registered opaque publisher control is the same
     * dispatch as a manual backfill, not a series or a fresh web lookup. */
    internal fun submitPublisherBook(context:Context,item:IndexedItem):Boolean{
        val offer=checkNotNull(item.publisherBook)
        val changed="Publisher selection changed. Refresh the catalogue and choose the file again."
        check(!item.queued&&offer.name==SourceIndexParser.publisherBookName(item)&&
            !ProviderRetirement.isRetired(item.source)&&!ProviderRetirement.isRetired(item.url)){changed}
        val power=com.asterion.nexus.NexusDownloadRecovery.power(context)
        return SourceIndexDb(context).use{db->
            val claim=db.claimDirect(item)?:error("This edition changed or is already being submitted. Check Downloads.")
            try{
                check(db.owns(claim,manual=true)){changed}
                check(AppPower.current(context,power)&&!Thread.currentThread().isInterrupted){"Resume downloads first"}
                // Propagate the real account, folder or Android route
                // requirement to NexusOriginalAdmission, not a generic failure.
                val id=stageOriginal(context,item)
                check(id!=null||CrossSourceDedup(context).use{it.alreadyHandled(item.url)}){
                    "This edition changed or is already being submitted. Check Downloads."
                }
                db.markQueued(claim)
                id!=null
            }finally{db.releaseDirect(claim)}
        }
    }

    internal fun submitOriginal(context:Context,item:IndexedItem,continuation:Boolean=false,
                                 onDirectEnqueued:(Long)->Unit={}):Boolean=runCatching{
        if(!SourceIndexParser.safe(item.url)||RegistrationMedia.removedGallerySource(item.source,item.url,item.referer))return false
        if(item.area=="COSPLAY"){
            // SourceIndex owns only gallery *discovery*. Previously it sent
            // individual publisher .jpg links to Android DownloadManager,
            // yielding HTTP 403 for entire Kyora publishers. The native
            // GalleryFlow scanner owns album originals and media receipts.
            val parent=when {
                SiteBackfillProfiles.recognizesGalleryPage(
                    item.source,item.url)->item.url
                SiteBackfillProfiles.recognizesGalleryPage(
                    item.source,item.source)->item.source
                else->null
            }?:return false // No verifiable album: never fake a file transfer.
            return ApprovedCosplayActions.enqueueExactOriginal(
                context,item.source,parent,item.title)
        }
        if(item.kind=="video"&&!(continuation&&continuationCandidate(context,item))){
            // An unselected video page is never a direct original. Only
            // an explicitly enabled, exact direct continuation can dispatch.
            return false
        }
        if(!SourceIndexParser.autoOriginal(item))return false
        if(item.publisherBook==null&&item.area=="COMICS" && (NhentaiChapters.isGallery(item.url) ||
            MangaDexChapters.isSeries(item.url))){
            ChapterQueue(context).use{it.enqueue(item.url,item.title)}
            ChapterArchives.start(context)
            return true
        }
        if(item.area=="BOOKS" && item.kind=="books"){
            NovelEpubService.enqueue(context,item.url,item.title)
            return true
        }
        val id=stageOriginal(context,item)
        if(id!=null)runCatching{onDirectEnqueued(id)}
        id!=null||CrossSourceDedup(context).use{it.alreadyHandled(item.url)}
    }.getOrDefault(false)
    private fun stageOriginal(context:Context,item:IndexedItem):Long?{
        check(SourceIndexParser.autoOriginal(item))
        val filename=SourceIndexParser.stagingFilename(item)
        return NexusDownloadStaging.enqueue(context,item.url,ModuleOriginalAgents.folder(item.area),
            filename,item.publisherBook?.post?:item.source)
    }
    fun status(context:Context,area:String):List<IndexedSource> =
        SourceIndexDb(context).use{db->
            db.sources().filter{!ProviderRetirement.isRetired(it.url)&&!RegistrationMedia.removedGallerySource(it.url)&&
                (area=="ALL"||it.moduleArea==area)}
        }
    /** Legacy callers must not silently move every other path on the host. */
    fun assignWebsiteModule(context:Context,address:String,module:String):Int =
        moveRegisteredWebsite(context,address,module)
    fun moveRegisteredWebsite(context:Context,address:String,module:String):Int =
        SourceIndexDb(context).use{db->db.moveRegisteredWebsite(address,module)}

    internal fun websiteModuleAreas(context:Context):Set<String> = status(context,"ALL").asSequence()
        .filter{AdaptiveProviderActions.isRegistration(it.adapter)||RegistrationMedia.nativeArtworkWebsite(it)}
        .map{it.moduleArea}.toSet()
    data class NexusCatalogueCursor(val discoveredAt:Long,val url:String)
    data class NexusCatalogueSlice(val entries:List<IndexedItem>,val next:NexusCatalogueCursor?,val scanned:Int)
    fun nexusCatalogueSlice(context:Context,term:String,area:String,source:String?,
                            after:NexusCatalogueCursor?,limit:Int=100,
                            signal:android.os.CancellationSignal?=null):NexusCatalogueSlice =
        SourceIndexDb(context).use{db->
            val modules=area.takeUnless{it=="ALL"}?.let{setOf(it)}
            db.nexusCatalogueSlice(term.trim().take(180),modules,source,after,limit,signal=signal)
        }
    /** Bound every search and catalogue page to the same live registered
     * placement. Video-only search and the scoped video shelves reject
     * picture rows without throwing away the mixed All content view. */
    internal fun retainedWebsiteSlice(context:Context,term:String,modules:Set<String>?,
            after:NexusCatalogueCursor?,limit:Int,videoOnly:Boolean=false,
            signal:android.os.CancellationSignal?=null):NexusCatalogueSlice =
        SourceIndexDb(context).use{db->
            db.nexusCatalogueSlice(term.trim().take(180),modules,null,after,limit,videoOnly=videoOnly,signal=signal)
        }
    fun nexusPage(context:Context,term:String,area:String?=null,source:String?=null,offset:Int=0,
                  limit:Int=100,unqueuedOnly:Boolean=false):List<IndexedItem> =
        SourceIndexDb(context).use{db->
            db.nexusPage(term.trim().take(180),area,source,offset,limit,unqueuedOnly).filter{entry->
                !ProviderRetirement.isRetired(entry.url)&&!ProviderRetirement.isRetired(entry.source)&&
                    !RegistrationMedia.removedGallerySource(entry.url,entry.source,entry.referer)
            }
        }
    fun items(context:Context,area:String?=null,limit:Int=40):List<IndexedItem> =
        SourceIndexDb(context).use{db->
            db.items(area,limit).filter{entry->
                !ProviderRetirement.isRetired(entry.url)&&!ProviderRetirement.isRetired(entry.source)&&
                    !RegistrationMedia.removedGallerySource(entry.url,entry.source,entry.referer)
            }
        }
}

class SourceIndexJob:JobService() {
    private class Run(val lease:SavingWakeOrder.Lease) {
        var worker:Thread?=null
        fun stop(){SourceIndex.stopWake(lease);worker?.interrupt()}
    }
    private var active:Run?=null
    private val main=Handler(Looper.getMainLooper())
    override fun onStartJob(params:JobParameters):Boolean {
        // The new engine owns this provider's recurring work.
        if(com.asterion.nexus.NexusDownloadV11Migration.retiredJob(javaClass.name))return false

        val lease=SourceIndex.beginWake(applicationContext,params.jobId)?:return false
        val run=Run(lease)
        active=run
        run.worker=thread(name="asterion-source-index-job"){
            var retry=true
            try{
                // scan's existing finally block computes the next eligible
                // operation; requests arriving in flight join that same wake.
                retry=!SourceIndex.scan(applicationContext){lease.stopped.get()}
            }catch(failure:Exception){
                retry=true
                if(!lease.stopped.get())Log.w("AsterionSourceIndex","Background discovery run unavailable")
            }finally{
                main.post{
                    if(active!==run||lease.stopped.get())return@post
                    active=null
                    val retained=runCatching{SourceIndex.endWake(applicationContext,lease,retry)}.getOrDefault(false)
                    jobFinished(params,!retained&&AppPower.enabled(applicationContext))
                }
            }
        }
        return true
    }
    override fun onStopJob(params:JobParameters):Boolean{
        val run=active?.takeIf{it.lease.id==params.jobId}?:return false
        active=null
        run.stop()
        return AppPower.enabled(applicationContext)
    }
    override fun onDestroy(){
        active?.stop()
        active=null
        super.onDestroy()
    }
}
