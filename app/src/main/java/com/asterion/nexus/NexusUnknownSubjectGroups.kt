package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.PI

/** Durable, disjoint *consultation* cohorts. The native E08 representation is
 * retrieval geometry, not an independently calibrated identity classifier.
 * A cohort is admissible only when its angular cap proves a conservative
 * within-cohort similarity bound strictly above every observed alternative
 * that contributed to its admission. No chaining, canonical union, or
 * confidence assertion. The number of retained members is not capped; only
 * the source examples sent in each consultation are bounded. */
internal object NexusUnknownSubjectGroups {
    private val p=NexusCorpusProtocol
    data class Member(val image:Int,val sha:String,val raster:String,val proof:String)
    fun install(db:SQLiteDatabase){
        if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_unknown_group_eligible'",null).use{it.moveToFirst()})return
        db.beginTransactionNonExclusive();try{
            db.execSQL("CREATE TABLE IF NOT EXISTS nx_unknown_group(id TEXT PRIMARY KEY,scope TEXT NOT NULL,anchor INTEGER NOT NULL UNIQUE,anchor_proof TEXT NOT NULL,member_count INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_unknown_group_member(image INTEGER PRIMARY KEY,group_id TEXT NOT NULL,sha TEXT NOT NULL,raster TEXT NOT NULL,proof TEXT NOT NULL,pair TEXT,anchor_cosine REAL NOT NULL,alternative REAL NOT NULL,
                UNIQUE(group_id,sha),UNIQUE(group_id,raster))""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_unknown_group_rank ON nx_unknown_group(member_count DESC,id)")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_unknown_group_count_add AFTER INSERT ON nx_unknown_group_member BEGIN
                UPDATE nx_unknown_group SET member_count=member_count+1 WHERE id=NEW.group_id; END""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_unknown_group_count_remove AFTER DELETE ON nx_unknown_group_member BEGIN
                UPDATE nx_unknown_group SET member_count=member_count-1 WHERE id=OLD.group_id; END""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_unknown_group_member_radius ON nx_unknown_group_member(group_id,anchor_cosine)")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_unknown_group_member_alternative ON nx_unknown_group_member(group_id,alternative)")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_unknown_group_member_pair ON nx_unknown_group_member(pair)")
            // Replay only historical exact retained views, not Library
            // originals or a new raster scan, when introducing grouped
            // consultation into an existing installation.
            db.execSQL("CREATE TABLE IF NOT EXISTS nx_unknown_group_frontier(slot INTEGER PRIMARY KEY,last_image INTEGER NOT NULL,through_image INTEGER NOT NULL)")
            db.execSQL("INSERT OR IGNORE INTO nx_unknown_group_frontier SELECT 1,0,COALESCE(MAX(image),0) FROM nx_unknown_view")
            // On anchor loss dissolve this retrieval cohort and schedule its
            // surviving observations for fresh comparisons, not a CH split.
            // A non-anchor loss removes only the unsupported observation.
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_unknown_group_view_lost AFTER DELETE ON nx_unknown_view BEGIN
                INSERT OR IGNORE INTO nx_unknown_pending(image,due) SELECT m.image,0 FROM nx_unknown_group_member m JOIN nx_unknown_group g ON g.id=m.group_id
                    WHERE g.anchor=OLD.image AND m.image<>OLD.image;
                DELETE FROM nx_unknown_group_member WHERE image=OLD.image OR group_id IN (SELECT id FROM nx_unknown_group WHERE anchor=OLD.image);
                DELETE FROM nx_unknown_group WHERE anchor=OLD.image;
            END""")
            // An edge receipt can be withdrawn independently of a view.
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_unknown_group_pair_lost AFTER DELETE ON nx_unknown_pair BEGIN
                INSERT OR IGNORE INTO nx_unknown_pending(image,due) SELECT image,0 FROM nx_unknown_group_member WHERE pair=OLD.id;
                DELETE FROM nx_unknown_group_member WHERE pair=OLD.id;
            END""")
            // Durable threshold transitions are independent of the roster cursor.
            // The queue contains only exact cohort identities, never labels.
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_unknown_group_eligible(
                group_id TEXT PRIMARY KEY,anchor INTEGER NOT NULL,proof TEXT NOT NULL,due INTEGER NOT NULL DEFAULT 0) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_unknown_group_eligible_due ON nx_unknown_group_eligible(due,group_id)")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_unknown_group_eligible_add AFTER UPDATE OF member_count ON nx_unknown_group
                WHEN OLD.member_count<3 AND NEW.member_count>=3 BEGIN
                INSERT OR IGNORE INTO nx_unknown_group_eligible(group_id,anchor,proof) VALUES(NEW.id,NEW.anchor,NEW.anchor_proof); END""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_unknown_group_eligible_remove AFTER UPDATE OF member_count ON nx_unknown_group
                WHEN NEW.member_count<3 BEGIN DELETE FROM nx_unknown_group_eligible WHERE group_id=NEW.id; END""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_unknown_group_eligible_delete AFTER DELETE ON nx_unknown_group BEGIN
                DELETE FROM nx_unknown_group_eligible WHERE group_id=OLD.id; END""")
            // One-time upgrade from earlier grouped indexes: seed only retained
            // eligible groups. No original scan or roster cursor rewind.
            db.execSQL("""INSERT OR IGNORE INTO nx_unknown_group_eligible(group_id,anchor,proof)
                SELECT id,anchor,anchor_proof FROM nx_unknown_group WHERE member_count>=3""")
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun seed(db:SQLiteDatabase):Boolean{
        val cursor=db.rawQuery("SELECT last_image,through_image FROM nx_unknown_group_frontier WHERE slot=1",null).use{r->if(!r.moveToFirst())null else r.getInt(0) to r.getInt(1)}?:return false
        if(cursor.first>=cursor.second)return false
        val rows=db.rawQuery("SELECT image FROM nx_unknown_view WHERE image>? AND image<=? ORDER BY image LIMIT 64",arrayOf(cursor.first.toString(),cursor.second.toString())).use{r->buildList{while(r.moveToNext())add(r.getInt(0))}}
        db.beginTransactionNonExclusive();try{
            for(image in rows)db.execSQL("INSERT OR IGNORE INTO nx_unknown_pending(image) VALUES(?)",arrayOf(image))
            db.execSQL("UPDATE nx_unknown_group_frontier SET last_image=? WHERE slot=1",arrayOf(rows.lastOrNull()?:cursor.second));db.setTransactionSuccessful()
        }finally{db.endTransaction()};return rows.isNotEmpty()
    }
    /** Triangle inequality on spherical angular distance. Any two vectors
     * whose angle from the exact anchor is <= radius have similarity >= this
     * lower bound. No fitted or arbitrary identity cutoff is introduced. */
    internal fun lowerBound(minAnchorCosine:Double):Double{
        require(minAnchorCosine.isFinite()&&minAnchorCosine in -1.0..1.0)
        return cos(minOf(PI,2*acos(minAnchorCosine)))
    }
    fun group(db:SQLiteDatabase,image:Int):String?=db.rawQuery("SELECT group_id FROM nx_unknown_group_member WHERE image=?",arrayOf(image.toString())).use{if(it.moveToFirst())it.getString(0)else null}
    fun anchor(db:SQLiteDatabase,group:String,scope:String):Int?=db.rawQuery("SELECT anchor FROM nx_unknown_group WHERE id=? AND scope=?",arrayOf(group,scope)).use{if(it.moveToFirst())it.getInt(0)else null}
    private fun current(db:SQLiteDatabase,m:Member,scope:String):Boolean=db.rawQuery("SELECT 1 FROM nx_unknown_view WHERE image=? AND sha=? AND raster=? AND proof=? AND scope=?",arrayOf(m.image.toString(),m.sha,m.raster,m.proof,scope)).use{it.moveToFirst()}
    private fun insert(db:SQLiteDatabase,m:Member,id:String,pair:String?,similarity:Double,alternative:Double){
        db.execSQL("INSERT INTO nx_unknown_group_member VALUES(?,?,?,?,?,?,?,?)",arrayOf<Any?>(m.image,id,m.sha,m.raster,m.proof,pair,similarity,alternative))
    }
    /** Existing exact source-location linkage is not independent
     * corroboration, even if a distinct raster/encoding was observed. */
    private fun sharesGroupSource(db:SQLiteDatabase,sha:String,group:String):Boolean{
        if(!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='fusion_e08_review_source_links'",null).use{it.moveToFirst()})return false
        return db.rawQuery("""WITH RECURSIVE linked(sha) AS(
            SELECT ? UNION SELECT second.source_sha FROM linked
            JOIN fusion_e08_review_source_links first ON first.source_sha=linked.sha
            JOIN fusion_e08_review_source_links second ON second.location_key=first.location_key
            ) SELECT 1 FROM linked JOIN nx_unknown_group_member m ON m.sha=linked.sha WHERE m.group_id=? LIMIT 1""",
            arrayOf(sha,group)).use{it.moveToFirst()}
    }
    /** Called with an actual, source-current pair in the same writer
     * transaction. Runner-up is mandatory; a single retrieved neighbor alone
     * cannot establish observed separation. A member of another cohort is
     * never merged merely because it was nearest in one direction. */
    fun admit(db:SQLiteDatabase,scope:String,pair:String,anchor:Member,member:Member,similarity:Double,runnerUp:Double?,compared:Int):Boolean{
        if(compared<2||runnerUp==null||!runnerUp.isFinite()||!similarity.isFinite()||similarity<=0||similarity<=runnerUp||
            anchor.image==member.image||anchor.sha==member.sha||anchor.raster==member.raster||!current(db,anchor,scope)||!current(db,member,scope))return false
        if(group(db,member.image)!=null)return false
        val existing=group(db,anchor.image)
        val anchorContrary=contradictionFloor(db,scope,anchor,member,existing)
        val memberContrary=contradictionFloor(db,scope,member,anchor,existing)
        val alternative=maxOf(runnerUp,anchorContrary,memberContrary)
        if(similarity<=alternative)return false
        if(existing==null){
            val id=p.digest(JSONObject().put("scope",scope).put("anchor",anchor.sha).put("proof",anchor.proof))
            db.execSQL("INSERT INTO nx_unknown_group(id,scope,anchor,anchor_proof) VALUES(?,?,?,?)",arrayOf(id,scope,anchor.image,anchor.proof))
            insert(db,anchor,id,null,1.0,anchorContrary);insert(db,member,id,pair,similarity,maxOf(runnerUp,memberContrary))
            return true
        }
        if(!db.rawQuery("SELECT 1 FROM nx_unknown_group WHERE id=? AND scope=? AND anchor=? AND anchor_proof=?",arrayOf(existing,scope,anchor.image.toString(),anchor.proof)).use{it.moveToFirst()})return false
        if(db.rawQuery("SELECT 1 FROM nx_unknown_group_member WHERE group_id=? AND (sha=? OR raster=?)",arrayOf(existing,member.sha,member.raster)).use{it.moveToFirst()}||
            sharesGroupSource(db,member.sha,existing))return false
        val limits=db.rawQuery("SELECT MIN(anchor_cosine),MAX(alternative),COUNT(*) FROM nx_unknown_group_member WHERE group_id=?",arrayOf(existing)).use{it.moveToFirst();Triple(it.getDouble(0),it.getDouble(1),it.getLong(2))}
        // A more confusing alternative is a reason to keep the candidate
        // separate, not to grow or relabel the old group. The cap bounds ALL
        // existing/new members without a full pairwise scan.
        if((if(limits.third==1L)similarity else lowerBound(minOf(limits.first,similarity)))<=maxOf(limits.second,alternative))return false
        // The anchor's independently observed contrary floor belongs to
        // its own retained member row, not an invented member observation.
        db.execSQL("UPDATE nx_unknown_group_member SET alternative=MAX(alternative,?) WHERE group_id=? AND image=?",
            arrayOf(anchorContrary,existing,anchor.image))
        insert(db,member,existing,pair,similarity,maxOf(runnerUp,memberContrary))
        return true
    }
    /** A contradicted grouping must not immediately reconstruct itself
     * from the same narrower evidence. Retain exact contrary comparisons
     * until either source proof or its independence family changes. */
    fun installContradictions(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_unknown_group_contradiction(query INTEGER NOT NULL,other INTEGER NOT NULL,
            proof TEXT NOT NULL,other_proof TEXT NOT NULL,score REAL NOT NULL,epoch INTEGER NOT NULL,
            PRIMARY KEY(query,other)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_unknown_group_contradiction_other ON nx_unknown_group_contradiction(other)")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_unknown_group_contradiction_lost AFTER DELETE ON nx_unknown_view BEGIN
            DELETE FROM nx_unknown_group_contradiction WHERE query=OLD.image OR other=OLD.image;
            END""")
    }
    private fun contradictionFloor(db:SQLiteDatabase,scope:String,query:Member,joining:Member,groupId:String?):Double{
        if(!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_unknown_group_contradiction'",null).use{it.moveToFirst()})return -1.0
        return db.rawQuery("""SELECT MAX(d.score) FROM nx_unknown_group_contradiction d JOIN nx_unknown_view v
            ON v.image=d.other AND v.proof=d.other_proof AND v.scope=? JOIN nx_unknown_family_epoch e ON e.slot=1 AND e.epoch=d.epoch
            WHERE d.query=? AND d.proof=? AND d.other<>? AND NOT EXISTS(SELECT 1 FROM nx_unknown_group_member m
            WHERE m.image=d.other AND m.group_id=?)""",arrayOf(scope,query.image.toString(),query.proof,joining.image.toString(),groupId.orEmpty())).use{
            if(it.moveToFirst()&&!it.isNull(0))it.getDouble(0)else -1.0
        }
    }
    /** A wider approximate comparison may discover an exact current
     * outside alternative that the old signature cells missed. Update the
     * actual observed alternative frontier; withdraw only the unsupported
     * retrieval hypothesis, never the underlying image or identity. */
    fun reconsiderAlternative(db:SQLiteDatabase,scope:String,groupId:String,member:Member,outside:Member,score:Double):Boolean{
        require(score.isFinite()&&score in -1.0..1.0)
        if(!current(db,member,scope)||!current(db,outside,scope)||member.sha==outside.sha||
            member.raster==outside.raster||group(db,outside.image)==groupId||sharesGroupSource(db,outside.sha,groupId))return false
        val info=db.rawQuery("""SELECT g.anchor,m.alternative,m.pair FROM nx_unknown_group g JOIN nx_unknown_group_member m
            ON m.group_id=g.id WHERE g.id=? AND g.scope=? AND m.image=? AND m.proof=?""",
            arrayOf(groupId,scope,member.image.toString(),member.proof)).use{
            if(it.moveToFirst())Triple(it.getInt(0),it.getDouble(1),if(it.isNull(2))null else it.getString(2))else null
        }?:return false
        if(score<=info.second)return false
        val minCos=db.rawQuery("SELECT MIN(anchor_cosine) FROM nx_unknown_group_member WHERE group_id=?",arrayOf(groupId)).use{
            it.moveToFirst();it.getDouble(0)
        }
        if(score<lowerBound(minCos)){
            db.execSQL("UPDATE nx_unknown_group_member SET alternative=? WHERE group_id=? AND image=?",arrayOf(score,groupId,member.image))
            if(info.third!=null){
                val previous=db.rawQuery("SELECT receipt FROM nx_unknown_pair WHERE id=?",arrayOf(info.third)).use{
                    if(it.moveToFirst())JSONObject(it.getString(0))else null
                }
                previous?.let{
                    it.put("nextSimilarity",score).put("expandedAlternativeSource",outside.sha)
                        .put("expandedAlternativeProof",outside.proof)
                    db.execSQL("UPDATE nx_unknown_pair SET receipt=? WHERE id=?",arrayOf(it.toString(),info.third))
                }
            }
            return false
        }
        val epoch=db.rawQuery("SELECT epoch FROM nx_unknown_family_epoch WHERE slot=1",null).use{it.moveToFirst();it.getLong(0)}
        db.execSQL("INSERT OR REPLACE INTO nx_unknown_group_contradiction VALUES(?,?,?,?,?,?)",
            arrayOf(member.image,outside.image,member.proof,outside.proof,score,epoch))
        if(member.image==info.first){
            // The anchor itself has a competing current alternative. Its
            // old cap cannot support the group, so schedule surviving views.
            db.execSQL("INSERT OR IGNORE INTO nx_unknown_pending(image,due) SELECT image,0 FROM nx_unknown_group_member WHERE group_id=?",arrayOf(groupId))
            db.execSQL("DELETE FROM nx_unknown_pair WHERE id IN (SELECT pair FROM nx_unknown_group_member WHERE group_id=? AND pair IS NOT NULL)",arrayOf(groupId))
            db.execSQL("DELETE FROM nx_unknown_group_member WHERE group_id=?",arrayOf(groupId))
            db.execSQL("DELETE FROM nx_unknown_group WHERE id=?",arrayOf(groupId))
        }else{
            db.execSQL("INSERT OR IGNORE INTO nx_unknown_pending(image,due) VALUES(?,0)",arrayOf(member.image))
            if(info.third!=null)db.execSQL("DELETE FROM nx_unknown_pair WHERE id=?",arrayOf(info.third))
            db.execSQL("DELETE FROM nx_unknown_group_member WHERE group_id=? AND image=?",arrayOf(groupId,member.image))
        }
        return true
    }
    data class Cohort(val id:String,val scope:String,val size:Long,val sample:List<Pair<Int,JSONObject>>,val lower:Double,val alternative:Double)
    /** Current source examples are a bounded consultation page, not the
     * stored population. Emit one group rather than all of its pair edges.
     * A group must retain at least three independent source observations. */
    fun cohorts(db:SQLiteDatabase,edition:String,authority:Long,limit:Int,budget:Int,
                after:NexusUnknownSubjectPagination.GroupKey?,currentSample:(Cohort)->Boolean):NexusUnknownSubjectPagination.Page<NexusUnknownSubjectPagination.GroupKey,Cohort> =
        NexusUnknownSubjectPagination.scan(after,limit,budget,load={key,step->
            val continuation=if(key==null)"" else " AND (g.member_count<? OR (g.member_count=? AND g.id>?))"
            db.rawQuery("""SELECT g.id,g.scope,g.anchor,g.member_count,
              (SELECT MIN(m.anchor_cosine) FROM nx_unknown_group_member m WHERE m.group_id=g.id),
              (SELECT MAX(m.alternative) FROM nx_unknown_group_member m WHERE m.group_id=g.id)
            FROM nx_unknown_group g WHERE g.member_count>=3
            AND EXISTS(SELECT 1 FROM fusion_native_recognition_evidence n WHERE n.image_id=g.anchor AND n.proof=g.anchor_proof AND n.edition=? AND n.authority=?)
            $continuation ORDER BY g.member_count DESC,g.id LIMIT ?""",
            (listOf(edition,authority.toString())+(key?.let{listOf(it.count.toString(),it.count.toString(),it.id)}?:emptyList())+step.toString()).toTypedArray()).use{r->buildList{
                while(r.moveToNext()){
                    val group=Cohort(r.getString(0),r.getString(1),r.getLong(3),emptyList(),lowerBound(r.getDouble(4)),r.getDouble(5))
                    add(NexusUnknownSubjectPagination.Row(NexusUnknownSubjectPagination.GroupKey(group.size,group.id),group to r.getInt(2)))
                }
            }}
        },admit={ (group,anchor)->
            if(group.lower<=group.alternative)null else {
                // A cohort may predate a later source-family correction.
                // Search its retained witnesses for distinct actual source
                // families, not merely the first four image IDs.
                val sample=mutableListOf<Pair<Int,JSONObject>>();val families=hashSetOf<String>()
                var offset=0
                while(sample.size<4){
                    val page=db.rawQuery("""SELECT m.image,v.witness,m.sha FROM nx_unknown_group_member m JOIN nx_unknown_view v ON v.image=m.image AND v.proof=m.proof AND v.scope=?
                        WHERE m.group_id=? ORDER BY CASE WHEN m.image=? THEN 0 ELSE 1 END,m.anchor_cosine,m.image LIMIT 32 OFFSET ?""",
                        arrayOf(group.scope,group.id,anchor.toString(),offset.toString())).use{r->buildList{
                            while(r.moveToNext())add(Triple(r.getInt(0),JSONObject(r.getString(1)),r.getString(2)))
                        }}
                    if(page.isEmpty())break
                    offset+=page.size
                    for((image,witness,sha) in page){
                        val family=com.ailm.android.runtime.StandaloneRuntime.e08ReviewSourceFamily(sha)
                        if(families.add(family))sample.add(image to witness)
                        if(sample.size>=4)break
                    }
                }
                if(sample.size<3)null else group.copy(sample=sample).takeIf(currentSample)
            }
        })
    fun receipt(group:Cohort)=JSONObject().put("schema","nexus.unknown-subject-retrieval/1").put("id",group.id).put("scope",group.scope)
        .put("sources",JSONArray(group.sample.map{it.second})).put("similarity",group.lower).put("observedAlternativeFrontier",group.alternative)
        .put("memberCount",group.size).put("sourceSampleComplete",group.sample.size.toLong()==group.size)
        .put("grouping","angular-cap-consultation-hypothesis").put("status","possible-recurring-unresolved-subject")
        .put("searchComplete",false).put("identityAccepted",false).put("canonicalWrite",false).put("identityCalibrationAvailable",false)
}
