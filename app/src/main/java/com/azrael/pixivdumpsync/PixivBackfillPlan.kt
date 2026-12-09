package com.azrael.pixivdumpsync

import android.database.sqlite.SQLiteDatabase

/**
 * One immutable, account and destination bound manual history request.
 * Provider work IDs are observations at the time of enumeration, not a
 * claim that the remote catalogue is immutable. A new request enumerates
 * again; an interrupted request keeps its exact unfinished work.
 */
internal class PixivBackfillPlan private constructor(
    private val db:SQLiteDatabase,val request:String,val owner:String,
    private val guard:()->Unit,val artists:List<String>
){
    companion object{
        fun schema(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE IF NOT EXISTS pixiv_backfill_plan(
                request_id TEXT PRIMARY KEY,owner TEXT NOT NULL,scope TEXT NOT NULL,
                target TEXT NOT NULL,selected_only INTEGER NOT NULL,created INTEGER NOT NULL)""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS pixiv_backfill_plan_artists(
                request_id TEXT NOT NULL,ordinal INTEGER NOT NULL,artist TEXT NOT NULL,
                manifest_count INTEGER,completed INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(request_id,artist),UNIQUE(request_id,ordinal)) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS pixiv_backfill_plan_works(
                request_id TEXT NOT NULL,artist TEXT NOT NULL,ordinal INTEGER NOT NULL,work TEXT NOT NULL,
                PRIMARY KEY(request_id,artist,ordinal),UNIQUE(request_id,artist,work)) WITHOUT ROWID""")
        }
        fun open(database:AppDb,request:String,owner:String,scope:String,target:String?,
                 selectedOnly:Boolean,candidates:List<String>,guard:()->Unit):PixivBackfillPlan{
            require(request.isNotBlank()&&owner.matches(Regex("[0-9]+"))&&scope.isNotBlank())
            require(candidates.distinct().size==candidates.size&&candidates.all{it.matches(Regex("[0-9]+"))})
            val db=database.writableDatabase
            db.beginTransactionNonExclusive()
            try{
                guard()
                val retained=db.rawQuery("SELECT owner,scope,target,selected_only FROM pixiv_backfill_plan WHERE request_id=?",arrayOf(request)).use{r->
                    if(!r.moveToFirst())false else{
                        check(r.getString(0)==owner&&r.getString(1)==scope&&r.getString(2)==target.orEmpty()&&
                            (r.getInt(3)==1)==selectedOnly){"Restore the original Pixiv and publication account to resume this request"}
                        true
                    }
                }
                if(!retained){
                    check(candidates.isNotEmpty()){"No authorized Pixiv artists for backfill"}
                    if(target!=null)check(candidates==listOf(target)){"Pixiv request artist changed"}
                    db.execSQL("INSERT INTO pixiv_backfill_plan VALUES(?,?,?,?,?,?)",
                        arrayOf(request,owner,scope,target.orEmpty(),if(selectedOnly)1 else 0,System.currentTimeMillis()))
                    for((i,artist) in candidates.withIndex())
                        db.execSQL("INSERT INTO pixiv_backfill_plan_artists(request_id,ordinal,artist) VALUES(?,?,?)",
                            arrayOf(request,i,artist))
                }
                val ordered=db.rawQuery("SELECT artist FROM pixiv_backfill_plan_artists WHERE request_id=? ORDER BY ordinal",arrayOf(request)).use{r->
                    buildList{while(r.moveToNext())add(r.getString(0))}
                }
                check(ordered.isNotEmpty()&&(target==null||ordered==listOf(target))){"Retained Pixiv request extent changed"}
                guard()
                db.setTransactionSuccessful()
                return PixivBackfillPlan(db,request,owner,guard,ordered)
            }finally{db.endTransaction()}
        }
    }
    private fun state(artist:String):Pair<Int?,Boolean> = db.rawQuery(
        "SELECT manifest_count,completed FROM pixiv_backfill_plan_artists WHERE request_id=? AND artist=?",
        arrayOf(request,artist)).use{r->
        check(r.moveToFirst()){"Artist is not in this history request"}
        (if(r.isNull(0))null else r.getInt(0)) to (r.getInt(1)==1)
    }
    fun manifest(artist:String):List<String>?{
        val count=state(artist).first?:return null
        return db.rawQuery("SELECT work FROM pixiv_backfill_plan_works WHERE request_id=? AND artist=? ORDER BY ordinal",
            arrayOf(request,artist)).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}.also{
            check(it.size==count){"Retained Pixiv work enumeration is incomplete"}
        }
    }
    fun recordManifest(artist:String,ids:List<String>){
        require(ids.distinct().size==ids.size&&ids.all{it.matches(Regex("[0-9]+"))})
        db.beginTransactionNonExclusive()
        try{
            guard()
            val old=manifest(artist)
            if(old!=null)check(old==ids){"Cannot replace an admitted history enumeration"}
            else{
                for((i,id) in ids.withIndex())db.execSQL("INSERT INTO pixiv_backfill_plan_works VALUES(?,?,?,?)",arrayOf(request,artist,i,id))
                db.execSQL("UPDATE pixiv_backfill_plan_artists SET manifest_count=? WHERE request_id=? AND artist=?",arrayOf(ids.size,request,artist))
            }
            guard()
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun completedCount(artist:String):Int?{
        val (count,complete)=state(artist)
        return if(complete)checkNotNull(count) else null
    }
    fun finishArtist(artist:String,terminalCount:Int){
        db.beginTransactionNonExclusive()
        try{
            guard()
            val count=checkNotNull(state(artist).first){"History enumeration was not retained"}
            check(count==terminalCount){"History work extent is incomplete"}
            db.execSQL("UPDATE pixiv_backfill_plan_artists SET completed=1 WHERE request_id=? AND artist=?",arrayOf(request,artist))
            guard()
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun allComplete():Boolean=artists.all{completedCount(it)!=null}
}
