package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import org.json.JSONArray

/** Reopenable source metadata (not a downloader or independent queue).
 * Complete roster snapshots are immutable while the common engine has a
 * pagination cursor. An incomplete external enumeration never unfollows. */
internal class NexusDownloadV11ArtCatalogue(context:Context):SQLiteOpenHelper(context.applicationContext,"nexus-art-source-v11.db",null,5) {
    private val app=context.applicationContext
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE roster(source TEXT NOT NULL,account TEXT NOT NULL,revision TEXT NOT NULL,artist TEXT NOT NULL,handle TEXT NOT NULL,metadata TEXT NOT NULL, PRIMARY KEY(source,account,revision,artist))")
        db.execSQL("CREATE TABLE roster_head(source TEXT NOT NULL,account TEXT NOT NULL,revision TEXT NOT NULL,observed INTEGER NOT NULL, PRIMARY KEY(source,account))")
        db.execSQL("CREATE TABLE artwork_snapshot(source TEXT NOT NULL,account TEXT NOT NULL,run TEXT NOT NULL,artist TEXT NOT NULL,position INTEGER NOT NULL,post TEXT NOT NULL, PRIMARY KEY(source,account,run,artist,position))")
        db.execSQL("CREATE TABLE artwork_snapshot_head(source TEXT NOT NULL,account TEXT NOT NULL,run TEXT NOT NULL,artist TEXT NOT NULL,count INTEGER NOT NULL, PRIMARY KEY(source,account,run,artist))")
        coverageTables(db)
    }
    private fun coverageTables(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS observed_post(source TEXT NOT NULL,account TEXT NOT NULL,artist TEXT NOT NULL,post TEXT NOT NULL, PRIMARY KEY(source,account,artist,post))")
        db.execSQL("CREATE TABLE IF NOT EXISTS x_coverage(source TEXT NOT NULL,account TEXT NOT NULL,artist TEXT NOT NULL,head INTEGER NOT NULL, PRIMARY KEY(source,account,artist))")
        db.execSQL("CREATE TABLE IF NOT EXISTS x_pending(source TEXT NOT NULL,account TEXT NOT NULL,artist TEXT NOT NULL,post TEXT NOT NULL, PRIMARY KEY(source,account,artist,post))")
        db.execSQL("CREATE TABLE IF NOT EXISTS profile_relation(pixiv_id TEXT NOT NULL,x_id TEXT NOT NULL,x_handle TEXT NOT NULL,pixiv_url TEXT NOT NULL,x_url TEXT NOT NULL,observed INTEGER NOT NULL, PRIMARY KEY(pixiv_id,x_id))")
        db.execSQL("CREATE TABLE IF NOT EXISTS roster_candidate_page(source TEXT NOT NULL,account TEXT NOT NULL,run TEXT NOT NULL,page_key TEXT NOT NULL,digest TEXT NOT NULL, PRIMARY KEY(source,account,run,page_key))")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){if(oldVersion<5)coverageTables(db)}
    fun latestAccount(source:String):String?=readableDatabase.rawQuery("SELECT account FROM roster_head WHERE source=? ORDER BY observed DESC LIMIT 1",arrayOf(source)).use{r->if(r.moveToFirst())r.getString(0)else null}
    fun seen(source:String,account:String,artist:String):Set<String> =readableDatabase.rawQuery("SELECT post FROM observed_post WHERE source=? AND account=? AND artist=?",
        arrayOf(source,account,artist)).use{r->buildSet{while(r.moveToNext())add(r.getString(0))}}
    /** The engine's returned continuation is the acknowledgement that its
     * prior page was durably recorded. No adapter advances work completion. */
    fun acknowledge(source:String,account:String,artist:String,ids:List<String>){
        val db=writableDatabase;db.beginTransaction()
        try{
            ids.forEach{id->db.execSQL("INSERT OR IGNORE INTO observed_post VALUES(?,?,?,?)",arrayOf(source,account,artist,id))}
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun xCoverage(source:String,account:String,artist:String):Long?=readableDatabase.rawQuery("SELECT head FROM x_coverage WHERE source=? AND account=? AND artist=?",arrayOf(source,account,artist)).use{r->if(r.moveToFirst())r.getLong(0)else null}
    fun acknowledgeXCoverage(source:String,account:String,artist:String,head:Long){
        val db=writableDatabase
        db.execSQL("INSERT OR IGNORE INTO x_coverage VALUES(?,?,?,?)",arrayOf(source,account,artist,head))
        db.execSQL("UPDATE x_coverage SET head=MAX(head,?) WHERE source=? AND account=? AND artist=?",arrayOf(head,source,account,artist))
    }
    fun xPending(source:String,account:String,artist:String):List<String> =readableDatabase.rawQuery("SELECT post FROM x_pending WHERE source=? AND account=? AND artist=? ORDER BY length(post),post",
        arrayOf(source,account,artist)).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
    fun acknowledgeXPending(source:String,account:String,artist:String,observed:JSONArray){
        val db=writableDatabase;db.beginTransaction()
        try{
            for(i in 0 until observed.length()){
                val row=observed.getJSONObject(i);val id=row.getString("id")
                if(row.getBoolean("complete"))db.delete("x_pending","source=? AND account=? AND artist=? AND post=?",arrayOf(source,account,artist,id))
                else db.execSQL("INSERT OR IGNORE INTO x_pending VALUES(?,?,?,?)",arrayOf(source,account,artist,id))
            };db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun artistPreviews(source:String,account:String,revision:String,artist:String,observed:JSONArray){
        val db=writableDatabase
        val current=db.rawQuery("SELECT metadata FROM roster WHERE source=? AND account=? AND revision=? AND artist=?",
            arrayOf(source,account,revision,artist)).use{r->if(r.moveToFirst())JSONObject(r.getString(0))else null}?:return
        val prior=current.optJSONArray("previews")?:JSONArray()
        val byId=linkedMapOf<String,JSONObject>()
        for(rows in listOf(observed,prior))for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i);if(row.optString("url").isNotBlank())byId.putIfAbsent(row.getString("id"),row)
        }
        // Representative display thumbnails only. Every post remains in
        // the general source catalogue, independently of this small shelf.
        current.put("previews",JSONArray(byId.values.take(6)))
        db.execSQL("UPDATE roster SET metadata=? WHERE source=? AND account=? AND revision=? AND artist=?",
            arrayOf(current.toString(),source,account,revision,artist))
    }
    fun reciprocal(pixivId:String,xId:String,handle:String,pixivUrl:String,xUrl:String){
        require(pixivId.matches(Regex("[1-9][0-9]*"))&&xId.matches(Regex("[1-9][0-9]*")))
        val db=writableDatabase
        val newlyRelated=!db.rawQuery("SELECT 1 FROM profile_relation WHERE pixiv_id=? AND x_id=?",arrayOf(pixivId,xId)).use{it.moveToFirst()}
        db.execSQL("INSERT OR REPLACE INTO profile_relation VALUES(?,?,?,?,?,?)",
            arrayOf(pixivId,xId,handle,pixivUrl,xUrl,System.currentTimeMillis()))
        // Existing verified identity evidence may now consolidate two
        // presentation aliases; it never creates an owner judgment.
        if(newlyRelated)runCatching{NexusPreferenceTiers.artistRelationChanged(app,pixivId,xId)}
            .onFailure{android.util.Log.w("NexusArtCatalogue","Tier alias refresh deferred",it)}
    }
    fun reciprocalLinks(pixiv:Boolean,id:String):List<JSONObject>{
        val column=if(pixiv)"pixiv_id" else "x_id"
        return readableDatabase.rawQuery("SELECT pixiv_id,x_id,pixiv_url,x_url,observed FROM profile_relation WHERE $column=?",arrayOf(id)).use{r->buildList{
            while(r.moveToNext())add(JSONObject().put("url",r.getString(if(pixiv)3 else 2))
                .put("artistId",r.getString(if(pixiv)1 else 0)).put("observedAt",r.getLong(4)).put("evidence","Reciprocal explicit creator profile links"))
        }}
    }
    fun markIdentityChecked(source:String,account:String,revision:String,artist:String,actual:JSONObject){
        val db=writableDatabase
        val current=db.rawQuery("SELECT metadata FROM roster WHERE source=? AND account=? AND revision=? AND artist=?",
            arrayOf(source,account,revision,artist)).use{r->if(r.moveToFirst())JSONObject(r.getString(0))else null}?:return
        actual.keys().forEach{key->current.put(key,actual.get(key))}
        current.put("identityChecked",System.currentTimeMillis())
        db.execSQL("UPDATE roster SET metadata=? WHERE source=? AND account=? AND revision=? AND artist=?",
            arrayOf(current.toString(),source,account,revision,artist))
    }
    /** Unpublished candidate pages are not the current Following roster.
     * The common engine persists the actual continuation, so a restart
     * resumes the exact incomplete authenticated enumeration. */
    fun stageRoster(source:String,account:String,run:String,key:String,artists:List<Artist>){
        val db=writableDatabase
        val digest=NexusCorpusProtocol.digest(JSONArray(artists.map{JSONObject().put("id",it.id).put("handle",it.handle)}).toString())
        db.beginTransaction()
        try{
            val prior=db.rawQuery("SELECT digest FROM roster_candidate_page WHERE source=? AND account=? AND run=? AND page_key=?",
                arrayOf(source,account,run,key)).use{r->if(r.moveToFirst())r.getString(0)else null}
            if(prior!=null){require(prior==digest){"Following page changed before durable cursor acknowledgement"};db.setTransactionSuccessful();return}
            require(artists.map{it.id}.distinct().size==artists.size)
            artists.forEach{artist->
                // Any unexplained overlap across complete provider pages
                // invalidates this candidate, never the existing roster.
                require(!db.rawQuery("SELECT 1 FROM roster WHERE source=? AND account=? AND revision=? AND artist=?",
                    arrayOf(source,account,run,artist.id)).use{it.moveToFirst()}){"Following page repeated an artist"}
                db.execSQL("INSERT INTO roster VALUES(?,?,?,?,?,?)",arrayOf(source,account,run,artist.id,artist.handle,artist.metadata.toString()))
            }
            db.execSQL("INSERT INTO roster_candidate_page VALUES(?,?,?,?,?)",arrayOf(source,account,run,key,digest))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun completeRoster(source:String,account:String,run:String,expected:Int):String{
        val rows=readableDatabase.rawQuery("SELECT artist,handle,metadata FROM roster WHERE source=? AND account=? AND revision=? ORDER BY length(artist),artist",
            arrayOf(source,account,run)).use{r->buildList{while(r.moveToNext())add(Artist(r.getString(0),r.getString(1),JSONObject(r.getString(2))))}}
        require(expected>=0&&rows.size==expected){"Following terminal count did not reconcile; previous roster unchanged"}
        val revision=NexusCorpusProtocol.digest(rows.joinToString("\n"){it.id+":"+it.handle})
        saveRoster(source,account,revision,rows)
        return revision
    }
    fun releaseCandidate(source:String,account:String,run:String){
        val db=writableDatabase;db.beginTransaction()
        try{
            db.execSQL("DELETE FROM roster WHERE source=? AND account=? AND revision=?",arrayOf(source,account,run))
            db.execSQL("DELETE FROM roster_candidate_page WHERE source=? AND account=? AND run=?",arrayOf(source,account,run))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    data class Artist(val id:String,val handle:String,val metadata:JSONObject)
    fun head(source:String,account:String):String?=readableDatabase.rawQuery("SELECT revision FROM roster_head WHERE source=? AND account=?",arrayOf(source,account)).use{r->if(r.moveToFirst())r.getString(0)else null}
    fun saveRoster(source:String,account:String,revision:String,artists:List<Artist>){
        val db=writableDatabase
        db.beginTransaction()
        try{
            require(artists.map{it.id}.distinct().size==artists.size)
            artists.forEach{artist->
                val previous=db.rawQuery("SELECT metadata FROM roster WHERE source=? AND account=? AND artist=? AND revision IN (?,COALESCE((SELECT revision FROM roster_head WHERE source=? AND account=?),?)) ORDER BY CASE WHEN revision=? THEN 0 ELSE 1 END LIMIT 1",
                    arrayOf(source,account,artist.id,revision,source,account,revision,revision)).use{r->if(r.moveToFirst())JSONObject(r.getString(0))else null}
                val metadata=previous?:JSONObject()
                artist.metadata.keys().forEach{key->metadata.put(key,artist.metadata.get(key))}
                db.execSQL("INSERT OR REPLACE INTO roster VALUES(?,?,?,?,?,?)",
                    arrayOf(source,account,revision,artist.id,artist.handle,metadata.toString()))
            }
            db.execSQL("INSERT OR REPLACE INTO roster_head VALUES(?,?,?,?)",arrayOf(source,account,revision,System.currentTimeMillis()))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun artist(source:String,account:String,revision:String,position:Int):Artist?{
        require(position>=0)
        return readableDatabase.rawQuery("SELECT artist,handle,metadata FROM roster WHERE source=? AND account=? AND revision=? ORDER BY length(artist),artist LIMIT 1 OFFSET ?",
            arrayOf(source,account,revision,position.toString())).use{r->if(r.moveToFirst())Artist(r.getString(0),r.getString(1),JSONObject(r.getString(2)))else null}
    }
    fun rosterPage(source:String,account:String,offset:Int,count:Int,query:String?=null,
                   snapshotRevision:String?=null):List<Artist>{
        val revision=snapshotRevision?:head(source,account)?:return emptyList()
        val needle=query?.trim()?.takeIf{it.isNotEmpty()}
        val filter=if(needle==null)"" else " AND (instr(lower(handle),lower(?))>0 OR artist=? OR instr(lower(metadata),lower(?))>0)"
        val args=if(needle==null)arrayOf(source,account,revision,count.toString(),offset.toString())
            else arrayOf(source,account,revision,needle,needle,needle,count.toString(),offset.toString())
        return readableDatabase.rawQuery("SELECT artist,handle,metadata FROM roster WHERE source=? AND account=? AND revision=?"+filter+" ORDER BY lower(handle),artist LIMIT ? OFFSET ?",args).use{r->buildList{
            while(r.moveToNext())add(Artist(r.getString(0),r.getString(1),JSONObject(r.getString(2))))
        }}
    }
    fun artistById(source:String,account:String,revision:String,id:String):Artist?=
        readableDatabase.rawQuery("SELECT artist,handle,metadata FROM roster WHERE source=? AND account=? AND revision=? AND artist=?",
            arrayOf(source,account,revision,id)).use{r->if(r.moveToFirst())Artist(r.getString(0),r.getString(1),JSONObject(r.getString(2)))else null}
    fun artistByHandle(source:String,account:String,handle:String):Artist?{
        val revision=head(source,account)?:return null
        return readableDatabase.rawQuery("SELECT artist,handle,metadata FROM roster WHERE source=? AND account=? AND revision=? AND lower(handle)=lower(?)",
            arrayOf(source,account,revision,handle)).use{r->
            if(!r.moveToFirst())null else Artist(r.getString(0),r.getString(1),JSONObject(r.getString(2))).takeUnless{r.moveToNext()}
        }
    }
    fun hasArtist(source:String,account:String,artist:String):Boolean{
        val revision=head(source,account)?:return false
        return readableDatabase.rawQuery("SELECT 1 FROM roster WHERE source=? AND account=? AND revision=? AND artist=?",
            arrayOf(source,account,revision,artist)).use{it.moveToFirst()}
    }
    fun postCount(source:String,account:String,run:String,artist:String):Int?=
        readableDatabase.rawQuery("SELECT count FROM artwork_snapshot_head WHERE source=? AND account=? AND run=? AND artist=?",
            arrayOf(source,account,run,artist)).use{r->if(r.moveToFirst())r.getInt(0)else null}
    fun savePosts(source:String,account:String,run:String,artist:String,ids:List<String>){
        val db=writableDatabase
        db.beginTransaction()
        try{
            db.execSQL("DELETE FROM artwork_snapshot WHERE source=? AND account=? AND run=? AND artist=?",arrayOf(source,account,run,artist))
            ids.forEachIndexed{position,id->db.execSQL("INSERT INTO artwork_snapshot VALUES(?,?,?,?,?,?)",arrayOf(source,account,run,artist,position,id))}
            db.execSQL("INSERT OR REPLACE INTO artwork_snapshot_head VALUES(?,?,?,?,?)",arrayOf(source,account,run,artist,ids.size))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun releasePosts(source:String,account:String,run:String,artist:String){
        val db=writableDatabase
        db.beginTransaction()
        try{
            db.execSQL("DELETE FROM artwork_snapshot WHERE source=? AND account=? AND run=? AND artist=?",arrayOf(source,account,run,artist))
            db.execSQL("DELETE FROM artwork_snapshot_head WHERE source=? AND account=? AND run=? AND artist=?",arrayOf(source,account,run,artist))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun posts(source:String,account:String,run:String,artist:String,position:Int,count:Int):List<String> =
        readableDatabase.rawQuery("SELECT post FROM artwork_snapshot WHERE source=? AND account=? AND run=? AND artist=? AND position>=? ORDER BY position LIMIT ?",
            arrayOf(source,account,run,artist,position.toString(),count.toString())).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
}
