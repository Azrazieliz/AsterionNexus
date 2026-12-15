package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase

/** In-memory source fixture. No provider, owner file, inference or job service. */
internal object NexusProseReviewFixture {
    fun checkAdjacentEvidence() {
        SQLiteDatabase.create(null).use { db ->
            NexusProseReview.install(db)
            NexusProseContext.install(db)
            val source="1".repeat(64)
            val revision=NexusProseReview.revision("engine:utf8-ranges-v5"+NexusProseContext.MARKER,"ja",0L)
            val run=NexusProseReview.run(source,revision)
            val key=NexusProseReview.address(source,"ja",0,"Text paragraph",0,"朝")
            db.execSQL("INSERT INTO prose_parts VALUES(?,0,1)",arrayOf(run))
            db.execSQL("INSERT INTO prose_parts VALUES(?,1,0)",arrayOf(run))
            db.execSQL("INSERT INTO prose_segments VALUES(?,0,0,'Text paragraph',?,'朝','Dawn')",arrayOf(run,key))
            fun prior(part:Int=1,member:String="Text paragraph",seq:Int=0) =
                NexusProseContext.prior(db,run,source,"ja",revision,part,member,seq)
            val previous=checkNotNull(prior())
            check(previous.english=="Dawn" && previous.original=="朝")
            check(prior(2)==null)
            check(runCatching { prior(0,"wrong chapter",1) }.isFailure)
            db.execSQL("INSERT INTO prose_context VALUES(?,'next',?,?,2)",arrayOf(run,key,previous.fingerprint))
            check(NexusProseContext.evidence(db,run,"next",previous)?.compared==2)
            db.execSQL("UPDATE prose_segments SET english='Morning'")
            check(runCatching { NexusProseContext.evidence(db,run,"next",prior()) }.isFailure)
        }
    }

    fun checkPublication() {
        SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE jobs(sha TEXT,language TEXT,mime TEXT,model TEXT,run_token TEXT,state TEXT,next INTEGER,total INTEGER)")
            NexusProseReview.install(db)
            val source = "1".repeat(64)
            val draft = "2".repeat(64)
            val engine = "engine:lore-v1:"+"3".repeat(64)+":prose-paragraph-v4"
            val revision = NexusProseReview.revision(engine,"ja",0)
            val run = NexusProseReview.run(source,revision)
            val address = NexusProseReview.address(source,"ja",1,"Text paragraph",0,"朝")
            db.execSQL("INSERT INTO jobs VALUES(?,'ja','text/plain',?,'token','running',2,2)",arrayOf(source,revision))
            fun publish(token: String = "token") = NexusProseReview.publish(db,source,draft,revision,token)
            db.execSQL("INSERT INTO prose_parts VALUES(?,0,0)",arrayOf(run))
            check(runCatching { publish() }.isFailure)
            db.execSQL("INSERT INTO prose_parts VALUES(?,1,0)",arrayOf(run))
            check(runCatching { publish() }.isFailure)
            db.execSQL("INSERT INTO prose_segments VALUES(?,1,0,'Text paragraph',?,'朝','Morning')",arrayOf(run,address))
            db.execSQL("DELETE FROM prose_parts WHERE part=1")
            fun saved(occurrence:Int=0,original:String="朝") =
                NexusProseReview.retained(db,run,1,"Text paragraph",occurrence,address,original)
            check(saved()=="Morning")
            check(saved(1)==null)
            check(runCatching { saved(original="昼") }.isFailure)
            db.execSQL("INSERT INTO prose_parts VALUES(?,1,2)",arrayOf(run))
            check(runCatching { saved(1) }.isFailure)
            check(runCatching { publish() }.isFailure)
            db.execSQL("UPDATE prose_parts SET count=1 WHERE part=1")
            check(runCatching { publish("stale") }.isFailure)
            publish()
            publish()
            db.rawQuery("SELECT passages FROM prose_editions",null).use {
                check(it.moveToFirst() && it.getInt(0)==1 && !it.moveToNext())
            }
            db.execSQL("""INSERT INTO prose_edits(source_sha,language,parent,revision,address,original,english,created)
                VALUES(?,'ja',?,?,?,'朝','Dawn',0)""",arrayOf(source,draft,revision,address))
            check(runCatching { publish() }.isFailure)
            check(NexusProseReview.epoch(db,source,"ko")==0L)
            check(NexusProseReview.epoch(db,source,"ja")>0L)
        }
    }
}
