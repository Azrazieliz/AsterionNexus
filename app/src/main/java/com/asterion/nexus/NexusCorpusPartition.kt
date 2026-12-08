package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import org.asterion.runtime.NexusCorpusClient
import org.asterion.runtime.NexusCorpusStore
import org.json.JSONObject
import org.json.JSONArray
import java.io.IOException
import java.util.ArrayDeque

/** An independent host-side gate over the native store's exact admitted
 * asset pages. It cannot grant rights or produce qualification evidence.
 * Explicit protected work/identity/session groups also protect duplicate
 * content and the entire recorded source/derivative connected component.
 * Unknown source group evidence remains unknown, never a generated label. */
internal object NexusCorpusPartition {
    private val P=NexusCorpusProtocol
    private const val MAX_COMPONENT=1_000_000
    private var lastAudit:String?=null
    private fun keys(e:JSONObject):Set<String>{
        val out=HashSet<String>()
        val groups=e.optJSONArray("groups")
        if(groups!=null)for(i in 0 until groups.length()){
            val value=groups.opt(i)
            if(value is String&&value.isNotBlank())out.add(value)
        }
        val work=e.optJSONObject("provenance")?.optString("sourceWork")
        if(!work.isNullOrBlank())out.add(work)
        return out
    }
    private fun protectedKeys(a:JSONArray):Set<String>{
        val values=HashSet<String>()
        for(i in 0 until a.length()){
            val key=a.opt(i)
            P.require(key is String&&key.isNotBlank(),"SCHEMA","Protected groups must be explicit nonempty identifiers")
            values.add(key as String)
        }
        return values
    }
    private fun relationRevision(db:SQLiteDatabase):String=
        db.rawQuery("SELECT COUNT(*),COALESCE(MAX(created_at),0) FROM content_relations",null).use{
            it.moveToFirst();it.getLong(0).toString()+":"+it.getLong(1)
        }
    @Synchronized fun audit(c:Context,client:NexusCorpusClient,store:NexusCorpusStore,frontiers:JSONObject,
                            protected:JSONArray,signal:CancellationSignal){
        signal.throwIfCanceled()
        val excluded=protectedKeys(protected)
        val generation=NexusCorpusEvidence.generation()
        NexusRegistry(c).corpusReadDatabase().use{registry->
            if(android.os.Build.VERSION.SDK_INT>=35)registry.beginTransactionReadOnly()
            else registry.beginTransactionNonExclusive()
            try{
                val relation=relationRevision(registry)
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
                val fingerprint=P.digest(JSONObject().put("admissions",admissions)
                    .put("protected",JSONArray(excluded.sorted())).put("evidenceGeneration",generation).put("relations",relation))
                if(lastAudit==fingerprint)return
                NexusCorpusEvidence.Reader(c).use{evidence->
                    val blocked=HashSet<String>()
                    val pending=ArrayDeque<String>()
                    fun protect(sha:String){
                        P.require(P.sha.matches(sha),"INTEGRITY","Invalid content relation identity")
                        if(blocked.add(sha)){
                            P.require(blocked.size<=MAX_COMPONENT,"RESOURCE","Independent evidence component exceeds audit bound")
                            pending.addLast(sha)
                        }
                    }
                    if(excluded.isNotEmpty()){
                        evidence.forEach{sha,assertion->
                            signal.throwIfCanceled()
                            if(keys(assertion).any{it in excluded}||sha in excluded)protect(sha)
                        }
                        // A protected explicit SHA can also identify an
                        // original without a previously imported assertion.
                        excluded.filter{P.sha.matches(it)}.forEach(::protect)
                        while(pending.isNotEmpty()){
                            signal.throwIfCanceled()
                            val sha=pending.removeFirst()
                            registry.rawQuery("SELECT source_sha FROM content_relations WHERE output_sha=? UNION SELECT output_sha FROM content_relations WHERE source_sha=?",arrayOf(sha,sha)).use{rows->
                                while(rows.moveToNext())protect(rows.getString(0))
                            }
                        }
                    }
                    for(name in admissions.keys()){
                        val a=admissions.getJSONObject(name)
                        val count=a.getLong("count")
                        var first=0L
                        while(first<count){
                            signal.throwIfCanceled()
                            val rows=store.selectedAssets(a.getString("inventory"),a.getString("snapshot"),first,minOf(64L,count-first).toInt())
                            P.require(rows.length()>0,"INTEGRITY","Native selected evidence frontier has a hole")
                            for(i in 0 until rows.length()){
                                val asset=rows.getJSONObject(i)
                                val groups=asset.optJSONArray("groups")
                                val work=asset.optJSONObject("provenance")?.optString("sourceWork")
                                val sha=asset.getString("originalSha256")
                                P.require(groups!=null&&groups.length()>0&&!work.isNullOrBlank(),
                                    "INCOMPLETE","Actual source work and identity/session groups are required for independent acquisition partition")
                                for(j in 0 until checkNotNull(groups).length()){
                                    val group=groups.opt(j)
                                    P.require(group is String&&group.isNotBlank(),"SCHEMA","Invalid source group")
                                }
                                NexusCorpusEvidence.checkPinned(evidence,asset)
                                P.require(sha !in blocked&&sha !in excluded&&keys(asset).none{it in excluded},
                                    "PERMISSION","Construction population overlaps protected source, identity, work or derivative evidence")
                            }
                            first=Math.addExact(first,rows.length().toLong())
                        }
                    }
                }
                P.require(generation==NexusCorpusEvidence.generation(),"STALE","Source assertions changed during partition audit")
                lastAudit=fingerprint
            }finally{registry.endTransaction()}
        }
    }
}
