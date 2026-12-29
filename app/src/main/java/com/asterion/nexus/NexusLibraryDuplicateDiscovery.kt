package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.SystemClock
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.io.InterruptedIOException
import org.json.JSONObject

/**
 * Independent exact-copy discovery for all nonvisual originals, including a
 * nonvisual file whose bytes match an image. Catalogue checksums are candidate
 * evidence only. Full original hash verification is paid only for a matching
 * candidate without an already qualified proof, and never retains its bytes.
 * One stable work row per exact pair prevents repeated verification, including
 * after catalogue regeneration. Stops and outages preserve pending work.
 */
internal object NexusLibraryDuplicateDiscovery {
    data class Slice(val more:Boolean,val retryAt:Long=0)
    private data class Edge(val generation:Int,val revision:Long,val path:String,val policy:String)
    private data class Member(val path:String,val id:Long,val bytes:Long,val modified:Long,val md5:String) {
        fun json()=JSONObject().put("path",path).put("id",id).put("bytes",bytes)
            .put("modified",modified).put("md5",md5)
        fun uri(account:String)=FgTeraboxDocumentsProvider.uriForAccountVersion(account,path,bytes,id.toString(),modified,md5)
        fun matches(remote:NexusCloudOperations.Remote)=remote.path==path&&remote.fsId==id&&remote.bytes==bytes&&remote.md5==md5
        companion object {
            fun from(row:FgTeraboxSearchIndex.HomeMedia)=Member(row.path,row.objectId.toLong(),row.size,row.modified,row.checksum)
            fun from(row:JSONObject)=Member(row.getString("path"),row.getLong("id"),row.getLong("bytes"),
                row.getLong("modified"),row.getString("md5"))
        }
    }
    private data class PairWork(val key:String,val donor:Member,val keeper:Member)
    private class Store(c:Context):SQLiteOpenHelper(c,"nexus_library_duplicate_discovery.sqlite",null,1) {
        override fun onCreate(db:SQLiteDatabase) {
            db.execSQL("CREATE TABLE frontier(account TEXT PRIMARY KEY,generation INTEGER NOT NULL,revision INTEGER NOT NULL,path TEXT NOT NULL,policy TEXT NOT NULL)")
            db.execSQL("CREATE TABLE work(account TEXT NOT NULL,work_key TEXT NOT NULL,donor TEXT NOT NULL,keeper TEXT NOT NULL,state TEXT NOT NULL DEFAULT 'pending',retry INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(account,work_key))")
            db.execSQL("CREATE INDEX work_ready ON work(account,state,retry,work_key)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unknown duplicate discovery schema")
        fun edge(account:String,generation:Int,policy:String):Edge=readableDatabase.rawQuery(
            "SELECT generation,revision,path,policy FROM frontier WHERE account=?",arrayOf(account)).use{
            if(it.moveToFirst()&&it.getInt(0)==generation&&it.getString(3)==policy)
                Edge(generation,it.getLong(1),it.getString(2),policy) else Edge(generation,0,"",policy)
        }
        fun advance(account:String,edge:Edge,pairs:List<PairWork>,current:()->Boolean) {
            val db=writableDatabase
            db.beginTransaction()
            try {
                for(pair in pairs){
                    val v=ContentValues().apply{
                        put("account",account);put("work_key",pair.key);put("donor",pair.donor.json().toString());put("keeper",pair.keeper.json().toString())
                    }
                    db.insertWithOnConflict("work",null,v,SQLiteDatabase.CONFLICT_IGNORE)
                    // A previously absent/suspect catalogue member may now
                    // reappear with precisely the same original revision.
                    db.execSQL("UPDATE work SET state='pending',retry=0 WHERE account=? AND work_key=? AND state='retired'",
                        arrayOf(account,pair.key))
                }
                check(current())
                val v=ContentValues().apply{put("account",account);put("generation",edge.generation);put("revision",edge.revision);put("path",edge.path);put("policy",edge.policy)}
                db.insertWithOnConflict("frontier",null,v,SQLiteDatabase.CONFLICT_REPLACE)
                db.setTransactionSuccessful()
            } finally {db.endTransaction()}
        }
        fun next(account:String,now:Long):PairWork?=readableDatabase.rawQuery(
            "SELECT work_key,donor,keeper FROM work WHERE account=? AND state='pending' AND retry<=? ORDER BY retry,work_key LIMIT 1",
            arrayOf(account,now.toString())).use{
            if(!it.moveToFirst())null else PairWork(it.getString(0),Member.from(JSONObject(it.getString(1))),Member.from(JSONObject(it.getString(2))))
        }
        fun finish(account:String,job:PairWork,state:String,retry:Long=0) {
            writableDatabase.update("work",ContentValues().apply{put("state",state);put("retry",retry)},
                "account=? AND work_key=?",arrayOf(account,job.key))
        }
        fun earliest(account:String):Long?=readableDatabase.rawQuery(
            "SELECT MIN(retry) FROM work WHERE account=? AND state='pending'",arrayOf(account)).use{
            if(it.moveToFirst()&&!it.isNull(0))it.getLong(0) else null
        }
    }

    private fun pair(a:Member,b:Member):PairWork {
        require(a.id>0&&b.id>0&&a.id!=b.id&&a.path!=b.path&&a.bytes==b.bytes&&a.md5==b.md5)
        val donor=if(a.id>b.id)a else b
        val keeper=if(a.id>b.id)b else a
        // Exact version, not a heuristic age judgment; direction remains stable.
        val key=java.security.MessageDigest.getInstance("SHA-256")
            .digest(JSONObject().put("donor",donor.json()).put("keeper",keeper.json()).toString().toByteArray(Charsets.UTF_8))
            .joinToString(""){"%02x".format(it.toInt() and 255)}
        return PairWork(key,donor,keeper)
    }

    /** Caller holds the live Core automation generation and checked accounts.
     * Each account gets bounded local metadata work and one ready pair per
     * slice. A failed pair backs off without blocking other originals. */
    @Synchronized fun run(c:Context,accounts:List<String>,keepGoing:()->Boolean,excluded:(String)->List<String>):Slice {
        val registry=NexusRegistry(c)
        val ticket=com.azrael.pixivdumpsync.AppPower.ticket(c)
        fun active()=keepGoing()&&!Thread.currentThread().isInterrupted&&com.azrael.pixivdumpsync.AppPower.current(c,ticket)
        var more=false
        var retryAt=0L
        fun retry(value:Long){if(value>0)retryAt=if(retryAt==0L)value else minOf(retryAt,value)}
        Store(c).use{store->
            for(account in accounts){
                if(!active())break
                try {
                    val client=FgTeraboxClient.forScope(c,account)
                    client.requireScope(account)
                    val blocked=excluded(account)
                    val policy=org.json.JSONArray(blocked).toString()
                    fun allowed(member:Member,roots:List<String>)=roots.none{root->
                        root=="/"||member.path==root||member.path.startsWith(root.trimEnd('/')+"/")
                    }&&!member.path.startsWith("/Asterion Learning/")&&
                        member.path.split('/').none{it=="Nexus publishing"}
                    FgTeraboxSearchIndex(c,client,account,null).use{index->
                        val frontier=index.artworkIntakeFrontier()
                        if(frontier.generation<=0)return@use
                        var edge=store.edge(account,frontier.generation,policy)
                        val deadline=SystemClock.elapsedRealtime()+5000L
                        var exhausted=false
                        do {
                            val page=index.duplicateMetadataPage(frontier.generation,edge.revision,edge.path,1024)
                            val pairs=ArrayList<PairWork>()
                            for(entry in page){
                                if(!active())throw InterruptedIOException("Duplicate discovery paused")
                                val source=Member.from(entry.source.media)
                                val peerPath=entry.peerPath?:continue
                                val peer=Member(peerPath,entry.peerId,source.bytes,entry.peerModified,source.md5)
                                if(allowed(source,blocked)&&allowed(peer,blocked))pairs.add(pair(source,peer))
                            }
                            if(page.isNotEmpty()){
                                val tail=page.last().source
                                edge=Edge(frontier.generation,tail.revision,tail.media.path,policy)
                                store.advance(account,edge,pairs,::active)
                            }
                            exhausted=page.size<1024
                        }while(!exhausted&&active()&&SystemClock.elapsedRealtime()<deadline)
                        more=more||!exhausted
                        val work=store.next(account,System.currentTimeMillis())
                        if(work!=null&&active()){
                            fun current(member:Member)=index.duplicateMemberCurrent(frontier.generation,member.path,member.id,
                                member.bytes,member.modified,member.md5)
                            try {
                                val livePolicy=excluded(account)
                                if(!allowed(work.donor,livePolicy)||!allowed(work.keeper,livePolicy)){
                                    store.finish(account,work,"retired")
                                }else if(!current(work.donor)||!current(work.keeper)){
                                    // Ineligible indexed candidate only, never
                                    // an original deletion or taste judgement.
                                    if(frontier.complete)store.finish(account,work,"retired")
                                    else store.finish(account,work,"pending",System.currentTimeMillis()+15*60_000L)
                                }else{
                                    fun verify(member:Member):String {
                                        if(!active())throw InterruptedIOException("Duplicate verification paused")
                                        val uri=member.uri(account)
                                        val selected=NexusCloudIdentity.selected(c,uri)
                                        check(member.matches(selected)&&selected.account==account)
                                        val retained=registry.remote(account,member.id)?.takeIf{
                                            it.path==member.path&&it.length==member.bytes&&it.md5==member.md5&&registry.hasVerifiedCloudLocation(it)
                                        }?.sha256
                                        return retained?:NexusCloudIdentity.verifySelected(c,uri,member.path.substringAfterLast('/'),
                                            FgTeraboxClient.mime(member.path),selected,{!active()}){_,_->}.sha256
                                    }
                                    val keeperSha=verify(work.keeper)
                                    val donorSha=verify(work.donor)
                                    if(!active())throw InterruptedIOException("Duplicate verification paused")
                                    if(keeperSha!=donorSha){
                                        // Independent hashes disagree; MD5 and
                                        // byte length never imply equivalence.
                                        store.finish(account,work,"different")
                                    }else{
                                        val keeperNow=NexusCloudIdentity.selected(c,work.keeper.uri(account))
                                        val donorNow=NexusCloudIdentity.selected(c,work.donor.uri(account))
                                        val finalPolicy=excluded(account)
                                        check(work.keeper.matches(keeperNow)&&work.donor.matches(donorNow)&&active()&&
                                            allowed(work.keeper,finalPolicy)&&allowed(work.donor,finalPolicy))
                                        check(registry.hasVerifiedCloudLocation(account,work.keeper.id,work.keeper.path,
                                            work.keeper.bytes,work.keeper.md5,keeperSha)&&
                                            registry.hasVerifiedCloudLocation(account,work.donor.id,work.donor.path,
                                                work.donor.bytes,work.donor.md5,donorSha))
                                        // Stable exact pair; existing alternate
                                        // review/dismissal cannot be overwritten.
                                        val reason="Verified exact duplicate: ${work.keeper.path} · SHA-256 $keeperSha · pair ${work.key} · both originals preserved"
                                        if(registry.noteVerifiedDuplicateReview(account,work.donor.path,work.donor.id,work.donor.bytes,
                                            work.donor.md5,donorSha,work.keeper.path,work.keeper.id,work.keeper.md5,reason){active()})
                                            store.finish(account,work,"reviewed")
                                        else store.finish(account,work,"pending",System.currentTimeMillis()+24*60*60_000L)
                                    }
                                }
                            }catch(failure:Exception){
                                if(!active()||failure is InterruptedException)throw failure
                                val until=(failure as? com.openlocal.office.core.FgProviderRateGate.RateLimitedException)?.retryAtMs
                                store.finish(account,work,"pending",maxOf(System.currentTimeMillis()+15*60_000L,until?:0L))
                            }
                        }
                        val next=store.earliest(account)
                        if(next!=null){
                            if(next<=System.currentTimeMillis())more=true else retry(next)
                        }
                    }
                }catch(failure:Exception){
                    if(!active()||failure is InterruptedException)break
                    retry(System.currentTimeMillis()+15*60_000L)
                }
            }
        }
        return Slice(active()&&more,if(active())retryAt else 0)
    }
}
