package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase

/** Private in-memory fixture. Does not enqueue a worker or invoke a model. */
internal object NexusProseWordingFixture {
    fun checkHold(){
        SQLiteDatabase.create(null).use { db->
            NexusProseReview.install(db)
            NexusProseWording.install(db)
            db.execSQL("""CREATE TABLE jobs(sha TEXT,language TEXT,model TEXT,run_token TEXT,
                state TEXT,next INTEGER,total INTEGER,error TEXT,updated INTEGER)""")
            val source="1".repeat(64)
            val memory=NexusLoreStore.Snapshot("book:"+source,"",mapOf("星" to "Hoshi"))
            val revision=NexusProseReview.revision("engine:lore-v1:"+memory.policy+NexusProseContext.MARKER,"ja",0L)
            val run=NexusProseReview.run(source,revision)
            val address=NexusProseReview.address(source,"ja",4,"Text paragraph",0,"星です。")
            val issue=NexusProseWording.Issue(run,address,4,"Text paragraph",0,"星です。","It is a star.")
            db.execSQL("INSERT INTO jobs VALUES(?,'ja',?,'lease','running',4,8,NULL,0)",arrayOf(source,revision))
            fun write(block:()->Unit) {
                db.beginTransaction()
                try{block();db.setTransactionSuccessful()}finally{db.endTransaction()}
            }
            fun hold(token:String) = write { NexusProseWording.hold(db,issue,source,"ja",revision,token) }
            check(runCatching{hold("stale")}.isFailure)
            check(NexusProseWording.read(db,run)==null)
            hold("lease")
            check(NexusProseWording.read(db,run)==issue)
            val time=db.rawQuery("SELECT updated FROM jobs WHERE state='wording_review' AND run_token IS NULL",null)
                .use{check(it.moveToFirst());it.getLong(0)}
            val request=NexusProseWording.Request(issue,revision,3L,memory.policy,listOf("Hoshi"),null)
            fun supply(text:String,stamp:Long=time)=write{
                NexusProseWording.respond(db,request,source,"ja",stamp,text,memory)
            }
            check(runCatching{NexusProseWording.verifyPublication(db,run)}.isFailure)
            check(runCatching{supply("It is a star.")}.isFailure)
            check(runCatching{supply("It is Hoshi.",time-1)}.isFailure)
            check(NexusProseWording.read(db,run)==issue)
            supply("It is Hoshi.")
            check(runCatching{supply("I am Hoshi.")}.isFailure)
            check(NexusProseWording.read(db,run)==null)
            check(NexusProseWording.read(db,run,address)==issue.copy(answer="It is Hoshi."))
            db.rawQuery("SELECT 1 FROM jobs WHERE state='queued' AND next=4 AND total=8 AND model=?",
                arrayOf(revision)).use{check(it.moveToFirst())}
            check(runCatching{NexusProseWording.verifyPublication(db,run)}.isFailure)
            db.execSQL("INSERT INTO prose_segments VALUES(?,4,0,'Text paragraph',?,'星です。','It is Hoshi.')",
                arrayOf(run,address))
            NexusProseWording.verifyPublication(db,run)
            db.execSQL("UPDATE prose_segments SET english='It is a star.'")
            check(runCatching{NexusProseWording.verifyPublication(db,run)}.isFailure)
        }
    }
}
