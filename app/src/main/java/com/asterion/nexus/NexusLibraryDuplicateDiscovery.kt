package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.SystemClock
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import java.io.InterruptedIOException
import java.util.UUID
import org.json.JSONObject

/**
 * A provider checksum and extent admit only a candidate cohort. Enumerate
 * its eligible physical members by durable exact keyset, independently
 * measure their real SHA-256, and then partition by that actual content.
 * Neither a blocked first peer nor a mismatched checksum collision can
 * suppress a different verified duplicate inside the same candidate group.
 * Verified complete originals enter exact automatic cleanup, never taste evidence. Ambiguous metadata or unavailable custody remains pending/Review.
 */
internal object NexusLibraryDuplicateDiscovery {
    data class Slice(val more:Boolean,val retryAt:Long=0)
    private data class Edge(val generation:Int,val revision:Long,val path:String,val policy:String)
    private data class GroupKey(val bytes:Long,val md5:String){
        init{require(bytes>0&&md5.matches(Regex("[0-9a-f]{32}")))}
    }
    private data class Group(val key:GroupKey,val generation:Int,val policy:String,val wanted:Long,val captured:Long,
                             val token:String,val phase:String,val afterId:Long,val afterPath:String)
    private data class Member(val path:String,val id:Long,val bytes:Long,val modified:Long,val md5:String,val kind:String){
        val group get()=GroupKey(bytes,md5)
        // Preserve the old exact-pair identity format. Existing dismissed
        // or reviewed pairs must not acquire a second legacy work key.
        fun json()=JSONObject().put("path",path).put("id",id).put("bytes",bytes).put("modified",modified).put("md5",md5)
        fun uri(account:String)=FgTeraboxDocumentsProvider.uriForAccountVersion(account,path,bytes,id.toString(),modified,md5)
        fun matches(remote:NexusCloudOperations.Remote)=remote.path==path&&remote.fsId==id&&remote.bytes==bytes&&remote.md5==md5
        companion object{
            fun from(row:FgTeraboxSearchIndex.HomeMedia)=Member(row.path,row.objectId.toLong(),row.size,row.modified,row.checksum,row.kind)
            fun restored(row:JSONObject):Member{
                val id=FgCloudRevision.number(row,"id",-1L);val bytes=FgCloudRevision.number(row,"bytes",-1L)
                val modified=FgCloudRevision.number(row,"modified",-1L);val path=row.getString("path");val md5=row.getString("md5")
                require(id>0&&bytes>0&&modified>0&&path.startsWith("/")&&md5.matches(Regex("[0-9a-f]{32}")))
                return Member(path,id,bytes,modified,md5,"")
            }
        }
    }
    private data class MemberWork(val member:Member,val sha:String?,val verifiedAt:Long)
    private data class ExactReadback(val member:Member,val sha:String,val verifiedAt:Long)
    private data class PairWork(val key:String,val donor:Member,val keeper:Member)
    private data class ReviewDelta(val lane:String,val member:Member,val revision:Long)
    private data class ReviewEvent(val key:String,val lane:String,val member:Member,val after:String)
    private data class ReviewProbe(val key:String,val ticket:String)

    private class Store(c:Context):SQLiteOpenHelper(c,"nexus_library_duplicate_discovery.sqlite",null,4){
        override fun onCreate(db:SQLiteDatabase){
            // The old pair journal is retained for exact prior dispositions.
            db.execSQL("CREATE TABLE frontier(account TEXT PRIMARY KEY,generation INTEGER NOT NULL,revision INTEGER NOT NULL,path TEXT NOT NULL,policy TEXT NOT NULL)")
            db.execSQL("CREATE TABLE work(account TEXT NOT NULL,work_key TEXT NOT NULL,donor TEXT NOT NULL,keeper TEXT NOT NULL,state TEXT NOT NULL DEFAULT 'pending',retry INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(account,work_key))")
            db.execSQL("CREATE INDEX work_ready ON work(account,state,retry,work_key)")
            cohorts(db);reviewRetirement(db);exactReadbacks(db)
        }
        private fun cohorts(db:SQLiteDatabase){
            // Fresh metadata-only frontiers discover previously missed
            // cohorts once. Old pair work and owner Review state stay intact.
            db.execSQL("""CREATE TABLE cohort_frontier(account TEXT NOT NULL,lane TEXT NOT NULL,generation INTEGER NOT NULL,
                revision INTEGER NOT NULL,path TEXT NOT NULL,policy TEXT NOT NULL,PRIMARY KEY(account,lane)) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE cohort(account TEXT NOT NULL,bytes INTEGER NOT NULL,md5 TEXT NOT NULL,
                generation INTEGER NOT NULL,policy TEXT NOT NULL,wanted INTEGER NOT NULL,captured INTEGER NOT NULL DEFAULT 0,
                token TEXT NOT NULL DEFAULT '',phase TEXT NOT NULL DEFAULT 'scan',after_id INTEGER NOT NULL DEFAULT 0,
                after_path TEXT NOT NULL DEFAULT '',due INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(account,bytes,md5)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX cohort_due ON cohort(account,generation,policy,due,bytes,md5)")
            db.execSQL("""CREATE TABLE cohort_member(account TEXT NOT NULL,bytes INTEGER NOT NULL,md5 TEXT NOT NULL,token TEXT NOT NULL,
                fs_id INTEGER NOT NULL,path TEXT NOT NULL,modified INTEGER NOT NULL,kind TEXT NOT NULL,keeper_rank INTEGER NOT NULL,
                state TEXT NOT NULL DEFAULT 'pending',verify_due INTEGER NOT NULL DEFAULT 0,
                sha TEXT,verified_at INTEGER NOT NULL DEFAULT 0,review_state TEXT NOT NULL DEFAULT 'pending',
                review_due INTEGER NOT NULL DEFAULT 0,keeper_due INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(account,bytes,md5,token,fs_id,path))""")
            db.execSQL("CREATE INDEX cohort_member_verify ON cohort_member(account,bytes,md5,token,state,verify_due,fs_id,path)")
            db.execSQL("CREATE INDEX cohort_member_review ON cohort_member(account,bytes,md5,token,state,review_state,review_due,fs_id,path)")
            db.execSQL("CREATE INDEX cohort_member_sha ON cohort_member(account,bytes,md5,token,sha,state,keeper_rank,fs_id,path)")
        }
        private fun reviewRetirement(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE review_pair_link(account TEXT NOT NULL,work_key TEXT NOT NULL,role TEXT NOT NULL,
                fs_id INTEGER NOT NULL,path TEXT NOT NULL,member TEXT NOT NULL,PRIMARY KEY(account,work_key,role)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX review_pair_link_id ON review_pair_link(account,fs_id,work_key)")
            db.execSQL("CREATE INDEX review_pair_link_path ON review_pair_link(account,path,work_key)")
            db.execSQL("""CREATE TABLE duplicate_review_seed(account TEXT PRIMARY KEY,after_key TEXT NOT NULL,complete INTEGER NOT NULL) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE duplicate_review_event(account TEXT NOT NULL,event_key TEXT NOT NULL,lane TEXT NOT NULL,
                member TEXT NOT NULL,after_key TEXT NOT NULL,due INTEGER NOT NULL,PRIMARY KEY(account,event_key)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX duplicate_review_event_due ON duplicate_review_event(account,due,event_key)")
            db.execSQL("""CREATE TABLE duplicate_review_probe(account TEXT NOT NULL,work_key TEXT NOT NULL,ticket TEXT NOT NULL,
                due INTEGER NOT NULL,PRIMARY KEY(account,work_key)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX duplicate_review_probe_due ON duplicate_review_probe(account,due,work_key)")
        }
        /** Latest independently read exact metadata revision per provider
         * object, never a second copy of the media or its content history.
         * An observed provider clock need not agree with the local clock. */
        private fun exactReadbacks(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE duplicate_exact_readback(account TEXT NOT NULL,fs_id INTEGER NOT NULL,
                path TEXT NOT NULL,bytes INTEGER NOT NULL,modified INTEGER NOT NULL,md5 TEXT NOT NULL,
                sha TEXT NOT NULL,verified_at INTEGER NOT NULL,PRIMARY KEY(account,fs_id)) WITHOUT ROWID""")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            require(oldVersion in 1..3&&newVersion==4)
            if(oldVersion<2)cohorts(db)
            if(oldVersion<3)reviewRetirement(db)
            exactReadbacks(db)
        }
        fun edge(account:String,lane:String,generation:Int,policy:String):Edge=readableDatabase.rawQuery(
            "SELECT generation,revision,path,policy FROM cohort_frontier WHERE account=? AND lane=?",arrayOf(account,lane)).use{
            if(it.moveToFirst()&&it.getInt(0)==generation&&it.getString(3)==policy)
                Edge(generation,it.getLong(1),it.getString(2),policy)else Edge(generation,0,"",policy)
        }
        fun advance(account:String,lane:String,edge:Edge,groups:Map<GroupKey,Long>,reviewDeltas:List<ReviewDelta>,current:()->Boolean){
            val db=writableDatabase
            db.beginTransaction()
            try{
                for((key,revision) in groups){
                    val args=arrayOf(account,key.bytes.toString(),key.md5)
                    val old=db.rawQuery("SELECT generation,policy FROM cohort WHERE account=? AND bytes=? AND md5=?",args)
                        .use{if(it.moveToFirst())it.getInt(0) to it.getString(1)else null}
                    // Only a positive candidate activates a new cohort;
                    // removed-catalogue rows revisit known groups only.
                    if(old==null||old.first!=edge.generation||old.second!=edge.policy){
                        if(lane=="removed")continue
                        db.execSQL("""INSERT OR REPLACE INTO cohort(account,bytes,md5,generation,policy,wanted)
                            VALUES(?,?,?,?,?,?)""",arrayOf(account,key.bytes,key.md5,edge.generation,edge.policy,revision))
                    }else db.execSQL("""UPDATE cohort SET wanted=MAX(wanted,?),due=CASE WHEN ?>captured THEN 0 ELSE due END
                        WHERE account=? AND bytes=? AND md5=? AND generation=? AND policy=?""",
                        arrayOf(revision,revision,account,key.bytes,key.md5,edge.generation,edge.policy))
                }
                for(delta in reviewDeltas)scheduleReviewEvent(db,account,edge.policy,delta)
                check(current())
                db.execSQL("INSERT OR REPLACE INTO cohort_frontier VALUES(?,?,?,?,?,?)",
                    arrayOf(account,lane,edge.generation,edge.revision,edge.path,edge.policy))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        private fun group(row:android.database.Cursor):Group=Group(GroupKey(row.getLong(0),row.getString(1)),row.getInt(2),
            row.getString(3),row.getLong(4),row.getLong(5),row.getString(6),row.getString(7),row.getLong(8),row.getString(9))
        private fun groupArgs(account:String,g:Group)=arrayOf(account,g.key.bytes.toString(),g.key.md5,g.token)
        fun next(account:String,generation:Int,policy:String,now:Long):Group?=readableDatabase.rawQuery(
            """SELECT bytes,md5,generation,policy,wanted,captured,token,phase,after_id,after_path FROM cohort
                WHERE account=? AND generation=? AND policy=? AND due<=? AND (phase<>'done' OR wanted>captured)
                ORDER BY due,bytes,md5 LIMIT 1""",arrayOf(account,generation.toString(),policy,now.toString())).use{
            if(it.moveToFirst())group(it)else null
        }
        fun earliest(account:String,generation:Int,policy:String):Long?=readableDatabase.rawQuery(
            """SELECT MIN(due) FROM cohort WHERE account=? AND generation=? AND policy=? AND
                (phase<>'done' OR wanted>captured)""",arrayOf(account,generation.toString(),policy)).use{
            if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null
        }
        fun start(account:String,g:Group,revision:Long):Group{
            check(revision>=g.wanted)
            val started=g.copy(captured=revision,token=UUID.randomUUID().toString(),phase="scan",afterId=0,afterPath="")
            val values=ContentValues().apply{put("captured",revision);put("token",started.token);put("phase","scan")
                put("after_id",0L);put("after_path","");put("due",System.currentTimeMillis())}
            check(writableDatabase.update("cohort",values,
                "account=? AND bytes=? AND md5=? AND generation=? AND policy=? AND token=?",
                arrayOf(account,g.key.bytes.toString(),g.key.md5,g.generation.toString(),g.policy,g.token))==1)
            return started
        }
        private fun due(account:String,g:Group,value:Long,phase:String?=null){
            val values=ContentValues().apply{put("due",value);phase?.let{put("phase",it)}}
            writableDatabase.update("cohort",values,"account=? AND bytes=? AND md5=? AND token=?",groupArgs(account,g))
        }
        fun rescheduleNow(account:String,g:Group)=due(account,g,System.currentTimeMillis())
        fun defer(account:String,g:Group,until:Long)=due(account,g,until)
        fun deferCurrent(account:String,g:Group,until:Long){
            writableDatabase.update("cohort",ContentValues().apply{put("due",until)},
                "account=? AND bytes=? AND md5=? AND generation=? AND policy=?",
                arrayOf(account,g.key.bytes.toString(),g.key.md5,g.generation.toString(),g.policy))
        }
        fun scan(account:String,g:Group,page:List<Member>,accepted:List<Member>,exhausted:Boolean,current:()->Boolean){
            val db=writableDatabase
            db.beginTransaction()
            try{
                check(db.rawQuery("SELECT 1 FROM cohort WHERE account=? AND bytes=? AND md5=? AND token=? AND phase='scan'",groupArgs(account,g)).use{it.moveToFirst()})
                for(member in accepted){
                    check(member.group==g.key)
                    db.execSQL("""INSERT OR IGNORE INTO cohort_member(account,bytes,md5,token,fs_id,path,modified,kind,keeper_rank)
                        VALUES(?,?,?,?,?,?,?,?,?)""",arrayOf(account,g.key.bytes,g.key.md5,g.token,member.id,member.path,member.modified,member.kind,
                            if(member.kind=="image")0 else 1))
                }
                check(current())
                val tail=page.lastOrNull()
                db.execSQL("""UPDATE cohort SET after_id=?,after_path=?,phase=?,due=?
                    WHERE account=? AND bytes=? AND md5=? AND token=?""",
                    arrayOf(tail?.id?:g.afterId,tail?.path?:g.afterPath,if(exhausted)"execute" else "scan",
                        System.currentTimeMillis(),account,g.key.bytes,g.key.md5,g.token))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        private fun member(row:android.database.Cursor,g:Group)=MemberWork(
            Member(row.getString(1),row.getLong(0),g.key.bytes,row.getLong(2),g.key.md5,row.getString(3)),
            if(row.isNull(4))null else row.getString(4),row.getLong(5))
        private val sameGroup="account=? AND bytes=? AND md5=? AND token=?"
        private val projection="fs_id,path,modified,kind,sha,verified_at"
        fun multipleEligible(account:String,g:Group):Boolean{
            val args=groupArgs(account,g)
            if(!readableDatabase.rawQuery("SELECT 1 FROM cohort_member WHERE $sameGroup AND state<>'retired'  LIMIT 1",args).use{it.moveToFirst()})return false
            return readableDatabase.rawQuery("""SELECT fs_id FROM cohort_member WHERE $sameGroup AND state<>'retired'
                GROUP BY fs_id ORDER BY fs_id LIMIT 2""",args).use{it.moveToFirst()&&it.moveToNext()}
        }
        fun nextVerify(account:String,g:Group,now:Long):MemberWork?=readableDatabase.rawQuery(
            """SELECT $projection FROM cohort_member WHERE $sameGroup AND state='pending' AND verify_due<=?
                ORDER BY verify_due,fs_id,path LIMIT 1""",groupArgs(account,g)+now.toString()).use{if(it.moveToFirst())member(it,g)else null}
        fun ambiguousId(account:String,g:Group,m:Member):Boolean=readableDatabase.rawQuery(
            "SELECT path FROM cohort_member WHERE $sameGroup AND fs_id=? AND state<>'retired' LIMIT 2",
            groupArgs(account,g)+m.id.toString()).use{it.moveToFirst()&&it.moveToNext()}
        private fun memberArgs(account:String,g:Group,m:Member)=groupArgs(account,g)+arrayOf(m.id.toString(),m.path)
        fun exactReadback(account:String,id:Long):ExactReadback?=readableDatabase.rawQuery(
            "SELECT path,bytes,modified,md5,sha,verified_at FROM duplicate_exact_readback WHERE account=? AND fs_id=?",
            arrayOf(account,id.toString())).use{r->
            if(!r.moveToFirst())null else ExactReadback(Member(r.getString(0),id,r.getLong(1),r.getLong(2),r.getString(3),""),
                r.getString(4),r.getLong(5))
        }
        fun verified(account:String,g:Group,m:Member,sha:String,at:Long,exactlyReadNow:Boolean){
            check(sha.matches(Regex("[0-9a-f]{64}"))&&at>0L)
            val db=writableDatabase
            db.beginTransaction()
            try{
                if(exactlyReadNow){
                    // Only the route which just read every byte under the
                    // versioned URI and independently matched the provider
                    // checksum may write this exact revision checkpoint.
                    db.execSQL("""INSERT OR REPLACE INTO duplicate_exact_readback(account,fs_id,path,bytes,modified,md5,sha,verified_at)
                        VALUES(?,?,?,?,?,?,?,?)""",arrayOf(account,m.id,m.path,m.bytes,m.modified,m.md5,sha,at))
                }
                db.execSQL("""UPDATE cohort_member SET state='verified',sha=?,verified_at=?,verify_due=0,review_state='pending',review_due=0
                    WHERE $sameGroup AND fs_id=? AND path=? AND modified=?""",
                    arrayOf(sha,at,account,g.key.bytes,g.key.md5,g.token,m.id,m.path,m.modified))
                // An earlier singleton/survivor can now have a separate
                // actual SHA-equivalent peer. This is not a deletion event.
                db.execSQL("""UPDATE cohort_member SET review_state='pending',review_due=0
                    WHERE $sameGroup AND sha=? AND state='verified' AND review_state='survivor'""",
                    arrayOf(account,g.key.bytes,g.key.md5,g.token,sha))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun verifyLater(account:String,g:Group,m:Member,until:Long){
            writableDatabase.update("cohort_member",ContentValues().apply{put("verify_due",until)},
                "$sameGroup AND fs_id=? AND path=?",memberArgs(account,g,m))
        }
        fun retire(account:String,g:Group,w:MemberWork){
            val db=writableDatabase
            db.beginTransaction()
            try{
                db.update("cohort_member",ContentValues().apply{put("state","retired")},
                    "$sameGroup AND fs_id=? AND path=?",memberArgs(account,g,w.member))
                w.sha?.let{sha->db.execSQL("""UPDATE cohort_member SET review_state='pending',review_due=0
                    WHERE $sameGroup AND sha=? AND state='verified' AND review_state='survivor'""",
                    arrayOf(account,g.key.bytes,g.key.md5,g.token,sha))}
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun reverify(account:String,g:Group,w:MemberWork,until:Long){
            val db=writableDatabase
            db.beginTransaction()
            try{
                db.update("cohort_member",ContentValues().apply{
                    put("state","pending");put("verify_due",until);putNull("sha");put("verified_at",0L)
                    put("review_state","pending");put("review_due",0L);put("keeper_due",0L)
                },"$sameGroup AND fs_id=? AND path=?",memberArgs(account,g,w.member))
                w.sha?.let{sha->db.execSQL("""UPDATE cohort_member SET review_state='pending',review_due=0
                    WHERE $sameGroup AND sha=? AND state='verified' AND review_state='survivor'""",
                    arrayOf(account,g.key.bytes,g.key.md5,g.token,sha))}
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun retireAmbiguous(account:String,g:Group,m:Member){
            writableDatabase.update("cohort_member",ContentValues().apply{put("state","retired")},
                "$sameGroup AND fs_id=?",groupArgs(account,g)+m.id.toString())
        }
        fun nextReview(account:String,g:Group,now:Long):MemberWork?=readableDatabase.rawQuery(
            """SELECT $projection FROM cohort_member WHERE $sameGroup AND state='verified'
                AND review_state='pending' AND review_due<=? ORDER BY review_due,fs_id,path LIMIT 1""",
            groupArgs(account,g)+now.toString()).use{if(it.moveToFirst())member(it,g)else null}
        fun keeper(account:String,g:Group,sha:String,now:Long):MemberWork?=readableDatabase.rawQuery(
            """SELECT $projection FROM cohort_member WHERE $sameGroup AND sha=? AND state='verified' AND keeper_due<=?
                ORDER BY keeper_rank,fs_id,path COLLATE BINARY LIMIT 1""",
            groupArgs(account,g)+arrayOf(sha,now.toString())).use{if(it.moveToFirst())member(it,g)else null}
        fun deferredPeer(account:String,g:Group,sha:String,id:Long,now:Long):Long?=readableDatabase.rawQuery(
            """SELECT MIN(keeper_due) FROM cohort_member WHERE $sameGroup AND sha=? AND state='verified'
                AND fs_id<>? AND (keeper_rank=0 OR fs_id<?) AND keeper_due>?""",groupArgs(account,g)+arrayOf(sha,id.toString(),id.toString(),now.toString())).use{
            if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null
        }
        fun keeperLater(account:String,g:Group,m:Member,until:Long){
            writableDatabase.update("cohort_member",ContentValues().apply{put("keeper_due",until)},
                "$sameGroup AND fs_id=? AND path=?",memberArgs(account,g,m))
        }
        fun reviewState(account:String,g:Group,m:Member,state:String,until:Long=0){
            writableDatabase.update("cohort_member",ContentValues().apply{put("review_state",state);put("review_due",until)},
                "$sameGroup AND fs_id=? AND path=?",memberArgs(account,g,m))
        }
        /** A recoverable typed pair precedes publishing a Review note.
         * Interruption after note commit cannot strand its evidence key.
         * A prepared row alone is never a claim that Review happened. */
        fun preparePair(account:String,pair:PairWork){
            val db=writableDatabase
            db.beginTransaction()
            try{
                db.execSQL("""INSERT OR IGNORE INTO work(account,work_key,donor,keeper,state,retry)
                    VALUES(?,?,?,?,'prepared',0)""",arrayOf(account,pair.key,pair.donor.json().toString(),pair.keeper.json().toString()))
                linkPair(db,account,pair)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        fun pairReceipt(account:String,pair:PairWork){
            writableDatabase.execSQL("""INSERT OR IGNORE INTO work(account,work_key,donor,keeper,state,retry)
                VALUES(?,?,?,?, 'reviewed',0)""",arrayOf(account,pair.key,pair.donor.json().toString(),pair.keeper.json().toString()))
            writableDatabase.execSQL("UPDATE work SET state='reviewed',retry=0 WHERE account=? AND work_key=?",
                arrayOf(account,pair.key))
        }
        /** Reopen old typed exact pair evidence directly by its existing
         * digest key. Never infer old peer identity from Review prose. */
        fun priorPair(account:String,key:String):PairWork?{
            if(!key.matches(Regex("[0-9a-f]{64}")))return null
            return readableDatabase.rawQuery("SELECT donor,keeper FROM work WHERE account=? AND work_key=? AND state IN ('reviewed','prepared','pending')",
                arrayOf(account,key)).use{r->
                if(!r.moveToFirst())null else runCatching{
                    pair(Member.restored(JSONObject(r.getString(0))),Member.restored(JSONObject(r.getString(1))))
                        .takeIf{it.key==key}
                }.getOrNull()
            }
        }
        private fun linkPair(db:SQLiteDatabase,account:String,p:PairWork){
            for((role,m) in listOf("donor" to p.donor,"keeper" to p.keeper)){
                db.execSQL("""INSERT OR IGNORE INTO review_pair_link(account,work_key,role,fs_id,path,member)
                    VALUES(?,?,?,?,?,?)""",arrayOf(account,p.key,role,m.id,m.path,m.json().toString()))
            }
        }
        private fun queueProbe(db:SQLiteDatabase,account:String,key:String){
            db.execSQL("""INSERT OR REPLACE INTO duplicate_review_probe(account,work_key,ticket,due) VALUES(?,?,?,0)""",
                arrayOf(account,key,UUID.randomUUID().toString()))
        }
        /** Recovers the old typed pair journal once, without a Library
         * reindex or a newly acquired original. Pairs arriving behind the
         * keyset receive links atomically at preparePair. */
        fun seedReviewLinks(account:String):Boolean{
            val state=readableDatabase.rawQuery("SELECT after_key,complete FROM duplicate_review_seed WHERE account=?",arrayOf(account))
                .use{if(it.moveToFirst())it.getString(0) to (it.getInt(1)!=0)else "" to false}
            if(state.second)return false
            val page=readableDatabase.rawQuery("""SELECT work_key,donor,keeper,state FROM work
                WHERE account=? AND work_key>? ORDER BY work_key LIMIT 64""",arrayOf(account,state.first)).use{r->
                buildList{while(r.moveToNext())add(listOf(r.getString(0),r.getString(1),r.getString(2),r.getString(3)))}
            }
            val db=writableDatabase
            db.beginTransaction()
            try{
                for(row in page){
                    if(row[3] !in setOf("reviewed","prepared","pending"))continue
                    val p=runCatching{pair(Member.restored(JSONObject(row[1])),Member.restored(JSONObject(row[2])))}
                        .getOrNull()?.takeIf{it.key==row[0]}?:continue
                    linkPair(db,account,p);queueProbe(db,account,p.key)
                }
                db.execSQL("INSERT OR REPLACE INTO duplicate_review_seed VALUES(?,?,?)",
                    arrayOf(account,page.lastOrNull()?.first()?:state.first,if(page.size<64)1 else 0))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            return page.isNotEmpty()
        }
        /** Ordinary delta admission stores only events affecting a retained
         * typed pair. A single keeper with many copies is expanded by a
         * durable keyset, not a giant list or a quadratic pair search. */
        private fun scheduleReviewEvent(db:SQLiteDatabase,account:String,policy:String,delta:ReviewDelta){
            val m=delta.member
            if(m.id<=0||m.modified<=0||m.bytes<=0||!m.md5.matches(Regex("[0-9a-f]{32}")))return
            val wire=m.json().toString()
            val op=if(delta.lane=="removed")"=" else "<>"
            if(!db.rawQuery("""SELECT 1 FROM review_pair_link WHERE account=? AND (fs_id=? OR path=?) AND member$op? LIMIT 1""",
                    arrayOf(account,m.id.toString(),m.path,wire)).use{it.moveToFirst()})return
            val key=NexusCorpusProtocol.digest(JSONObject().put("scope",account).put("policy",policy).put("lane",delta.lane)
                .put("revision",delta.revision).put("member",m.json()).toString())
            db.execSQL("""INSERT OR IGNORE INTO duplicate_review_event(account,event_key,lane,member,after_key,due)
                VALUES(?,?,?,?, '',0)""",arrayOf(account,key,delta.lane,wire))
        }
        fun advanceReviewEvent(account:String):Boolean{
            val raw=readableDatabase.rawQuery("""SELECT event_key,lane,member,after_key FROM duplicate_review_event
                WHERE account=? AND due<=? ORDER BY due,event_key LIMIT 1""",
                arrayOf(account,System.currentTimeMillis().toString())).use{r->
                if(!r.moveToFirst())null else listOf(r.getString(0),r.getString(1),r.getString(2),r.getString(3))
            }?:return false
            val job=runCatching{require(raw[1] in setOf("removed","positive"))
                ReviewEvent(raw[0],raw[1],Member.restored(JSONObject(raw[2])),raw[3])}.getOrElse{
                // A malformed local journal is not stale evidence. Hold this
                // item without starving different well-formed events.
                writableDatabase.execSQL("UPDATE duplicate_review_event SET due=? WHERE account=? AND event_key=?",
                    arrayOf(System.currentTimeMillis()+24*60*60_000L,account,raw[0]))
                return false
            }
            val op=if(job.lane=="removed")"=" else "<>"
            val wire=job.member.json().toString()
            val keys=readableDatabase.rawQuery("""SELECT work_key FROM review_pair_link
                WHERE account=? AND fs_id=? AND work_key>? AND member$op?
                UNION SELECT work_key FROM review_pair_link
                WHERE account=? AND path=? AND work_key>? AND member$op?
                ORDER BY work_key LIMIT 64""",arrayOf(account,job.member.id.toString(),job.after,wire,
                    account,job.member.path,job.after,wire)).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
            val db=writableDatabase
            db.beginTransaction()
            try{
                for(key in keys)queueProbe(db,account,key)
                if(keys.size<64)db.delete("duplicate_review_event","account=? AND event_key=?",arrayOf(account,job.key))
                else db.execSQL("UPDATE duplicate_review_event SET after_key=?,due=? WHERE account=? AND event_key=?",
                    arrayOf(keys.last(),System.currentTimeMillis(),account,job.key))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            return true
        }
        fun nextReviewProbe(account:String):ReviewProbe?=readableDatabase.rawQuery(
            """SELECT work_key,ticket FROM duplicate_review_probe WHERE account=? AND due<=? ORDER BY due,work_key LIMIT 1""",
            arrayOf(account,System.currentTimeMillis().toString())).use{
            if(it.moveToFirst())ReviewProbe(it.getString(0),it.getString(1))else null
        }
        fun finishReviewProbe(account:String,p:ReviewProbe){
            writableDatabase.delete("duplicate_review_probe","account=? AND work_key=? AND ticket=?",arrayOf(account,p.key,p.ticket))
        }
        fun deferReviewProbe(account:String,p:ReviewProbe,until:Long){
            writableDatabase.update("duplicate_review_probe",ContentValues().apply{put("due",until)},
                "account=? AND work_key=? AND ticket=?",arrayOf(account,p.key,p.ticket))
        }
        fun reviewEarliest(account:String):Long?{
            if(!readableDatabase.rawQuery("SELECT 1 FROM duplicate_review_seed WHERE account=? AND complete=1",arrayOf(account)).use{it.moveToFirst()})return 0L
            return readableDatabase.rawQuery("""SELECT MIN(at) FROM(
                SELECT due AS at FROM duplicate_review_probe WHERE account=? UNION ALL
                SELECT due AS at FROM duplicate_review_event WHERE account=?
                )""",arrayOf(account,account)).use{if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null}
        }

        fun waiting(account:String,g:Group):Long?{
            val args=groupArgs(account,g)
            return readableDatabase.rawQuery("""SELECT MIN(at) FROM(
                SELECT verify_due AS at FROM cohort_member WHERE $sameGroup AND state='pending'
                UNION ALL SELECT review_due AS at FROM cohort_member WHERE $sameGroup AND state='verified'  AND review_state='pending'
                )""",args+args).use{if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null}
        }
        fun beginCleanup(account:String,g:Group)=due(account,g,System.currentTimeMillis(),"cleanup")
        fun cleanup(account:String,g:Group){
            // Rows are only discovery workspace; exact SHA receipts remain
            // in the original registry and published review pair journal.
            // Bounded deletion removes neither an original nor an owner
            // decision, and never discards another group's active roster.
            val db=writableDatabase
            db.beginTransaction()
            try{
                check(db.rawQuery("SELECT 1 FROM cohort WHERE account=? AND bytes=? AND md5=? AND token=? AND phase='cleanup'",
                    groupArgs(account,g)).use{it.moveToFirst()})
                db.execSQL("""DELETE FROM cohort_member WHERE rowid IN(SELECT rowid FROM cohort_member
                    WHERE account=? AND bytes=? AND md5=? ORDER BY token,fs_id,path LIMIT 256)""",
                    arrayOf(account,g.key.bytes,g.key.md5))
                val more=db.rawQuery("SELECT 1 FROM cohort_member WHERE account=? AND bytes=? AND md5=? LIMIT 1",
                    arrayOf(account,g.key.bytes.toString(),g.key.md5)).use{it.moveToFirst()}
                db.execSQL("UPDATE cohort SET phase=?,due=? WHERE account=? AND bytes=? AND md5=? AND token=?",
                    arrayOf(if(more)"cleanup" else "done",System.currentTimeMillis(),account,g.key.bytes,g.key.md5,g.token))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }

    private fun pair(donor:Member,keeper:Member):PairWork{
        require(donor.id>0&&keeper.id>0&&donor.id!=keeper.id&&donor.path!=keeper.path&&donor.group==keeper.group)
        val key=java.security.MessageDigest.getInstance("SHA-256")
            .digest(JSONObject().put("donor",donor.json()).put("keeper",keeper.json()).toString().toByteArray(Charsets.UTF_8))
            .joinToString(""){"%02x".format(it.toInt() and 255)}
        return PairWork(key,donor,keeper)
    }
    private fun allowed(member:Member,roots:List<String>)=roots.none{root->
        root=="/"||member.path==root||member.path.startsWith(root.trimEnd('/')+"/")
    }&&!member.path.startsWith("/Asterion Learning/")&&member.path.split('/').none{it=="Nexus publishing"}

    private fun reason(pair:PairWork,sha:String)=
        "Verified exact duplicate: ${pair.keeper.path} · SHA-256 $sha · pair ${pair.key} · both originals preserved"

    /** Reopen the exact persisted duplicate comparison, never parse a
     * filename as authority. Only the original typed pair, SHA and current
     * provider revisions can enable the ordinary Review compare action. */
    data class ReviewPair(val key:String,val donorUri:android.net.Uri,val keeperUri:android.net.Uri,val keeperName:String)
    private fun reviewWork(c:Context,store:Store,row:NexusRegistry.OrganizationReview):Pair<PairWork,String>?{
        val registry=NexusRegistry(c)
        if(!registry.pendingOrganizationReview(row))return null
        val key=Regex(" · pair ([0-9a-f]{64}) · both originals preserved$").find(row.reason())?.groupValues?.get(1)?:return null
        val pair=store.priorPair(row.account(),key)?:return null
        val donor=pair.donor
        if(donor.id!=row.fsId()||donor.path!=row.path()||donor.bytes!=row.bytes())return null
        val sha=registry.remote(row.account(),donor.id)?.sha256?.takeIf{it.matches(Regex("[0-9a-f]{64}"))}?:return null
        if(reason(pair,sha)!=row.reason()||proof(store,registry,row.account(),donor,sha)<=0||
            proof(store,registry,row.account(),pair.keeper,sha)<=0)return null
        return pair to sha
    }
    /** Compare the actual current ordered pair against the exact earlier
     * dismissed case in the same organization review ledger. */
    fun ownerKeptPair(c:Context,a:NexusCloudOperations.Remote,aModified:Long,b:NexusCloudOperations.Remote,bModified:Long,sha:String):Boolean{
        if(a.account!=b.account||a.fsId==b.fsId||a.bytes!=b.bytes||a.md5!=b.md5)return false
        val registry=NexusRegistry(c)
        fun member(r:NexusCloudOperations.Remote,time:Long)=Member(r.path,r.fsId,r.bytes,time,r.md5,"")
        fun choices(value:Long)=listOf(value,value/1000L).distinct().filter{FgCloudRevision.canonicalMillis(it)==FgCloudRevision.canonicalMillis(value)}
        for(am in choices(aModified))for(bm in choices(bModified)){
            val first=member(a,am);val second=member(b,bm)
            if(registry.keptOrganizationDuplicate(a.account,a.path,a.fsId,a.bytes,reason(pair(first,second),sha))||
                registry.keptOrganizationDuplicate(b.account,b.path,b.fsId,b.bytes,reason(pair(second,first),sha)))return true
        }
        return false
    }
    fun reviewPair(c:Context,row:NexusRegistry.OrganizationReview):ReviewPair?=Store(c).use{store->
        val (pair,_)=reviewWork(c,store,row)?:return@use null
        if(!pair.donor.matches(NexusCloudIdentity.selected(c,pair.donor.uri(row.account())))||
            !pair.keeper.matches(NexusCloudIdentity.selected(c,pair.keeper.uri(row.account()))))return@use null
        ReviewPair(pair.key,pair.donor.uri(row.account()),pair.keeper.uri(row.account()),pair.keeper.path.substringAfterLast('/'))
    }
    fun confirmReviewPair(c:Context,row:NexusRegistry.OrganizationReview,expected:ReviewPair,active:()->Boolean):Boolean=Store(c).use{store->
        val (pair,sha)=reviewWork(c,store,row)?:return@use false
        val registry=NexusRegistry(c);val donor=pair.donor;val keeper=pair.keeper
        if(expected.key!=pair.key||expected.donorUri!=donor.uri(row.account())||expected.keeperUri!=keeper.uri(row.account()))return@use false
        fun remote(m:Member)=NexusCloudOperations.Remote(row.account(),m.id,m.path,m.bytes,m.md5)
        fun current():Boolean=active()&&registry.pendingOrganizationReview(row)&&
            proof(store,registry,row.account(),donor,sha)>0&&proof(store,registry,row.account(),keeper,sha)>0
        if(!current())return@use false
        val result=NexusCloudOperations.deleteAutomaticallyVerified(c,donor.uri(row.account()),remote(donor),pair.key,
            NexusCloudOperations.Cleanup("duplicate",sha,remote(keeper),keeper.modified,sha),{!active()},::current)
        result.state=="DELETED"&&NexusCloudOperations.confirmedVerifiedCleanupDeparture(c,row.account(),donor.id,pair.key,"duplicate")
    }

    private fun refreshPending(catalogue:FgTeraboxSearchIndex,registry:NexusRegistry,store:Store,account:String,
                               frontier:FgTeraboxSearchIndex.PreviewFrontier,pair:PairWork,sha:String,
                               scopeCurrent:()->Boolean):Boolean{
        if(!frontier.complete)return false
        val donor=pair.donor;val keeper=pair.keeper
        val formerReason=registry.pendingExactDuplicateReason(account,donor.path,donor.id,donor.bytes)?:return false
        // The text is only a lookup key; the exact older physical pair and
        // complete canonical reason are independently rederived from the
        // retained typed pair record and the same current content proof.
        val oldKey=Regex(" · pair ([0-9a-f]{64}) · both originals preserved$").find(formerReason)?.groupValues?.get(1)?:return false
        val old=store.priorPair(account,oldKey)?:return false
        if(old.key==pair.key||old.donor.json().toString()!=donor.json().toString()||reason(old,sha)!=formerReason)return false
        fun formerlySuperseded()=catalogue.duplicateMemberSuperseded(frontier.generation,old.keeper.path,
            old.keeper.id,old.keeper.bytes,old.keeper.modified,old.keeper.md5)
        fun current(m:Member)=catalogue.duplicateMemberCurrent(frontier.generation,m.path,m.id,m.bytes,m.modified,m.md5)
        if(!scopeCurrent()||!formerlySuperseded())return false
        return registry.refreshVerifiedDuplicateReview(account,donor.path,donor.id,donor.bytes,donor.md5,sha,
            keeper.path,keeper.id,keeper.md5,formerReason,reason(pair,sha),
            {scopeCurrent()&&current(donor)&&current(keeper)&&formerlySuperseded()})
    }

    /** No new original read: an older derived suggestion is conditionally
     * retired only when the actual former physical tuple has positive
     * supersession evidence within a complete current catalogue. */
    private fun retireOneReview(catalogue:FgTeraboxSearchIndex,registry:NexusRegistry,store:Store,account:String,
                                frontier:FgTeraboxSearchIndex.PreviewFrontier,scopeCurrent:()->Boolean):Boolean{
        val probe=store.nextReviewProbe(account)?:return false
        fun finish(){store.finishReviewProbe(account,probe)}
        fun defer(){store.deferReviewProbe(account,probe,System.currentTimeMillis()+15*60_000L)}
        val old=store.priorPair(account,probe.key)?:run{finish();return true}
        val donor=old.donor
        val pending=registry.pendingExactDuplicateReason(account,donor.path,donor.id,donor.bytes)?:run{finish();return true}
        val prefix="Verified exact duplicate: ${old.keeper.path} · SHA-256 "
        val suffix=" · pair ${old.key} · both originals preserved"
        if(!pending.startsWith(prefix)||!pending.endsWith(suffix)){finish();return true}
        val sha=pending.removePrefix(prefix).removeSuffix(suffix)
        if(!sha.matches(Regex("[0-9a-f]{64}"))||reason(old,sha)!=pending){finish();return true}
        if(!frontier.complete){defer();return false}
        fun superseded(m:Member)=catalogue.duplicateMemberSuperseded(frontier.generation,m.path,m.id,m.bytes,m.modified,m.md5)
        fun stale()=scopeCurrent()&&(superseded(old.donor)||superseded(old.keeper))
        return try{
            val before=catalogue.artworkIntakeFrontier()
            if(!before.complete||before.generation!=frontier.generation){defer();return false}
            val established=stale()
            val after=catalogue.artworkIntakeFrontier()
            if(!scopeCurrent()||!after.complete||after.generation!=before.generation||after.revision!=before.revision){
                defer();return false
            }
            if(established){
                if(registry.supersedePendingExactDuplicateReview(account,donor.path,donor.id,donor.bytes,pending,::stale)){
                    finish();true
                }else if(registry.pendingExactDuplicateReason(account,donor.path,donor.id,donor.bytes)!=pending){
                    finish();true
                }else{defer();false}
            }else if(scopeCurrent()){finish();true}else{defer();false}
        }catch(failure:Exception){
            if(!scopeCurrent()||failure is InterruptedException)throw failure
            defer();false
        }
    }

    /** Only a still-current provider selection can reuse a full readback.
     * A known changed exact pin must be read again, even if its provider
     * clock moved backwards or the MD5 stayed equal. For a never-enrolled
     * object, the existing chronological full-readback authority remains
     * usable; it does not fabricate an exact revision checkpoint. */
    private fun proof(store:Store,registry:NexusRegistry,account:String,member:Member,sha:String):Long{
        val at=registry.verifiedCloudReadbackAt(account,member.id,member.path,member.bytes,member.md5,sha)
        if(at<=0L)return 0L
        val prior=store.exactReadback(account,member.id)
        if(prior!=null){
            return if(prior.member.json().toString()==member.json().toString()&&prior.sha==sha&&
                prior.verifiedAt>0L&&at>=prior.verifiedAt)at else 0L
        }
        return if(at>=FgCloudRevision.canonicalMillis(member.modified))at else 0L
    }

    private fun process(c:Context,store:Store,registry:NexusRegistry,index:FgTeraboxSearchIndex,
                        account:String,frontier:FgTeraboxSearchIndex.PreviewFrontier,selected:Group,
                        roots:List<String>,active:()->Boolean,scopeCurrent:()->Boolean){
        val g=if(selected.token.isEmpty()||selected.phase=="done")store.start(account,selected,frontier.revision)else selected
        fun current(member:Member)=index.duplicateMemberCurrent(g.generation,member.path,member.id,
            member.bytes,member.modified,member.md5)
        fun live(member:Member):NexusCloudOperations.Remote{
            if(!scopeCurrent())throw InterruptedIOException("Duplicate study paused")
            return NexusCloudIdentity.selected(c,member.uri(account)).also{check(it.account==account&&member.matches(it))}
        }
        val now=System.currentTimeMillis()
        fun backoff(failure:Exception)=maxOf(System.currentTimeMillis()+15*60_000L,
            (failure as? com.openlocal.office.core.FgProviderRateGate.RateLimitedException)?.retryAtMs?:0L)
        check(scopeCurrent())
        when(g.phase){
            "scan"->{
                val page=index.duplicateCohortPage(g.generation,g.captured,g.key.bytes,g.key.md5,g.afterId,g.afterPath,256)
                    .map{Member.from(it.media)}
                store.scan(account,g,page,page.filter{allowed(it,roots)},page.size<256,scopeCurrent)
            }
            "cleanup"->store.cleanup(account,g)
            "execute"->{
                if(!store.multipleEligible(account,g)){
                    store.beginCleanup(account,g);return
                }
                val selectedMember=store.nextVerify(account,g,now)
                if(selectedMember!=null){
                    val member=selectedMember.member
                    try{
                        when{
                            store.ambiguousId(account,g,member)->store.retireAmbiguous(account,g,member)
                            !allowed(member,roots)->store.retire(account,g,selectedMember)
                            !current(member)->if(frontier.complete)store.retire(account,g,selectedMember)
                                else store.verifyLater(account,g,member,now+15*60_000L)
                            else->{
                                val remote=live(member)
                                val retained=registry.remote(account,member.id)?.sha256?.takeIf{proof(store,registry,account,member,it)>0}
                                val sha=retained?:NexusCloudIdentity.verifySelectedResumable(c,member.uri(account),member.path.substringAfterLast('/'),
                                    FgTeraboxClient.mime(member.path),remote,{!active()},requireFresh=true){_,_->}.sha256
                                if(!scopeCurrent())throw InterruptedIOException("Duplicate study paused")
                                // The actual just-completed readback was
                                // fenced by the exact URI before and after its
                                // entire digest. Provider/device wall-clock
                                // skew does not turn that proof into failure.
                                val observedAt=if(retained==null)registry.verifiedCloudReadbackAt(
                                    account,member.id,member.path,member.bytes,member.md5,sha)
                                    else proof(store,registry,account,member,sha)
                                check(observedAt>0L&&current(member))
                                store.verified(account,g,member,sha,observedAt,exactlyReadNow=retained==null)
                            }
                        }
                    }catch(failure:Exception){
                        if(!active()||failure is InterruptedException)throw failure
                        store.verifyLater(account,g,member,backoff(failure))
                    }
                    store.rescheduleNow(account,g);return
                }
                // A failed or temporarily inaccessible candidate cannot
                // stall the other verified SHA partitions of this group.
                val donorWork=store.nextReview(account,g,now)
                if(donorWork!=null){
                    val donor=donorWork.member;val sha=checkNotNull(donorWork.sha)
                    val keeperWork=store.keeper(account,g,sha,now)
                    if(keeperWork==null||keeperWork.member.id==donor.id||
                        (keeperWork.member.kind!="image"&&donor.kind=="image")){
                        val postponed=store.deferredPeer(account,g,sha,donor.id,now)
                        store.reviewState(account,g,donor,if(postponed==null)"survivor" else "pending",postponed?:0)
                    }else{
                        val keeper=keeperWork.member
                        // Core continues to own image-only duplicate review.
                        // Prefer one actual image survivor when a nonvisual
                        // path aliases it; never queue two-way deletion advice.
                        try{
                            if(!allowed(donor,roots)||!current(donor)){
                                if(frontier.complete||!allowed(donor,roots))store.retire(account,g,donorWork)
                                else store.reviewState(account,g,donor,"pending",now+15*60_000L)
                            }else if(!allowed(keeper,roots)||!current(keeper)){
                                if(frontier.complete||!allowed(keeper,roots))store.retire(account,g,keeperWork)
                                else store.keeperLater(account,g,keeper,now+15*60_000L)
                            }else{
                                // Revalidate the exact two independently
                                // measured originals; no recovered MD5-only
                                // candidate may produce a review.
                                live(donor)
                                try{live(keeper)}catch(failure:Exception){
                                    if(!active()||failure is InterruptedException)throw failure
                                    store.keeperLater(account,g,keeper,backoff(failure));store.rescheduleNow(account,g);return
                                }
                                val donorAt=proof(store,registry,account,donor,sha);val keeperAt=proof(store,registry,account,keeper,sha)
                                if(donorAt<=0||keeperAt<=0){
                                    // A current member whose registry proof
                                    // was withdrawn needs a fresh exact
                                    // readback, not a false absence finding.
                                    if(donorAt<=0)store.reverify(account,g,donorWork,now)
                                    if(keeperAt<=0)store.reverify(account,g,keeperWork,now)
                                }else{
                                    check(scopeCurrent()&&current(donor)&&current(keeper))
                                    val found=pair(donor,keeper)
                                    fun remote(m:Member)=NexusCloudOperations.Remote(account,m.id,m.path,m.bytes,m.md5)
                                    fun revision(m:Member)=FgCloudRevision.Selection(m.path,m.id,m.bytes,m.modified,m.md5)
                                    fun cleanup(d:Member,k:Member)=NexusCloudOperations.Cleanup("duplicate",sha,remote(k),k.modified,sha)
                                    // Prefer the deterministic physical survivor. If
                                    // an accepted description/protected binding
                                    // belongs to the other exact copy, invert the
                                    // pair only when that really preserves it.
                                    val normal=NexusVerifiedCleanup.current(c,remote(donor),revision(donor),cleanup(donor,keeper))
                                    val reverse=!normal&&NexusVerifiedCleanup.current(c,remote(keeper),revision(keeper),cleanup(keeper,donor))
                                    if(normal||reverse){
                                        val drop=if(normal)donor else keeper
                                        val kept=if(normal)keeper else donor
                                        val witness=pair(drop,kept)
                                        val policy=cleanup(drop,kept)
                                        val removed=NexusCloudOperations.deleteAutomaticallyVerified(c,drop.uri(account),remote(drop),
                                            witness.key,policy,{!active()}){scopeCurrent()&&current(drop)&&current(kept)&&
                                            proof(store,registry,account,drop,sha)>0&&proof(store,registry,account,kept,sha)>0}
                                        when(removed.state){
                                            "DELETED"->{
                                                store.retire(account,g,if(normal)donorWork else keeperWork)
                                                if(reverse)store.reviewState(account,g,donor,"survivor")
                                            }
                                            "RESTORED"->store.reviewState(account,g,donor,"survivor")
                                            else->store.reviewState(account,g,donor,"pending",now+15*60_000L)
                                        }
                                    }else{
                                        // Only genuinely blocked equivalence
                                        // metadata/active custody reaches Review.
                                        store.preparePair(account,found)
                                        if(registry.noteVerifiedDuplicateReview(account,donor.path,donor.id,donor.bytes,donor.md5,sha,
                                                keeper.path,keeper.id,keeper.md5,reason(found,sha),{scopeCurrent()})||
                                            refreshPending(index,registry,store,account,frontier,found,sha,scopeCurrent)){
                                            store.pairReceipt(account,found)
                                        }
                                        store.reviewState(account,g,donor,"pending",now+24*60*60_000L)
                                    }
                                }
                            }
                        }catch(failure:Exception){
                            if(!active()||failure is InterruptedException)throw failure
                            store.reviewState(account,g,donor,"pending",backoff(failure))
                        }
                    }
                    store.rescheduleNow(account,g);return
                }
                val next=store.waiting(account,g)
                if(next!=null)store.defer(account,g,next)else store.beginCleanup(account,g)
            }
            else->error("Unknown duplicate cohort phase")
        }
    }

    /** Caller owns the live Core automation generation and checked accounts.
     * Discovery and work pages are independent and keep exact progress across
     * interruption; one failed member does not determine another's contents. */
    @Synchronized fun run(c:Context,accounts:List<String>,keepGoing:()->Boolean,excluded:(String)->List<String>):Slice{
        val registry=NexusRegistry(c)
        val ticket=com.azrael.pixivdumpsync.AppPower.ticket(c)
        fun active()=keepGoing()&&!Thread.currentThread().isInterrupted&&com.azrael.pixivdumpsync.AppPower.current(c,ticket)
        var more=false;var retryAt=0L
        fun retry(value:Long){if(value>0)retryAt=if(retryAt==0L)value else minOf(retryAt,value)}
        Store(c).use{store->
            for(account in accounts){
                if(!active())break
                try{
                    val client=FgTeraboxClient.forScope(c,account);client.requireScope(account)
                    more=NexusCloudOperations.recoverRatingDeletes(c,account){!active()}||more
                    val roots=excluded(account).distinct().sorted()
                    FgTeraboxSearchIndex(c,client,account,null).use{index->
                        val frontier=index.artworkIntakeFrontier()
                        if(frontier.generation<=0)return@use
                        val identity=index.corpusCatalogueIdentity()
                        val policy=JSONObject().put("catalogue",identity).put("exactCleanup",1).put("excluded",org.json.JSONArray(roots)).toString()
                        fun currentPolicy()=active()&&excluded(account).distinct().sorted()==roots
                        var lastPolicyCheck=0L;var policyOkay=true
                        fun currentDuringRead():Boolean{
                            if(!active())return false
                            val elapsed=SystemClock.elapsedRealtime()
                            if(elapsed-lastPolicyCheck>=1000L){
                                policyOkay=currentPolicy();lastPolicyCheck=elapsed
                            }
                            return policyOkay
                        }
                        val deadline=SystemClock.elapsedRealtime()+5000L
                        for(lane in listOf("removed","positive")){
                            var edge=store.edge(account,lane,frontier.generation,policy)
                            var exhausted=false
                            do{
                                val groups=linkedMapOf<GroupKey,Long>()
                                val reviewDeltas=ArrayList<ReviewDelta>()
                                val tail=if(lane=="positive"){
                                    val page=index.duplicateMetadataPage(frontier.generation,edge.revision,edge.path,1024)
                                    for(entry in page){
                                        if(!active())throw InterruptedIOException("Duplicate scope changed")
                                        val source=Member.from(entry.source.media)
                                        reviewDeltas.add(ReviewDelta(lane,source,entry.source.revision))
                                        // The first peer proves a candidate
                                        // group exists, not which peer wins.
                                        if(entry.peerPath!=null&&allowed(source,roots)){
                                            val key=source.group;groups[key]=maxOf(groups[key]?:0L,entry.source.revision)
                                        }
                                    }
                                    exhausted=page.size<1024;page.lastOrNull()?.source
                                }else{
                                    val page=index.duplicateCohortRemovalPage(frontier.generation,edge.revision,edge.path,1024)
                                    for(entry in page){
                                        if(!active())throw InterruptedIOException("Duplicate scope changed")
                                        val departed=Member.from(entry.media);reviewDeltas.add(ReviewDelta(lane,departed,entry.revision))
                                        val key=departed.group;groups[key]=maxOf(groups[key]?:0L,entry.revision)
                                    }
                                    exhausted=page.size<1024;page.lastOrNull()
                                }
                                if(tail!=null){
                                    edge=Edge(frontier.generation,tail.revision,tail.media.path,policy)
                                    store.advance(account,lane,edge,groups,reviewDeltas,::currentPolicy)
                                }
                            }while(!exhausted&&currentPolicy()&&SystemClock.elapsedRealtime()<deadline)
                            more=more||!exhausted
                        }
                        val latest=index.artworkIntakeFrontier()
                        if(latest.generation!=frontier.generation||!currentPolicy())throw InterruptedIOException("Duplicate catalogue changed")
                        val job=store.next(account,latest.generation,policy,System.currentTimeMillis())
                        if(job!=null&&currentPolicy())try{
                            process(c,store,registry,index,account,latest,job,roots,::currentDuringRead,::currentPolicy)
                        }catch(failure:Exception){
                            if(!currentPolicy()||failure is InterruptedException)throw failure
                            val until=(failure as? com.openlocal.office.core.FgProviderRateGate.RateLimitedException)?.retryAtMs
                            // Reopen the current token in case an interrupted
                            // start persisted a fresh roster before failing.
                            store.deferCurrent(account,job,maxOf(System.currentTimeMillis()+15*60_000L,until?:0L))
                            retry(System.currentTimeMillis()+15*60_000L)
                        }
                        // Independent bounded derived-Review maintenance,
                        // never a condition on ordinary duplicate grouping.
                        if(currentPolicy()){
                            val seeded=store.seedReviewLinks(account)
                            val expanded=store.advanceReviewEvent(account)
                            val retired=retireOneReview(index,registry,store,account,latest,::currentPolicy)
                            more=more||seeded||expanded||retired
                            val reviewDue=store.reviewEarliest(account)
                            if(reviewDue!=null){if(reviewDue<=System.currentTimeMillis())more=true else retry(reviewDue)}
                        }
                        val next=store.earliest(account,frontier.generation,policy)
                        if(next!=null){if(next<=System.currentTimeMillis())more=true else retry(next)}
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
