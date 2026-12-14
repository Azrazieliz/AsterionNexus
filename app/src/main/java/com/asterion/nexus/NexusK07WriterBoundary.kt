package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

/**
 * This is a writer fence, not a second taxonomy. It survives process death
 * and applies to older SQLite handles, imports, background workers and
 * cascades. Owner observations, ratings and unrelated app tables stay live.
 * AFTER + RAISE(ABORT) also fences REPLACE but permits true OR IGNORE no-ops
 * (including the schema helper's insert of an already retained revision).
 */
internal object NexusK07WriterBoundary {
    private const val PREFIX="nexus_k07_guard_"
    private val verbs=listOf("INSERT","UPDATE","DELETE")
    internal fun scope():JSONObject{
        val sources=JSONObject()
        NexusLegacyKnowledgeSource.canonicalWriters.forEach{(source,tables)->sources.put(source,JSONArray(tables.sorted()))}
        return JSONObject().put("schema","nexus-k07-immutable-tables/1")
            .put("operations",JSONArray(verbs)).put("sources",sources)
    }
    internal fun definitions(source:String,freeze:String):Map<String,String>{
        require(freeze.matches(Regex("[a-f0-9]{64}")))
        val sql=linkedMapOf<String,String>()
        for(table in NexusLegacyKnowledgeSource.canonicalWriters.getValue(source)){
            require(table.matches(Regex("[a-z_]+")))
            for(verb in verbs){
                val name=PREFIX+verb.lowercase()+"_"+table
                sql[name]="CREATE TRIGGER \"$name\" AFTER $verb ON \"$table\" BEGIN "+
                    "SELECT RAISE(ABORT, 'Canonical source retained read-only by K07: $freeze'); END"
            }
        }
        check(sql.isNotEmpty())
        return sql
    }
    private fun actual(db:SQLiteDatabase):Map<String,String>{
        check(db.inTransaction())
        val result=linkedMapOf<String,String>()
        db.rawQuery("SELECT name,sql FROM sqlite_master WHERE type='trigger' AND name GLOB '${PREFIX}*'",null).use{rows->
            while(rows.moveToNext())check(result.put(rows.getString(0),rows.getString(1))==null)
        }
        return result
    }
    fun requireLocked(db:SQLiteDatabase,source:String,freeze:String):Set<String>{
        val expected=definitions(source,freeze)
        check(actual(db)==expected){"The complete $source writer freeze is absent or changed. Keep K07 paused."}
        return expected.keys
    }

    /** Per-store commit, not a cross-database commit. The journal always
     * precedes the first trigger. Native publication is strictly LAST, after
     * both committed fences are reopened and every evidence row is re-read
     * under four write reservations. An interrupted prefix grants nothing. */
    internal fun retain(c:Context,freeze:String,checkCanceled:()->Unit)=
        apply(c,freeze,install=true,checkCanceled=checkCanceled)
    internal fun verify(c:Context,freeze:String,checkCanceled:()->Unit)=
        apply(c,freeze,install=null,checkCanceled=checkCanceled)
    internal fun releaseUnpublished(c:Context,freeze:String,checkCanceled:()->Unit)=
        apply(c,freeze,install=false,checkCanceled=checkCanceled)

    /** After initial reconciliation, ratings and other unrelated evidence
     * may legitimately advance. Protect only the two immutable writer stores
     * during the native transition, in the original acquisition order. */
    internal fun <T> whileProtected(c:Context,freeze:String,checkCanceled:()->Unit,block:()->T):T{
        val sources=NexusLegacyKnowledgeSource.canonicalWriters.keys.toList()
        check(sources.isNotEmpty())
        fun acquire(index:Int):T{
            checkCanceled()
            if(index==sources.size)return block()
            val source=sources[index]
            val path=c.getDatabasePath(NexusLegacyKnowledgeSource.sourceFile(source))
            require(path.isFile&&path.canonicalFile==java.io.File(checkNotNull(path.parentFile).canonicalFile,path.name)){
                "Missing installed $source database"
            }
            return SQLiteDatabase.openDatabase(path.path,null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use{db->
                db.beginTransactionNonExclusive()
                try{
                    requireLocked(db,source,freeze)
                    acquire(index+1).also{db.setTransactionSuccessful()}
                }finally{db.endTransaction()}
            }
        }
        return acquire(0)
    }

    private fun apply(c:Context,freeze:String,install:Boolean?,checkCanceled:()->Unit){
        for(source in NexusLegacyKnowledgeSource.canonicalWriters.keys){
            checkCanceled()
            val path=c.getDatabasePath(NexusLegacyKnowledgeSource.sourceFile(source))
            require(path.isFile&&path.canonicalFile==java.io.File(checkNotNull(path.parentFile).canonicalFile,path.name)){"Missing installed $source database"}
            SQLiteDatabase.openDatabase(path.path,null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use{db->
                db.beginTransactionNonExclusive()
                try{
                    val expected=definitions(source,freeze)
                    val found=actual(db)
                    require(found.isEmpty()||found==expected){"Conflicting canonical writer protection. Nothing replaced."}
                    when(install){
                        true->if(found.isEmpty())for(sql in expected.values){checkCanceled();db.execSQL(sql)}
                        false->for(name in found.keys){checkCanceled();db.execSQL("DROP TRIGGER \"$name\"")}
                        null->Unit
                    }
                    if(install==false)check(actual(db).isEmpty()) else requireLocked(db,source,freeze)
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
            }
        }
    }
}
