package com.ailm.android.runtime

import android.database.sqlite.SQLiteDatabase

/** Unfinished raw encoder source work, separate from reviewed concept
 * learning. A temporary transport or metadata problem cannot pin the
 * Library cursor or create a falsely learned image. */
internal class CoreE08RawLearningAgenda(private val db:SQLiteDatabase, private val scope:String) {
    init {
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_raw_learning_pending(
            scope TEXT NOT NULL,image INTEGER NOT NULL,source_key TEXT NOT NULL,
            attempts INTEGER NOT NULL,due INTEGER NOT NULL,PRIMARY KEY(scope,image))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_raw_learning_due ON nx_e08_raw_learning_pending(scope,due,image)")
    }
    fun contains(image:Int,key:String)=db.rawQuery("SELECT 1 FROM nx_e08_raw_learning_pending WHERE scope=? AND image=? AND source_key=?",
        arrayOf(scope,image.toString(),key)).use{it.moveToFirst()}
    fun defer(image:Int,key:String,now:Long){
        val previous=db.rawQuery("SELECT attempts FROM nx_e08_raw_learning_pending WHERE scope=? AND image=? AND source_key=?",
            arrayOf(scope,image.toString(),key)).use{if(it.moveToFirst())it.getLong(0)else 0L}
        val attempts=(previous+1).coerceAtMost(Long.MAX_VALUE-1)
        val due=CoreE08DeferredLearning.nextAttempt(now,attempts,null,false)
        db.execSQL("INSERT OR REPLACE INTO nx_e08_raw_learning_pending(scope,image,source_key,attempts,due) VALUES(?,?,?,?,?)",
            arrayOf(scope,image,key,attempts,due))
    }
    fun clear(image:Int){db.delete("nx_e08_raw_learning_pending","scope=? AND image=?",arrayOf(scope,image.toString()))}
    fun due(now:Long):Int?=db.rawQuery("SELECT image FROM nx_e08_raw_learning_pending WHERE scope=? AND due<=? ORDER BY due,image LIMIT 1",
        arrayOf(scope,now.toString())).use{if(it.moveToFirst())it.getInt(0)else null}
    fun earliest():Long?=db.rawQuery("SELECT MIN(due) FROM nx_e08_raw_learning_pending WHERE scope=?",arrayOf(scope))
        .use{if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null}
}
