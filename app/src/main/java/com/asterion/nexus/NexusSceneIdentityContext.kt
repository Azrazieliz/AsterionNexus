package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import com.ailm.android.runtime.CoreE08RasterWitness
import com.ailm.android.runtime.CoreE08ReviewPriority
import android.os.OperationCanceledException
import com.ailm.android.runtime.CoreOwnerArtworkAnalysis
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.runtime.StandaloneRuntime
import com.ailm.android.runtime.exactReviewSourceRevision
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ln

/** Whole-scene explicit identity co-occurrence, never a visual label or
 * identification authority. A context vote can only prioritize an actual
 * compared candidate in a previously unresolved subject. Independent
 * held owner confirmations must show positive Review reordering benefit. */
internal object NexusSceneIdentityContext {
    private val p=NexusCorpusProtocol
    private const val SCHEMA="nexus.e08-reviewed-scene-context/1"
    private val identity=Regex("CH[0-9]+(?:-[0-9]+)?")
    private fun base(id:String)=id.substringBefore('-')
    private fun scope(ref:CoreOwnerArtworkAnalysis.Ref)="${ref.edition}:${ref.authority}"
    private fun rows(a:JSONArray)=List(a.length(),a::getJSONObject)
    private fun install(db:SQLiteDatabase){
        if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_e08_scene_context_model'",null).use{it.moveToFirst()})return
        db.beginTransactionNonExclusive();try{
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_e08_scene_context_epoch(slot INTEGER PRIMARY KEY,epoch INTEGER NOT NULL)")
        db.execSQL("INSERT OR IGNORE INTO nx_e08_scene_context_epoch VALUES(1,0)")
        for(event in listOf("INSERT","UPDATE","DELETE")){
            val side=if(event=="DELETE")"OLD"else "NEW"
            val guard=if(event=="UPDATE")"OLD.owner_confirmed=1 OR NEW.owner_confirmed=1" else "$side.owner_confirmed=1"
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_e08_scene_context_owner_$event AFTER $event ON fusion_native_series_membership
                WHEN $guard BEGIN UPDATE nx_e08_scene_context_epoch SET epoch=epoch+1 WHERE slot=1; END""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_e08_scene_context_native_$event AFTER $event ON fusion_native_recognition_evidence
                WHEN EXISTS(SELECT 1 FROM fusion_native_series_membership m WHERE m.image_id=$side.image_id AND m.owner_confirmed=1)
                BEGIN UPDATE nx_e08_scene_context_epoch SET epoch=epoch+1 WHERE slot=1; END""")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_e08_scene_context_family_$event AFTER $event ON fusion_e08_review_source_links
                BEGIN UPDATE nx_e08_scene_context_epoch SET epoch=epoch+1 WHERE slot=1; END""")
        }
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_e08_scene_context_source_update AFTER UPDATE OF active,uri,size_bytes,modified_at_ms,last_modified_ms ON images
            WHEN (OLD.active IS NOT NEW.active OR OLD.uri IS NOT NEW.uri OR OLD.size_bytes IS NOT NEW.size_bytes OR
                OLD.modified_at_ms IS NOT NEW.modified_at_ms OR OLD.last_modified_ms IS NOT NEW.last_modified_ms)
                AND EXISTS(SELECT 1 FROM fusion_native_series_membership m WHERE m.image_id=NEW.image_id AND m.owner_confirmed=1)
            BEGIN UPDATE nx_e08_scene_context_epoch SET epoch=epoch+1 WHERE slot=1; END""")
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_e08_scene_context_model(scope TEXT PRIMARY KEY,epoch INTEGER NOT NULL,body TEXT NOT NULL)")
        db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private fun epoch(db:SQLiteDatabase)=db.rawQuery("SELECT epoch FROM nx_e08_scene_context_epoch WHERE slot=1",null).use{
        check(it.moveToFirst());it.getLong(0)
    }
    private data class Candidate(val identity:String,val comparison:JSONObject)
    private data class PairRank(val leading:Candidate,val alternate:Candidate)
    /** Strict candidate type and complete scan: never import a Character
     * merely from scene context or override an actual open-set rejection.
     * Multiple region decisions must offer the same actual pair/order. */
    private fun pair(subject:JSONObject,allowed:(JSONObject)->Boolean):PairRank?{
        if(subject.optString("status")!="ambiguous"||!subject.isNull("identity"))return null
        val members=subject.optJSONArray("members")?:return null
        if(members.length()==0)return null
        var result:PairRank?=null
        for(m in rows(members)){
            if(m.optString("status")!="ambiguous"||!m.optBoolean("pageScanComplete")||m.opt("canonical_write")!=false||
                m.optJSONObject("knownness")?.optBoolean("permitsIdentity")!=true)return null
            val rank=m.optJSONObject("rankSummary")?:return null
            fun candidate(key:String):Candidate?{
                val row=rank.optJSONObject(key)?:return null
                val id=row.optString("identity")
                val score=row.optDouble("probability",Double.NaN)
                val link=row.optJSONObject("character")
                if(!id.matches(identity)||row.optString("status")!="compared-inferred"||!score.isFinite()||score !in 0.0..1.0||
                    link==null||link.optString("namespace").isBlank()||link.optString("revision").isBlank()||
                    link.optString("object").isBlank()||!allowed(row))return null
                return Candidate(id,row)
            }
            val a=candidate("best")?:return null
            val z=candidate("runner")?:return null
            if(base(a.identity)==base(z.identity)||a.comparison.getDouble("probability")<=z.comparison.getDouble("probability"))return null
            val old=result
            if(old!=null&&(old.leading.identity!=a.identity||old.alternate.identity!=z.identity))return null
            result=PairRank(a,z)
        }
        return result
    }
    private fun anchors(body:JSONObject):Map<Int,String>{
        val subjects=body.optJSONArray("subjects")?:return emptyMap()
        val accepted=body.optJSONArray("acceptedSeriesSubjects")?:return emptyMap()
        val output=linkedMapOf<Int,String>()
        for(row in rows(accepted)){
            val i=row.optInt("subjectIndex",-1);val id=row.optString("identity")
            val group=subjects.optJSONObject(i)?:continue
            if(id.matches(identity)&&group.optString("status")=="identified-inferred"&&group.optString("identity")==id&&
                row.optJSONObject("knowledge")?.let{p.sha.matches(it.optString("sha"))&&it.optString("revision").isNotBlank()}==true)
                output[i]=base(id)
        }
        return output
    }
    private data class HeldCase(val anchor:String,val target:String,val leading:String,val alternate:String)
    private data class Scene(val source:String,val family:String,val raster:String,val location:String,
                             val identities:Set<String>,val cases:List<HeldCase>,val independentOfContextHint:Boolean)
    private fun sourceScene(db:SQLiteDatabase,image:Int,revision:String,proof:String,raw:String):Scene?{
        val live=StandaloneRuntime.nexusRatingSource(image)?:return null
        if(exactReviewSourceRevision(image,live)!=revision)return null
        val body=JSONObject(raw)
        if(!p.sha.matches(proof)||p.digest(body)!=proof||body.optString("schema")!="nexus.core-native-recognition/1"||
            body.optString("interpretation")!="grounded-interpretation")return null
        val original=body.optJSONObject("original")?:return null
        val sha=original.optString("sha256")
        if(!p.sha.matches(sha))return null
        val source=StandaloneRuntime.e08SemanticOriginal(sha,Long.MAX_VALUE)?:return null
        if(source.imageId!=image||source.bytes!=original.optLong("size")||
            !StandaloneRuntime.e08SemanticOriginalCurrent(source))return null
        val raster=CoreE08RasterWitness.key(body.optJSONObject("decodedRasterWitness"),sha)?:return null
        val subjects=body.optJSONArray("subjects")?:return null
        if(subjects.length()<2)return null
        val labels=linkedMapOf<Int,String>()
        db.rawQuery("""SELECT subject_index,character_id,owner_confirmed FROM fusion_native_series_membership
            WHERE image_id=? AND source_sha=? AND source_revision=? AND proof=? ORDER BY subject_index""",
            arrayOf(image.toString(),sha,revision,proof)).use{r->while(r.moveToNext()){
            val index=r.getInt(0);val id=r.getString(1)
            if(index !in 0 until subjects.length()||r.getInt(2)!=1||!id.matches(identity)||labels.put(index,base(id))!=null)return null
        }}
        // Missing or automatically inferred owner labels never imply
        // absence. Only the complete explicit review of this exact scene
        // can support a negative co-occurrence contrast.
        if(labels.size!=subjects.length()||labels.values.distinct().size<2)return null
        val accepted=anchors(body).filter{(i,id)->labels[i]==id}
        val cases=mutableListOf<HeldCase>()
        for((i,target) in labels){
            if(i in accepted)continue
            val rank=pair(subjects.getJSONObject(i)){true}?:continue
            val a=base(rank.leading.identity);val z=base(rank.alternate.identity)
            if(target!=a&&target!=z)continue
            for((j,anchor) in accepted)if(i!=j&&anchor!=a&&anchor!=z)cases.add(HeldCase(anchor,target,a,z))
        }
        val family=StandaloneRuntime.e08ReviewSourceFamily(sha)
        if(!p.sha.matches(family))return null
        val location=p.digest(if(live.account!=null&&live.remoteId!=null)"remote:${live.account}:${live.remoteId}"else live.uri)
        // A previously displayed contextual candidate may have influenced
        // the owner's later judgement. Its confirmation is not independent
        // proof of that same context learner. Preserve source lineage, but
        // admit neither a fit nor held contribution from this scene.
        val priorContext=body.optJSONObject("sceneIdentityContext")?.optJSONArray("candidates")
        return Scene(sha,family,raster,location,labels.values.toSet(),cases.distinct(),priorContext==null||priorContext.length()==0)
    }
    private fun held(group:String)=group.take(2).toInt(16)%4==0
    private class Counts{
        var scenes=0L
        val identities=linkedMapOf<String,Long>()
        val pairs=linkedMapOf<String,MutableMap<String,Long>>()
        fun add(scene:Scene){
            scenes++
            for(a in scene.identities){
                identities[a]=(identities[a]?:0)+1
                val other=pairs.getOrPut(a){linkedMapOf()}
                for(z in scene.identities)if(z!=a)other[z]=(other[z]?:0)+1
            }
        }
        fun wire()=JSONObject().put("scenes",scenes).put("identities",JSONObject(identities))
            .put("pairs",JSONObject(pairs.mapValues{JSONObject(it.value)}))
    }
    /** Conditional prevalence relative to the observed ordinary corpus,
     * not a product of regional probabilities or an identity likelihood. */
    internal fun preferred(counts:JSONObject,anchor:String,a:String,z:String):String?{
        val all=counts.getLong("scenes")
        val global=counts.getJSONObject("identities")
        val conditional=counts.getJSONObject("pairs").optJSONObject(anchor)?:return null
        val n=global.optLong(anchor)
        if(n<2||global.optLong(a)<2||global.optLong(z)<2||all<=0)return null
        fun lift(id:String)=ln(((conditional.optLong(id)+0.5)/(n+1.0))/((global.optLong(id)+0.5)/(all+1.0)))
        val aa=lift(a);val zz=lift(z)
        if(!aa.isFinite()||!zz.isFinite()||kotlin.math.abs(aa-zz)<=1e-12)return null
        val preferred=if(aa>zz)a else z
        if(maxOf(aa,zz)<=0||conditional.optLong(preferred)<2)return null
        return preferred
    }
    private fun fit(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,expected:Long,signal:CancellationSignal):JSONObject?{
        val byGroup=linkedMapOf<String,Scene>();val conflicts=hashSetOf<String>()
        val rasterOwners=hashMapOf<String,String>();val locationOwners=hashMapOf<String,String>()
        db.rawQuery("""SELECT e.image_id,e.source_revision,e.proof,e.evidence FROM fusion_native_recognition_evidence e
            JOIN images i ON i.image_id=e.image_id AND i.active=1
            WHERE e.edition=? AND e.authority=? AND EXISTS(SELECT 1 FROM fusion_native_series_membership n
            WHERE n.image_id=e.image_id AND n.source_revision=e.source_revision AND n.proof=e.proof AND n.owner_confirmed=1
            GROUP BY n.image_id HAVING COUNT(*)>=2) ORDER BY e.image_id,e.source_revision""",
            arrayOf(ref.edition,ref.authority.toString()),signal).use{r->while(r.moveToNext()){
            signal.throwIfCanceled()
            val scene=try{sourceScene(db,r.getInt(0),r.getString(1),r.getString(2),r.getString(3))}
                catch(cancel:OperationCanceledException){throw cancel}
                catch(_:Exception){signal.throwIfCanceled();null}?:continue
            val old=byGroup[scene.family]
            if(old!=null&&old.identities!=scene.identities)conflicts.add(scene.family)
            else if(old==null)byGroup[scene.family]=scene
            if(!scene.independentOfContextHint)conflicts.add(scene.family)
            rasterOwners.putIfAbsent(scene.raster,scene.family)?.takeIf{it!=scene.family}?.let{conflicts.add(it);conflicts.add(scene.family)}
            locationOwners.putIfAbsent(scene.location,scene.family)?.takeIf{it!=scene.family}?.let{conflicts.add(it);conflicts.add(scene.family)}
            // Respect actual current working memory. No fixed scene count,
            // and never silently fit a truncated owner population.
            val vm=Runtime.getRuntime()
            if(vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())<maxOf(8L shl 20,vm.maxMemory()/12))return null
        }}
        val scenes=byGroup.values.filter{it.family !in conflicts}
        val counts=Counts()
        for(scene in scenes)if(!held(scene.family))counts.add(scene)
        val wire=counts.wire()
        data class Trial(var gains:Int=0,var regressions:Int=0,var consulted:Int=0)
        val evaluation=linkedMapOf<String,Trial>()
        for(scene in scenes){
            signal.throwIfCanceled();if(!held(scene.family))continue
            for((anchor,cases) in scene.cases.groupBy(HeldCase::anchor)){
                var gain=false;var regression=false;var consulted=false
                for(case in cases){
                    val choice=preferred(wire,anchor,case.leading,case.alternate)?:continue
                    if(choice==case.leading)continue
                    consulted=true
                    gain=gain||choice==case.target&&case.leading!=case.target
                    regression=regression||choice!=case.target&&case.leading==case.target
                }
                if(consulted){
                    val row=evaluation.getOrPut(anchor){Trial()};row.consulted++
                    if(gain)row.gains++
                    if(regression)row.regressions++
                }
            }
        }
        if(epoch(db)!=expected)return null
        // All aliases, including excluded/conflicted examples, fence the
        // query from being mistaken for independently unseen material.
        return JSONObject().put("schema",SCHEMA).put("scope",scope(ref)).put("epoch",expected)
            .put("counts",wire).put("held",JSONObject(evaluation.mapValues{(_,v)->JSONObject().put("gains",v.gains)
                .put("regressions",v.regressions).put("sources",v.consulted)}))
            .put("families",JSONArray(byGroup.keys.toList())).put("rasters",JSONArray(rasterOwners.keys.toList()))
            .put("sourceLocations",JSONArray(locationOwners.keys.toList()))
            .put("sourceCount",scenes.size).put("nearAliasIndependenceEstablished",false)
    }
    @Volatile private var cached:JSONObject?=null
    @Synchronized private fun model(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,signal:CancellationSignal):JSONObject?{
        install(db);val expected=epoch(db)
        cached?.takeIf{it.optString("scope")==scope(ref)&&it.optLong("epoch")==expected}?.let{return it}
        val saved=db.rawQuery("SELECT body FROM nx_e08_scene_context_model WHERE scope=? AND epoch=?",arrayOf(scope(ref),expected.toString())).use{
            if(it.moveToFirst())JSONObject(it.getString(0))else null
        }
        val value=saved?:fit(db,ref,expected,signal)?:return null
        if(epoch(db)!=expected)return null
        if(saved==null)db.execSQL("INSERT OR REPLACE INTO nx_e08_scene_context_model VALUES(?,?,?)",arrayOf(scope(ref),expected,value.toString()))
        cached=value
        return value
    }
    /** Context can only reorder an actual visually compared ambiguity.
     * Conflicting independently accepted anchor contexts, a protected
     * existing visual priority, or an unsupported held cohort abstain. */
    fun suggest(c:Context,ref:CoreOwnerArtworkAnalysis.Ref,body:JSONObject,signal:CancellationSignal,current:()->Unit,
                allowed:(JSONObject)->Boolean):JSONObject?{
        if(body.optString("interpretation")!="grounded-interpretation")return null
        val accepted=anchors(body);if(accepted.isEmpty())return null
        val subjects=body.getJSONArray("subjects")
        val needed=rows(subjects).withIndex().mapNotNull{(i,x)->pair(x,allowed)?.let{i to it}}
        if(needed.isEmpty())return null
        val sha=body.getJSONObject("original").getString("sha256")
        val raster=CoreE08RasterWitness.key(body.optJSONObject("decodedRasterWitness"),sha)?:return null
        val family=StandaloneRuntime.e08ReviewSourceFamily(sha)
        return LocalDatabase(c).use{local->
            val db=local.writableDatabase
            val model=model(db,ref,signal)?:return@use null
            fun contains(key:String,value:String)=model.getJSONArray(key).let{a->(0 until a.length()).any{a.getString(it)==value}}
            if(contains("families",family)||contains("rasters",raster))return@use null
            val source=StandaloneRuntime.e08SemanticOriginal(sha,Long.MAX_VALUE)
            val loc=source?.let{StandaloneRuntime.nexusRatingSource(it.imageId)}?.let{live->
                p.digest(if(live.account!=null&&live.remoteId!=null)"remote:${live.account}:${live.remoteId}"else live.uri)
            }
            if(loc!=null&&contains("sourceLocations",loc))return@use null
            val suggestions=JSONArray()
            for((index,rank) in needed){
                signal.throwIfCanceled()
                val leading=base(rank.leading.identity);val alternate=base(rank.alternate.identity)
                val anchors=accepted.filter{(i,id)->i!=index&&id!=leading&&id!=alternate}.values.distinct()
                val corroboration=mutableListOf<JSONObject>();var conflict=false
                for(anchor in anchors){
                    val held=model.getJSONObject("held").optJSONObject(anchor)?:continue
                    if(held.getInt("gains")<2||held.getInt("regressions")!=0||held.getInt("sources")<2)continue
                    val vote=preferred(model.getJSONObject("counts"),anchor,leading,alternate)?:continue
                    if(vote!=alternate){conflict=true;break}
                    corroboration.add(JSONObject().put("anchor",anchor).put("heldGainSources",held.getInt("gains"))
                        .put("heldRegressions",held.getInt("regressions")).put("heldConsultedSources",held.getInt("sources")))
                }
                if(conflict||corroboration.isEmpty())continue
                val protected=CoreE08ReviewPriority.consensus(subjects.getJSONObject(index).getJSONArray("members"))
                if(protected!=null&&protected.identity!=rank.alternate.identity)continue
                suggestions.put(JSONObject().put("subjectIndex",index).put("identity",rank.alternate.identity)
                    .put("visualLeading",rank.leading.identity).put("actualComparedCharacter",rank.alternate.comparison.getJSONObject("character"))
                    .put("independentAnchorContexts",JSONArray(corroboration))
                    .put("reviewOrderingOnly",true).put("confidenceCalibrated",false).put("identityAccepted",false)
                    .put("exclusionAuthority",false).put("canonicalWrite",false).put("automaticFilingAuthority",false))
            }
            current()
            if(epoch(db)!=model.getLong("epoch")||suggestions.length()==0)return@use null
            JSONObject().put("schema",SCHEMA).put("source",sha).put("modelEpoch",model.getLong("epoch"))
                .put("evidenceScope",scope(ref)).put("sourceDisjoint",true).put("nearAliasIndependenceEstablished",false)
                .put("candidates",suggestions).put("reviewOrderingOnly",true).put("identityAccepted",false)
                .put("canonicalWrite",false).put("automaticFilingAuthority",false)
        }
    }
}
