package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import com.openlocal.office.core.FgFilenameSearch
import java.io.File

/** In-memory owner-selection fixture. No account, provider or owner originals. */
object NexusOfflinePinFixture {
    fun verify(){
        val hash="ac".repeat(32)
        val digest="ab".repeat(16)
        SQLiteDatabase.create(null).use{db->
            db.setCustomScalarFunction("nexus_fold_name"){FgFilenameSearch.fold(it)}
            db.execSQL("""CREATE TABLE remote_locations(account TEXT,fs_id INTEGER,path TEXT,bytes INTEGER,
                remote_md5 TEXT,sha256 TEXT,pinned INTEGER,verified_at INTEGER,PRIMARY KEY(account,fs_id))""")
            db.execSQL("CREATE TABLE originals(sha256 TEXT,byte_length INTEGER)")
            db.execSQL("CREATE TABLE locations(id INTEGER,sha256 TEXT,source_kind TEXT,account_key TEXT,origin_key TEXT)")
            db.execSQL("INSERT INTO originals VALUES(?,11)",arrayOf(hash))
            for(scope in listOf("a","b"))for(id in 1..117){
                db.execSQL("INSERT INTO remote_locations VALUES(?,?,?,11,?,?,1,?)",
                    arrayOf(scope,id,"/Été/Ａ $id.pdf",digest,hash,id%3))
            }
            val key=NexusOfflinePins.origin("b",103)
            db.execSQL("INSERT INTO locations VALUES(101,?,'terabox','b',?)",arrayOf(hash,key))
            db.execSQL("INSERT INTO locations VALUES(102,?,'terabox','a',?)",arrayOf(hash,key))
            val local=NexusRegistry.Item(101,hash,"A 103.pdf","application/pdf","terabox","b",11)
            val unrelated=NexusRegistry.Item(102,hash,"A 103.pdf","application/pdf","terabox","a",11)
            check(NexusOfflinePins.exactDownload(db,unrelated)==null)
            val selected=checkNotNull(NexusOfflinePins.exactDownload(db,local))
            check(selected.fsId==103L&&selected.account=="b")
            var page=NexusOfflinePins.page(db,"été/a ",null,false,64)
            val seen=mutableSetOf<Pair<String,Long>>()
            while(true){
                for(row in page.rows)check(seen.add(row.account to row.fsId))
                if(!page.next)break
                val next=NexusOfflinePins.page(db,"été/a ",page.rows.last(),false,64)
                val reverse=NexusOfflinePins.page(db,"été/a ",next.rows.first(),true,64)
                check(reverse.rows.size==page.rows.size&&reverse.rows.zip(page.rows).all{NexusOfflinePins.same(it.first,it.second)})
                page=next
            }
            check(seen.size==234)
            val bytes=NexusOriginalStore.VerifiedFile(hash,11,File("not-opened"),false)
            fun accept(prior:NexusRegistry.RemoteLocation,stop:Boolean){
                db.beginTransaction()
                try{
                    NexusOfflinePins.Approval("b",103,selected.path,digest,prior,null){stop}.record(db,bytes)
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
            }
            check(runCatching{accept(selected,true)}.isFailure)
            check(NexusOfflinePins.same(selected,NexusOfflinePins.exactDownload(db,local)))
            accept(selected,false)
            check(!NexusOfflinePins.unpin(db,selected))
            val current=checkNotNull(NexusOfflinePins.exactDownload(db,local))
            check(current.verifiedAt>selected.verifiedAt&&NexusOfflinePins.unpin(db,current))
            check(!NexusOfflinePins.unpin(db,current))
            check(runCatching{accept(current,false)}.isFailure)
            check(NexusOfflinePins.exactDownload(db,local)==null)
        }
    }
}
