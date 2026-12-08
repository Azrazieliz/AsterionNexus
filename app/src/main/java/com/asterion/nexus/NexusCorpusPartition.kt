package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.CancellationSignal
import org.asterion.runtime.NexusCorpusClient
import org.asterion.runtime.NexusCorpusStore
import org.json.JSONObject
import org.json.JSONArray

/** Independent partition audit of exact native admitted asset pages. Both
 * duplicate bytes and the complete transitive group/work/derivative graph
 * are protected. Durable scratch contains only identifiers and cursors,
 * never media or authority grants; interruption cannot certify a partial audit. */
internal object NexusCorpusPartition {
    private val P=NexusCorpusProtocol
    private class AuditDb(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-partition-audit-v2.sqlite",null,1){
        override fun onConfigure(db:SQLiteDatabase){db.setForeignKeyConstraintsEnabled(true)}
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE audits(id TEXT PRIMARY KEY,complete INTEGER NOT NULL DEFAULT 0,admission INTEGER NOT NULL DEFAULT 0,ordinal INTEGER NOT NULL DEFAULT 0,updated INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE nodes(audit TEXT NOT NULL REFERENCES audits(id) ON DELETE CASCADE,kind TEXT NOT NULL,value TEXT NOT NULL,processed INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(audit,kind,value))")
            db.execSQL("CREATE INDEX node_frontier ON nodes(audit,processed,kind,value)")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){}
    }
    data class Stamp(val evidence:String,val relations:String)
    private fun protectedKeys(a:JSONArray):Set<String>{
        val values=HashSet<String>()
        for(i in 0 until a.length()){
            val key=a.opt(i)
            P.require(key is String&&key.isNotBlank(),"SCHEMA","Protected groups must be explicit nonempty identifiers")
            values.add(key as String)
        }
        return values
    }
    private fun relationRevision(db:SQLiteDatabase):String{
        fun version(table:String)=db.rawQuery("SELECT COUNT(*),COALESCE(MAX(created_at),0) FROM "+table,null).use{
            it.moveToFirst();it.getLong(0).toString()+":"+it.getLong(1)
        }
        return version("content_relations")+":"+
            if(NexusCorpusEvidence.pdfReceiptsAvailable(db))version("pdf_source_receipts") else "none"
    }
    fun assertCurrent(c:Context,stamp:Stamp){
        P.require(NexusCorpusEvidence.revision(c)==stamp.evidence,"STALE","Owner source assertions changed after partition audit")
        NexusRegistry(c).corpusReadDatabase().use{registry->
            P.require(relationRevision(registry)==stamp.relations,"STALE","Source derivative graph changed after partition audit")
        }
    }
    private fun transaction(db:SQLiteDatabase,action:()->Unit){
        db.beginTransactionNonExclusive()
        try{action();db.setTransactionSuccessful()}finally{db.endTransaction()}
    }
    private fun neighbors(registry:SQLiteDatabase,shas:List<String>,receive:(String)->Unit){
        if(shas.isEmpty())return
        val marks=shas.joinToString(","){"?"}
        fun edges(table:String){
            registry.rawQuery("SELECT source_sha FROM "+table+" WHERE output_sha IN ("+marks+") UNION SELECT output_sha FROM "+table+" WHERE source_sha IN ("+marks+")",(shas+shas).toTypedArray()).use{
                while(it.moveToNext())receive(it.getString(0))
            }
        }
        edges("content_relations")
        if(NexusCorpusEvidence.pdfReceiptsAvailable(registry))edges("pdf_source_receipts")
    }
    private fun intersects(db:SQLiteDatabase,id:String,kind:String,values:Collection<String>):Boolean{
        return values.chunked(128).any{batch->
            db.rawQuery("SELECT 1 FROM nodes WHERE audit=? AND kind=? AND value IN ("+batch.joinToString(","){"?"}+") LIMIT 1",
                (listOf(id,kind)+batch).toTypedArray()).use{it.moveToFirst()}
        }
    }
    @Synchronized fun audit(c:Context,client:NexusCorpusClient,store:NexusCorpusStore,frontiers:JSONObject,
                            protected:JSONArray,signal:CancellationSignal):Stamp{
        signal.throwIfCanceled()
        val excluded=protectedKeys(protected)
        val admissions=JSONObject()
        for(name in frontiers.keys()){
            val f=frontiers.getJSONObject(name)
            val inventory=f.getJSONObject("inventory").getString("inventoryId")
            val snapshot=f.getString("snapshotId")
            val admitted=store.requireObservedAdmission(client,inventory,snapshot)
            P.require(admitted.getString("digest")==f.getJSONObject("admission").getString("digest"),
                "STALE","Independent partition source admission changed")
            admissions.put(name,JSONObject().put("inventory",inventory).put("snapshot",snapshot)
                .put("digest",admitted.getString("digest")).put("count",admitted.getLong("count")))
        }
        val stamp=NexusRegistry(c).corpusReadDatabase().use{registry->
            if(android.os.Build.VERSION.SDK_INT>=35)registry.beginTransactionReadOnly()
            else registry.beginTransactionNonExclusive()
            try{
                NexusCorpusEvidence.Reader(c).use{evidence->
                    val pinned=Stamp(evidence.revision,relationRevision(registry))
                    val id=P.digest(JSONObject().put("admissions",admissions)
                        .put("protected",JSONArray(excluded.sorted())).put("evidenceRevision",pinned.evidence)
                        .put("relations",pinned.relations))
                    AuditDb(c).use{helper->
                        val db=helper.writableDatabase
                        var checks=0
                        fun protect(kind:String,value:String){
                            signal.throwIfCanceled()
                            if(kind=="sha")P.require(P.sha.matches(value),"INTEGRITY","Invalid content relation identity")
                            if(++checks%256==0)P.require(c.filesDir.usableSpace>64L*1024*1024,"RESOURCE","Independent evidence audit storage unavailable")
                            db.execSQL("INSERT OR IGNORE INTO nodes(audit,kind,value) VALUES(?,?,?)",arrayOf(id,kind,value))
                        }
                        transaction(db){
                            db.execSQL("INSERT OR IGNORE INTO audits(id,updated) VALUES(?,?)",arrayOf(id,System.currentTimeMillis()))
                            val complete=db.rawQuery("SELECT complete FROM audits WHERE id=?",arrayOf(id)).use{it.moveToFirst();it.getInt(0)!=0}
                            if(!complete)for(key in excluded){
                                protect("key",key)
                                if(P.sha.matches(key))protect("sha",key)
                            }
                        }
                        val progress=db.rawQuery("SELECT complete,admission,ordinal FROM audits WHERE id=?",arrayOf(id)).use{
                            check(it.moveToFirst());Triple(it.getInt(0)!=0,it.getInt(1),it.getLong(2))
                        }
                        if(!progress.first){
                            // Every connected protected identity expands to
                            // all its work/session groups, then every asset in
                            // those groups. Each committed batch is resumable.
                            while(true){
                                signal.throwIfCanceled()
                                val nodes=db.rawQuery("SELECT kind,value FROM nodes WHERE audit=? AND processed=0 ORDER BY kind,value LIMIT 64",arrayOf(id)).use{rows->
                                    buildList{while(rows.moveToNext())add(rows.getString(0) to rows.getString(1))}
                                }
                                if(nodes.isEmpty())break
                                val keys=nodes.filter{it.first=="key"}.map{it.second}
                                val shas=nodes.filter{it.first=="sha"}.map{it.second}
                                transaction(db){
                                    evidence.shasForKeys(keys){protect("sha",it)}
                                    evidence.keysForShas(shas){protect("key",it)}
                                    neighbors(registry,shas){protect("sha",it)}
                                    for(node in nodes)db.execSQL("UPDATE nodes SET processed=1 WHERE audit=? AND kind=? AND value=?",arrayOf(id,node.first,node.second))
                                    db.execSQL("UPDATE audits SET updated=? WHERE id=?",arrayOf(System.currentTimeMillis(),id))
                                }
                            }
                            val names=admissions.keys().asSequence().sorted().toList()
                            for(index in progress.second until names.size){
                                val a=admissions.getJSONObject(names[index])
                                val count=a.getLong("count")
                                var first=if(index==progress.second)progress.third else 0L
                                while(first<count){
                                    signal.throwIfCanceled()
                                    val rows=store.selectedAssets(a.getString("inventory"),a.getString("snapshot"),first,minOf(64L,count-first).toInt())
                                    P.require(rows.length()>0&&rows.length().toLong()<=count-first,"INTEGRITY","Native selected evidence frontier has a hole")
                                    val hashes=HashSet<String>();val keys=HashSet<String>()
                                    for(i in 0 until rows.length()){
                                        signal.throwIfCanceled()
                                        val asset=rows.getJSONObject(i)
                                        val groups=asset.optJSONArray("groups")
                                        val work=asset.optJSONObject("provenance")?.optString("sourceWork")
                                        P.require(groups!=null&&groups.length()>0&&!work.isNullOrBlank(),
                                            "INCOMPLETE","Actual source work and identity/session groups are required for independent acquisition partition")
                                        for(j in 0 until checkNotNull(groups).length()){
                                            val group=groups.opt(j)
                                            P.require(group is String&&group.isNotBlank(),"SCHEMA","Invalid source group")
                                        }
                                        NexusCorpusEvidence.checkPinned(evidence,asset)
                                        hashes.add(asset.getString("originalSha256"));keys.addAll(NexusCorpusEvidence.groupingKeys(asset))
                                    }
                                    P.require(!intersects(db,id,"sha",hashes)&&!intersects(db,id,"key",keys),
                                        "PERMISSION","Construction population overlaps protected source, identity, work or derivative evidence")
                                    first=Math.addExact(first,rows.length().toLong())
                                    db.execSQL("UPDATE audits SET admission=?,ordinal=?,updated=? WHERE id=?",
                                        arrayOf(index,first,System.currentTimeMillis(),id))
                                }
                                db.execSQL("UPDATE audits SET admission=?,ordinal=0,updated=? WHERE id=?",arrayOf(index+1,System.currentTimeMillis(),id))
                            }
                            signal.throwIfCanceled()
                            transaction(db){
                                db.execSQL("UPDATE audits SET complete=1,updated=? WHERE id=?",arrayOf(System.currentTimeMillis(),id))
                                db.execSQL("DELETE FROM nodes WHERE audit=?",arrayOf(id))
                            }
                        }
                    }
                    pinned
                }
            }finally{registry.endTransaction()}
        }
        assertCurrent(c,stamp)
        return stamp
    }
}
