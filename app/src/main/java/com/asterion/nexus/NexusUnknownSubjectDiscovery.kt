package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.ailm.android.runtime.CoreOwnerArtworkAnalysis
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.runtime.StandaloneRuntime
import com.ailm.android.runtime.exactReviewSourceRevision
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.sqrt

/** Incremental retrieval of recurring *unresolved* single-subject visual
 * observations. The calibrated native rejection establishes only no known
 * match. Angular retrieval helps prioritize independent corroborating views;
 * neither a neighbor nor a bucket is an identity, confidence or approval. */
internal object NexusUnknownSubjectDiscovery {
    private val p=NexusCorpusProtocol
    private var publicTurn=false
    private fun install(db:SQLiteDatabase){
        if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_unknown_pair'",null).use{it.moveToFirst()})return
        db.beginTransactionNonExclusive();try{
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_unknown_frontier(slot INTEGER PRIMARY KEY,last_row INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_unknown_pending(image INTEGER PRIMARY KEY,due INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_unknown_view(image INTEGER PRIMARY KEY,sha TEXT NOT NULL,proof TEXT NOT NULL,scope TEXT NOT NULL,raster TEXT NOT NULL,features TEXT NOT NULL,witness TEXT NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_unknown_band(scope TEXT NOT NULL,band INTEGER NOT NULL,bucket INTEGER NOT NULL,image INTEGER NOT NULL,PRIMARY KEY(scope,band,bucket,image)) WITHOUT ROWID")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_unknown_band_image ON nx_unknown_band(image)")
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_unknown_pair(id TEXT PRIMARY KEY,scope TEXT NOT NULL,left_image INTEGER NOT NULL,right_image INTEGER NOT NULL,receipt TEXT NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_unknown_pair_left ON nx_unknown_pair(left_image)")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_unknown_pair_right ON nx_unknown_pair(right_image)")
        db.execSQL("INSERT OR IGNORE INTO nx_unknown_frontier VALUES(1,0)")
        for(table in listOf("fusion_native_recognition_evidence","fusion_image_subjects","fusion_native_series_membership","fusion_image_fingerprints","nexus_artwork_catalog_bindings","images")){
            for(op in listOf("INSERT","UPDATE","DELETE")){
                val side=if(op=="DELETE")"OLD"else "NEW"
                // Immediately invalidate any proposal depending on a changed
                // source. Re-admission always reopens the current native proof.
                val event=if(table=="images"&&op=="UPDATE")"UPDATE OF active,uri,size_bytes,modified_at_ms,last_modified_ms"else op
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_unknown_${table}_$op AFTER $event ON $table BEGIN
                    DELETE FROM nx_unknown_pair WHERE left_image=$side.image_id OR right_image=$side.image_id;
                    DELETE FROM nx_unknown_band WHERE image=$side.image_id;
                    DELETE FROM nx_unknown_view WHERE image=$side.image_id;
                    INSERT OR REPLACE INTO nx_unknown_pending(image,due) SELECT $side.image_id,0
                        WHERE EXISTS(SELECT 1 FROM fusion_native_recognition_evidence WHERE image_id=$side.image_id);
                    END""")
            }
        }
        db.setTransactionSuccessful()}finally{db.endTransaction()}
    }
    /** Strict admission: do not confuse lack of recognition, missing candidate
     * comparisons, occlusion or a mixed/ambiguous partition with novelty. */
    internal fun unknown(e:JSONObject):Boolean{
        if(e.optString("schema")!="nexus.core-native-recognition/1"||e.optString("interpretation")!="grounded-interpretation"||!e.optBoolean("originalCharacter")||e.optJSONObject("filingTaxonomy")==null)return false
        val subjects=e.optJSONArray("subjects")?:return false
        if(subjects.length()!=1)return false
        val s=subjects.optJSONObject(0)?:return false
        if(!s.has("identity")||!s.isNull("identity")||s.optString("status")!="unknown-under-calibrated-scope")return false
        val members=s.optJSONArray("members")?:return false
        return members.length()>0&&(0 until members.length()).all{i->
            val m=members.optJSONObject(i)?:return@all false
            val h=m.optJSONObject("openSetHypothesis")?:return@all false
            m.optBoolean("pageScanComplete")&&m.optString("status")=="unknown-under-calibrated-scope"&&
                h.optString("state")=="supported-no-known-match"&&h.optBoolean("candidateCoverageComplete")&&h.optInt("missingCandidateComparisons",-1)==0
        }
    }
    private fun vector(a:JSONArray):DoubleArray{
        require(a.length()>1)
        val v=DoubleArray(a.length()){a.getDouble(it)};require(v.all(Double::isFinite))
        val norm=sqrt(v.sumOf{it*it});require(norm.isFinite()&&norm>0)
        return DoubleArray(v.size){v[it]/norm}
    }
    /** Multi-band locality search only prioritizes comparisons. The full
     * normalized vectors, not their signatures, supply the returned score. */
    internal fun bands(v:DoubleArray):IntArray=IntArray(4){band->
        var bits=0
        for(bit in 0 until 8){
            val i=(band*19+bit*31)%v.size;val j=(band*43+bit*17+1)%v.size
            if(v[i]>v[j])bits=bits or (1 shl bit)
        };bits
    }
    private fun vector(e:JSONObject):DoubleArray{
        val f=e.getJSONObject("learnedFeatures");require(f.getBoolean("learningAllowed")&&f.getInt("groupCount")==1)
        val s=f.getJSONArray("subjects");require(s.length()==1&&s.getJSONObject(0).getInt("subjectIndex")==0)
        return vector(s.getJSONObject(0).getJSONArray("embedding"))
    }
    /** A later signed catalog revision may resolve an earlier open-set
     * subject. Old witnesses remain historical evidence, not current novelty. */
    private fun taxonomyCurrent(c:Context,pin:JSONObject?):Boolean{
        if(pin==null)return false
        val id=pin.optString("namespace");if(!p.uuid.matches(id))return false
        val row=NexusKnowledgeFiles.current(c,id)?:return false
        return row.optString("revision")==pin.optString("revision")&&row.optString("sha256")==pin.optString("sha")
    }
    private data class View(val image:Int,val sha:String,val proof:String,val scope:String,val raster:String,val v:DoubleArray,val witness:JSONObject)
    private fun live(c:Context,db:SQLiteDatabase,id:Int,ref:CoreOwnerArtworkAnalysis.Ref,s:CancellationSignal):View?{
        val loc=StandaloneRuntime.nexusRatingSource(id)?:return null
        val revision=exactReviewSourceRevision(id,loc)?:return null
        val row=db.rawQuery("""SELECT n.proof,n.evidence FROM fusion_native_recognition_evidence n
            JOIN images i ON i.image_id=n.image_id AND i.active=1
            WHERE n.image_id=? AND n.edition=? AND n.authority=? AND n.source_revision=?
            AND NOT EXISTS(SELECT 1 FROM fusion_native_series_membership m WHERE m.image_id=n.image_id)
            AND NOT EXISTS(SELECT 1 FROM fusion_image_subjects x WHERE x.image_id=n.image_id AND x.resolved_character_id IS NOT NULL)""",
            arrayOf(id.toString(),ref.edition,ref.authority.toString(),revision),s).use{r->
                if(!r.moveToFirst())null else (r.getString(0) to JSONObject(r.getString(1))).takeUnless{r.moveToNext()}
            }?:return null
        val (proof,e)=row;if(!unknown(e)||!p.sha.matches(proof)||p.digest(e)!=proof||!taxonomyCurrent(c,e.optJSONObject("filingTaxonomy")))return null
        val original=e.getJSONObject("original");val sha=original.getString("sha256")
        val source=StandaloneRuntime.e08SemanticOriginal(sha,Long.MAX_VALUE)?:return null
        if(source.imageId!=id||source.bytes!=original.getLong("size"))return null
        val roster=e.getString("recognitionRosterDigest");require(p.sha.matches(roster))
        val scope=p.digest(JSONObject().put("edition",ref.edition).put("authority",ref.authority)
            .put("roster",roster).put("review",e.optString("recognitionReviewDigest")).put("taxonomy",e.getJSONObject("taxonomy")))
        val features=vector(e)
        val witness=NexusCoreRecognitionNative(c).verifyTaxonomyStudySource(ref,proof,e,s){
            require(StandaloneRuntime.e08SemanticOriginalCurrent(source)&&loc.matchesRevision(StandaloneRuntime.nexusRatingSource(id)))
            require(db.rawQuery("SELECT 1 FROM fusion_native_recognition_evidence WHERE image_id=? AND proof=?",arrayOf(id.toString(),proof)).use{it.moveToFirst()})
        }
        return View(id,sha,proof,scope,witness.getString("raster"),features,witness.put("sourceRevision",revision).put("filingTaxonomy",e.getJSONObject("filingTaxonomy")))
    }
    private fun remove(db:SQLiteDatabase,id:Int){
        db.execSQL("DELETE FROM nx_unknown_pair WHERE left_image=? OR right_image=?",arrayOf(id,id))
        db.execSQL("DELETE FROM nx_unknown_band WHERE image=?",arrayOf(id))
        db.execSQL("DELETE FROM nx_unknown_view WHERE image=?",arrayOf(id))
    }
    private fun seed(db:SQLiteDatabase):Boolean{
        val after=db.rawQuery("SELECT last_row FROM nx_unknown_frontier WHERE slot=1",null).use{it.moveToFirst();it.getLong(0)}
        if(after<0)return false
        val rows=db.rawQuery("SELECT rowid,image_id FROM fusion_native_recognition_evidence WHERE rowid>? ORDER BY rowid LIMIT 128",arrayOf(after.toString())).use{r->buildList{while(r.moveToNext())add(r.getLong(0) to r.getInt(1))}}
        db.beginTransactionNonExclusive();try{
            for((_,id) in rows)db.execSQL("INSERT OR IGNORE INTO nx_unknown_pending(image) VALUES(?)",arrayOf(id))
            db.execSQL("UPDATE nx_unknown_frontier SET last_row=? WHERE slot=1",arrayOf(rows.lastOrNull()?.first?:-1L));db.setTransactionSuccessful()
        }finally{db.endTransaction()};return rows.isNotEmpty()
    }
    @Synchronized fun runSlice(c:Context,s:CancellationSignal):Boolean=LocalDatabase(c).use{local->
        val db=local.writableDatabase;install(db);NexusUnknownSubjectGroups.install(db);val seeded=seed(db) or NexusUnknownSubjectGroups.seed(db)
        val selection=(NexusCoreRecognitionNative(c).selection() as? CoreOwnerArtworkAnalysis.Selection.Selected)?.ref?:return@use seeded
        val reconsidered=try{NexusUnknownSubjectReconsideration.runSlice(c,db,selection,s)}
            catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){s.throwIfCanceled();false}
        if(reconsidered)return@use true
        // Give exact public identity leads a durable work slice. They can
        // extend K07 before the next recognition roster is available.
        publicTurn=!publicTurn
        if(publicTurn&&NexusUnknownPublicIdentity.runSlice(c,db,selection,s))return@use true
        val id=db.rawQuery("SELECT image FROM nx_unknown_pending WHERE due<=? ORDER BY due,image LIMIT 1",arrayOf(System.currentTimeMillis().toString())).use{if(it.moveToFirst())it.getInt(0) else null}
            ?:return@use if(!publicTurn)NexusUnknownPublicIdentity.runSlice(c,db,selection,s)||seeded else seeded
        try{
            s.throwIfCanceled();val v=live(c,db,id,selection,s)
            if(v==null){remove(db,id);db.delete("nx_unknown_pending","image=?",arrayOf(id.toString()));return@use true}
            val bands=bands(v.v);val ids=linkedSetOf<Int>()
            for((band,bucket) in bands.withIndex())db.rawQuery("SELECT image FROM nx_unknown_band WHERE scope=? AND band=? AND bucket=? AND image<>? ORDER BY image LIMIT 64",arrayOf(v.scope,band.toString(),bucket.toString(),id.toString())).use{r->while(r.moveToNext())ids.add(r.getInt(0))}
            val ranked=ids.mapNotNull{other->db.rawQuery("SELECT sha,raster,features FROM nx_unknown_view WHERE image=? AND scope=?",arrayOf(other.toString(),v.scope)).use{r->
                if(!r.moveToFirst()||r.getString(0)==v.sha||r.getString(1)==v.raster)null else {
                    val w=vector(JSONArray(r.getString(2)));if(w.size!=v.v.size)null else other to w.indices.sumOf{w[it]*v.v[it]}.coerceIn(-1.0,1.0)
                }
            }}.sortedWith(compareByDescending<Pair<Int,Double>>{it.second}.thenBy{it.first})
            // Reverify the strongest independently sourced retrieval candidate.
            // This remains a ranked possible recurrence, not a CH assignment.
            val best=ranked.firstOrNull()?.takeIf{it.second>0}?.let{rank->live(c,db,rank.first,selection,s)?.takeIf{it.scope==v.scope&&it.sha!=v.sha&&it.raster!=v.raster&&it.v.size==v.v.size}}
            // A retrieved member can point to an existing consultation
            // anchor, but must be compared directly to that exact anchor.
            // Other provisional members are not outside alternatives. The
            // conservative cap, not transitivity, must justify admission.
            val proposedGroup=best?.let{NexusUnknownSubjectGroups.group(db,it.image)}
            val anchorCandidate=proposedGroup?.let{NexusUnknownSubjectGroups.anchor(db,it,v.scope)}?.let{anchor->
                if(anchor==best?.image)best else live(c,db,anchor,selection,s)?.takeIf{it.scope==v.scope&&it.sha!=v.sha&&it.raster!=v.raster&&it.v.size==v.v.size}
            }?:best
            val rival=ranked.firstOrNull{(image,_)->image!=anchorCandidate?.image&&
                (proposedGroup==null||NexusUnknownSubjectGroups.group(db,image)!=proposedGroup)}?.let{rank->
                    live(c,db,rank.first,selection,s)?.takeIf{it.scope==v.scope&&it.sha!=v.sha&&it.raster!=v.raster&&it.v.size==v.v.size}
                }
            val outside=rival?.let{v.v.indices.sumOf{i->v.v[i]*it.v[i]}.coerceIn(-1.0,1.0)}
            s.throwIfCanceled();require(exactReviewSourceRevision(id,StandaloneRuntime.nexusRatingSource(id))==v.witness.getString("sourceRevision")&&taxonomyCurrent(c,v.witness.optJSONObject("filingTaxonomy")))
            db.beginTransactionNonExclusive();try{
                require(db.rawQuery("SELECT 1 FROM fusion_native_recognition_evidence WHERE image_id=? AND proof=?",arrayOf(id.toString(),v.proof)).use{it.moveToFirst()})
                remove(db,id)
                db.execSQL("INSERT INTO nx_unknown_view VALUES(?,?,?,?,?,?,?)",arrayOf(id,v.sha,v.proof,v.scope,v.raster,JSONArray(v.v.toList()).toString(),v.witness.toString()))
                for((band,bucket) in bands.withIndex())db.execSQL("INSERT INTO nx_unknown_band VALUES(?,?,?,?)",arrayOf(v.scope,band,bucket,id))
                fun retain(other:View,alternative:Double?,cohort:Boolean):String{
                    val roots=listOf(v,other).sortedBy{it.sha}
                    val pair=p.digest(JSONObject().put("scope",v.scope).put("sources",JSONArray(roots.map{it.sha})))
                    val receipt=JSONObject().put("schema","nexus.unknown-subject-retrieval/1").put("id",pair).put("scope",v.scope)
                        .put("sources",JSONArray(roots.map{it.witness})).put("similarity",v.v.indices.sumOf{v.v[it]*other.v[it]}.coerceIn(-1.0,1.0))
                        .put("comparedCandidates",ranked.size).put("nextSimilarity",alternative?:JSONObject.NULL)
                        .put("consultationAnchorComparison",cohort).put("status","possible-recurring-unresolved-subject").put("searchComplete",false).put("identityAccepted",false).put("canonicalWrite",false)
                    db.execSQL("INSERT OR REPLACE INTO nx_unknown_pair VALUES(?,?,?,?,?)",arrayOf(pair,v.scope,roots[0].image,roots[1].image,receipt.toString()))
                    return pair
                }
                fun current(other:View)=db.rawQuery("SELECT 1 FROM nx_unknown_view WHERE image=? AND proof=?",arrayOf(other.image.toString(),other.proof)).use{it.moveToFirst()}
                var grouped=false
                if(anchorCandidate!=null&&outside!=null&&rival!=null&&current(anchorCandidate)&&current(rival)){
                    val pair=retain(anchorCandidate,outside,true)
                    grouped=NexusUnknownSubjectGroups.admit(db,v.scope,pair,
                        NexusUnknownSubjectGroups.Member(anchorCandidate.image,anchorCandidate.sha,anchorCandidate.raster,anchorCandidate.proof),
                        NexusUnknownSubjectGroups.Member(v.image,v.sha,v.raster,v.proof),v.v.indices.sumOf{v.v[it]*anchorCandidate.v[it]}.coerceIn(-1.0,1.0),outside,ranked.size)
                    if(!grouped)db.delete("nx_unknown_pair","id=?",arrayOf(pair))
                }
                if(!grouped&&best!=null&&current(best))retain(best,ranked.getOrNull(1)?.second,false)
                db.delete("nx_unknown_pending","image=?",arrayOf(id.toString()));db.setTransactionSuccessful()
            }finally{db.endTransaction()};true
        }catch(e:OperationCanceledException){throw e}catch(_:Exception){s.throwIfCanceled();db.execSQL("UPDATE nx_unknown_pending SET due=? WHERE image=?",arrayOf(System.currentTimeMillis()+30*60*1000L,id));seeded}
    }
    /** Current source-bound evidence for Control consultation. Never return
     * stale or cross-edition observations as if accepted Character Knowledge. */
    private data class PairWitness(val receipt:String,val leftSha:String,val rightSha:String,val left:Int,val right:Int)
    fun candidates(c:Context,query:NexusPreferencePeerContract.UnknownSubjectQuery):JSONObject=LocalDatabase(c).use{local->
        val limit=query.limit;require(limit in 1..50);val db=local.writableDatabase;install(db);NexusUnknownSubjectGroups.install(db)
        val result=JSONArray()
        fun response(next:NexusPreferencePeerContract.UnknownSubjectContinuation?=null)=JSONObject().put("schema","nexus.unknown-subject-consultation/1")
            .put("candidates",result).put("consultationIncomplete",next!=null).put("continuation",next?.wire()?:JSONObject.NULL)
            .put("searchComplete",false).put("identityAccepted",false).put("canonicalWrite",false)
        val native=NexusCoreRecognitionNative(c)
        val current=(native.selection() as? CoreOwnerArtworkAnalysis.Selection.Selected)?.ref
        val cursor=query.continuation
        // A continuation cannot mix independently selected native editions.
        // Each returned witness is still checked against its individual
        // current source and filing taxonomy; the scan is not a snapshot or
        // an exhaustive search for unfamiliar identities.
        check(cursor==null||current!=null&&cursor.edition==current.edition&&cursor.authority==current.authority){"UNKNOWN_SUBJECT_CONTINUATION_STALE"}
        if(current==null)return@use response()
        var remaining=cursor?.remaining?:limit
        var budget=NexusUnknownSubjectPagination.WORK_BUDGET
        val acceptedGroups=cursor?.acceptedGroups?.toCollection(linkedSetOf<String>())?:linkedSetOf()
        fun next(groupsComplete:Boolean,groupAfter:NexusUnknownSubjectPagination.GroupKey?,pairBefore:Long?)=
            NexusPreferencePeerContract.UnknownSubjectContinuation(current.edition,current.authority,remaining,groupsComplete,groupAfter,pairBefore,acceptedGroups.toList())
        if(cursor?.groupsComplete!=true){
            val page=NexusUnknownSubjectGroups.cohorts(db,current.edition,current.authority,remaining,budget,cursor?.afterGroup){group->
                group.id !in acceptedGroups&&group.sample.all{(image,witness)->
                    val source=StandaloneRuntime.e08SemanticOriginal(witness.getJSONObject("source").getString("sha256"),Long.MAX_VALUE)
                    source?.imageId==image&&exactReviewSourceRevision(image,StandaloneRuntime.nexusRatingSource(image))==witness.optString("sourceRevision")&&taxonomyCurrent(c,witness.optJSONObject("filingTaxonomy"))
                }
            }
            for(group in page.values){result.put(NexusUnknownSubjectGroups.receipt(group));acceptedGroups.add(group.id)}
            remaining-=page.values.size;budget-=page.inspected
            check(native.selection()==CoreOwnerArtworkAnalysis.Selection.Selected(current)){"UNKNOWN_SUBJECT_CONTINUATION_STALE"}
            if(remaining==0)return@use response()
            if(!page.exhausted)return@use response(next(false,checkNotNull(page.after),null))
        }
        val excluded=if(acceptedGroups.isEmpty())""else " AND NOT EXISTS(SELECT 1 FROM nx_unknown_group_member m WHERE m.pair=p.id AND m.group_id IN ("+acceptedGroups.joinToString(","){"?"}+"))"
        val page=NexusUnknownSubjectPagination.scan(cursor?.beforePair,remaining,budget,load={before,step->
            val continuation=if(before==null)"" else " AND p.rowid<?"
            db.rawQuery("""SELECT p.rowid,p.receipt,a.sha,b.sha,a.image,b.image FROM nx_unknown_pair p JOIN nx_unknown_view a ON a.image=p.left_image
                JOIN nx_unknown_view b ON b.image=p.right_image WHERE EXISTS(SELECT 1 FROM fusion_native_recognition_evidence n WHERE n.image_id=a.image AND n.proof=a.proof AND n.edition=? AND n.authority=?)
                AND EXISTS(SELECT 1 FROM fusion_native_recognition_evidence n WHERE n.image_id=b.image AND n.proof=b.proof AND n.edition=? AND n.authority=?) $excluded $continuation ORDER BY p.rowid DESC LIMIT ?""",
                (listOf(current.edition,current.authority.toString(),current.edition,current.authority.toString())+acceptedGroups+(before?.let{listOf(it.toString())}?:emptyList())+step.toString()).toTypedArray()).use{r->buildList{
                    while(r.moveToNext())add(NexusUnknownSubjectPagination.Row(r.getLong(0),PairWitness(r.getString(1),r.getString(2),r.getString(3),r.getInt(4),r.getInt(5))))
                }}
        },admit={row->
            val a=StandaloneRuntime.e08SemanticOriginal(row.leftSha,Long.MAX_VALUE);val b=StandaloneRuntime.e08SemanticOriginal(row.rightSha,Long.MAX_VALUE)
            val receipt=JSONObject(row.receipt);val roots=receipt.getJSONArray("sources")
            receipt.takeIf{a!=null&&b!=null&&a.imageId==row.left&&b.imageId==row.right&&roots.length()==2&&
                exactReviewSourceRevision(a.imageId,StandaloneRuntime.nexusRatingSource(a.imageId))==roots.getJSONObject(0).getString("sourceRevision")&&
                exactReviewSourceRevision(b.imageId,StandaloneRuntime.nexusRatingSource(b.imageId))==roots.getJSONObject(1).getString("sourceRevision")&&
                taxonomyCurrent(c,roots.getJSONObject(0).optJSONObject("filingTaxonomy"))&&taxonomyCurrent(c,roots.getJSONObject(1).optJSONObject("filingTaxonomy"))}
        })
        for(receipt in page.values)result.put(receipt)
        remaining-=page.values.size
        check(native.selection()==CoreOwnerArtworkAnalysis.Selection.Selected(current)){"UNKNOWN_SUBJECT_CONTINUATION_STALE"}
        response(if(remaining>0&&!page.exhausted)next(true,null,page.after)else null)
    }
}
