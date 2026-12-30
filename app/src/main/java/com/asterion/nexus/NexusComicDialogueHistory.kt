package com.asterion.nexus

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase

/** Only the latest exact owner permutation for this source, language and
 * page is eligible. A later reset is itself retained as an event, not a
 * deletion that could resurrect an earlier instruction. */
internal object NexusComicDialogueHistory {
    fun install(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE comic_dialogue_events(
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            source_sha TEXT NOT NULL,language TEXT NOT NULL,page INTEGER NOT NULL,
            draft_sha TEXT NOT NULL,revision TEXT NOT NULL,source_location INTEGER NOT NULL,
            draft_location INTEGER NOT NULL,prior_digest TEXT NOT NULL,ordered_keys TEXT,
            recorded INTEGER NOT NULL)""")
        db.execSQL("CREATE INDEX comic_dialogue_epoch ON comic_dialogue_events(source_sha,language,id)")
        db.execSQL("CREATE INDEX comic_dialogue_page ON comic_dialogue_events(source_sha,language,page,id)")
    }
    fun epoch(db:SQLiteDatabase,source:String,language:String)=db.rawQuery(
        "SELECT coalesce(max(id),0) FROM comic_dialogue_events WHERE source_sha=? AND language=?",
        arrayOf(source,language)).use{check(it.moveToFirst());it.getLong(0)}

    fun read(db:SQLiteDatabase,source:String,language:String,page:Int,epoch:Long):NexusComicDialogue.Choice? {
        if(epoch==0L)return null
        return db.rawQuery("""SELECT id,ordered_keys FROM comic_dialogue_events
            WHERE source_sha=? AND language=? AND page=? AND id<=? ORDER BY id DESC LIMIT 1""",
            arrayOf(source,language,page.toString(),epoch.toString())).use{
            if(!it.moveToFirst() || it.isNull(1))null
            else NexusComicDialogue.Choice(it.getLong(0),it.getString(1).split(','))
        }
    }

    fun record(db:SQLiteDatabase,source:String,draft:String,revision:String,sourceLocation:Long,draftLocation:Long,
               page:Int,language:String,original:List<String>,chosen:List<String>?){
        require(db.inTransaction() && sourceLocation>0 && draftLocation>0 && page>=0)
        require(language in setOf("ja","ko","zh"))
        require(original.size>=2 && NexusComicDialogue.validKeys(original))
        require(chosen==null || chosen.size==original.size && chosen.toSet()==original.toSet())
        val scope=arrayOf(source,draft,revision,language)
        val condition="sha=? AND output=? AND model=? AND language=? AND state='draft_verified'"
        check(db.rawQuery("SELECT 1 FROM jobs WHERE $condition",scope).use{it.moveToFirst()}){
            "A newer draft is active. Reopen its lettering review."
        }
        val prior=epoch(db,source,language)
        check(chosen!=null || read(db,source,language,page,prior)!=null){"No saved order to reset"}
        val now=System.currentTimeMillis()
        db.insertOrThrow("comic_dialogue_events",null,ContentValues().apply{
            put("source_sha",source);put("draft_sha",draft);put("revision",revision)
            put("page",page);put("language",language);put("source_location",sourceLocation)
            put("draft_location",draftLocation);put("recorded",now)
            put("prior_digest",NexusLorePolicy.digest(original.joinToString(",")))
            if(chosen!=null)put("ordered_keys",chosen.joinToString(",")) else putNull("ordered_keys")
        })
        check(db.update("jobs",ContentValues().apply{
            put("state","queued");put("next",0);put("total",0);putNull("model")
            putNull("run_token");putNull("error");put("updated",now)
        },condition,scope)==1)
    }
}
