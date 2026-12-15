package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase

/** In-memory fixture for the actual Storage and integrity chooser SQL. */
object NexusStorageChoiceFixture {
    fun verify(){
        val sha="ab".repeat(32)
        val md5="cd".repeat(16)
        SQLiteDatabase.create(null).use { db->
            db.execSQL("""CREATE TABLE remote_locations(account TEXT,fs_id INTEGER,path TEXT,bytes INTEGER,
                remote_md5 TEXT,sha256 TEXT,pinned INTEGER,verified_at INTEGER,PRIMARY KEY(account,fs_id))""")
            db.execSQL("CREATE TABLE remote_content_proofs(account TEXT,fs_id INTEGER,sha256 TEXT,bytes INTEGER,md5 TEXT)")
            db.execSQL("CREATE TABLE local_evictions(account TEXT,fs_id INTEGER,sha256 TEXT,bytes INTEGER,remote_md5 TEXT,state TEXT)")
            for(scope in listOf("disconnected","a","b"))for(id in 1..125){
                db.execSQL("INSERT INTO remote_locations VALUES(?,?,?,33,?,?,0,?)",
                    arrayOf(scope,id,"/copy-$id",md5,sha,126-id))
                if(id<125)db.execSQL("INSERT INTO remote_content_proofs VALUES(?,?,?,33,?)",arrayOf(scope,id,sha,md5))
            }
            db.execSQL("INSERT INTO local_evictions VALUES('a',125,?,33,?,'EVICTED')",arrayOf(sha,md5))
            db.execSQL("UPDATE remote_content_proofs SET bytes=22 WHERE fs_id=6")
            db.execSQL("UPDATE remote_locations SET remote_md5='invalid' WHERE fs_id=7")
            fun page(anchor:NexusRegistry.RemoteLocation?=null,back:Boolean=false,release:Boolean=false)=
                NexusRegistry.storageChoices(db,sha,33L,setOf("b","a"),release,anchor,back,21)
            val first=page().take(20)
            val second=page(first.last()).take(20)
            check(page(second.first(),back=true).take(20).reversed().map{it.fsId}==first.map{it.fsId})
            val all=mutableListOf<NexusRegistry.RemoteLocation>()
            while(true){
                val batch=page(all.lastOrNull())
                all.addAll(batch.take(20))
                if(batch.size<=20)break
                check(all.size<250)
            }
            check(all.size==245 && all.none{it.account=="disconnected" || it.fsId in 6L..7L})
            check(all.distinctBy{it.account to it.fsId}.size==245)
            check(all[122].account=="a" && all[122].fsId==125L && all[123].account=="b")
            check(page(all[123],back=true).first().fsId==125L)
            check(page(release=true).any{it.fsId==6L}) // requires a fresh readback; not a restore proof
        }
    }
}
