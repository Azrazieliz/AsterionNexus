package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase

/** In-memory schema fixture: no remote or owner material is needed. */
object NexusEpubRangeProofFixture {
    fun verify(){
        SQLiteDatabase.create(null).use { db->
            NexusEpubSourceSlices.install(db)
            val member="0".repeat(64)
            db.execSQL("""INSERT INTO epub_source_parts(source_sha,run,scope,part,total,exact_name,bytes,crc,member_sha)
                VALUES('book','edition','current',1,3,'chapter.xhtml',22,99,?)""",arrayOf(member))
            fun lookup(source:String="book",revision:String="edition",account:String="current",index:Int=1)=
                NexusEpubSourceSlices.selected(db,source,revision,account,index)
            check(lookup()?.sha==member)
            check(lookup(source="different")==null)
            check(lookup(revision="stale")==null)
            check(lookup(account="changed")==null)
            check(lookup(index=2)==null)
            db.execSQL("UPDATE epub_source_parts SET total=1")
            check(runCatching { lookup() }.isFailure)
        }
    }
}
