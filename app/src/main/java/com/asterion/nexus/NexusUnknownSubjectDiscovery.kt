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
    private const val SEARCH_POLICY=2
    private fun install(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_unknown_study_frontier(scope TEXT PRIMARY KEY,after_row INTEGER NOT NULL)")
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
    /** A bounded page is a scheduling quantum, not a population ceiling.
     * Keep one query's compact exact-source comparisons until every
     * applicable retained bucket member has competed. */
    private fun installSearch(db:SQLiteDatabase){
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_unknown_scope_image ON nx_unknown_view(scope,image)")
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_unknown_search(image INTEGER PRIMARY KEY,proof TEXT NOT NULL,scope TEXT NOT NULL,after_image INTEGER NOT NULL,through_image INTEGER NOT NULL,compared INTEGER NOT NULL,family_epoch INTEGER NOT NULL,policy INTEGER NOT NULL DEFAULT 0)")
        val hasPolicy=db.rawQuery("PRAGMA table_info(nx_unknown_search)",null).use{r->
            var present=false;while(r.moveToNext())if(r.getString(1)=="policy")present=true;present
        }
        if(!hasPolicy)db.execSQL("ALTER TABLE nx_unknown_search ADD COLUMN policy INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_unknown_probe_frontier(slot INTEGER PRIMARY KEY,last_image INTEGER NOT NULL,through_image INTEGER NOT NULL)")
        db.execSQL("INSERT OR IGNORE INTO nx_unknown_probe_frontier SELECT 1,0,COALESCE(MAX(image),0) FROM nx_unknown_view")
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_unknown_view_family(image INTEGER PRIMARY KEY,proof TEXT NOT NULL,family TEXT NOT NULL,epoch INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_unknown_rank(query INTEGER NOT NULL,other INTEGER NOT NULL,proof TEXT NOT NULL,score REAL NOT NULL,PRIMARY KEY(query,other)) WITHOUT ROWID")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_unknown_rank_score ON nx_unknown_rank(query,score DESC,other)")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_unknown_rank_other ON nx_unknown_rank(other)")
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_unknown_family_epoch(slot INTEGER PRIMARY KEY CHECK(slot=1),epoch INTEGER NOT NULL)")
        db.execSQL("INSERT OR IGNORE INTO nx_unknown_family_epoch VALUES(1,0)")
        if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='fusion_e08_review_source_links'",null).use{it.moveToFirst()}){
            for(event in listOf("INSERT","UPDATE","DELETE"))db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_unknown_family_$event AFTER $event ON fusion_e08_review_source_links BEGIN
                UPDATE nx_unknown_family_epoch SET epoch=epoch+1 WHERE slot=1;
            END""")
        }
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_unknown_search_frontier(slot INTEGER PRIMARY KEY,last_image INTEGER NOT NULL,through_image INTEGER NOT NULL)")
        db.execSQL("INSERT OR IGNORE INTO nx_unknown_search_frontier SELECT 1,0,COALESCE(MAX(image),0) FROM nx_unknown_view")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_unknown_search_view_lost AFTER DELETE ON nx_unknown_view BEGIN
            DELETE FROM nx_unknown_search WHERE image=OLD.image;
            DELETE FROM nx_unknown_rank WHERE query=OLD.image OR other=OLD.image;
            DELETE FROM nx_unknown_view_family WHERE image=OLD.image;
        END""")
    }
    private fun seedSearch(db:SQLiteDatabase):Boolean{
        val edge=db.rawQuery("SELECT last_image,through_image FROM nx_unknown_search_frontier WHERE slot=1",null).use{r->r.moveToFirst();r.getInt(0) to r.getInt(1)}
        if(edge.first>=edge.second)return false
        val ids=db.rawQuery("""SELECT v.image FROM nx_unknown_view v WHERE v.image>? AND v.image<=?
            AND NOT EXISTS(SELECT 1 FROM nx_unknown_group_member m WHERE m.image=v.image)
            ORDER BY v.image LIMIT 64""",arrayOf(edge.first.toString(),edge.second.toString())).use{r->buildList{while(r.moveToNext())add(r.getInt(0))}}
        db.beginTransactionNonExclusive();try{
            for(id in ids)db.execSQL("INSERT OR IGNORE INTO nx_unknown_pending(image,due) VALUES(?,0)",arrayOf(id))
            db.execSQL("UPDATE nx_unknown_search_frontier SET last_image=? WHERE slot=1",arrayOf(ids.lastOrNull()?:edge.second))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return ids.isNotEmpty()
    }
    /** Reconsider only the finite historical retained roster on this
     * retrieval-policy migration. No old media is decoded again. */
    private fun seedProbeUpgrade(db:SQLiteDatabase):Boolean{
        val edge=db.rawQuery("SELECT last_image,through_image FROM nx_unknown_probe_frontier WHERE slot=1",null).use{
            r->r.moveToFirst();r.getInt(0) to r.getInt(1)
        }
        if(edge.first>=edge.second)return false
        val ids=db.rawQuery("SELECT image FROM nx_unknown_view WHERE image>? AND image<=? ORDER BY image LIMIT 64",
            arrayOf(edge.first.toString(),edge.second.toString())).use{r->buildList{while(r.moveToNext())add(r.getInt(0))}}
        db.beginTransactionNonExclusive();try{
            for(id in ids)db.execSQL("INSERT OR IGNORE INTO nx_unknown_pending(image,due) VALUES(?,0)",arrayOf(id))
            db.execSQL("UPDATE nx_unknown_probe_frontier SET last_image=? WHERE slot=1",arrayOf(ids.lastOrNull()?:edge.second))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return ids.isNotEmpty()
    }
    private fun familyEpoch(db:SQLiteDatabase)=db.rawQuery("SELECT epoch FROM nx_unknown_family_epoch WHERE slot=1",null).use{r->r.moveToFirst();r.getLong(0)}
    private fun sourceFamily(db:SQLiteDatabase,image:Int,proof:String,sha:String,refresh:Boolean=false):String{
        val epoch=familyEpoch(db)
        if(!refresh)db.rawQuery("SELECT family FROM nx_unknown_view_family WHERE image=? AND proof=? AND epoch=?",arrayOf(image.toString(),proof,epoch.toString())).use{r->
            if(r.moveToFirst())return r.getString(0)
        }
        val value=StandaloneRuntime.e08ReviewSourceFamily(sha);require(value.isNotBlank())
        check(familyEpoch(db)==epoch)
        db.execSQL("INSERT OR REPLACE INTO nx_unknown_view_family VALUES(?,?,?,?)",arrayOf(image,proof,value,epoch))
        return value
    }
    private data class Search(val after:Int,val through:Int,val count:Int,val epoch:Long)
    private fun ensureSearch(db:SQLiteDatabase,v:View):Search{
        val saved=db.rawQuery("SELECT proof,scope,after_image,through_image,compared,family_epoch,policy FROM nx_unknown_search WHERE image=?",arrayOf(v.image.toString())).use{r->
            if(r.moveToFirst()&&r.getString(0)==v.proof&&r.getString(1)==v.scope)Search(r.getInt(2),r.getInt(3),r.getInt(4),r.getLong(5)).takeIf{it.epoch==familyEpoch(db)&&r.getInt(6)==SEARCH_POLICY}else null
        }
        if(saved!=null)return saved
        val through=db.rawQuery("SELECT COALESCE(MAX(image),0) FROM nx_unknown_view WHERE scope=?",arrayOf(v.scope)).use{r->r.moveToFirst();r.getInt(0)}
        db.execSQL("DELETE FROM nx_unknown_rank WHERE query=?",arrayOf(v.image))
        val epoch=familyEpoch(db)
        db.execSQL("INSERT OR REPLACE INTO nx_unknown_search(image,proof,scope,after_image,through_image,compared,family_epoch,policy) VALUES(?,?,?,0,?,0,?,?)",arrayOf(v.image,v.proof,v.scope,through,epoch,SEARCH_POLICY))
        return Search(0,through,0,epoch)
    }
    private fun comparePage(db:SQLiteDatabase,v:View,search:Search,s:CancellationSignal):Boolean{
        val candidates=sortedSetOf<Int>();var boundary=search.through
        for((band,probes) in probeBuckets(v.v).withIndex())for(bucket in probes){
            s.throwIfCanceled()
            val page=db.rawQuery("SELECT image FROM nx_unknown_band WHERE scope=? AND band=? AND bucket=? AND image>? AND image<=? ORDER BY image LIMIT 128",
                arrayOf(v.scope,band.toString(),bucket.toString(),search.after.toString(),search.through.toString())).use{r->buildList{while(r.moveToNext())add(r.getInt(0))}}
            candidates.addAll(page)
            if(page.size==128)boundary=minOf(boundary,page.last())
        }
        val sourceGroup=sourceFamily(db,v.image,v.proof,v.sha)
        val rows=mutableListOf<Triple<Int,String,Double>>()
        for(other in candidates){
            if(other>boundary)break
            if(other==v.image)continue
            s.throwIfCanceled()
            val stored=db.rawQuery("SELECT sha,raster,proof,features FROM nx_unknown_view WHERE image=? AND scope=?",arrayOf(other.toString(),v.scope)).use{r->
                if(r.moveToFirst()&&r.getString(0)!=v.sha&&r.getString(1)!=v.raster)List(4,r::getString)else null
            }?:continue
            val family=sourceFamily(db,other,stored[2],stored[0])
            if(family!=sourceGroup){
                val w=vector(JSONArray(stored[3]))
                if(w.size==v.v.size)rows.add(Triple(other,stored[2],w.indices.sumOf{w[it]*v.v[it]}.coerceIn(-1.0,1.0)))
            }
        }
        db.beginTransactionNonExclusive();try{
            check(familyEpoch(db)==search.epoch)
            check(db.rawQuery("SELECT 1 FROM nx_unknown_search WHERE image=? AND proof=? AND after_image=? AND policy=?",arrayOf(v.image.toString(),v.proof,search.after.toString(),SEARCH_POLICY.toString())).use{it.moveToFirst()})
            for((other,proof,score) in rows)db.execSQL("INSERT OR IGNORE INTO nx_unknown_rank VALUES(?,?,?,?)",arrayOf(v.image,other,proof,score))
            db.execSQL("UPDATE nx_unknown_search SET after_image=?,compared=compared+? WHERE image=? AND proof=?",arrayOf(boundary,rows.size,v.image,v.proof))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return boundary>=search.through
    }
    private fun retainedView(c:Context,db:SQLiteDatabase,id:Int,ref:CoreOwnerArtworkAnalysis.Ref,s:CancellationSignal):View?{
        val row=db.rawQuery("""SELECT v.sha,v.proof,v.scope,v.raster,v.features,v.witness FROM nx_unknown_view v
            JOIN fusion_native_recognition_evidence n ON n.image_id=v.image AND n.proof=v.proof AND n.edition=? AND n.authority=?
            JOIN images i ON i.image_id=v.image AND i.active=1 WHERE v.image=?""",arrayOf(ref.edition,ref.authority.toString(),id.toString())).use{r->
            if(!r.moveToFirst())null else View(id,r.getString(0),r.getString(1),r.getString(2),r.getString(3),vector(JSONArray(r.getString(4))),JSONObject(r.getString(5)))
        }?:return null
        val source=StandaloneRuntime.e08SemanticOriginal(row.sha,Long.MAX_VALUE)?:return null
        if(source.imageId!=id||!StandaloneRuntime.e08SemanticOriginalCurrent(source)||
            exactReviewSourceRevision(id,StandaloneRuntime.nexusRatingSource(id))!=row.witness.optString("sourceRevision")||
            !taxonomyCurrent(c,witnessTaxonomy(row.witness),s))return null
        return row
    }
    private fun independent(db:SQLiteDatabase,a:View,b:View)=a.sha!=b.sha&&a.raster!=b.raster&&
        sourceFamily(db,a.image,a.proof,a.sha,true)!=sourceFamily(db,b.image,b.proof,b.sha,true)
    /** Reopen the strongest *current* candidate from the fully paged
     * approximate signature population. If a candidate disappeared or its
     * source family changed, discard it and continue, not a false absence. */
    private fun strongest(c:Context,db:SQLiteDatabase,v:View,ref:CoreOwnerArtworkAnalysis.Ref,s:CancellationSignal,
                          outsideGroup:String?=null,except:View?=null):View?{
        val qFamily=sourceFamily(db,v.image,v.proof,v.sha,true)
        var upper=2.0;var after=0
        while(true){
            val rows=db.rawQuery("""SELECT r.other,r.score,n.proof FROM nx_unknown_rank r JOIN nx_unknown_view n ON n.image=r.other AND n.proof=r.proof
                LEFT JOIN nx_unknown_view_family f ON f.image=n.image AND f.proof=n.proof AND f.epoch=?
                LEFT JOIN nx_unknown_group_member m ON m.image=n.image
                WHERE r.query=? AND (f.family IS NULL OR f.family<>?) AND (?='' OR m.group_id IS NULL OR m.group_id<>?)
                AND n.image<>? AND (r.score<? OR (r.score=? AND r.other>?))
                ORDER BY r.score DESC,r.other LIMIT 32""",arrayOf(familyEpoch(db).toString(),v.image.toString(),qFamily,outsideGroup.orEmpty(),outsideGroup.orEmpty(),
                (except?.image?:-1).toString(),upper.toString(),upper.toString(),after.toString())).use{r->buildList{
                    while(r.moveToNext())add(Triple(r.getInt(0),r.getDouble(1),r.getString(2)))
                }}
            if(rows.isEmpty())return null
            for((id,score,proof) in rows){
                s.throwIfCanceled();upper=score;after=id
                val candidate=retainedView(c,db,id,ref,s)?:continue
                if(candidate.proof==proof&&candidate.scope==v.scope&&candidate.v.size==v.v.size&&independent(db,v,candidate)&&
                    (except==null||independent(db,except,candidate)))return candidate
            }
        }
    }
    /** Strict admission: do not confuse lack of recognition, missing candidate
     * comparisons, occlusion or a mixed/ambiguous partition with novelty. */
    internal fun studyTaxonomy(e:JSONObject,recoveredStudy:JSONObject?=null):JSONObject?{
        val study=e.optJSONObject("openSetStudy")?:recoveredStudy
        if(study!=null){
            if(study.optString("schema")!="nexus.e08-calibrated-no-known-match-study/1"||!study.optBoolean("candidateCoverageComplete")||
                !study.optBoolean("identityOnlyStudy")||study.opt("automaticFilingAuthority")!=false||study.opt("identityAccepted")!=false||
                study.opt("deletionAuthority")!=false||study.opt("canonicalWrite")!=false||!p.sha.matches(study.optString("identityComparisonCalibration")))return null
            val taxonomy=study.optJSONObject("taxonomy")?:return null
            val actual=e.optJSONObject("taxonomy")?:return null
            val subject=e.optJSONArray("subjects")?.optJSONObject(0)?:return null
            return taxonomy.takeIf{it.optString("namespace")==actual.optString("namespace")&&it.optString("revision")==actual.optString("revision")&&
                subject.optString("subject")==study.optString("subject")&&p.sha.matches(it.optString("sha"))}
        }
        // Previously qualified native filing-route observations remain
        // legitimate study evidence; never manufacture a study-only marker.
        return e.optJSONObject("filingTaxonomy")?.takeIf{e.optBoolean("originalCharacter")}
    }
    internal fun witnessTaxonomy(w:JSONObject)=w.optJSONObject("studyTaxonomy")?:w.optJSONObject("filingTaxonomy")
    internal fun unknown(e:JSONObject):Boolean=candidateUnknown(e)&&studyTaxonomy(e)!=null
    /** Selection for reopening the exact stored native receipt ONLY. This
     * is not an admitted cohort or proof until calibration custody reopens. */
    internal fun candidateUnknown(e:JSONObject):Boolean{
        if(e.optString("schema")!="nexus.core-native-recognition/1"||e.optString("interpretation")!="grounded-interpretation")return false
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
    /**
     * An exact sign difference close to a comparison boundary is fragile
     * under ordinary variation. Probe the lowest-margin bit alternatives
     * as well as the exact signature. Every selected cell receives complete
     * keyset traversal; full vectors, not signatures, determine similarity.
     * This is an approximate search policy, not a calibrated identity score.
     */
    internal fun probeBuckets(v:DoubleArray):List<Set<Int>>{
        val exact=bands(v)
        return exact.mapIndexed{band,base->
            val weak=(0 until 8).mapNotNull{bit->
                val i=(band*19+bit*31)%v.size;val j=(band*43+bit*17+1)%v.size
                if(i==j)null else bit to kotlin.math.abs(v[i]-v[j])
            }.sortedWith(compareBy<Pair<Int,Double>>{it.second}.thenBy{it.first}).take(3)
            buildSet{
                add(base)
                for((bit,_) in weak)add(base xor (1 shl bit))
                if(weak.size>=2)add(base xor (1 shl weak[0].first) xor (1 shl weak[1].first))
            }
        }
    }
    private fun vector(e:JSONObject):DoubleArray{
        val f=e.getJSONObject("learnedFeatures");require(f.getBoolean("learningAllowed")&&f.getInt("groupCount")==1)
        val s=f.getJSONArray("subjects");require(s.length()==1&&s.getJSONObject(0).getInt("subjectIndex")==0)
        return vector(s.getJSONObject(0).getJSONArray("embedding"))
    }
    /** A later signed catalog revision may resolve an earlier open-set
     * subject. Old witnesses remain historical evidence, not current novelty. */
    internal fun taxonomyCurrent(c:Context,pin:JSONObject?,signal:CancellationSignal=CancellationSignal()):Boolean{
        if(pin==null)return false
        val id=pin.optString("namespace");val revision=pin.optString("revision");val sha=pin.optString("sha")
        if(!p.uuid.matches(id)||!p.sha.matches(revision)||!p.sha.matches(sha))return false
        return try{
            signal.throwIfCanceled()
            // Match ordinary E08 routeCurrent: the actual current transferred
            // signed K07 head takes precedence over a historical installed
            // metadata row of the same namespace. Never treat a different
            // or missing head as present knowledge.
            val transferred=NexusK07Transfer.catalogs(c,signal).map(NexusFirstFiles::binding).filter{it.namespace==id}
            if(transferred.isNotEmpty())transferred.size==1&&transferred.single().profile=="K07"&&
                transferred.single().revision==revision&&transferred.single().sha==sha
            else NexusKnowledgeFiles.current(c,id)?.optString("profile")=="K07"&&
                NexusKnowledgeFiles.currentExact(c,CoreOwnerArtworkAnalysis.KnowledgePin(id,revision,sha))
        }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();false}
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
        val (proof,e)=row;if(!candidateUnknown(e)||!p.sha.matches(proof)||p.digest(e)!=proof)return null
        val existingTaxonomy=studyTaxonomy(e)
        if(existingTaxonomy!=null&&!taxonomyCurrent(c,existingTaxonomy,s))return null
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
        val exactTaxonomy=studyTaxonomy(e,witness.optJSONObject("openSetStudy"))?:return null
        if(!taxonomyCurrent(c,exactTaxonomy,s))return null
        return View(id,sha,proof,scope,witness.getString("raster"),features,witness.put("sourceRevision",revision).put("studyTaxonomy",exactTaxonomy).apply{
            if(e.optBoolean("originalCharacter"))e.optJSONObject("filingTaxonomy")?.let{put("filingTaxonomy",it)}
        })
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
    /** Reopen legacy retained no-match decisions that had no accepted
     * content classification and were formerly skipped. Bounded durable
     * cursor, no original acquisition or duplicate existing view work. */
    private fun seedStudy(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref):Boolean{
        val scope="${ref.edition}:${ref.authority}"
        val after=db.rawQuery("SELECT after_row FROM nx_unknown_study_frontier WHERE scope=?",arrayOf(scope)).use{r->if(r.moveToFirst())r.getLong(0)else 0L}
        if(after<0)return false
        val page=db.rawQuery("""SELECT n.rowid,n.image_id,n.evidence FROM fusion_native_recognition_evidence n
            WHERE n.edition=? AND n.authority=? AND n.rowid>? AND n.evidence LIKE '%unknown-under-calibrated-scope%'
            AND NOT EXISTS(SELECT 1 FROM nx_unknown_view v WHERE v.image=n.image_id AND v.proof=n.proof)
            ORDER BY n.rowid LIMIT 128""",arrayOf(ref.edition,ref.authority.toString(),after.toString())).use{r->buildList{
            while(r.moveToNext())add(Triple(r.getLong(0),r.getInt(1),runCatching{candidateUnknown(JSONObject(r.getString(2)))}.getOrDefault(false)))
        }}
        db.beginTransactionNonExclusive();try{
            for((_,image,eligible)in page)if(eligible)db.execSQL("INSERT OR IGNORE INTO nx_unknown_pending(image) VALUES(?)",arrayOf(image))
            db.execSQL("INSERT OR REPLACE INTO nx_unknown_study_frontier VALUES(?,?)",arrayOf(scope,page.lastOrNull()?.first?:-1L))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return page.isNotEmpty()
    }
    @Synchronized fun runSlice(c:Context,s:CancellationSignal):Boolean=LocalDatabase(c).use{local->
        val db=local.writableDatabase;install(db);NexusUnknownSubjectGroups.install(db);installSearch(db);NexusUnknownSubjectGroups.installContradictions(db);var seeded=seed(db) or NexusUnknownSubjectGroups.seed(db) or seedSearch(db) or seedProbeUpgrade(db)
        val selection=(NexusCoreRecognitionNative(c).selection() as? CoreOwnerArtworkAnalysis.Selection.Selected)?.ref?:return@use seeded
        seeded=seeded or seedStudy(db,selection)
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
            s.throwIfCanceled()
            val retained=retainedView(c,db,id,selection,s)
            val v=retained?:live(c,db,id,selection,s)
            if(v==null){remove(db,id);db.delete("nx_unknown_pending","image=?",arrayOf(id.toString()));return@use true}
            if(retained==null){
                db.beginTransactionNonExclusive();try{
                    require(db.rawQuery("SELECT 1 FROM fusion_native_recognition_evidence WHERE image_id=? AND proof=?",arrayOf(id.toString(),v.proof)).use{it.moveToFirst()})
                    remove(db,id)
                    db.execSQL("INSERT INTO nx_unknown_view VALUES(?,?,?,?,?,?,?)",arrayOf(id,v.sha,v.proof,v.scope,v.raster,JSONArray(v.v.toList()).toString(),v.witness.toString()))
                    for((band,bucket) in bands(v.v).withIndex())db.execSQL("INSERT INTO nx_unknown_band VALUES(?,?,?,?)",arrayOf(v.scope,band,bucket,id))
                    sourceFamily(db,id,v.proof,v.sha,true)
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
            }
            val search=ensureSearch(db,v)
            if(search.after<search.through&&!comparePage(db,v,search,s))return@use true
            val completed=ensureSearch(db,v)
            if(completed.after<completed.through)return@use true
            val existingGroup=NexusUnknownSubjectGroups.group(db,id)
            if(existingGroup!=null){
                val outside=strongest(c,db,v,selection,s,existingGroup)
                val score=outside?.let{v.v.indices.sumOf{i->v.v[i]*it.v[i]}.coerceIn(-1.0,1.0)}
                s.throwIfCanceled()
                require(exactReviewSourceRevision(id,StandaloneRuntime.nexusRatingSource(id))==v.witness.getString("sourceRevision")&&
                    taxonomyCurrent(c,witnessTaxonomy(v.witness),s))
                db.beginTransactionNonExclusive();try{
                    require(familyEpoch(db)==completed.epoch)
                    val contradicted=if(outside!=null&&score!=null)
                        NexusUnknownSubjectGroups.reconsiderAlternative(db,v.scope,existingGroup,
                            NexusUnknownSubjectGroups.Member(v.image,v.sha,v.raster,v.proof),
                            NexusUnknownSubjectGroups.Member(outside.image,outside.sha,outside.raster,outside.proof),score)
                    else false
                    if(!contradicted){
                        db.delete("nx_unknown_search","image=?",arrayOf(id.toString()))
                        db.delete("nx_unknown_rank","query=?",arrayOf(id.toString()))
                        db.delete("nx_unknown_pending","image=?",arrayOf(id.toString()))
                    }
                    db.setTransactionSuccessful()
                    // A positively contradicted derived grouping is not an
                    // identity correction. Preserve this complete search to
                    // form a fresh hypothesis on the next ordinary slice.
                    return@use true
                }finally{db.endTransaction()}
            }
            val best=strongest(c,db,v,selection,s)?.takeIf{candidate->v.v.indices.sumOf{v.v[it]*candidate.v[it]}>0.0}
            val proposedGroup=best?.let{NexusUnknownSubjectGroups.group(db,it.image)}
            val anchorCandidate=proposedGroup?.let{NexusUnknownSubjectGroups.anchor(db,it,v.scope)}?.let{anchor->
                if(anchor==best?.image)best else retainedView(c,db,anchor,selection,s)?.takeIf{it.scope==v.scope&&it.v.size==v.v.size&&independent(db,v,it)}
            }?:best
            val rival=strongest(c,db,v,selection,s,proposedGroup,anchorCandidate)
            val outside=rival?.let{v.v.indices.sumOf{i->v.v[i]*it.v[i]}.coerceIn(-1.0,1.0)}
            s.throwIfCanceled();require(exactReviewSourceRevision(id,StandaloneRuntime.nexusRatingSource(id))==v.witness.getString("sourceRevision")&&taxonomyCurrent(c,witnessTaxonomy(v.witness),s))
            db.beginTransactionNonExclusive();try{
                require(familyEpoch(db)==completed.epoch&&db.rawQuery("SELECT 1 FROM fusion_native_recognition_evidence WHERE image_id=? AND proof=?",arrayOf(id.toString(),v.proof)).use{it.moveToFirst()})
                fun retain(other:View,alternative:Double?,cohort:Boolean):String{
                    val roots=listOf(v,other).sortedBy{it.sha}
                    val pair=p.digest(JSONObject().put("scope",v.scope).put("sources",JSONArray(roots.map{it.sha})))
                    val receipt=JSONObject().put("schema","nexus.unknown-subject-retrieval/1").put("id",pair).put("scope",v.scope)
                        .put("sources",JSONArray(roots.map{it.witness})).put("similarity",v.v.indices.sumOf{v.v[it]*other.v[it]}.coerceIn(-1.0,1.0))
                        .put("comparedCandidates",completed.count).put("nextSimilarity",alternative?:JSONObject.NULL)
                        .put("applicableSignaturePagesCompleted",completed.after>=completed.through).put("signatureSearchThroughImage",completed.through)
                        .put("signatureSearchPolicy","actual-vector-low-margin-multiprobe/2").put("probeCells",probeBuckets(v.v).sumOf{it.size})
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
                        NexusUnknownSubjectGroups.Member(v.image,v.sha,v.raster,v.proof),v.v.indices.sumOf{v.v[it]*anchorCandidate.v[it]}.coerceIn(-1.0,1.0),outside,completed.count)
                    if(!grouped)db.delete("nx_unknown_pair","id=?",arrayOf(pair))
                }
                if(!grouped&&best!=null&&current(best))retain(best,outside,false)
                db.delete("nx_unknown_search","image=?",arrayOf(id.toString()))
                db.delete("nx_unknown_rank","query=?",arrayOf(id.toString()))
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
                group.id !in acceptedGroups&&group.sample.map{(_,w)->StandaloneRuntime.e08ReviewSourceFamily(w.getJSONObject("source").getString("sha256"))}.distinct().size==group.sample.size&&group.sample.all{(image,witness)->
                    val source=StandaloneRuntime.e08SemanticOriginal(witness.getJSONObject("source").getString("sha256"),Long.MAX_VALUE)
                    source?.imageId==image&&exactReviewSourceRevision(image,StandaloneRuntime.nexusRatingSource(image))==witness.optString("sourceRevision")&&taxonomyCurrent(c,witnessTaxonomy(witness))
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
                taxonomyCurrent(c,witnessTaxonomy(roots.getJSONObject(0)))&&taxonomyCurrent(c,witnessTaxonomy(roots.getJSONObject(1)))}
        })
        for(receipt in page.values)result.put(receipt)
        remaining-=page.values.size
        check(native.selection()==CoreOwnerArtworkAnalysis.Selection.Selected(current)){"UNKNOWN_SUBJECT_CONTINUATION_STALE"}
        response(if(remaining>0&&!page.exhausted)next(true,null,page.after)else null)
    }
}
