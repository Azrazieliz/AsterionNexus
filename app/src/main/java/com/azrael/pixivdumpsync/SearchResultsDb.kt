package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.Locale

data class SavedSearchHit(val query:String,val title:String,val url:String,
    val source:String,val score:Int,val queued:Boolean,val checkedAt:Long,val thumbnail:String?=null)

/** A query spelling is not an identity claim. Keep the original label, but
 * use a locale-independent key for case variants of the same search. */
internal fun searchQueryKey(query:String):String=query.trim().lowercase(Locale.ROOT)

/** Persistent search evidence. Legacy rows remain intact. Profile-attributed
 * evidence has its own exact source key so a name match cannot overwrite it. */
class SearchResultsDb(context:Context):
    SQLiteOpenHelper(context,"asterion_search_results.sqlite",null,3) {
    override fun onCreate(db:SQLiteDatabase) {
        db.execSQL("""CREATE TABLE results(
            query TEXT NOT NULL, url_key TEXT NOT NULL,
            url TEXT NOT NULL, title TEXT NOT NULL,
            source TEXT NOT NULL, score INTEGER NOT NULL DEFAULT 0,
            queued INTEGER NOT NULL DEFAULT 0, checked_at INTEGER NOT NULL,
            thumbnail TEXT, query_key TEXT NOT NULL DEFAULT '',
            PRIMARY KEY(query,url_key))""")
        db.execSQL("CREATE INDEX search_recent ON results(checked_at DESC)")
        createEvidenceSchema(db)
    }

    private fun createEvidenceSchema(db:SQLiteDatabase){
        db.execSQL("CREATE INDEX IF NOT EXISTS search_query_url ON results(query_key,url_key)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS profile_evidence(
            query_key TEXT NOT NULL, source TEXT NOT NULL, url_key TEXT NOT NULL,
            query TEXT NOT NULL, title TEXT NOT NULL, url TEXT NOT NULL,
            score INTEGER NOT NULL, checked_at INTEGER NOT NULL, thumbnail TEXT,
            PRIMARY KEY(query_key,source,url_key))""")
    }

    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        if(oldVersion<2)db.execSQL("ALTER TABLE results ADD COLUMN thumbnail TEXT")
        if(oldVersion<3){
            db.execSQL("ALTER TABLE results ADD COLUMN query_key TEXT NOT NULL DEFAULT ''")
            // Additive migration: preserve every old result and queue bit.
            val spellings=ArrayList<String>()
            db.rawQuery("SELECT DISTINCT query FROM results",null).use{c->
                while(c.moveToNext())spellings.add(c.getString(0))
            }
            db.compileStatement("UPDATE results SET query_key=? WHERE query=?").use{statement->
                for(spelling in spellings){
                    statement.clearBindings()
                    statement.bindString(1,searchQueryKey(spelling))
                    statement.bindString(2,spelling)
                    statement.executeUpdateDelete()
                }
            }
            createEvidenceSchema(db)
            db.execSQL("""INSERT OR IGNORE INTO profile_evidence
                (query_key,source,url_key,query,title,url,score,checked_at,thumbnail)
                SELECT query_key,source,url_key,query,title,url,score,checked_at,thumbnail
                FROM results WHERE source GLOB 'Verified profile: ?*'
                ORDER BY checked_at DESC,score DESC,query""")
        }
    }

    private fun isProfile(source:String)=source.startsWith("Verified profile: ")&&
        source.removePrefix("Verified profile: ").isNotBlank()

    fun save(query:String,hits:List<RankedHit>):Int {
        val db=writableDatabase
        val spelling=query.trim()
        val normalized=searchQueryKey(spelling)
        var stored=0
        db.beginTransaction()
        try {
            for(item in hits){
                val key=SearchRanking.canonicalKey(item.url)
                val checked=System.currentTimeMillis()
                val row=ContentValues().apply {
                    put("query",spelling);put("query_key",normalized);put("url_key",key)
                    put("url",item.url);put("title",item.title);put("source",item.source)
                    put("score",item.score);put("checked_at",checked)
                    if(item.thumbnail!=null)put("thumbnail",item.thumbnail)
                }
                // The caller supplies existing publisher evidence. This store
                // never infers verification from a spelling or a title match.
                if(isProfile(item.source)){
                    val args=arrayOf(normalized,item.source,key)
                    if(db.insertWithOnConflict("profile_evidence",null,row,SQLiteDatabase.CONFLICT_IGNORE)==-1L)
                        db.update("profile_evidence",row,"query_key=? AND source=? AND url_key=?",args)
                }
                val existing=db.rawQuery("""SELECT query,source FROM results
                    WHERE query_key=? AND url_key=?
                    ORDER BY CASE WHEN source GLOB 'Verified profile: ?*' THEN 0 ELSE 1 END,
                    score DESC,checked_at DESC,query LIMIT 1""",arrayOf(normalized,key)).use{c->
                    if(c.moveToFirst())c.getString(0) to c.getString(1) else null
                }
                if(existing==null){
                    db.insertOrThrow("results",null,row)
                    stored++
                }else if(!isProfile(existing.second)||existing.second==item.source){
                    // Preserve old spelling and queue state. Distinct exact
                    // publisher profiles are retained in the evidence table.
                    row.put("query",existing.first)
                    db.update("results",row,"query=? AND url_key=?",arrayOf(existing.first,key))
                }
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return stored
    }

    fun wasQueued(query:String,url:String):Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM results WHERE query_key=? AND url_key=? AND queued=1 LIMIT 1",
            arrayOf(searchQueryKey(query),SearchRanking.canonicalKey(url))).use{it.moveToFirst()}

    /** A URL submitted under a different search query is still a tracked candidate. */
    fun hasQueuedUrl(url:String):Boolean=readableDatabase.rawQuery(
        "SELECT 1 FROM results WHERE url_key=? AND queued=1 LIMIT 1",
        arrayOf(SearchRanking.canonicalKey(url))).use{it.moveToFirst()}

    /** Search receipts are indexed by (query, url), not URL alone. A results
     * panel previously scanned the entire cross-query ledger once per card.
     * Keep the same canonical equality in one cancellable pass per slice. */
    internal fun queuedKeys(urls:List<String>,signal:android.os.CancellationSignal?):Set<String>{
        val keys=urls.map{SearchRanking.canonicalKey(it)}.distinct()
        if(keys.isEmpty())return emptySet()
        require(keys.size<=250)
        val slots=keys.joinToString(","){"?"}
        return readableDatabase.rawQuery("SELECT DISTINCT url_key FROM results "+
            "WHERE queued=1 AND url_key IN ($slots)",keys.toTypedArray(),signal).use{rows->
            buildSet<String>{while(rows.moveToNext()){
                signal?.throwIfCanceled()
                add(rows.getString(0))
            }}
        }
    }

    fun markQueued(query:String,url:String) {
        writableDatabase.update("results",ContentValues().apply{put("queued",1)},
            "query_key=? AND url_key=?",arrayOf(searchQueryKey(query),SearchRanking.canonicalKey(url)))
    }

    fun countForQuery(query:String):Int = readableDatabase.rawQuery(
        "SELECT COUNT(DISTINCT url_key) FROM results WHERE query_key=?",
        arrayOf(searchQueryKey(query))).use{c->if(c.moveToFirst())c.getInt(0) else 0}

    private fun Cursor.evidenceRow()=SavedSearchHit(
        getString(0),getString(1),getString(2),getString(3),
        getInt(4),getInt(5)==1,getLong(6),getString(7))

    private fun readRows(c:Cursor):List<SavedSearchHit>{
        val records=ArrayList<SavedSearchHit>()
        while(c.moveToNext())records.add(c.evidenceRow())
        return records
    }

    /** Fold legacy case variants at read time, without deleting their history.
     * Queue state is true if ANY case variant was actually submitted. */
    private fun representatives(query:String?,limit:Int,offset:Int,recent:Boolean):List<SavedSearchHit>{
        val where=if(query==null)"" else "WHERE query_key=?"
        val order=if(recent)"checked_at DESC,score DESC" else "score DESC,checked_at DESC"
        val args=(listOfNotNull(query?.let(::searchQueryKey))+
            listOf(limit.coerceIn(1,5000).toString(),offset.coerceAtLeast(0).toString())).toTypedArray()
        return readableDatabase.rawQuery("""WITH ranked AS (
            SELECT query,title,url,source,score,checked_at,thumbnail,query_key,url_key,
            MAX(queued) OVER(PARTITION BY query_key,url_key) AS any_queued,
            ROW_NUMBER() OVER(PARTITION BY query_key,url_key ORDER BY
                CASE WHEN source GLOB 'Verified profile: ?*' THEN 0 ELSE 1 END,
                score DESC,checked_at DESC,query) AS position
            FROM results $where)
            SELECT query,title,url,source,score,any_queued,checked_at,thumbnail
            FROM ranked WHERE position=1 ORDER BY $order,query_key,url_key LIMIT ? OFFSET ?""",args).use(::readRows)
    }

    fun listForQuery(query:String,limit:Int=100,offset:Int=0):List<SavedSearchHit> =
        representatives(query,limit,offset,false)

    /** Only the exact publisher evidence key is accepted. A similarly named
     * account or generic search result is not proof of profile ownership. */
    fun countVerifiedProfile(query:String,profile:String):Int = readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM profile_evidence WHERE query_key=? AND source=?",
        arrayOf(searchQueryKey(query),"Verified profile: "+profile)
    ).use{c->if(c.moveToFirst())c.getInt(0) else 0}

    fun listVerifiedProfile(query:String,profile:String,limit:Int=100,offset:Int=0):List<SavedSearchHit> =
        readableDatabase.rawQuery("""SELECT e.query,e.title,e.url,e.source,e.score,
            EXISTS(SELECT 1 FROM results r WHERE r.query_key=e.query_key AND r.url_key=e.url_key AND r.queued=1),
            e.checked_at,e.thumbnail FROM profile_evidence e WHERE e.query_key=? AND e.source=?
            ORDER BY e.score DESC,e.checked_at DESC,e.url_key LIMIT ? OFFSET ?""",
            arrayOf(searchQueryKey(query),"Verified profile: "+profile,
                limit.coerceIn(1,1000).toString(),offset.coerceAtLeast(0).toString())).use(::readRows)

    internal data class CreatorPage(val hits:List<SavedSearchHit>,val more:Boolean)

    /** Filter before counting the visible offset. Never render an empty
     * intermediate page because navigation/foreign records ranked first.
     * Keep at most one window plus lookahead; no corpus-sized list. */
    internal fun creatorPage(watch:NameWatch,attributed:Boolean,page:Int,size:Int=12):CreatorPage {
        val key=searchQueryKey(watch.name)
        val limit=size.coerceIn(1,24)
        val skip=page.coerceAtLeast(0).toLong()*limit
        val cursor=if(attributed)readableDatabase.rawQuery("""
            SELECT e.query,e.title,e.url,e.source,e.score,
                EXISTS(SELECT 1 FROM results r WHERE r.query_key=e.query_key AND r.url_key=e.url_key AND r.queued=1),
                e.checked_at,e.thumbnail FROM profile_evidence e WHERE e.query_key=? AND e.source=?
                ORDER BY e.score DESC,e.checked_at DESC,e.url_key""",
            arrayOf(key,"Verified profile: "+watch.source))
        else readableDatabase.rawQuery("""WITH ranked AS (
            SELECT query,title,url,source,score,checked_at,thumbnail,url_key,
                MAX(queued) OVER(PARTITION BY url_key) AS any_queued,
                ROW_NUMBER() OVER(PARTITION BY url_key ORDER BY score DESC,checked_at DESC,query) AS position
            FROM results r WHERE query_key=? AND source NOT GLOB 'Verified profile: *'
              AND NOT EXISTS(SELECT 1 FROM profile_evidence e WHERE e.query_key=r.query_key AND e.url_key=r.url_key))
            SELECT query,title,url,source,score,any_queued,checked_at,thumbnail
            FROM ranked WHERE position=1 ORDER BY score DESC,checked_at DESC,url_key""",arrayOf(key))
        return cursor.use{c->
            val hits=ArrayList<SavedSearchHit>(limit)
            var eligible=0L
            while(c.moveToNext()){
                if(Thread.currentThread().isInterrupted)throw InterruptedException()
                val hit=c.evidenceRow()
                if(!PerformerFollowPolicy.visibleEvidence(watch,hit,attributed))continue
                if(eligible++<skip)continue
                if(hits.size==limit)return@use CreatorPage(hits,true)
                hits.add(hit)
            }
            CreatorPage(hits,false)
        }
    }

    fun list(limit:Int=100):List<SavedSearchHit> = representatives(null,limit,0,true)
}
