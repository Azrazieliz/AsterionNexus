package com.asterion.nexus

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase

/** A rejected beam or stale glossary correction is not a segment and cannot
 * enter the rendered book, series memory or an accepted draft. An owner can
 * supply wording for this exact unsealed occurrence without restarting earlier
 * parts. This is a draft-specific input, not an edition review or glossary. */
internal object NexusProseWording {
    class Missing(val suggestion:String):IllegalArgumentException("No English alternative satisfies the glossary.")
    class Waiting:Exception("Waiting for a passage correction.")
    data class Issue(val run:String,val address:String,val part:Int,val member:String,val sequence:Int,
                     val original:String,val suggestion:String,val answer:String?=null)
    data class Request(val issue:Issue,val revision:String,val location:Long,val policy:String,
                       val required:List<String>,val prior:NexusProseContext.Prior?)

    fun install(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE prose_wording_holds(run TEXT NOT NULL,address TEXT NOT NULL,
            part INTEGER NOT NULL,member TEXT NOT NULL,sequence INTEGER NOT NULL,original TEXT NOT NULL,
            suggestion TEXT NOT NULL,answer TEXT,raised INTEGER NOT NULL,answered INTEGER,
            PRIMARY KEY(run,address),UNIQUE(run,part,sequence))""")
        db.execSQL("CREATE UNIQUE INDEX prose_wording_wait ON prose_wording_holds(run) WHERE answer IS NULL")
    }

    fun read(db:SQLiteDatabase,run:String,address:String?=null):Issue? {
        val suffix=if(address==null)"answer IS NULL" else "address=?"
        return db.rawQuery("""SELECT address,part,member,sequence,original,suggestion,answer,answered
            FROM prose_wording_holds WHERE run=? AND $suffix""",
            if(address==null)arrayOf(run) else arrayOf(run,address)).use { c->
            if(!c.moveToFirst())return@use null
            check(c.isNull(6)==c.isNull(7))
            Issue(run,c.getString(0),c.getInt(1),c.getString(2),c.getInt(3),c.getString(4),c.getString(5),c.getString(6))
        }
    }

    fun checkOccurrence(issue:Issue,source:String,language:String,revision:String,part:Int,member:String,
                        sequence:Int,original:String) {
        check(issue.run==NexusProseReview.run(source,revision) &&
            issue.address==NexusProseReview.address(source,language,part,member,sequence,original) &&
            issue.part==part && issue.member==member && issue.sequence==sequence && issue.original==original &&
            part>=0 && sequence>=0 && member.isNotBlank()){"The source passage changed. Reopen this original."}
    }

    /** Same transaction as the worker's exact lease check and release. */
    fun hold(db:SQLiteDatabase,issue:Issue,source:String,language:String,revision:String,token:String){
        check(db.inTransaction() && issue.answer==null)
        checkOccurrence(issue,source,language,revision,issue.part,issue.member,issue.sequence,issue.original)
        val now=System.currentTimeMillis()
        db.execSQL("""INSERT OR IGNORE INTO prose_wording_holds(run,address,part,member,sequence,original,suggestion,raised)
            VALUES(?,?,?,?,?,?,?,?)""",arrayOf(issue.run,issue.address,issue.part,issue.member,issue.sequence,
                issue.original,issue.suggestion,now))
        check(read(db,issue.run)==issue)
        check(db.update("jobs",ContentValues().apply{
            put("state","wording_review");putNull("run_token");put("updated",now)
            put("error","Open Review translated passages and supply English wording for part "+(issue.part+1)+".")
        },"sha=? AND language=? AND model=? AND state='running' AND run_token=?",
            arrayOf(source,language,revision,token))==1)
    }

    /** Do not advance the next-part cursor. Retry the same part under the same
     * revision, replaying all of its already retained preceding passages. */
    fun respond(db:SQLiteDatabase,request:Request,source:String,language:String,updated:Long,english:String,
                memory:NexusLoreStore.Snapshot){
        check(db.inTransaction() && request.policy==memory.policy)
        val issue=request.issue
        checkOccurrence(issue,source,language,request.revision,issue.part,issue.member,issue.sequence,issue.original)
        check(issue.answer==null && read(db,issue.run)==issue &&
            NexusProseReview.retained(db,issue.run,issue.part,issue.member,issue.sequence,issue.address,issue.original)==null)
        val answer=NexusProseReview.validCorrection(issue.original,english,memory.terms)
        val now=System.currentTimeMillis()
        check(db.update("prose_wording_holds",ContentValues().apply{
            put("answer",answer);put("answered",now)
        },"run=? AND address=? AND answer IS NULL",arrayOf(issue.run,issue.address))==1)
        check(db.update("jobs",ContentValues().apply{
            put("state","queued");putNull("error");put("updated",now)
        },"sha=? AND language=? AND state='wording_review' AND model=? AND updated=? AND run_token IS NULL",
            arrayOf(source,language,request.revision,updated.toString()))==1)
    }

    /**
     * The owner can replace an earlier correction which no longer matches the
     * glossary. The new answer is *only* for the occurrence shown in this run.
     * Caller binds the live edit and edition epoch. Keep the saved correction
     * and every other draft intact. SQL aliases: s = segment, x = live edit.
     */
    const val ANSWER_FOR_EDIT="""EXISTS(SELECT 1 FROM prose_wording_holds w
        WHERE w.run=s.run AND w.address=s.address AND w.part=s.part AND w.sequence=s.sequence
        AND w.member=s.member AND w.original=s.original AND w.original=x.original
        AND w.suggestion=x.english AND w.answer=s.english AND w.answered IS NOT NULL)"""

    fun verifyPublication(db:SQLiteDatabase,run:String){
        check(db.rawQuery("""SELECT 1 FROM prose_wording_holds w LEFT JOIN prose_segments s
            ON s.run=w.run AND s.address=w.address AND s.part=w.part AND s.member=w.member
            AND s.sequence=w.sequence AND s.original=w.original AND s.english=w.answer
            WHERE w.run=? AND (s.address IS NULL OR w.answer IS NULL OR w.answered IS NULL) LIMIT 1""",
            arrayOf(run)).use{!it.moveToFirst()}){"A supplied passage was not retained. No draft was approved."}
    }
}
