package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase

/** Incremental local index for typed media descriptors introduced after the
 * original catalogue FTS roster. Existing catalogue, observations and
 * qualified result memberships are never rebuilt or modified here. */
internal object NexusDownloadAliasIndex {
    const val CREATE_FTS = "CREATE VIRTUAL TABLE IF NOT EXISTS works_media_alias_search USING fts4(descriptors,tokenize=unicode61)"
    const val CREATE_STATE = """CREATE TABLE IF NOT EXISTS works_media_alias_frontier(
        singleton INTEGER PRIMARY KEY CHECK(singleton=1),after_row INTEGER NOT NULL,complete INTEGER NOT NULL)"""
    const val INITIAL_STATE = "INSERT OR IGNORE INTO works_media_alias_frontier VALUES(1,0,0)"
    const val CURSOR = "SELECT after_row,complete FROM works_media_alias_frontier WHERE singleton=1"
    const val PAGE = "SELECT rowid FROM works WHERE rowid>? ORDER BY rowid LIMIT ?"
    // The safe tree paths and array/object boundary mirror the original
    // media index. Arbitrary transport, nested URL or opaque JSON keys
    // can never qualify a catalogue entry through this supplemental index.
    val fields=listOf("artistName","publisherCreatorHandles","gameTitle","releaseRole","gameVersion","releaseVersion","version","platform")
    fun descriptors(row:String):String {
        require(row in setOf("w","new"))
        val safe="CASE WHEN json_valid($row.metadata) THEN $row.metadata ELSE '{}' END"
        return fields.joinToString(" || ' ' || "){field->
            """COALESCE((SELECT group_concat(value,' ') FROM json_tree($safe,'$.$field')
                WHERE type='text' AND (parent IS NULL OR typeof(key)='integer' AND substr(path,length('$.$field')+1) NOT LIKE '%.%')
                AND trim(value) NOT LIKE 'http://%' AND trim(value) NOT LIKE 'https://%' AND trim(value) NOT LIKE 'magnet:%'),'')"""
        }
    }
    const val DELETE_RANGE = "DELETE FROM works_media_alias_search WHERE docid>? AND docid<=?"
    fun insertRange()="""INSERT INTO works_media_alias_search(docid,descriptors)
        SELECT docid,descriptors FROM (SELECT w.rowid AS docid,${descriptors("w")} AS descriptors
            FROM works w WHERE w.rowid>? AND w.rowid<=?) WHERE trim(descriptors)<>''"""
    const val ADVANCE="UPDATE works_media_alias_frontier SET after_row=?,complete=? WHERE singleton=1"
    fun install(db:SQLiteDatabase,fresh:Boolean=false){
        db.execSQL(CREATE_FTS);db.execSQL(CREATE_STATE);db.execSQL(INITIAL_STATE)
        // No historical catalogue exists on a fresh install; all future
        // rows are maintained by triggers. Avoid redundantly sweeping them.
        if(fresh)db.execSQL("UPDATE works_media_alias_frontier SET complete=1 WHERE singleton=1")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS works_media_alias_insert AFTER INSERT ON works BEGIN
            INSERT INTO works_media_alias_search(docid,descriptors)
            SELECT docid,descriptors FROM (SELECT new.rowid AS docid,${descriptors("new")} AS descriptors)
            WHERE trim(descriptors)<>''; END""")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS works_media_alias_update AFTER UPDATE OF metadata ON works
            WHEN old.metadata<>new.metadata BEGIN
            DELETE FROM works_media_alias_search WHERE docid=old.rowid;
            INSERT INTO works_media_alias_search(docid,descriptors)
            SELECT docid,descriptors FROM (SELECT new.rowid AS docid,${descriptors("new")} AS descriptors)
            WHERE trim(descriptors)<>''; END""")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS works_media_alias_delete AFTER DELETE ON works BEGIN
            DELETE FROM works_media_alias_search WHERE docid=old.rowid; END""")
    }
    /** One short local page in the caller's write transaction. Live writes
     * maintain their own index row, including during initial recovery. */
    fun advance(db:SQLiteDatabase,limit:Int):Boolean{
        require(db.inTransaction()&&limit>0)
        val state=db.rawQuery(CURSOR,null).use{r->check(r.moveToFirst());r.getLong(0) to (r.getInt(1)!=0)}
        if(state.second)return false
        var last=state.first;var count=0
        db.rawQuery(PAGE,arrayOf(last.toString(),limit.toString())).use{r->
            while(r.moveToNext()){last=r.getLong(0);count++}
        }
        if(count>0){
            check(last>state.first)
            val bounds=arrayOf<Any>(state.first,last)
            db.execSQL(DELETE_RANGE,bounds)
            db.execSQL(insertRange(),bounds)
        }
        db.execSQL(ADVANCE,arrayOf<Any>(last,if(count<limit)1 else 0))
        return count>0
    }
}
