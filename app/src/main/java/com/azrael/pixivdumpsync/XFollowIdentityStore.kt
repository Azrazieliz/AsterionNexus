package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.util.UUID

/** Numeric identities are future acquisition bindings. A historical
 * handle-only subscription or photo is not retroactively certified. */
internal object XFollowIdentityStore{
    data class Frontier(val id:String,val userId:String,val route:String,val next:String)
    data class Observation(val postId:String,val url:String,val authorId:String)
    fun schema(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS x_source_identity(source TEXT PRIMARY KEY,user_id TEXT NOT NULL,handle TEXT NOT NULL,evidence TEXT NOT NULL,bound_at INTEGER NOT NULL,updated INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS x_source_identity_id ON x_source_identity(user_id,source)")
        db.execSQL("CREATE INDEX IF NOT EXISTS x_identity_alias_order ON x_source_identity(user_id,bound_at,source)")
        db.execSQL("CREATE INDEX IF NOT EXISTS x_follow_receipt_handle_id ON following_receipt_members(lower(handle),user_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS x_follow_active_handle_id ON following_seen(lower(handle),user_id)")
        db.execSQL("CREATE TABLE IF NOT EXISTS x_timeline_runs(id TEXT PRIMARY KEY,source TEXT NOT NULL,user_id TEXT NOT NULL,route TEXT NOT NULL,next_cursor TEXT,legacy_cursor TEXT,state TEXT NOT NULL,created INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS x_timeline_source ON x_timeline_runs(source,state,created)")
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS x_timeline_one_active ON x_timeline_runs(source) WHERE state='active'")
        db.execSQL("CREATE TABLE IF NOT EXISTS x_timeline_consumed(run TEXT NOT NULL,cursor TEXT NOT NULL,PRIMARY KEY(run,cursor)) WITHOUT ROWID")
        db.execSQL("CREATE TABLE IF NOT EXISTS x_photo_observations(source TEXT NOT NULL,post_id TEXT NOT NULL,photo_url TEXT NOT NULL,author_id TEXT NOT NULL,observed INTEGER NOT NULL,PRIMARY KEY(source,post_id,photo_url,author_id)) WITHOUT ROWID")
    }
    fun identity(db:SQLiteDatabase,source:String):String?=db.rawQuery(
        "SELECT user_id FROM x_source_identity WHERE source=?",arrayOf(source)).use{if(it.moveToFirst())it.getString(0)else null}
    private fun observedIds(db:SQLiteDatabase,handle:String):Set<String> = db.rawQuery(
        "SELECT user_id FROM following_receipt_members WHERE lower(handle)=? UNION SELECT user_id FROM following_seen WHERE lower(handle)=? LIMIT 2",
        arrayOf(handle.lowercase(java.util.Locale.ROOT),handle.lowercase(java.util.Locale.ROOT))).use{r->buildSet{while(r.moveToNext())add(r.getString(0))}}
    fun validId(id:String)=id.matches(Regex("[1-9][0-9]{0,23}"))
    private fun bind(db:SQLiteDatabase,source:String,id:String,handle:String,evidence:String){
        require(validId(id)&&XFollowingImportPolicy.isFollowedAccount(handle,true))
        val prior=identity(db,source)
        require(prior==null||prior==id){"X subscription identity differs from the observed account"}
        val now=System.currentTimeMillis()
        if(prior==null)db.execSQL("INSERT INTO x_source_identity VALUES(?,?,?,?,?,?)",arrayOf(source,id,handle,evidence,now,now))
        else db.execSQL("UPDATE x_source_identity SET handle=?,updated=? WHERE source=? AND user_id=?",arrayOf(handle,now,source,id))
        // The URL remains the immutable legacy transfer key. Only the display
        // handle changes on genuine same-numeric-ID evidence.
        db.execSQL("UPDATE sources SET handle=? WHERE url=?",arrayOf(handle,source))
    }
    fun recoverLegacy(db:SQLiteDatabase){
        var after=""
        while(true){
            val rows=db.rawQuery("SELECT url,handle FROM sources WHERE url>? AND handle IS NOT NULL ORDER BY url LIMIT 96",
                arrayOf(after)).use{r->buildList{while(r.moveToNext())add(r.getString(0) to r.getString(1))}}
            if(rows.isEmpty())return
            for((source,handle) in rows){
                if(!XFollowingImportPolicy.isFollowedAccount(handle,true)||XProfileUrlPolicy.parse(source)==null)continue
                val ids=observedIds(db,handle)
                if(ids.size==1&&validId(ids.single()))bind(db,source,ids.single(),handle,"retained-authenticated-following")
                else if(ids.size>1)db.execSQL("UPDATE sources SET last_error=? WHERE url=?",arrayOf("Multiple observed numeric identities for this historical handle; verify the account before new discovery",source))
            }
            after=rows.last().first
        }
    }
    /** Import never deletes or retargets an old key. A recycled handle can
     * coexist with its old identity under the genuine numeric profile URL. */
    fun importObserved(db:SQLiteDatabase,user:XFollowedIdentity,restoreRemoved:Boolean=false):Boolean{
        val id=user.id;val handle=user.handle.lowercase(java.util.Locale.ROOT)
        require(validId(id))
        val existing=db.rawQuery("SELECT b.source FROM x_source_identity b JOIN sources s ON s.url=b.source WHERE b.user_id=? ORDER BY b.bound_at,b.source LIMIT 1",arrayOf(id)).use{
            if(it.moveToFirst())it.getString(0)else null
        }
        if(existing!=null){bind(db,existing,id,handle,"authenticated-following");return false}
        val restored=db.rawQuery("SELECT source FROM x_source_identity WHERE user_id=? ORDER BY bound_at,source LIMIT 1",arrayOf(id)).use{
            if(it.moveToFirst())it.getString(0)else null
        }
        // Retained identity without an active source records a removed
        // watch. Importing Following again is not a request to recreate it.
        if(restored!=null&&!restoreRemoved)return false
        if(restored==null&&!restoreRemoved){
            val legacy=db.rawQuery("SELECT s.url FROM sources s LEFT JOIN x_source_identity b ON b.source=s.url WHERE lower(s.handle)=? AND b.source IS NULL ORDER BY s.url LIMIT 2",arrayOf(handle)).use{
                buildList{while(it.moveToNext())add(it.getString(0))}
            }
            if(legacy.size==1&&observedIds(db,handle).all{it==id}&&XProfileUrlPolicy.parse(legacy.single())!=null){
                bind(db,legacy.single(),id,handle,"authenticated-following");return false
            }
        }
        val url=restored?:"https://x.com/i/user/"+id
        require(identity(db,url)?.let{it==id}!=false){"Numeric X subscription key conflicts with retained evidence"}
        val inserted=db.insertWithOnConflict("sources",null,ContentValues().apply{
            put("url",url);put("handle",handle);put("state","disabled")
            frontier(db,url)?.let{put("cursor",it.next)}
            put("live_enabled",0);put("backfill_enabled",0);put("updated",System.currentTimeMillis())
        },SQLiteDatabase.CONFLICT_IGNORE)>0
        bind(db,url,id,handle,"authenticated-following")
        return inserted
    }
    /** A URL may already belong to an earlier owner of the same handle.
     * Prefer an exact numeric binding (including the original key after an
     * explicit re-follow). Never reuse another account's saved timeline. */
    fun retainPublic(db:SQLiteDatabase,profile:XProfileUrlPolicy.Profile,observed:XFollowedIdentity):String{
        val id=observed.id
        val handle=profile.handle
        require(validId(id)&&observed.handle.equals(handle,true))
        val retained=db.rawQuery("""SELECT b.source FROM x_source_identity b
            LEFT JOIN sources s ON s.url=b.source WHERE b.user_id=?
            ORDER BY s.url IS NULL,b.bound_at,b.source LIMIT 1""",arrayOf(id)).use{
            if(it.moveToFirst())it.getString(0)else null
        }
        val url=retained?:run{
            val candidates=db.rawQuery("""SELECT s.url FROM sources s LEFT JOIN x_source_identity b ON b.source=s.url
                WHERE lower(s.handle)=? AND b.source IS NULL ORDER BY s.url LIMIT 2""",arrayOf(handle)).use{r->
                buildList{while(r.moveToNext())add(r.getString(0))}
            }
            val historical=candidates.singleOrNull()
            if(historical!=null&&XProfileUrlPolicy.parse(historical)==profile&&observedIds(db,handle).all{it==id})
                historical else "https://x.com/i/user/"+id
        }
        check(identity(db,url)?.let{it==id}!=false){"The selected X key is reserved for another account"}
        val present=db.rawQuery("SELECT 1 FROM sources WHERE url=?",arrayOf(url)).use{it.moveToFirst()}
        if(!present)db.insertOrThrow("sources",null,ContentValues().apply{
            put("url",url);put("handle",handle);put("state","disabled")
            frontier(db,url)?.let{cursor->
                require(cursor.userId==id){"The saved X timeline belongs to another account"}
                put("cursor",cursor.next)
            }
            put("live_enabled",0);put("backfill_enabled",0);put("updated",System.currentTimeMillis())
        })
        bind(db,url,id,handle,"resolved-public-profile")
        return url
    }
    fun resolve(db:SQLiteDatabase,source:String,id:String,handle:String){
        require(validId(id)&&XFollowingImportPolicy.isFollowedAccount(handle,true))
        val prior=identity(db,source)
        require(prior==null||prior==id){"X profile identity changed"}
        if(prior==null)require(observedIds(db,handle).all{it==id}){
            "Historical handle has conflicting numeric identities; import authenticated follows to retain a distinct account"
        }
        require(db.rawQuery("SELECT 1 FROM sources WHERE url=?",arrayOf(source)).use{it.moveToFirst()}){"X subscription unavailable"}
        bind(db,source,id,handle,"resolved-public-profile")
    }
    fun frontier(db:SQLiteDatabase,source:String):Frontier?=db.rawQuery(
        "SELECT id,user_id,route,next_cursor FROM x_timeline_runs WHERE source=? AND state='active'",arrayOf(source)).use{
        if(it.moveToFirst())Frontier(it.getString(0),it.getString(1),it.getString(2),it.getString(3))else null
    }
    fun record(db:SQLiteDatabase,source:String,id:String,observations:List<Observation>){
        for(o in observations){
            require(o.authorId==id&&o.postId.matches(Regex("[0-9]+"))&&o.url.startsWith("https://pbs.twimg.com/media/"))
            db.execSQL("INSERT OR IGNORE INTO x_photo_observations VALUES(?,?,?,?,?)",arrayOf(source,o.postId,o.url,id,System.currentTimeMillis()))
        }
    }
    /** Cursor and page observations are committed by the caller's single
     * writer transaction. Legacy cursor strings are retained but are not
     * silently reused against an unknown /media versus /statuses route. */
    fun advance(db:SQLiteDatabase,source:String,id:String,route:String,expected:String?,next:String?){
        require(route in setOf("media","statuses")&&(next==null||next.isNotBlank()&&next.length<=8192))
        val current=frontier(db,source)
        val run=if(current==null){
            require(expected==null){"No retained X timeline for this continuation"}
            val legacy=db.rawQuery("SELECT cursor FROM sources WHERE url=?",arrayOf(source)).use{
                require(it.moveToFirst());if(it.isNull(0))null else it.getString(0)
            }
            UUID.randomUUID().toString().also{key->
                db.execSQL("INSERT INTO x_timeline_runs VALUES(?,?,?,?,?,?,?,?)",arrayOf(key,source,id,route,next,legacy,if(next==null)"complete" else "active",System.currentTimeMillis()))
            }
        }else{
            require(current.userId==id&&current.route==route&&current.next==expected){"X timeline continuation changed"}
            val actual=db.rawQuery("SELECT cursor FROM sources WHERE url=?",arrayOf(source)).use{
                require(it.moveToFirst());if(it.isNull(0))null else it.getString(0)
            }
            require(actual==expected){"X timeline frontier no longer matches the subscription"}
            current.id
        }
        val cursor=expected.orEmpty()
        require(next!=cursor&& (next==null||!db.rawQuery("SELECT 1 FROM x_timeline_consumed WHERE run=? AND cursor=?",arrayOf(run,next)).use{it.moveToFirst()})){
            "X timeline repeated an observed cursor"
        }
        db.execSQL("INSERT INTO x_timeline_consumed VALUES(?,?)",arrayOf(run,cursor))
        db.execSQL("UPDATE x_timeline_runs SET next_cursor=?,state=? WHERE id=?",arrayOf(next,if(next==null)"complete" else "active",run))
        db.execSQL("UPDATE sources SET cursor=?,history_complete=?,last_error=NULL,updated=? WHERE url=?",arrayOf(next,if(next==null)1 else 0,System.currentTimeMillis(),source))
    }
}
