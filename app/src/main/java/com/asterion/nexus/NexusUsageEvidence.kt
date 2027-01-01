package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.SystemClock
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors

/** Actual local owner-interface interactions, not ratings. A direct
 * selection, progress, replay or repeated visit can mean inspection,
 * reference gathering, correction or enjoyment. This ledger never calls
 * rating/statement ingress merely because a viewer was opened. */
internal object NexusUsageEvidence {
    private val digest=Regex("[0-9a-f]{64}")
    private val surfaces=setOf("image","book","video","audio","document","archive","game-package","model")
    private val actions=setOf("choose","view-interaction","advance","seek","replay","play","progress","finish")
    private val writer=Executors.newSingleThreadExecutor{r->Thread(r,"nexus-local-usage").apply{isDaemon=true}}
    private val stampGuard=Any()
    private val recent=object:LinkedHashMap<String,Long>(64,.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<String,Long>?)=size>512
    }
    private fun hash(value:String)=MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString(""){"%02x".format(it)}
    @JvmStatic fun session():String=UUID.randomUUID().toString()
    private data class Ref(val key:String,val sha:String?,val account:String?,val id:Long,val bytes:Long,
                           val modified:Long,val md5:String?,val path:String?)
    private class Store(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus_local_usage.sqlite",null,3){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE source(key TEXT PRIMARY KEY,sha TEXT,account TEXT,id INTEGER NOT NULL,
                bytes INTEGER NOT NULL,modified INTEGER NOT NULL,md5 TEXT,path TEXT)""")
            db.execSQL("""CREATE TABLE visit(ref TEXT NOT NULL,session TEXT NOT NULL,surface TEXT NOT NULL,
                first INTEGER NOT NULL,last INTEGER NOT NULL,actions INTEGER NOT NULL DEFAULT 0,
                chosen INTEGER NOT NULL DEFAULT 0,replays INTEGER NOT NULL DEFAULT 0,
                progress INTEGER NOT NULL DEFAULT 0,last_position INTEGER NOT NULL DEFAULT -1,
                last_elapsed INTEGER NOT NULL DEFAULT -1,playing INTEGER NOT NULL DEFAULT 0,
                duration INTEGER NOT NULL DEFAULT 0,furthest INTEGER NOT NULL DEFAULT 0,finished INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(ref,session,surface)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX usage_recent ON visit(last,ref)")
            db.execSQL("CREATE INDEX usage_sha ON source(sha)")
            db.execSQL("""CREATE TABLE disposition(sha TEXT PRIMARY KEY,kind TEXT NOT NULL,stamp INTEGER NOT NULL,
                event TEXT)""")
            db.execSQL("CREATE TABLE frontier(slot TEXT PRIMARY KEY,after_key TEXT NOT NULL)")
            candidates(db);dirtySchema(db)
        }
        private fun candidates(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE IF NOT EXISTS candidate(sha TEXT PRIMARY KEY,domain TEXT NOT NULL,actions INTEGER NOT NULL,sessions INTEGER NOT NULL,last INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS candidate_order ON candidate(last DESC,sha)")
        }
        private fun dirtySchema(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE IF NOT EXISTS prepare_dirty(sha TEXT PRIMARY KEY,token TEXT NOT NULL,due INTEGER NOT NULL,touched INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS prepare_dirty_due ON prepare_dirty(due,touched DESC,sha)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            require(oldVersion in 1..2&&newVersion==3);candidates(db);dirtySchema(db)
        }
    }
    /** Exact durable invalidation, not a preference vote. A unique token
     * prevents an older preparation from acknowledging a concurrent visit,
     * custody correction, or owner judgement. Never queue unseen originals. */
    private fun dirty(db:SQLiteDatabase,sha:String,seed:Boolean=false){
        require(digest.matches(sha))
        if(seed)db.execSQL("INSERT OR IGNORE INTO prepare_dirty VALUES(?,?,0,0)",arrayOf(sha,UUID.randomUUID().toString()))
        else db.execSQL("INSERT OR REPLACE INTO prepare_dirty VALUES(?,?,0,?)",arrayOf<Any>(sha,UUID.randomUUID().toString(),System.currentTimeMillis()))
    }
    fun changed(c:Context,sha:String){
        if(!digest.matches(sha)||!c.applicationContext.getDatabasePath("nexus_local_usage.sqlite").isFile)return
        Store(c).use{h->
            val db=h.writableDatabase;db.beginTransactionNonExclusive()
            try{
                if(db.rawQuery("SELECT 1 FROM source WHERE sha=? UNION SELECT 1 FROM candidate WHERE sha=? LIMIT 1",arrayOf(sha,sha)).use{it.moveToFirst()})
                    dirty(db,sha)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    /** One bounded migration pass over retained usage, never the Library.
     * Newly committed interactions already enter the exact dirty queue. */
    private fun seed(db:SQLiteDatabase,stop:()->Boolean):Boolean{
        val after=db.rawQuery("SELECT after_key FROM frontier WHERE slot='prepare-seed'",null).use{q->
            if(q.moveToFirst())q.getString(0)else ""}
        if(after=="DONE"||stop())return false
        val rows=db.rawQuery("""SELECT sha FROM (
            SELECT sha FROM source WHERE sha IS NOT NULL AND sha>?
            UNION SELECT sha FROM candidate WHERE sha>?)
            ORDER BY sha LIMIT 96""",arrayOf(after,after)).use{q->buildList{while(q.moveToNext())add(q.getString(0))}}
        db.beginTransactionNonExclusive()
        try{
            var edge=after
            for(sha in rows){
                if(stop())break
                if(digest.matches(sha))dirty(db,sha,true)
                edge=sha
            }
            if(edge==rows.lastOrNull()||rows.isEmpty()){
                if(rows.size<96)edge="DONE"
            }
            db.execSQL("INSERT OR REPLACE INTO frontier VALUES('prepare-seed',?)",arrayOf(edge))
            db.setTransactionSuccessful()
            return edge!=after
        }finally{db.endTransaction()}
    }
    private fun exact(c:Context,uri:Uri):Ref?=runCatching{
        val local=NexusPlaybackHistory.retainedSha(c,uri)
        if(local!=null&&digest.matches(local)&&NexusRegistry(c).find(local)!=null)
            return@runCatching Ref("sha:$local",local,null,0,0,0,null,null)
        if(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY)return@runCatching null
        val file=FgTeraboxDocumentsProvider.scopedFile(uri)
        val p=FgTeraboxDocumentsProvider.revisionForUri(uri)?:return@runCatching null
        val md5=p.md5?:return@runCatching null
        require(file.path==p.path&&file.size==p.size&&p.objectId>0&&p.size>0&&p.modified>0)
        val key="cloud:"+hash(listOf(file.scope,p.objectId,p.size,p.modified,md5).joinToString(":"))
        Ref(key,null,file.scope,p.objectId,p.size,p.modified,md5,p.path)
    }.getOrNull()
    private fun exactRetainedSha(c:Context,sha:String):Ref?=
        if(digest.matches(sha)&&NexusRegistry(c).find(sha)!=null)Ref("sha:$sha",sha,null,0,0,0,null,null)else null
    private fun resolved(c:Context,r:Ref):String?{
        if(r.sha!=null)return r.sha.takeIf{digest.matches(it)&&NexusRegistry(c).find(it)!=null}
        val account=r.account?:return null
        if(!com.openlocal.office.core.FgTeraboxClient.retainedScopeActive(c,account))return null
        val reg=NexusRegistry(c);val row=reg.remote(account,r.id)?:return null
        // A verified relocation may preserve the content identity; a
        // filename, identity guess or same-size replacement cannot.
        if(row.length!=r.bytes||!row.md5.equals(r.md5,true)||!reg.hasVerifiedCloudLocation(row))return null
        return row.sha256.takeIf(digest::matches)
    }
    private fun throttle(ref:String,session:String,action:String,elapsed:Long):Boolean=synchronized(stampGuard){
        if(action !in setOf("view-interaction","advance"))return@synchronized false
        val key="$ref:$session:$action"
        val prior=recent[key]
        if(prior!=null&&elapsed>=prior&&elapsed-prior<1000L)return@synchronized true
        recent[key]=elapsed;false
    }
    /** A seek, restore, buffering pause or automatic playback never
     * becomes measured forward engagement. No time-based rating is derived. */
    internal fun naturalProgress(prior:SamplePoint?,current:SamplePoint):Long{
        if(prior==null||!prior.playing||!current.playing||prior.position<0||current.position<prior.position)return 0
        val elapsed=current.elapsed-prior.elapsed;val moved=current.position-prior.position
        return if(elapsed>0&&elapsed<=60_000L&&moved in 1..(elapsed*2L+500L))minOf(moved,elapsed)else 0L
    }
    data class SamplePoint(val position:Long,val elapsed:Long,val playing:Boolean)
    /** A meaningful interaction is an actual UI-originated selection or
     * deliberate gesture. Callers must never use this for automation,
     * restored offsets, recommendations or automatic queue progression. */
    @JvmStatic fun observe(c:Context,uri:Uri?,exactSha:String?,surface:String,action:String,session:String,
                           position:Long,duration:Long,playing:Boolean){
        if(surface !in surfaces||action !in actions||!runCatching{UUID.fromString(session).toString()==session}.getOrDefault(false))return
        // Do not block render, playback or reading with SQLite/descriptor IO.
        val app=c.applicationContext;val observed=System.currentTimeMillis();val elapsed=SystemClock.elapsedRealtime()
        val key=exactSha?:uri?.toString()?:return
        if(throttle(key,session,action,elapsed))return
        writer.execute{
            try{
                val ref=exactSha?.let{exactRetainedSha(app,it)}?:uri?.let{exact(app,it)}?:return@execute
                record(app,ref,surface,action,session,position,duration,playing,observed,elapsed)
                // No preference facts or ratings were created. The ordinary
                // agenda may ask a useful optional question after repeat use.
                NexusPreferenceEvidence.nudge(app)
            }catch(_:Exception){/* one unbound interaction cannot create evidence */}
        }
    }
    private fun record(c:Context,r:Ref,surface:String,action:String,session:String,position:Long,duration:Long,
                       playing:Boolean,observed:Long,elapsed:Long){
        Store(c).use{h->
            val db=h.writableDatabase;db.beginTransactionNonExclusive()
            try{
                db.execSQL("INSERT OR IGNORE INTO source VALUES(?,?,?,?,?,?,?,?)",arrayOf<Any?>(r.key,r.sha,r.account,r.id,r.bytes,r.modified,r.md5,r.path))
                val prior=db.rawQuery("SELECT last_position,last_elapsed,playing FROM visit WHERE ref=? AND session=? AND surface=?",
                    arrayOf(r.key,session,surface)).use{q->
                    if(q.moveToFirst())SamplePoint(q.getLong(0),q.getLong(1),q.getInt(2)!=0)else null
                }
                val playback=action=="progress"&&surface in setOf("video","audio")&&position>=0&&duration>0&&position<=duration
                val gain=if(playback)naturalProgress(prior,SamplePoint(position,elapsed,playing))else 0L
                val deliberate=action in setOf("choose","view-interaction","advance","seek","replay","play")
                val nextPosition=if(playback)position else -1L
                val nextElapsed=if(playback)elapsed else -1L
                db.execSQL("""INSERT INTO visit(ref,session,surface,first,last,actions,chosen,replays,progress,last_position,last_elapsed,playing,duration,furthest,finished)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(ref,session,surface) DO UPDATE SET
                    last=MAX(last,excluded.last),actions=actions+excluded.actions,chosen=MAX(chosen,excluded.chosen),
                    replays=replays+excluded.replays,progress=progress+excluded.progress,last_position=excluded.last_position,
                    last_elapsed=excluded.last_elapsed,playing=excluded.playing,duration=MAX(duration,excluded.duration),
                    furthest=MAX(furthest,excluded.furthest),finished=MAX(finished,excluded.finished)""",
                    arrayOf<Any>(r.key,session,surface,observed,observed,if(deliberate)1 else 0,if(action=="choose")1 else 0,
                        if(action=="replay")1 else 0,gain,nextPosition,nextElapsed,if(playback&&playing)1 else 0,
                        duration.coerceAtLeast(0L),position.coerceAtLeast(0L),if(action=="finish")1 else 0))
                // The exact alias may already have resolved since this UI
                // observation was captured. Enqueue its current exact SHA.
                if(deliberate||gain>0L||action=="finish")
                    db.rawQuery("SELECT sha FROM source WHERE key=? AND sha IS NOT NULL",arrayOf(r.key)).use{q->
                        if(q.moveToFirst())dirty(db,q.getString(0))
                    }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    data class Candidate(val sourceSha:String,val domain:String,val context:Map<String,String>,val observations:Int,
                         val distinctSessions:Int,val lastObservedAt:Long,val prompt:String,val displayName:String?=null)
    /** Deliberate repeat engagement can justify asking what it meant,
     * never inferring appreciation. Unknown identities are reconsidered
     * after ordinary verified-original intake; no extra media acquisition. */
    private fun resolvePage(c:Context,db:SQLiteDatabase,stop:()->Boolean){
        val after=db.rawQuery("SELECT after_key FROM frontier WHERE slot='identity'",null).use{q->
            if(q.moveToFirst())q.getString(0)else ""}
        val rows=db.rawQuery("""SELECT key,sha,account,id,bytes,modified,md5,path FROM source
            WHERE sha IS NULL AND account IS NOT NULL AND key>? ORDER BY key LIMIT 96""",arrayOf(after)).use{q->
            buildList{while(q.moveToNext())add(Ref(q.getString(0),q.getString(1),q.getString(2),q.getLong(3),
                q.getLong(4),q.getLong(5),q.getString(6),q.getString(7)))}}
        var edge=after
        for(row in rows){
            if(stop()||Thread.currentThread().isInterrupted)break
            val sha=resolved(c,row)
            if(sha!=null){
                db.beginTransactionNonExclusive()
                try{
                    db.execSQL("UPDATE source SET sha=? WHERE key=? AND sha IS NULL",arrayOf(sha,row.key))
                    db.rawQuery("SELECT sha FROM source WHERE key=? AND sha IS NOT NULL",arrayOf(row.key)).use{q->
                        if(q.moveToFirst())dirty(db,q.getString(0))
                    }
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
            }
            edge=row.key
        }
        if(rows.size<96&&edge==(rows.lastOrNull()?.key?:after))edge=""
        db.execSQL("INSERT OR REPLACE INTO frontier VALUES('identity',?)",arrayOf(edge))
    }
    /** A contradictory SHA for the SAME independently observed provider
     * revision is a custody correction, not a new edition or relocation.
     * Retire only affected usage-derived evidence; never a genuine rating.
     * A changed/absent revision alone leaves historical observations intact. */
    private fun reconcileBoundPage(c:Context,db:SQLiteDatabase,stop:()->Boolean):Boolean{
        val after=db.rawQuery("SELECT after_key FROM frontier WHERE slot='bound-correction'",null).use{q->if(q.moveToFirst())q.getString(0)else ""}
        val rows=db.rawQuery("""SELECT key,sha,account,id,bytes,modified,md5,path FROM source
            WHERE sha IS NOT NULL AND account IS NOT NULL AND key>? ORDER BY key LIMIT 64""",arrayOf(after)).use{q->
            buildList{while(q.moveToNext())add(Ref(q.getString(0),q.getString(1),q.getString(2),q.getLong(3),q.getLong(4),q.getLong(5),q.getString(6),q.getString(7)))}}
        val registry=NexusRegistry(c);var edge=after;var changed=false
        for(row in rows){
            if(stop()||Thread.currentThread().isInterrupted)break
            edge=row.key
            val account=row.account?:continue;val old=row.sha?:continue;val md5=row.md5?:continue
            val binding=registry.remote(account,row.id)?:continue
            if(binding.sha256==old||binding.length!=row.bytes||binding.md5!=md5||!registry.hasVerifiedCloudLocation(binding))continue
            val current=com.openlocal.office.core.FgTeraboxSearchIndex.currentExactObjectLocation(c,account,row.id,row.bytes,md5)?:continue
            if(current.path!=binding.path||current.modified!=com.openlocal.office.core.FgCloudRevision.canonicalMillis(row.modified))continue
            // Revalidate the exact competing retained content proof before
            // invalidating a mixed usage aggregate, then rebind only this
            // observation alias. All other exact source rows are preserved.
            if(registry.remote(account,row.id)?.sha256!=binding.sha256||!digest.matches(binding.sha256))continue
            val receipt="usage-source-correction:"+hash(listOf(row.key,old,binding.sha256,current.modified).joinToString(":"))
            NexusPersonalUnderstanding.retractRepresentationsForSource(c,old,"owner-usage-factual:",receipt,System.currentTimeMillis())
            db.beginTransactionNonExclusive()
            try{db.execSQL("UPDATE source SET sha=? WHERE key=? AND sha=?",arrayOf(binding.sha256,row.key,old))
                db.delete("candidate","sha=?",arrayOf(old));dirty(db,old);dirty(db,binding.sha256);db.setTransactionSuccessful()}
            finally{db.endTransaction()}
            changed=true
        }
        if(rows.size<64&&edge==(rows.lastOrNull()?.key?:after))edge=""
        db.execSQL("INSERT OR REPLACE INTO frontier VALUES('bound-correction',?)",arrayOf(edge))
        // The ordinary persistent worker will continue this independent
        // correction cursor on later wakes. Merely wrapping two different
        // source frontiers is not productive work and must not busy-loop.
        return changed
    }
    private fun currentWork(c:Context,sha:String):NexusPersonalUnderstanding.Work?{
        val registry=NexusRegistry(c);val item=registry.find(sha)?:return null
        if(!registry.localPresent(item)&&registry.exactVerifiedCloudLocation(item)?.let{
            com.openlocal.office.core.FgTeraboxClient.retainedScopeActive(c,it.account)&&registry.hasVerifiedCloudLocation(it)
        }!=true)return null
        return runCatching{NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha,true)}.getOrNull()?.takeUnless{it.domain.equals("library",true)}
    }
    /** Gallery can have committed an explicit decision before its durable
     * preference outbox runs. Never sample after even a current clear, and
     * recheck the selected opaque cloud revision before using its history. */
    private fun pendingOwnerDecision(c:Context,db:SQLiteDatabase,sha:String):Boolean{
        val registry=NexusRegistry(c)
        if(registry.selectedRatingDecisions(sha,null,0L,0L,0L,"").isNotEmpty())return true
        return db.rawQuery("SELECT account,id,bytes,modified,md5 FROM source WHERE sha=? AND account IS NOT NULL",arrayOf(sha)).use{q->
            while(q.moveToNext())if(registry.selectedRatingDecisions(null,q.getString(0),q.getLong(1),q.getLong(2),q.getLong(3),q.getString(4)).isNotEmpty())return@use true
            false
        }
    }
    private data class Row(val sha:String,val actions:Int,val sessions:Int,val last:Long)
    /** Independent preparation runs even with no Control connection. Every
     * bounded slice advances a durable source cursor; the peer never needs to
     * perform this scan or create an owner/presentation event. */
    fun advance(c:Context,stop:()->Boolean):Boolean{
        var progressed=false
        Store(c).use{h->
            val db=h.writableDatabase;resolvePage(c,db,stop)
            progressed=reconcileBoundPage(c,db,stop)||progressed
            progressed=seed(db,stop)||progressed
            data class Claim(val sha:String,val token:String)
            val claims=db.rawQuery("SELECT sha,token FROM prepare_dirty WHERE due<=? ORDER BY due,touched DESC,sha LIMIT 24",
                arrayOf(System.currentTimeMillis().toString())).use{q->buildList{while(q.moveToNext())add(Claim(q.getString(0),q.getString(1)))}}
            for(claim in claims){
                if(stop()||Thread.currentThread().isInterrupted)break
                try{
                    val row=db.rawQuery("""SELECT s.sha,SUM(v.actions),COUNT(DISTINCT v.session),MAX(v.last)
                        FROM source s JOIN visit v ON v.ref=s.key WHERE s.sha=? AND v.actions>0
                        GROUP BY s.sha HAVING COUNT(DISTINCT v.session)>1
                        AND (SUM(v.actions)>COUNT(DISTINCT v.session) OR SUM(v.progress)>0)""",arrayOf(claim.sha)).use{q->
                        if(q.moveToFirst())Row(q.getString(0),q.getInt(1),q.getInt(2),q.getLong(3))else null
                    }
                    if(row==null){
                        finish(db,claim.sha,claim.token,null)
                        progressed=true;continue
                    }
                    val w=currentWork(c,row.sha)
                    if(w==null){defer(db,claim.sha,claim.token);continue}
                    if(NexusPersonalUnderstanding.ownerRating(c,w)==null&&!pendingOwnerDecision(c,db,row.sha)){
                        // Each surface uses compatible observed quantities only.
                        // Do not count unchosen automatic plays, seeks as progress,
                        // or restored offsets. No feature represents appreciation.
                        data class Sample(val surface:String,val sessions:Int,val actions:Long,val replays:Long,val progress:Long,val duration:Long,val last:Long)
                        val samples=db.rawQuery("""SELECT v.surface,COUNT(DISTINCT v.session),SUM(v.actions),SUM(v.replays),SUM(v.progress),MAX(v.duration),MAX(v.last)
                            FROM source s JOIN visit v ON v.ref=s.key WHERE s.sha=? AND v.chosen>0 AND v.actions>0
                            GROUP BY v.surface HAVING COUNT(DISTINCT v.session)>1""",arrayOf(row.sha)).use{q->
                            buildList{while(q.moveToNext())add(Sample(q.getString(0),q.getInt(1),q.getLong(2),q.getLong(3),q.getLong(4),q.getLong(5),q.getLong(6)))}}
                        for(sample in samples){
                            if(stop())break
                            val n=sample.sessions.toDouble()
                            val values=listOf(kotlin.math.ln1p(n),kotlin.math.ln1p(sample.actions/n),kotlin.math.ln1p(sample.replays/n),
                                if(sample.duration>0)kotlin.math.ln1p(sample.progress.toDouble()/sample.duration/n) else 0.0)
                            val receipt="local-deliberate-session:"+hash(listOf(row.sha,sample.surface,sample.sessions,sample.actions,sample.replays,sample.progress,sample.duration,sample.last).joinToString(":"))
                            val r=NexusPersonalUnderstanding.Representation("owner-usage-factual:"+sample.surface,"pre-feedback-v1",row.sha,values,receipt)
                            if(NexusPersonalUnderstanding.recordExactUsageRepresentation(c,w,r,sample.last))progressed=true
                        }
                    }
                    if(stop()||Thread.currentThread().isInterrupted)break
                    val suppressed=db.rawQuery("SELECT 1 FROM disposition WHERE sha=?",arrayOf(row.sha)).use{it.moveToFirst()}
                    val eligible=!suppressed&&!NexusPersonalUnderstanding.hasConfirmedConsumption(c,row.sha)&&
                        NexusPersonalUnderstanding.ownerRating(c,w)==null&&!pendingOwnerDecision(c,db,row.sha)
                    finish(db,claim.sha,claim.token,if(eligible)row to w.domain else null)
                    progressed=true
                }catch(_:Exception){
                    if(stop())break
                    defer(db,claim.sha,claim.token)
                }
            }
        }
        return progressed
    }
    private fun defer(db:SQLiteDatabase,sha:String,token:String){
        // Device/descriptor unavailability is not a negative judgement.
        db.execSQL("UPDATE prepare_dirty SET due=? WHERE sha=? AND token=?",arrayOf<Any>(
            System.currentTimeMillis()+15*60_000L,sha,token))
    }
    private fun finish(db:SQLiteDatabase,sha:String,token:String,prepared:Pair<Row,String>?){
        db.beginTransactionNonExclusive()
        try{
            val current=db.rawQuery("SELECT 1 FROM prepare_dirty WHERE sha=? AND token=?",arrayOf(sha,token)).use{it.moveToFirst()}
            if(current){
                if(prepared==null)db.delete("candidate","sha=?",arrayOf(sha))
                else{
                    val (row,domain)=prepared
                    db.execSQL("INSERT OR REPLACE INTO candidate VALUES(?,?,?,?,?)",arrayOf<Any>(
                        sha,domain,row.actions,row.sessions,row.last))
                }
                db.delete("prepare_dirty","sha=? AND token=?",arrayOf(sha,token))
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    data class Page(val candidates:List<Candidate>,val next:NexusPreferencePeerContract.UsagePosition?)
    /** Fetch a bounded indexed visit page, advancing an exact continuation
     * even if all rows were already settled. No whole receipt set in RAM and
     * no repeated scan of a million historical interactions in a Binder call. */
    fun pendingPage(c:Context,limit:Int,stop:()->Boolean,after:NexusPreferencePeerContract.UsagePosition?,
                    excluded:(String)->Boolean):Page{
        require(limit>0)
        val picked=ArrayList<Candidate>()
        Store(c).use{h->
            val db=h.readableDatabase
            if(stop()||Thread.currentThread().isInterrupted)return Page(picked,after)
            val last=after?.last?:Long.MAX_VALUE;val key=after?.sha?:""
            val page=db.rawQuery("""SELECT sha,actions,sessions,last FROM candidate WHERE NOT EXISTS(SELECT 1 FROM disposition d WHERE d.sha=candidate.sha)
                AND (last<? OR (last=? AND sha>?)) ORDER BY last DESC,sha ASC LIMIT 97""",arrayOf(last.toString(),last.toString(),key)).use{q->
                buildList{while(q.moveToNext())add(Row(q.getString(0),q.getInt(1),q.getInt(2),q.getLong(3)))} }
            var edge=after
            for((index,row) in page.take(96).withIndex()){
                if(stop()||Thread.currentThread().isInterrupted)return Page(picked,edge)
                edge=NexusPreferencePeerContract.UsagePosition(row.last,row.sha)
                if(excluded(row.sha)||NexusPersonalUnderstanding.hasConfirmedConsumption(c,row.sha))continue
                val w=currentWork(c,row.sha)?:continue
                if(NexusPersonalUnderstanding.ownerRating(c,w)!=null||pendingOwnerDecision(c,db,row.sha))continue
                // Exact registered original has just passed currentWork's local or
                // active verified-cloud proof. Release only its existing display label.
                val name=NexusRegistry(c).let{registry->registry.find(row.sha)?.takeIf{item->
                    registry.localPresent(item)||registry.exactVerifiedCloudLocation(item)?.let{
                        com.openlocal.office.core.FgTeraboxClient.retainedScopeActive(c,it.account)&&registry.hasVerifiedCloudLocation(it)
                    }==true
                }?.displayName?.takeIf{it.isNotBlank()&&it.length<=240&&it.none{ch->ch.code<32||ch=='/'||ch=='\\'}&&!it.contains("://")}}
                // An unusable label must not monopolize all offer slots.
                if(name.isNullOrBlank())continue
                picked.add(Candidate(row.sha,w.domain,emptyMap(),row.actions,row.sessions,row.last,
                    "You deliberately returned to this work. Was it for personal enjoyment, inspection, translation, a reference, a task, or another reason?",name))
                if(picked.size>=limit)return Page(picked,edge.takeIf{index+1<page.size})
            }
            return Page(picked,edge.takeIf{page.size>96})
        }
    }
    fun dismiss(c:Context,sourceSha:String){
        require(digest.matches(sourceSha))
        Store(c).use{h->
            val db=h.writableDatabase;db.beginTransactionNonExclusive()
            try{
                db.execSQL("INSERT OR REPLACE INTO disposition VALUES(?,?,?,NULL)",arrayOf<Any>(sourceSha,"dismissed",System.currentTimeMillis()))
                db.delete("candidate","sha=?",arrayOf(sourceSha));dirty(db,sourceSha);db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    /** The caller is an actual explicit Nexus owner choice, never the
     * automatic session ledger. Preserve the same immutable owner-event
     * authority and revisions used by signed Control reports. */
    fun confirm(c:Context,sha:String,action:String,purpose:String,reason:String?,eventId:String,observedAt:Long){
        require(digest.matches(sha)&&eventId.startsWith("local-consumption:"))
        val w=checkNotNull(NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha,true)){"Exact work descriptor is unavailable"}
        val authority=NexusPersonalUnderstanding.authorityState(c)
        NexusPersonalUnderstanding.recordExactConsumption(c,w.domain,emptyMap(),sha,action,purpose,reason,eventId,observedAt,
            authority.getLong("revision"),authority.getString("knowledgeAuthority")){source->
            NexusPreferenceEvidence.verifiedLibraryDescriptor(c,source,true)
        }
        Store(c).use{h->
            val db=h.writableDatabase;db.beginTransactionNonExclusive()
            try{
                db.execSQL("INSERT OR REPLACE INTO disposition VALUES(?,?,?,?)",arrayOf<Any>(sha,"confirmed",observedAt,eventId))
                db.delete("candidate","sha=?",arrayOf(sha));dirty(db,sha);db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        NexusPreferenceEvidence.nudge(c)
    }
}
