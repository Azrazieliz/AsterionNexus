package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase

/** Private in-memory fixture. Does not enqueue a worker or invoke a model. */
internal object NexusProseWordingFixture {
    fun checkSupersededCorrection(){
        SQLiteDatabase.create(null).use { db->
            NexusProseReview.install(db)
            NexusProseWording.install(db)
            db.execSQL("""CREATE TABLE jobs(sha TEXT,language TEXT,model TEXT,run_token TEXT,
                state TEXT,next INTEGER,total INTEGER,error TEXT,updated INTEGER,mime TEXT)""")
            val source="1".repeat(64)
            val memory=NexusLoreStore.Snapshot("book:"+source,"",mapOf("星" to "Hoshi"))
            val address=NexusProseReview.address(source,"ja",0,"body",0,"星です。")
            db.execSQL("""INSERT INTO prose_edits(source_sha,language,parent,revision,address,original,english,created)
                VALUES(?,'ja','earlier','old',?,'星です。','It is a star.',0)""",arrayOf(source,address))
            val revision=NexusProseReview.revision("engine:lore-v1:"+memory.policy+NexusProseContext.MARKER,
                "ja",NexusProseReview.epoch(db,source,"ja"))
            val run=NexusProseReview.run(source,revision)
            db.execSQL("INSERT INTO jobs VALUES(?,'ja',?,'lease','running',1,1,NULL,0,'text/plain')",arrayOf(source,revision))
            db.execSQL("INSERT INTO prose_parts VALUES(?,0,1)",arrayOf(run))
            db.execSQL("INSERT INTO prose_segments VALUES(?,0,0,'body',?,'星です。','It is Hoshi.')",arrayOf(run,address))
            fun publish()=NexusProseReview.publish(db,source,null,revision,"lease")
            check(runCatching{publish()}.isFailure)
            db.execSQL("""INSERT INTO prose_wording_holds VALUES(?,?,0,'body',0,'星です。',
                'Different proposal','It is Hoshi.',1,2)""",arrayOf(run,address))
            check(runCatching{publish()}.isFailure)
            db.execSQL("UPDATE prose_wording_holds SET suggestion='It is a star.'")
            publish()
            db.execSQL("UPDATE prose_wording_holds SET member='some other part'")
            check(runCatching{publish()}.isFailure)
            db.rawQuery("SELECT english FROM prose_edits",null).use{
                check(it.moveToFirst() && it.getString(0)=="It is a star." && !it.moveToNext())
            }
        }
    }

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
