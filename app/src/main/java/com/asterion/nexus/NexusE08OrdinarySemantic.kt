package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.runtime.StandaloneRuntime
import org.json.JSONArray
import org.json.JSONObject

/**
 * Incremental weakly supervised semantic bank over the actual ordinary
 * raw-pyramid projections. Publisher tags are positive source evidence,
 * never labels of a particular region and never invented negatives.
 * Fit and query use the same frozen pixel encoder checkpoint. No source
 * publication tag enters the query's model inputs.
 */
internal object NexusE08OrdinarySemantic {
    private val p=NexusCorpusProtocol
    private fun rows(a:JSONArray)=List(a.length(),a::getJSONObject)
    private fun now()=System.currentTimeMillis()
    internal data class Source(val image:Int,val sha:String,val bytes:Long,val pin:JSONObject,val projection:JSONObject){
        fun wire()=p.copy(pin).put("projection",projection)
    }
    private fun installed(db:SQLiteDatabase)=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_e08_semantic_source'",null).use{it.moveToFirst()}
    fun install(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_source(scope TEXT NOT NULL,basis TEXT NOT NULL,image INTEGER NOT NULL,
            pin TEXT NOT NULL,digest TEXT NOT NULL,evidence TEXT NOT NULL,partition TEXT NOT NULL,PRIMARY KEY(scope,basis,image)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_topic(scope TEXT NOT NULL,basis TEXT NOT NULL,concept TEXT NOT NULL,image INTEGER NOT NULL,
            PRIMARY KEY(scope,basis,concept,image)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_semantic_topic_image ON nx_e08_semantic_topic(scope,basis,image,concept)")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_semantic_partition ON nx_e08_semantic_source(scope,basis,partition,image)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_pending(scope TEXT NOT NULL,basis TEXT NOT NULL,image INTEGER NOT NULL,due INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(scope,basis,image)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_semantic_source_due ON nx_e08_semantic_pending(scope,basis,due,image)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_frontier(scope TEXT NOT NULL,basis TEXT NOT NULL,after_image INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(scope,basis)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_publication_migration(scope TEXT NOT NULL,basis TEXT NOT NULL,after_image INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(scope,basis)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_turn(scope TEXT NOT NULL,basis TEXT NOT NULL,turn INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(scope,basis)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_taxonomy(scope TEXT NOT NULL,basis TEXT NOT NULL,head TEXT NOT NULL,
            PRIMARY KEY(scope,basis)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_source_change(scope TEXT NOT NULL,basis TEXT NOT NULL,after_seq INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(scope,basis)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_transport(scope TEXT NOT NULL,basis TEXT NOT NULL,version INTEGER NOT NULL,PRIMARY KEY(scope,basis)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_cohort(scope TEXT NOT NULL,basis TEXT NOT NULL,concept TEXT NOT NULL,epoch INTEGER NOT NULL,
            budget INTEGER NOT NULL,PRIMARY KEY(scope,basis,concept)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_cohort_lane(scope TEXT NOT NULL,basis TEXT NOT NULL,concept TEXT NOT NULL,lane INTEGER NOT NULL,
            after_image INTEGER NOT NULL DEFAULT 0,finished INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,basis,concept,lane)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_sweep(scope TEXT NOT NULL,basis TEXT NOT NULL,concept TEXT NOT NULL,lane INTEGER NOT NULL,
            after_image INTEGER NOT NULL DEFAULT 0,exhausted INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,basis,concept,lane)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_sweep_epoch(scope TEXT NOT NULL,basis TEXT NOT NULL,concept TEXT NOT NULL,epoch INTEGER NOT NULL,
            PRIMARY KEY(scope,basis,concept)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_cohort_member(scope TEXT NOT NULL,basis TEXT NOT NULL,concept TEXT NOT NULL,image INTEGER NOT NULL,
            digest TEXT NOT NULL,bytes INTEGER NOT NULL,PRIMARY KEY(scope,basis,concept,image)) WITHOUT ROWID""")
        // An optional study-only locality control is tied to its actual
        // positive seed and frozen cohort. A restart resumes the indexed
        // bucket cursor; it never skips the ordinary four-lane inventory.
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_hard_seed(scope TEXT NOT NULL,basis TEXT NOT NULL,concept TEXT NOT NULL,
            seed INTEGER NOT NULL,band INTEGER NOT NULL DEFAULT -1,bucket INTEGER NOT NULL DEFAULT -1,raw_lane INTEGER NOT NULL DEFAULT 0,
            after_image INTEGER NOT NULL DEFAULT 0,seek_band INTEGER NOT NULL DEFAULT 1,last_turn INTEGER NOT NULL DEFAULT 0,member INTEGER NOT NULL DEFAULT 0,finished INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(scope,basis,concept,seed)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_semantic_hard_member ON nx_e08_semantic_hard_seed(scope,basis,concept,member)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_work(scope TEXT NOT NULL,basis TEXT NOT NULL,concept TEXT NOT NULL,
            epoch INTEGER NOT NULL DEFAULT 0,due INTEGER NOT NULL DEFAULT 0,attempted INTEGER NOT NULL DEFAULT -1,
            PRIMARY KEY(scope,basis,concept)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_semantic_work_due ON nx_e08_semantic_work(scope,basis,due,concept)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_model(scope TEXT NOT NULL,basis TEXT NOT NULL,concept TEXT NOT NULL,
            id TEXT NOT NULL,model TEXT NOT NULL,epoch INTEGER NOT NULL,PRIMARY KEY(scope,basis,concept,id)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_model_source(scope TEXT NOT NULL,basis TEXT NOT NULL,concept TEXT NOT NULL,
            id TEXT NOT NULL,image INTEGER NOT NULL,digest TEXT NOT NULL,PRIMARY KEY(scope,basis,concept,id,image)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_semantic_model_source_image ON nx_e08_semantic_model_source(scope,basis,image,concept,id)")
        // Retain every independently qualified bank and its exact contributor
        // custody. These rows are NOT serving models or an uncalibrated union.
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_retained_bank(scope TEXT NOT NULL,basis TEXT NOT NULL,concept TEXT NOT NULL,
            bank TEXT NOT NULL,epoch INTEGER NOT NULL,activated INTEGER NOT NULL DEFAULT 0,valid INTEGER NOT NULL DEFAULT 1,retry_at INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(scope,basis,concept,bank)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_retained_mode(scope TEXT NOT NULL,basis TEXT NOT NULL,concept TEXT NOT NULL,
            bank TEXT NOT NULL,id TEXT NOT NULL,model TEXT NOT NULL,PRIMARY KEY(scope,basis,concept,bank,id)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_retained_source(scope TEXT NOT NULL,basis TEXT NOT NULL,concept TEXT NOT NULL,
            bank TEXT NOT NULL,id TEXT NOT NULL,image INTEGER NOT NULL,digest TEXT NOT NULL,
            PRIMARY KEY(scope,basis,concept,bank,id,image)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_semantic_retained_source_image ON nx_e08_semantic_retained_source(scope,basis,image,concept,bank)")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_semantic_retained_bank_source ON nx_e08_semantic_retained_source(scope,basis,concept,bank,image,digest)")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_semantic_retained_activated ON nx_e08_semantic_retained_bank(scope,basis,concept,valid,activated DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_semantic_retained_recovery ON nx_e08_semantic_retained_bank(scope,basis,valid,retry_at,activated DESC,concept,bank)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_candidate(scope TEXT NOT NULL,basis TEXT NOT NULL,concept TEXT NOT NULL,
            epoch INTEGER NOT NULL,diagnostics TEXT NOT NULL,PRIMARY KEY(scope,basis,concept)) WITHOUT ROWID""")
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_e08_inferred_epoch(slot INTEGER PRIMARY KEY,epoch INTEGER NOT NULL)")
        db.execSQL("INSERT OR IGNORE INTO nx_e08_inferred_epoch VALUES(1,0)")
        for(table in listOf("nx_e08_semantic_model","nx_e08_semantic_taxonomy"))for(event in listOf("INSERT","UPDATE","DELETE"))
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS ${table}_inference_$event AFTER $event ON $table
                BEGIN UPDATE nx_e08_inferred_epoch SET epoch=epoch+1 WHERE slot=1; END""")
        for(event in listOf("INSERT","UPDATE","DELETE")){
            val side=if(event=="DELETE")"OLD" else "NEW"
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_e08_semantic_projection_$event AFTER $event ON nx_e08_raw_motif_projection BEGIN
                INSERT OR REPLACE INTO nx_e08_semantic_pending(scope,basis,image,due) VALUES($side.scope,$side.basis,$side.image,0);
            END""")
        }
    }
    /** A stable source/artist grouping chooses one partition; a missing
     * publisher/artist never becomes a fabricated group. Native additionally
     * refuses all colliding source, raster, location or known group pins. */
    internal fun artists(pin:JSONObject):Set<String>{
        val multiple=pin.optJSONArray("unresolvedArtistGroups")
        if(multiple!=null){
            val values=List(multiple.length(),multiple::getString)
            require(!pin.has("artistGroup")&&!pin.has("publisherGroup")&&values.size>=2&&values==values.distinct().sorted()&&values.all(p.sha::matches))
            return values.toSet()
        }
        return setOfNotNull(pin.optString("artistGroup").takeIf(p.sha::matches))
    }
    internal fun publications(pin:JSONObject):Set<String>{
        val rows=pin.optJSONArray("publicationGroups")?:return emptySet()
        val values=List(rows.length(),rows::getString)
        require(values.isNotEmpty()&&values==values.distinct().sorted()&&values.all(p.sha::matches)&&pin.optString("group") in values)
        return values.toSet()
    }
    internal fun publicationOverlap(a:JSONObject,b:JSONObject):Boolean{
        val x=publications(a);val y=publications(b)
        return x.any{it in y||it==b.optString("group")}||y.any{it==a.optString("group")}
    }
    internal fun partition(pin:JSONObject):String{
        fun held(group:String)=p.digest("e08-weak-held/1:$group").substring(0,8).toLong(16)%4==0L
        // A disputed mirror may match several independently known
        // artists. Reserve it if ANY possible account belongs to the held
        // cohort. Native additionally excludes that held source when a
        // possible account overlaps the actual study population.
        val possible=artists(pin);val publications=publications(pin)
        if(possible.isNotEmpty())return if(possible.any(::held))"held" else "study"
        if(publications.isNotEmpty())return if(publications.any(::held))"held" else "study"
        val group=listOf("duplicateGroup","group").firstNotNullOfOrNull{k->pin.optString(k).takeIf(p.sha::matches)}
            ?:error("Unknown source group")
        return if(held(group))"held" else "study"
    }
    private fun evidence(c:Context,source:Source,signal:CancellationSignal):JSONObject=
        NexusE08OrdinarySourceEvidence.forOriginal(c,source.sha,source.bytes,signal)?:JSONObject()
    private fun pin(source:Source,evidence:JSONObject):JSONObject=p.copy(source.pin).apply{
        // Retain original verified-family group; publication/artist/duplicate
        // groups can only narrow the cohort's independence.
        // Later mirror evidence can expose a previously unresolved account
        // discrepancy. Do not retain the inherited first-artist identity
        // as if independent artist custody were still established.
        if((evidence.optJSONArray("unresolvedArtistGroups")?.length()?:0)>1){
            remove("artistGroup");remove("publisherGroup");put("unresolvedArtistGroups",evidence.getJSONArray("unresolvedArtistGroups"))
        }else if(evidence.has("artistGroup")){
            remove("unresolvedArtistGroups");if(!evidence.has("publisherGroup"))remove("publisherGroup")
        }
        for(key in listOf("artistGroup","publisherGroup","duplicateGroup"))
            evidence.optString(key).takeIf(p.sha::matches)?.let{put(key,it)}
        evidence.optString("group").takeIf(p.sha::matches)?.let{publication->
            // The raw source family's coalesced duplicate identity can be
            // broader than exact publication content, so retain BOTH.
            source.pin.optString("group").takeIf(p.sha::matches)?.let{put("duplicateGroup",it)}
            put("group",publication)
            evidence.optJSONArray("publicationGroups")?.let{put("publicationGroups",it)}
        }
        put("partition",partition(this))
    }
    private fun topics(evidence:JSONObject)=evidence.optJSONArray("topics")?.let{a->(0 until a.length()).map(a::getString).filter{it.isNotBlank()}.distinct().sorted()}.orEmpty()
    private fun digest(pin:JSONObject,evidence:JSONObject)=p.digest(JSONObject().put("pin",pin).put("evidence",evidence.optString("evidenceDigest")).put("topics",JSONArray(topics(evidence))))
    private fun dirty(db:SQLiteDatabase,scope:String,basis:String,concept:String){
        db.execSQL("INSERT OR IGNORE INTO nx_e08_semantic_work(scope,basis,concept) VALUES(?,?,?)",arrayOf(scope,basis,concept))
        db.execSQL("UPDATE nx_e08_semantic_work SET epoch=epoch+1,due=0 WHERE scope=? AND basis=? AND concept=?",arrayOf(scope,basis,concept))
    }
    private fun seed(db:SQLiteDatabase,scope:String,basis:String){
        db.execSQL("INSERT OR IGNORE INTO nx_e08_semantic_frontier(scope,basis) VALUES(?,?)",arrayOf(scope,basis))
        val at=db.rawQuery("SELECT after_image FROM nx_e08_semantic_frontier WHERE scope=? AND basis=?",arrayOf(scope,basis)).use{r->r.moveToFirst();r.getInt(0)}
        if(at<0)return
        val ids=db.rawQuery("SELECT image FROM nx_e08_raw_motif_projection WHERE scope=? AND basis=? AND image>? ORDER BY image LIMIT 64",arrayOf(scope,basis,at.toString()))
            .use{r->buildList{while(r.moveToNext())add(r.getInt(0))}}
        db.beginTransactionNonExclusive();try{
            ids.forEach{db.execSQL("INSERT OR IGNORE INTO nx_e08_semantic_pending(scope,basis,image) VALUES(?,?,?)",arrayOf(scope,basis,it))}
            db.execSQL("UPDATE nx_e08_semantic_frontier SET after_image=? WHERE scope=? AND basis=?",arrayOf(ids.lastOrNull()?:-1,scope,basis))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    /** Recover old multi-witness and unresolved-artist publication custody
     * incrementally from the existing compact evidence, never originals.
     * Sole known-artist pins already bind their complete publication. */
    private fun seedPublicationCustody(db:SQLiteDatabase,scope:String,basis:String):Boolean{
        db.execSQL("INSERT OR IGNORE INTO nx_e08_semantic_publication_migration(scope,basis) VALUES(?,?)",arrayOf(scope,basis))
        val at=db.rawQuery("SELECT after_image FROM nx_e08_semantic_publication_migration WHERE scope=? AND basis=?",arrayOf(scope,basis)).use{r->r.moveToFirst();r.getInt(0)}
        if(at<0)return false
        val rows=db.rawQuery("SELECT image,evidence FROM nx_e08_semantic_source WHERE scope=? AND basis=? AND image>? ORDER BY image LIMIT 64",arrayOf(scope,basis,at.toString()))
            .use{r->buildList{while(r.moveToNext())add(r.getInt(0) to JSONObject(r.getString(1)))}}
        db.beginTransactionNonExclusive();try{
            rows.forEach{(image,evidence)->
                val support=evidence.optJSONArray("support")
                if(!evidence.has("publicationGroups")&&support!=null&&support.length()>0&&(support.length()>1||!evidence.has("artistGroup")))
                    db.execSQL("INSERT OR IGNORE INTO nx_e08_semantic_pending(scope,basis,image) VALUES(?,?,?)",arrayOf(scope,basis,image))
            }
            db.execSQL("UPDATE nx_e08_semantic_publication_migration SET after_image=? WHERE scope=? AND basis=?",arrayOf(rows.lastOrNull()?.first?:-1,scope,basis))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return rows.isNotEmpty()
    }
    /** A publication evidence change invalidates only actual contributor
     * models and topic work, never unrelated encoder acquisition. */
    private fun index(c:Context,db:SQLiteDatabase,scope:String,basis:String,image:Int,source:Source?,signal:CancellationSignal){
        val ev=source?.let{evidence(c,it,signal)}?:JSONObject()
        val actual=source?.let{pin(it,ev)}
        val next=actual?.let{digest(it,ev)}
        val old=db.rawQuery("SELECT digest FROM nx_e08_semantic_source WHERE scope=? AND basis=? AND image=?",arrayOf(scope,basis,image.toString()))
            .use{r->if(r.moveToFirst())r.getString(0)else null}
        db.beginTransactionNonExclusive();try{
            if(old!=next){
                val affected=db.rawQuery("""SELECT concept FROM nx_e08_semantic_topic WHERE scope=? AND basis=? AND image=?
                    UNION SELECT concept FROM nx_e08_semantic_model_source WHERE scope=? AND basis=? AND image=?""",
                    arrayOf(scope,basis,image.toString(),scope,basis,image.toString())).use{r->buildSet{while(r.moveToNext())add(r.getString(0))}}
                // A stale contributor cannot leave an apparently qualified model.
                db.execSQL("""UPDATE nx_e08_semantic_retained_bank SET valid=0 WHERE scope=? AND basis=? AND EXISTS (
                    SELECT 1 FROM nx_e08_semantic_retained_source k WHERE k.scope=nx_e08_semantic_retained_bank.scope
                    AND k.basis=nx_e08_semantic_retained_bank.basis AND k.concept=nx_e08_semantic_retained_bank.concept
                    AND k.bank=nx_e08_semantic_retained_bank.bank AND k.image=?)""",arrayOf(scope,basis,image))
                db.execSQL("""DELETE FROM nx_e08_semantic_model WHERE scope=? AND basis=? AND id IN (
                    SELECT id FROM nx_e08_semantic_model_source WHERE scope=? AND basis=? AND image=?)""",arrayOf(scope,basis,scope,basis,image))
                db.execSQL("""DELETE FROM nx_e08_semantic_model_source WHERE scope=? AND basis=? AND NOT EXISTS (
                    SELECT 1 FROM nx_e08_semantic_model m WHERE m.scope=nx_e08_semantic_model_source.scope AND m.basis=nx_e08_semantic_model_source.basis AND m.id=nx_e08_semantic_model_source.id)""",
                    arrayOf(scope,basis))
                db.execSQL("DELETE FROM nx_e08_semantic_topic WHERE scope=? AND basis=? AND image=?",arrayOf(scope,basis,image))
                db.execSQL("DELETE FROM nx_e08_semantic_source WHERE scope=? AND basis=? AND image=?",arrayOf(scope,basis,image))
                if(actual!=null&&next!=null){
                    db.execSQL("INSERT INTO nx_e08_semantic_source VALUES(?,?,?,?,?,?,?)",arrayOf(scope,basis,image,actual.toString(),next,ev.toString(),actual.getString("partition")))
                    topics(ev).forEach{db.execSQL("INSERT INTO nx_e08_semantic_topic VALUES(?,?,?,?)",arrayOf(scope,basis,it,image))}
                }
                (affected+topics(ev)).forEach{dirty(db,scope,basis,it)}
                // Newly observed unlabelled controls can make an otherwise
                // under-supported positive concept qualify. Retry only
                // incomplete banks, never every accepted model.
                if(actual!=null)db.execSQL("""UPDATE nx_e08_semantic_work SET epoch=epoch+1,due=0
                    WHERE scope=? AND basis=? AND epoch=attempted AND NOT EXISTS (
                     SELECT 1 FROM nx_e08_semantic_model m WHERE m.scope=nx_e08_semantic_work.scope
                      AND m.basis=nx_e08_semantic_work.basis AND m.concept=nx_e08_semantic_work.concept)""",arrayOf(scope,basis))
            }
            db.execSQL("DELETE FROM nx_e08_semantic_pending WHERE scope=? AND basis=? AND image=?",arrayOf(scope,basis,image))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private data class Member(val image:Int,val digest:String,val wire:JSONObject)
    private fun member(c:Context,db:SQLiteDatabase,scope:String,basis:String,image:Int,get:(Int)->Source?,signal:CancellationSignal,queueStale:Boolean=true):Member?{
        val source=get(image)?:return null
        val value=db.rawQuery("SELECT pin,digest,evidence FROM nx_e08_semantic_source WHERE scope=? AND basis=? AND image=?",arrayOf(scope,basis,image.toString()))
            .use{r->if(!r.moveToFirst())null else Triple(JSONObject(r.getString(0)),r.getString(1),JSONObject(r.getString(2)))}?:return null
        val currentEvidence=evidence(c,source,signal);val actualPin=pin(source,currentEvidence)
        if(!p.same(actualPin,value.first)||digest(actualPin,currentEvidence)!=value.second){
            if(queueStale)db.execSQL("INSERT OR REPLACE INTO nx_e08_semantic_pending(scope,basis,image,due) VALUES(?,?,?,0)",arrayOf(scope,basis,image))
            return null
        }
        return Member(image,value.second,p.copy(actualPin).put("projection",source.projection).put("topics",JSONArray(topics(currentEvidence))))
    }
    /** Each query has genuinely disjoint source/duplicate/artist groups.
     * Same publisher can be unavoidable, so native receives its actual
     * recorded group and determines whether independent transfer is proven. */
    internal fun independent(a:JSONObject,b:JSONObject):Boolean=listOf("source","group","raster","location","projectionDigest","duplicateGroup").all{k->
        val x=a.optString(k);val y=b.optString(k);x.isBlank()||y.isBlank()||x!=y
    }&&!publicationOverlap(a,b)&&(a.optString("partition")==b.optString("partition")||
        artists(a).intersect(artists(b)).isEmpty())

    /** Preserve actual exact/near-original aliases in the native fit
     * manifest. A late bridge can merge two previously admitted components;
     * blindly skipping that row on Android would hide the bridge. Native
     * quarantines a connected family touching both partitions and keeps
     * every other unrelated eligible source. Same-publication independent
     * attachments still count one group and need not consume a fit window. */
    internal fun carriesAliasCustody(a:JSONObject,b:JSONObject):Boolean{
        if(listOf("source","raster","location","projectionDigest","duplicateGroup").any{k->
                val x=a.optString(k);x.isNotBlank()&&x==b.optString(k)})return true
        val x=a.optString("perceptualHash");val y=b.optString("perceptualHash")
        if(x.isEmpty()||x.length!=y.length)return false
        var distance=0
        for(i in x.indices){
            val p=x[i].digitToIntOrNull(16)?:return false;val q=y[i].digitToIntOrNull(16)?:return false
            distance+=Integer.bitCount(p xor q);if(distance>4)return false
        }
        return true
    }
    /** Distinct publication pages may bridge custody without becoming pixel aliases. */
    internal fun carriesFitCustody(a:JSONObject,b:JSONObject):Boolean=carriesAliasCustody(a,b)||
        (publicationOverlap(a,b)&&(publications(a)!=publications(b)||a.optString("partition")!=b.optString("partition")))
    /** Serving is not a new held-out experiment. Familiar artists and other
     * independent attachments of the same publication are legitimate new
     * queries. Exact raster, duplicate family and source custody remain hard
     * exclusions. For legacy pins with no explicit duplicate family retain
     * the old group as its conservative duplicate fallback. */
    internal fun productionIndependent(a:JSONObject,b:JSONObject):Boolean{
        val exact=listOf("source","raster","location","projectionDigest","duplicateGroup").all{k->
            val x=a.optString(k);val y=b.optString(k);x.isBlank()||y.isBlank()||x!=y
        }
        val af=a.optString("duplicateGroup").ifBlank{a.optString("group")}
        val bf=b.optString("duplicateGroup").ifBlank{b.optString("group")}
        return exact&&(af.isBlank()||bf.isBlank()||af!=bf)&&!carriesAliasCustody(a,b)
    }

    private data class Page(val image:Int,val digest:String,val pin:JSONObject,val extent:Long,val lane:Int,val hard:Boolean=false)
    private fun Member.page(concept:String):Page{
        val size=p.utf8(wire.toString()).size.toLong()+256L
        val positive=wire.optJSONArray("topics")?.let{a->(0 until a.length()).any{a.getString(it)==concept}}==true
        val lane=(if(positive)0 else 2)+(if(wire.getString("partition")=="held")1 else 0)
        return Page(image,digest,pagePin(wire),size,lane)
    }
    // Page manifest and native receipt carry only exact custody pins. The
    // real per-page bytes are metered separately from the control envelope.
    internal fun pagePin(wire:JSONObject):JSONObject=JSONObject().also{pin->
        wire.keys().forEach{key->if(key!="projection"&&key!="topics")pin.put(key,wire.get(key))}
    }
    internal fun descriptorExtent(pin:JSONObject):Long=p.utf8(pin.toString()).size.toLong()+768L
    /** Resource refusal only: keep independent balanced partitions in a
     * smaller trial. The native held qualification minimum is two independent
     * groups per lane; no count substitutes for a passing statistical test. */
    internal fun retryIndices(lanes:List<Int>):List<Int>{
        val byLane=lanes.indices.groupBy{lanes[it]}
        if((0..3).any{byLane[it].orEmpty().size<2})return emptyList()
        return (0..3).flatMap{lane->byLane.getValue(lane).let{items->items.take(maxOf(2,(items.size+1)/2))}}.sorted()
            .takeIf{it.size<lanes.size}.orEmpty()
    }
    internal fun actualFitWindowRefusal(failure:Throwable):Boolean=generateSequence(failure){it.cause}.take(8).any{
        it is NexusResidentBudget.MemoryPressure||it.message in setOf("E_BUDGET: owned inference memory","E_BUDGET: owned inference work","E_RESOURCE_EXHAUSTED: partial recognition envelope",
            "E_RESOURCE_EXHAUSTED: semantic joint control envelope")
    }
    /** A locality collision is only a nomination of a potentially hard
     * control. It does NOT assert the target absent, or generate/override a
     * publisher tag. The actual live source custody and positive-only
     * evidence are still rechecked before a candidate enters native fit.
     * Held rows never drive the search or enter the extra study lane.
     */
    internal const val hardBucketSql="""SELECT image FROM nx_e08_raw_motif_source_band
        WHERE scope=? AND basis=? AND partition=? AND band=? AND bucket=? AND image>? ORDER BY image LIMIT ?"""
    internal const val hardEligibleSql="""SELECT 1 FROM nx_e08_semantic_source s
        WHERE s.scope=? AND s.basis=? AND s.image=? AND s.partition='study'
        AND EXISTS(SELECT 1 FROM nx_e08_semantic_topic e WHERE e.scope=s.scope AND e.basis=s.basis AND e.image=s.image)
        AND NOT EXISTS(SELECT 1 FROM nx_e08_semantic_topic t WHERE t.scope=s.scope AND t.basis=s.basis AND t.image=s.image AND t.concept=?)"""
    /** Optional control cursor cannot advance an ordinary source sweep. */
    internal fun ordinaryFittedFrontier(ordinaryPlanned:List<Int>,ordinaryFitted:List<Int>):Int?{
        val planned=ordinaryPlanned.sorted();val fitted=ordinaryFitted.sorted()
        require(fitted==planned.take(fitted.size))
        if(fitted.size==planned.size)return null
        require(fitted.isNotEmpty())
        return fitted.last()
    }
    private data class HardCursor(val band:Int,val bucket:Int,val lane:Int,val after:Int,val seekBand:Boolean)
    private fun nextHardControl(c:Context,db:SQLiteDatabase,scope:String,basis:String,concept:String,selected:List<Page>,
                                get:(Int)->Source?,signal:CancellationSignal,accept:(Page)->Boolean):Page?{
        val turns=db.rawQuery("SELECT seed,last_turn,finished FROM nx_e08_semantic_hard_seed WHERE scope=? AND basis=? AND concept=?",
            arrayOf(scope,basis,concept)).use{r->buildMap{while(r.moveToNext())put(r.getInt(0),r.getLong(1) to (r.getInt(2)!=0))}}
        val seed=selected.asSequence().filter{it.lane==0&&!it.hard&&turns[it.image]?.second!=true}
            .minWithOrNull(compareBy<Page>{turns[it.image]?.first?:0L}.thenBy{it.image})?:return null
        val args=arrayOf(scope,basis,concept,seed.image.toString())
        db.execSQL("INSERT OR IGNORE INTO nx_e08_semantic_hard_seed(scope,basis,concept,seed) VALUES(?,?,?,?)",args)
        val turn=Math.addExact(turns.values.maxOfOrNull{it.first}?:0L,1L)
        db.execSQL("UPDATE nx_e08_semantic_hard_seed SET last_turn=? WHERE scope=? AND basis=? AND concept=? AND seed=?",arrayOf(turn,*args))
        val old=db.rawQuery("SELECT band,bucket,raw_lane,after_image,seek_band FROM nx_e08_semantic_hard_seed WHERE scope=? AND basis=? AND concept=? AND seed=?",
            args).use{r->check(r.moveToFirst());HardCursor(r.getInt(0),r.getInt(1),r.getInt(2),r.getInt(3),r.getInt(4)!=0)}
        var cursor=old
        if(cursor.seekBand){
            val next=db.rawQuery("""SELECT DISTINCT band,bucket FROM nx_e08_raw_motif_source_band
                WHERE scope=? AND basis=? AND image=? AND (band>? OR (band=? AND bucket>?))
                ORDER BY band,bucket LIMIT 1""",arrayOf(scope,basis,seed.image.toString(),cursor.band.toString(),cursor.band.toString(),cursor.bucket.toString())).use{r->
                if(r.moveToFirst())r.getInt(0) to r.getInt(1)else null}
            if(next==null){db.execSQL("UPDATE nx_e08_semantic_hard_seed SET finished=1 WHERE scope=? AND basis=? AND concept=? AND seed=?",args);return null}
            cursor=HardCursor(next.first,next.second,0,0,false)
        }
        val rawPartition=if(cursor.lane==0)"study" else "held"
        // Bounded index window, not a population ceiling. The durable
        // cursor visits later bucket pages on subsequent turns, while the
        // underlying semantic partition (artist/publication aware) is
        // checked independently of the raw locality index's old partition.
        val candidates=db.rawQuery(hardBucketSql,arrayOf(scope,basis,rawPartition,cursor.band.toString(),cursor.bucket.toString(),cursor.after.toString(),"16"))
            .use{r->buildList{while(r.moveToNext())add(r.getInt(0))}}
        for(image in candidates){
            signal.throwIfCanceled()
            if(image==seed.image||selected.any{it.image==image})continue
            if(!db.rawQuery(hardEligibleSql,arrayOf(scope,basis,image.toString(),concept)).use{it.moveToFirst()})continue
            val member=member(c,db,scope,basis,image,get,signal)?.page(concept)?:continue
            if(member.lane!=2||selected.any{!independent(it.pin,member.pin)||carriesAliasCustody(it.pin,member.pin)})continue
            val hard=member.copy(hard=true)
            if(!accept(hard))return null // wait for a real grant, do not advance
            db.beginTransactionNonExclusive();try{
                db.execSQL("INSERT INTO nx_e08_semantic_cohort_member VALUES(?,?,?,?,?,?)",arrayOf(scope,basis,concept,hard.image,hard.digest,hard.extent))
                db.execSQL("UPDATE nx_e08_semantic_hard_seed SET member=?,finished=1 WHERE scope=? AND basis=? AND concept=? AND seed=?",arrayOf(hard.image,*args))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            return hard
        }
        val next=if(candidates.isNotEmpty())cursor.copy(after=candidates.last())else if(cursor.lane==0)cursor.copy(lane=1,after=0)
            else cursor.copy(lane=0,after=0,seekBand=true)
        db.execSQL("UPDATE nx_e08_semantic_hard_seed SET band=?,bucket=?,raw_lane=?,after_image=?,seek_band=? WHERE scope=? AND basis=? AND concept=? AND seed=?",
            arrayOf(next.band,next.bucket,next.lane,next.after,if(next.seekBand)1 else 0,*args))
        return null
    }
    private data class Cohort(val epoch:Long,val members:List<Page>,val ready:Boolean)
    // Completing a resource-sized fit is not the same as exhausting the
    // inventory. Persist the traversal independently from each frozen fit.
    // Small lanes may wrap to provide balancing evidence in subsequent fits;
    // a sweep finishes only after all four lanes reach their actual end.
    internal data class SweepCursor(val after:Int=0,val exhausted:Boolean=false)
    internal data class FitCursor(val after:Int,val finished:Int)
    internal fun advanceSweep(previous:SweepCursor,fit:FitCursor):Pair<SweepCursor,Boolean>{
        val exhausted=fit.finished==1
        val next=SweepCursor(if(exhausted)0 else fit.after,previous.exhausted||exhausted)
        val progress=!previous.exhausted&&(exhausted||fit.after>previous.after)
        return next to progress
    }
    private fun cohort(c:Context,db:SQLiteDatabase,scope:String,basis:String,concept:String,epoch:Long,get:(Int)->Source?,signal:CancellationSignal,pageRoom:Long):Cohort{
        val limits=Runtime.getRuntime()
        // Only compact descriptors stay resident on Android. Source pages are
        // read and staged one by one under native grant and disk custody.
        val budget=minOf(NexusResidentBudget.unclaimed(c)/4L,pageRoom)
        val descriptorBudget=minOf(NexusJournalWire.request.toLong()/2,(limits.maxMemory()-(limits.totalMemory()-limits.freeMemory())).coerceAtLeast(0L)/8)
        require(descriptorBudget>0)
        val active=db.rawQuery("SELECT epoch,budget FROM nx_e08_semantic_cohort WHERE scope=? AND basis=? AND concept=?",arrayOf(scope,basis,concept))
            .use{r->if(r.moveToFirst())r.getLong(0) to r.getLong(1)else null}
        val frozen=active?.first?:epoch
        val ceiling=active?.second?.takeIf{it>0}?:budget
        require(ceiling>0&&budget>0)
        db.execSQL("INSERT OR IGNORE INTO nx_e08_semantic_sweep_epoch VALUES(?,?,?,?)",arrayOf(scope,basis,concept,frozen))
        if(active!=null&&active.second==0L)db.execSQL("UPDATE nx_e08_semantic_cohort SET budget=? WHERE scope=? AND basis=? AND concept=?",arrayOf(ceiling,scope,basis,concept))
        if(active==null){
            db.beginTransactionNonExclusive();try{
                db.execSQL("INSERT INTO nx_e08_semantic_cohort VALUES(?,?,?,?,?)",arrayOf(scope,basis,concept,frozen,ceiling))
                repeat(4){lane->
                    val after=db.rawQuery("SELECT after_image FROM nx_e08_semantic_sweep WHERE scope=? AND basis=? AND concept=? AND lane=?",
                        arrayOf(scope,basis,concept,lane.toString())).use{r->if(r.moveToFirst())r.getInt(0)else 0}
                    db.execSQL("INSERT INTO nx_e08_semantic_cohort_lane(scope,basis,concept,lane,after_image) VALUES(?,?,?,?,?)",arrayOf(scope,basis,concept,lane,after))
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        val selected=ArrayList<Page>()
        var used=0L;var descriptorUsed=0L
        data class Saved(val image:Int,val digest:String,val bytes:Long,val hard:Boolean)
        var saved=db.rawQuery("""SELECT m.image,m.digest,m.bytes,EXISTS(SELECT 1 FROM nx_e08_semantic_hard_seed h
            WHERE h.scope=m.scope AND h.basis=m.basis AND h.concept=m.concept AND h.member=m.image) AS hard
            FROM nx_e08_semantic_cohort_member m WHERE m.scope=? AND m.basis=? AND m.concept=? ORDER BY hard,m.image""",arrayOf(scope,basis,concept))
            .use{r->buildList{while(r.moveToNext())add(Saved(r.getInt(0),r.getString(1),r.getLong(2),r.getInt(3)!=0))}}
        fun discardHard(image:Int){
            db.beginTransactionNonExclusive();try{
                db.execSQL("DELETE FROM nx_e08_semantic_cohort_member WHERE scope=? AND basis=? AND concept=? AND image=?",arrayOf(scope,basis,concept,image))
                db.execSQL("UPDATE nx_e08_semantic_hard_seed SET member=0 WHERE scope=? AND basis=? AND concept=? AND member=?",arrayOf(scope,basis,concept,image))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        if(saved.sumOf{it.bytes}>budget){
            // A smaller measured grant may release optional controls but
            // never discard the frozen ordinary source traversal.
            saved.filter{it.hard}.forEach{discardHard(it.image)}
            saved=saved.filter{!it.hard}
        }
        require(saved.sumOf{it.bytes}<=budget){"The frozen semantic cohort awaits its original working-memory grant"}
        for((image,digest,bytes,hard) in saved){
            signal.throwIfCanceled()
            val m=member(c,db,scope,basis,image,get,signal)
            if(m==null||m.digest!=digest){
                db.execSQL("DELETE FROM nx_e08_semantic_cohort_member WHERE scope=? AND basis=? AND concept=? AND image=?",arrayOf(scope,basis,concept,image))
                if(hard)db.execSQL("DELETE FROM nx_e08_semantic_hard_seed WHERE scope=? AND basis=? AND concept=? AND member=?",arrayOf(scope,basis,concept,image))
            }else{
                val page=m.page(concept).copy(hard=hard);val descriptor=descriptorExtent(page.pin)
                if(hard&&descriptor>descriptorBudget-descriptorUsed){discardHard(image);continue}
                selected.add(page);used+=bytes;descriptorUsed+=descriptor;require(descriptorUsed<=descriptorBudget){"The frozen semantic manifests await working memory"}
            }
        }
        data class Lane(val id:Int,val after:Int,val finished:Boolean)
        val lanes=db.rawQuery("SELECT lane,after_image,finished FROM nx_e08_semantic_cohort_lane WHERE scope=? AND basis=? AND concept=? ORDER BY lane",arrayOf(scope,basis,concept))
            .use{r->buildList{while(r.moveToNext())add(Lane(r.getInt(0),r.getInt(1),r.getInt(2)!=0))}}
        // Four durable query windows per turn, with independent cursors.
        // On an extremely large/duplicate-heavy library this work cannot
        // monopolize the worker or rescan an earlier unsuccessful page.
        var finished=0
        for(lane in lanes){
            if(lane.finished){finished++;continue}
            val partition=if(lane.id%2==0)"study" else "held"
            val positive=lane.id<2
            val sql=if(positive)"""SELECT t.image FROM nx_e08_semantic_topic t JOIN nx_e08_semantic_source s
                ON s.scope=t.scope AND s.basis=t.basis AND s.image=t.image
                WHERE t.scope=? AND t.basis=? AND t.concept=? AND t.image>? AND s.partition=? ORDER BY t.image LIMIT 16"""
                else """SELECT s.image FROM nx_e08_semantic_source s WHERE s.scope=? AND s.basis=? AND s.image>? AND s.partition=?
                    AND EXISTS(SELECT 1 FROM nx_e08_semantic_topic any_topic WHERE any_topic.scope=s.scope AND any_topic.basis=s.basis AND any_topic.image=s.image)
                    AND NOT EXISTS(SELECT 1 FROM nx_e08_semantic_topic t WHERE t.scope=s.scope AND t.basis=s.basis AND t.image=s.image AND t.concept=?)
                    ORDER BY s.image LIMIT 16"""
            val args=if(positive)arrayOf(scope,basis,concept,lane.after.toString(),partition)else arrayOf(scope,basis,lane.after.toString(),partition,concept)
            val batch=db.rawQuery(sql,args).use{r->buildList{while(r.moveToNext())add(r.getInt(0))}}
            var after=lane.after
            // 1 = actual catalogue end, 2 = resource window end.
            var end=if(batch.isEmpty())1 else 0
            for(image in batch){
                signal.throwIfCanceled()
                val next=member(c,db,scope,basis,image,get,signal)?.page(concept)
                val already=selected.indexOfFirst{it.image==image}
                if(already>=0){
                    after=image
                    // If the ordinary lane later reaches a nominated
                    // control, it becomes ordinary coverage without adding
                    // another vote or retaining a misleading hard cursor.
                    if(selected[already].hard&&next!=null&&next.digest==selected[already].digest&&next.lane==lane.id){
                        selected[already]=next
                        db.execSQL("UPDATE nx_e08_semantic_hard_seed SET member=0 WHERE scope=? AND basis=? AND concept=? AND member=?",arrayOf(scope,basis,concept,image))
                        break
                    }
                    continue
                }
                // Optional out-of-order controls cannot suppress the
                // ordinary source census; native must see any later alias
                // bridge or shared publication from the normal cursor.
                if(next==null||selected.any{!it.hard&&!independent(it.pin,next.pin)}&&selected.none{!it.hard&&carriesFitCustody(it.pin,next.pin)}){after=image;continue}
                val extent=next.extent
                val descriptor=descriptorExtent(next.pin)
                if(used+extent>ceiling||descriptorUsed+descriptor>descriptorBudget){end=2;break}
                require(used+extent<=budget){"The frozen semantic cohort awaits working memory"}
                // One source group per lane turn; positivity and held
                // representation cannot be starved by the first wide lane.
                db.execSQL("INSERT OR REPLACE INTO nx_e08_semantic_cohort_member VALUES(?,?,?,?,?,?)",arrayOf(scope,basis,concept,image,next.digest,extent))
                used+=extent;descriptorUsed+=descriptor;selected.add(next);after=image;break
            }
            if(end!=0)finished++
            db.execSQL("UPDATE nx_e08_semantic_cohort_lane SET after_image=?,finished=? WHERE scope=? AND basis=? AND concept=? AND lane=?",
                arrayOf(after,end,scope,basis,concept,lane.id))
        }
        // Add at most one optional control per worker turn, and only after
        // ordinary positive/held/control lanes are already represented.
        // Preserve room for another full ordinary round while any lane is
        // unfinished, based on the actual retained page sizes, not a fixed
        // media-count quota. A control never changes the sweep's cursor.
        val ordinary=selected.filter{!it.hard}
        if((0..3).all{lane->ordinary.any{it.lane==lane}}){
            val reserve=if(finished==4)0L else ordinary.groupBy{it.lane}.values.sumOf{lane->lane.last().extent}
            val reserveDescriptors=if(finished==4)0L else ordinary.groupBy{it.lane}.values.sumOf{lane->descriptorExtent(lane.last().pin)}
            if(ceiling-used>reserve&&descriptorBudget-descriptorUsed>reserveDescriptors){
                nextHardControl(c,db,scope,basis,concept,selected,get,signal){page->
                    page.extent<=minOf(ceiling,budget)-used-reserve&&descriptorExtent(page.pin)<=descriptorBudget-descriptorUsed-reserveDescriptors
                }?.let{page->selected.add(page);used+=page.extent}
            }
        }
        return Cohort(frozen,selected,finished==4||used>=ceiling)
    }
    private fun clearCohort(db:SQLiteDatabase,scope:String,basis:String,concept:String){
        for(table in listOf("nx_e08_semantic_cohort","nx_e08_semantic_cohort_lane","nx_e08_semantic_cohort_member","nx_e08_semantic_hard_seed"))
            db.execSQL("DELETE FROM $table WHERE scope=? AND basis=? AND concept=?",arrayOf(scope,basis,concept))
    }
    // Called inside the model-publication transaction, only after the fit's
    // complete evidence roster is revalidated. An interrupted or rejected
    // fit never advances the durable inventory position.
    private enum class SweepResult{COMPLETE,ADVANCED,WAIT_RESOURCES}
    private fun advanceSweep(db:SQLiteDatabase,scope:String,basis:String,concept:String):SweepResult{
        val progress=db.rawQuery("""SELECT l.lane,l.after_image,l.finished,COALESCE(s.after_image,0),COALESCE(s.exhausted,0)
            FROM nx_e08_semantic_cohort_lane l LEFT JOIN nx_e08_semantic_sweep s
              ON s.scope=l.scope AND s.basis=l.basis AND s.concept=l.concept AND s.lane=l.lane
            WHERE l.scope=? AND l.basis=? AND l.concept=? ORDER BY l.lane""",arrayOf(scope,basis,concept)).use{r->
            buildList{while(r.moveToNext())add(r.getInt(0) to advanceSweep(SweepCursor(r.getInt(3),r.getInt(4)!=0),FitCursor(r.getInt(1),r.getInt(2))))}
        }
        require(progress.size==4)
        if(progress.all{it.second.first.exhausted}){
            db.execSQL("DELETE FROM nx_e08_semantic_sweep WHERE scope=? AND basis=? AND concept=?",arrayOf(scope,basis,concept))
            return SweepResult.COMPLETE
        }
        for((lane,transition) in progress){
            val cursor=transition.first
            db.execSQL("INSERT OR REPLACE INTO nx_e08_semantic_sweep VALUES(?,?,?,?,?,?)",
                arrayOf(scope,basis,concept,lane,cursor.after,if(cursor.exhausted)1 else 0))
        }
        return if(progress.any{it.second.second})SweepResult.ADVANCED else SweepResult.WAIT_RESOURCES
    }
    /** A newly available or changed K07 revisits only retained compact
     * perception/source metadata, not the original media or encoder. */
    private fun taxonomyChanged(c:Context,db:SQLiteDatabase,scope:String,basis:String,signal:CancellationSignal){
        val current=NexusCoreRecognitionNative(c).sourceCanonicalTopics(emptyList(),signal)?.optJSONObject("taxonomy")?.optString("sha256")
            ?.takeIf(p.sha::matches)?:return
        val old=db.rawQuery("SELECT head FROM nx_e08_semantic_taxonomy WHERE scope=? AND basis=?",arrayOf(scope,basis))
            .use{r->if(r.moveToFirst())r.getString(0)else null}
        if(old==current)return
        db.beginTransactionNonExclusive();try{
            // Registering another raw encoder for the SAME signed taxonomy
            // is not a taxonomy revision. Keep its earlier qualified banks
            // alive. Only mismatched taxonomy heads lose authority; a later
            // basis registration must not manufacture catastrophic forgetting.
            db.execSQL("""UPDATE nx_e08_semantic_retained_bank SET valid=0 WHERE scope=? AND EXISTS(
                SELECT 1 FROM nx_e08_semantic_taxonomy t WHERE t.scope=nx_e08_semantic_retained_bank.scope
                AND t.basis=nx_e08_semantic_retained_bank.basis AND t.head<>?)""",arrayOf(scope,current))
            db.execSQL("UPDATE nx_e08_semantic_taxonomy SET head='' WHERE scope=? AND head<>?",arrayOf(scope,current))
            db.execSQL("INSERT OR REPLACE INTO nx_e08_semantic_taxonomy VALUES(?,?,?)",arrayOf(scope,basis,current))
            // Source evidence digests include signed K07. Re-admit the
            // earlier compact source roster through its durable frontier.
            // Any old model's contributor is rechecked on query meanwhile.
            db.execSQL("INSERT OR REPLACE INTO nx_e08_semantic_frontier(scope,basis,after_image) VALUES(?,?,0)",arrayOf(scope,basis))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private fun sourceChanges(c:Context,db:SQLiteDatabase,scope:String,basis:String){
        db.execSQL("INSERT OR IGNORE INTO nx_e08_semantic_source_change(scope,basis) VALUES(?,?)",arrayOf(scope,basis))
        val after=db.rawQuery("SELECT after_seq FROM nx_e08_semantic_source_change WHERE scope=? AND basis=?",arrayOf(scope,basis)).use{r->r.moveToFirst();r.getLong(0)}
        val page=NexusDownloadV11Store(c).use{it.ordinaryEvidenceChanges(after,64)}
        if(page.isEmpty())return
        db.beginTransactionNonExclusive();try{
            for((seq,sha) in page){
                require(seq>after&&p.sha.matches(sha))
                // Immediately invalidate the affected models across frozen bases
                // before the per-basis source refresh can finish.
                db.execSQL("""UPDATE nx_e08_semantic_retained_bank SET valid=0 WHERE scope=? AND EXISTS (
                    SELECT 1 FROM nx_e08_semantic_retained_source k JOIN nx_e08_raw_motif_sample s ON s.scope=k.scope AND s.image=k.image
                    WHERE k.scope=nx_e08_semantic_retained_bank.scope AND k.basis=nx_e08_semantic_retained_bank.basis
                    AND k.concept=nx_e08_semantic_retained_bank.concept AND k.bank=nx_e08_semantic_retained_bank.bank AND s.sha=?)""",arrayOf(scope,sha))
                db.execSQL("""UPDATE nx_e08_semantic_work SET epoch=epoch+1,due=0 WHERE scope=? AND EXISTS(
                    SELECT 1 FROM nx_e08_semantic_model_source k JOIN nx_e08_raw_motif_sample s ON s.scope=k.scope AND s.image=k.image
                    WHERE k.scope=nx_e08_semantic_work.scope AND k.basis=nx_e08_semantic_work.basis AND k.concept=nx_e08_semantic_work.concept AND s.sha=?)""",arrayOf(scope,sha))
                db.execSQL("""DELETE FROM nx_e08_semantic_model WHERE scope=? AND EXISTS (
                    SELECT 1 FROM nx_e08_semantic_model_source k JOIN nx_e08_raw_motif_sample s ON s.scope=k.scope AND s.image=k.image
                    WHERE k.scope=nx_e08_semantic_model.scope AND k.basis=nx_e08_semantic_model.basis AND k.id=nx_e08_semantic_model.id AND s.sha=?)""",arrayOf(scope,sha))
                db.execSQL("""INSERT OR REPLACE INTO nx_e08_semantic_pending(scope,basis,image,due)
                    SELECT p.scope,p.basis,p.image,0 FROM nx_e08_raw_motif_projection p
                    JOIN nx_e08_raw_motif_sample s ON s.image=p.image AND s.scope=p.scope
                    WHERE p.scope=? AND p.basis=? AND s.sha=?""",arrayOf(scope,basis,sha))
            }
            db.execSQL("UPDATE nx_e08_semantic_source_change SET after_seq=? WHERE scope=? AND basis=?",arrayOf(page.maxOf{it.first},scope,basis))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    /** One-time upgrade from inline fitting to a paged raw roster. Retry
     * formerly wire-limited concepts without touching original media or
     * erasing qualified historical models or the saved source frontier.
     * Version 2 also reconsiders the existing stored projection cohorts for
     * the contextual descriptor family. Version 3 admits the separate
     * learned discriminative local candidate on existing stored projections.
     * Version 4 schedules the new region-relative and disputed-provenance
     * fit exactly once, including previously swept cached cohorts. No
     * transition invalidates a current qualified bank merely for its age,
     * changes encoder weights or restreams originals. Version 5 also
     * supplies optional independent hard controls from the retained
     * locality index, without changing held qualification or originals.
     * Version 6 requalifies retained modes against exact physical-source
     * topic witnesses: cropped aliases never lend labels to another raster.
     * Existing models are retained until fresh independent qualification
     * can prove an improvement; no original is fetched by this migration. */
    private fun pagedTransport(db:SQLiteDatabase,scope:String,basis:String){
        if(db.rawQuery("SELECT 1 FROM nx_e08_semantic_transport WHERE scope=? AND basis=? AND version=6",arrayOf(scope,basis)).use{it.moveToFirst()})return
        db.beginTransactionNonExclusive();try{
            db.execSQL("UPDATE nx_e08_semantic_work SET epoch=epoch+1,due=0 WHERE scope=? AND basis=?",arrayOf(scope,basis))
            db.execSQL("UPDATE nx_e08_semantic_cohort SET budget=0 WHERE scope=? AND basis=?",arrayOf(scope,basis))
            db.execSQL("UPDATE nx_e08_semantic_cohort_lane SET finished=0 WHERE scope=? AND basis=?",arrayOf(scope,basis))
            db.execSQL("DELETE FROM nx_e08_semantic_sweep WHERE scope=? AND basis=?",arrayOf(scope,basis))
            db.execSQL("INSERT OR REPLACE INTO nx_e08_semantic_transport VALUES(?,?,6)",arrayOf(scope,basis))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    // A genuinely equivalent serving decision must have the same encoded
    // direction, dimension and cutoff in the same exact producer. Similar
    // concepts or close cosine scores are not grounds for losing a rare mode.
    private fun sameServingMode(prior:JSONObject,next:JSONObject):Boolean{
        if(prior.optString("concept")!=next.optString("concept")||prior.optString("featureFamily")!=next.optString("featureFamily")||
            prior.optString("observationScope","local-candidate")!=next.optString("observationScope","local-candidate")||!prior.has("direction")||!prior.has("dimension")||
            !prior.has("cutoff")||prior.optString("direction")!=next.optString("direction")||
            prior.optInt("dimension",-1)!=next.optInt("dimension",-2)||prior.optDouble("cutoff",Double.NaN)!=next.optDouble("cutoff",Double.NaN))return false
        if(listOf("producerRevision","producerNamespace","rawCheckpointSha256","rawEncoderEdition").any{prior.optString(it)!=next.optString(it)})return false
        return true
    }
    internal fun comparableMode(prior:JSONObject,next:JSONObject):Boolean{
        if(!sameServingMode(prior,next))return false
        val a=prior.optJSONObject("qualification")?:return false
        val b=next.optJSONObject("qualification")?:return false
        if(!a.optBoolean("admitted")||!b.optBoolean("admitted"))return false
        fun noWorse(old:JSONObject,proposed:JSONObject,key:String):Boolean{
            val x=old.optDouble(key,Double.NaN);val y=proposed.optDouble(key,Double.NaN)
            return x.isFinite()&&y.isFinite()&&y>=x
        }
        if(!noWorse(a,b,"heldAdjustedConservativeLift"))return false
        for(partition in listOf("study","held")){
            val old=a.optJSONObject(partition)?:return false
            val proposed=b.optJSONObject(partition)?:return false
            if(listOf("positiveGroups","unlabeledGroups","conservativeLift90").any{!noWorse(old,proposed,it)})return false
        }
        return true
    }
    /** The native fit found a connected alias family crossing the intended
     * held split. Independently inspect exact retained mode custody before
     * invalidation; a family touching only one side does not revoke a bank. */
    internal fun compromisedMode(model:JSONObject,families:JSONArray):Boolean{
        val study=model.optJSONArray("studySources")?:return false
        val held=model.optJSONArray("heldSources")?:return false
        for(i in 0 until families.length()){
            val family=families.getJSONArray(i)
            if(family.length()<2)continue
            val pins=rows(family)
            if(rows(study).any{source->pins.any{carriesAliasCustody(source,it)||publicationOverlap(source,it)}}&&
                rows(held).any{source->pins.any{carriesAliasCustody(source,it)||publicationOverlap(source,it)}})return true
        }
        return false
    }
    internal fun replacesBank(prior:List<JSONObject>,next:List<JSONObject>):Boolean=
        next.isNotEmpty()&&(prior.isEmpty()||prior.all{old->next.any{comparableMode(old,it)}}&&
            next.all{fresh->prior.any{sameServingMode(it,fresh)}})
    private fun expansionReceipt(q:JSONObject):Boolean{
        if(q.opt("jointExpansionNonregressing")!=true)return false
        data class Counts(val positive:Long,val matched:Long,val unlabelled:Long,val unlabelledMatched:Long)
        fun counts(key:String):Counts?=runCatching{
            val row=q.getJSONObject(key)
            fun number(name:String):Long=when(val value=row.get(name)){is Int->value.toLong();is Long->value;else->error("Non-integral semantic source count")}
            Counts(number("positiveGroups"),number("positiveMatches"),number("unlabeledGroups"),number("unlabeledMatches"))
                .also{require(it.positive>0&&it.unlabelled>0&&it.matched in 0..it.positive&&it.unlabelledMatched in 0..it.unlabelled)}
        }.getOrNull()
        fun nonregression(partition:String,gain:Boolean):Boolean{
            val before=counts("jointIncumbent$partition")?:return false
            val after=counts("jointUnion$partition")?:return false
            return before.positive==after.positive&&before.unlabelled==after.unlabelled&&
                after.matched>=before.matched&&after.unlabelledMatched<=before.unlabelledMatched&&(!gain||after.matched>before.matched)
        }
        return nonregression("Study",false)&&nonregression("Held",true)
    }
    internal fun jointlyReplacesBank(prior:List<JSONObject>,next:List<JSONObject>,ids:Set<String>):Boolean{
        if(prior.isEmpty()||ids!=prior.map(p::digest).toSet()||next.isEmpty()||!prior.all{old->next.any{sameServingMode(old,it)}})return false
        val expansion=next.any{fresh->prior.none{sameServingMode(it,fresh)}}
        val first=next.first().optJSONObject("qualification")?:return false
        return next.all{model->model.optJSONObject("qualification")?.let{q->
            q.optBoolean("admitted")&&q.optBoolean("jointFixedModeRequalification")&&q.optBoolean("freshJointHeldOnly")&&
                q.optDouble("heldAdjustedConservativeLift",-1.0)>0.0&&q.optDouble("jointUnionAdjustedConservativeLift",-1.0)>0.0&&
                q.optJSONArray("jointPriorIds")?.let{a->a.length()==ids.size&&(0 until a.length()).map(a::getString).toSet()==ids}==true&&
                (!expansion||expansionReceipt(q)&&listOf("jointIncumbentStudy","jointIncumbentHeld","jointUnionStudy","jointUnionHeld").all{key->
                    val a=q.optJSONObject(key);val b=first.optJSONObject(key);a!=null&&b!=null&&p.same(a,b)})
        }==true}
    }
    private data class PriorBank(val models:List<JSONObject>,val sources:List<Pair<Int,String>>){
        fun wire()=models.map{JSONObject().put("id",p.digest(it)).put("model",it)}
    }
    private fun activeSources(db:SQLiteDatabase,scope:String,basis:String,concept:String):List<Pair<Int,String>> =
        db.rawQuery("""SELECT DISTINCT k.image,k.digest FROM nx_e08_semantic_model_source k JOIN nx_e08_semantic_model m
            ON m.scope=k.scope AND m.basis=k.basis AND m.concept=k.concept AND m.id=k.id
            WHERE k.scope=? AND k.basis=? AND k.concept=? ORDER BY k.image,k.digest""",arrayOf(scope,basis,concept))
            .use{r->buildList{while(r.moveToNext())add(r.getInt(0) to r.getString(1))}}
    private fun priorBank(c:Context,db:SQLiteDatabase,scope:String,basis:String,concept:String,get:(Int)->Source?,signal:CancellationSignal):PriorBank?{
        val runtime=Runtime.getRuntime()
        val room=minOf(NexusJournalWire.request.toLong()/2,(runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())).coerceAtLeast(0L)/8)
        var used=0L
        val models=db.rawQuery("SELECT id,model FROM nx_e08_semantic_model WHERE scope=? AND basis=? AND concept=? ORDER BY id",arrayOf(scope,basis,concept)).use{r->
            buildList{
                while(r.moveToNext()){
                    signal.throwIfCanceled()
                    val raw=r.getString(1)
                    used+=p.utf8(raw).size+256L
                    // This is the actual signed-control envelope reservation,
                    // not a mode-count cutoff. Never submit a partial bank.
                    if(used>room)return null
                    val m=JSONObject(raw)
                    require(p.digest(m)==r.getString(0)&&m.getJSONObject("qualification").getBoolean("admitted"))
                    add(m)
                }
            }
        }
        if(models.isEmpty())return null
        val sources=activeSources(db,scope,basis,concept)
        if(sources.isEmpty()||sources.map{it.first}.distinct().size!=sources.size)return null
        if(sources.any{(image,digest)->signal.throwIfCanceled();member(c,db,scope,basis,image,get,signal)?.digest!=digest})return null
        return PriorBank(models,sources)
    }
    private fun modelSet(models:List<JSONObject>)=models.map{p.digest(it)}.distinct().sorted()
    private fun exactBank(models:List<JSONObject>,contribute:(java.security.MessageDigest)->Unit):String{
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        modelSet(models).forEach{digest.update(p.utf8("$it\n"))}
        contribute(digest)
        return p.hex(digest.digest())
    }
    private fun appendCustody(digest:java.security.MessageDigest,id:String,image:Int,evidence:String){
        digest.update(p.utf8("$id:$image:$evidence\n"))
    }
    // These functions are used only inside the fit publication transaction.
    // Serving tables stay unchanged when a novel bank is retained; their
    // inference-epoch triggers therefore do not invalidate ordinary Gallery.
    private fun retainPrior(db:SQLiteDatabase,scope:String,basis:String,concept:String,prior:List<JSONObject>,epoch:Long){
        if(prior.isEmpty())return
        val bank=exactBank(prior){digest->
            db.rawQuery("""SELECT k.id,k.image,k.digest FROM nx_e08_semantic_model_source k JOIN nx_e08_semantic_model m
                ON m.scope=k.scope AND m.basis=k.basis AND m.concept=k.concept AND m.id=k.id
                WHERE k.scope=? AND k.basis=? AND k.concept=? ORDER BY k.id,k.image""",arrayOf(scope,basis,concept)).use{r->
                while(r.moveToNext())appendCustody(digest,r.getString(0),r.getInt(1),r.getString(2))}
        }
        db.execSQL("INSERT OR IGNORE INTO nx_e08_semantic_retained_bank(scope,basis,concept,bank,epoch,activated) VALUES(?,?,?,?,?,?)",
            arrayOf(scope,basis,concept,bank,epoch,now()))
        db.execSQL("""INSERT OR IGNORE INTO nx_e08_semantic_retained_mode
            SELECT scope,basis,concept,?,id,model FROM nx_e08_semantic_model WHERE scope=? AND basis=? AND concept=?""",arrayOf(bank,scope,basis,concept))
        db.execSQL("""INSERT OR IGNORE INTO nx_e08_semantic_retained_source
            SELECT scope,basis,concept,?,id,image,digest FROM nx_e08_semantic_model_source
            WHERE scope=? AND basis=? AND concept=? AND id IN(SELECT id FROM nx_e08_semantic_model WHERE scope=? AND basis=? AND concept=?)""",
            arrayOf(bank,scope,basis,concept,scope,basis,concept))
    }
    private fun retainFit(db:SQLiteDatabase,scope:String,basis:String,concept:String,qualified:List<JSONObject>,sources:List<Pair<Int,String>>,epoch:Long):String?{
        if(qualified.isEmpty())return null
        val exact=sources.distinct().sortedBy{it.first}
        require(exact.map{it.first}.distinct().size==exact.size)
        val bank=exactBank(qualified){digest->
            for(id in modelSet(qualified))for((image,evidence) in exact)appendCustody(digest,id,image,evidence)
        }
        db.execSQL("INSERT OR IGNORE INTO nx_e08_semantic_retained_bank(scope,basis,concept,bank,epoch) VALUES(?,?,?,?,?)",arrayOf(scope,basis,concept,bank,epoch))
        for(model in qualified){
            val id=p.digest(model)
            db.execSQL("INSERT OR IGNORE INTO nx_e08_semantic_retained_mode VALUES(?,?,?,?,?,?)",arrayOf(scope,basis,concept,bank,id,model.toString()))
            for((image,evidence) in exact)db.execSQL("INSERT OR IGNORE INTO nx_e08_semantic_retained_source VALUES(?,?,?,?,?,?,?)",arrayOf(scope,basis,concept,bank,id,image,evidence))
        }
        return bank
    }
    private fun recoveryCandidate(db:SQLiteDatabase,scope:String,basis:String):Pair<String,String>?=
        db.rawQuery("""SELECT b.concept,b.bank FROM nx_e08_semantic_retained_bank b WHERE b.scope=? AND b.basis=? AND b.valid=1 AND b.retry_at<=?
            AND NOT EXISTS(SELECT 1 FROM nx_e08_semantic_model a WHERE a.scope=b.scope AND a.basis=b.basis AND a.concept=b.concept)
            AND EXISTS(SELECT 1 FROM nx_e08_semantic_retained_mode m WHERE m.scope=b.scope AND m.basis=b.basis AND m.concept=b.concept AND m.bank=b.bank)
            AND EXISTS(SELECT 1 FROM nx_e08_semantic_retained_source k WHERE k.scope=b.scope AND k.basis=b.basis AND k.concept=b.concept AND k.bank=b.bank)
            AND NOT EXISTS(SELECT 1 FROM nx_e08_semantic_retained_source k LEFT JOIN nx_e08_semantic_source s ON s.scope=k.scope AND s.basis=k.basis AND s.image=k.image
              WHERE k.scope=b.scope AND k.basis=b.basis AND k.concept=b.concept AND k.bank=b.bank AND (s.digest IS NULL OR s.digest<>k.digest))
            ORDER BY b.activated DESC,b.concept,b.bank LIMIT 1""",arrayOf(scope,basis,now().toString())).use{r->if(r.moveToFirst())r.getString(0) to r.getString(1)else null}
    private fun recoverOne(c:Context,db:SQLiteDatabase,scope:String,basis:String,get:(Int)->Source?,signal:CancellationSignal):Boolean{
        val (concept,bank)=recoveryCandidate(db,scope,basis)?:return false
        // Revalidate one exact whole bank through existing evidence/projection
        // authority, incrementally reading its contributor index. No model
        // from another independent fit can enter this serving bank.
        var after=0
        var valid=true
        while(valid){
            signal.throwIfCanceled()
            val page=db.rawQuery("""SELECT DISTINCT image,digest FROM nx_e08_semantic_retained_source WHERE scope=? AND basis=? AND concept=? AND bank=? AND image>?
                ORDER BY image LIMIT 64""",arrayOf(scope,basis,concept,bank,after.toString())).use{r->buildList{while(r.moveToNext())add(r.getInt(0) to r.getString(1))}}
            if(page.isEmpty())break
            valid=try{page.all{(image,digest)->member(c,db,scope,basis,image,get,signal)?.digest==digest}}
            catch(cancel:OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();false}
            after=page.last().first
        }
        signal.throwIfCanceled()
        db.beginTransactionNonExclusive();try{
            if(!valid){
                // An unavailable projection or temporary source read must
                // not permanently discard a rare qualified predecessor.
                // Exact source-change indexing independently revokes truly
                // changed contributors. Retry this bank after backoff while
                // allowing other concepts and ordinary fitting to proceed.
                db.execSQL("UPDATE nx_e08_semantic_retained_bank SET retry_at=? WHERE scope=? AND basis=? AND concept=? AND bank=?",
                    arrayOf(now()+5*60_000L,scope,basis,concept,bank))
                dirty(db,scope,basis,concept)
            }else if(recoveryCandidate(db,scope,basis)==(concept to bank)){
                activateBank(db,scope,basis,concept,bank)
            }else valid=false
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        if(valid){
            runCatching{NexusCoreRecognitionReadiness.request(c,changed=true)}
            runCatching{StandaloneRuntime.invalidateAutomationReadiness()}
            runCatching{StandaloneRuntime.ownerArtworkAnalysisChoiceChanged()}
        }
        return true
    }
    private fun activateBank(db:SQLiteDatabase,scope:String,basis:String,concept:String,bank:String){
        require(db.rawQuery("SELECT 1 FROM nx_e08_semantic_retained_bank WHERE scope=? AND basis=? AND concept=? AND bank=? AND valid=1",arrayOf(scope,basis,concept,bank)).use{it.moveToFirst()})
        db.execSQL("DELETE FROM nx_e08_semantic_model_source WHERE scope=? AND basis=? AND concept=?",arrayOf(scope,basis,concept))
        db.execSQL("DELETE FROM nx_e08_semantic_model WHERE scope=? AND basis=? AND concept=?",arrayOf(scope,basis,concept))
        db.execSQL("""INSERT INTO nx_e08_semantic_model SELECT m.scope,m.basis,m.concept,m.id,m.model,b.epoch
            FROM nx_e08_semantic_retained_mode m JOIN nx_e08_semantic_retained_bank b USING(scope,basis,concept,bank)
            WHERE m.scope=? AND m.basis=? AND m.concept=? AND m.bank=? AND b.valid=1""",arrayOf(scope,basis,concept,bank))
        db.execSQL("""INSERT INTO nx_e08_semantic_model_source SELECT k.scope,k.basis,k.concept,k.id,k.image,k.digest
            FROM nx_e08_semantic_retained_source k JOIN nx_e08_semantic_retained_bank b USING(scope,basis,concept,bank)
            WHERE k.scope=? AND k.basis=? AND k.concept=? AND k.bank=? AND b.valid=1""",arrayOf(scope,basis,concept,bank))
        db.execSQL("UPDATE nx_e08_semantic_retained_bank SET activated=? WHERE scope=? AND basis=? AND concept=? AND bank=? AND valid=1",
            arrayOf(now(),scope,basis,concept,bank))
    }
    /** One incremental source or concept fit per independent scheduler turn. */
    fun runSlice(c:Context,db:SQLiteDatabase,scope:String,basis:String,signal:CancellationSignal,
                 get:(Int)->Source?,pageRoom:()->Long,fit:(String,List<JSONObject>,List<JSONObject>,(JSONObject)->JSONObject)->JSONObject):Boolean{
        install(db);NexusE08HeldExposure.install(db);pagedTransport(db,scope,basis);taxonomyChanged(c,db,scope,basis,signal);seed(db,scope,basis);val publicationMigrationAdvanced=seedPublicationCustody(db,scope,basis);sourceChanges(c,db,scope,basis)
        if(recoverOne(c,db,scope,basis,get,signal))return true
        // Fit and indexing are independently resumable. Alternate using the
        // persisted count parity so new arrivals cannot starve qualification.
        db.execSQL("INSERT OR IGNORE INTO nx_e08_semantic_turn(scope,basis) VALUES(?,?)",arrayOf(scope,basis))
        val turn=db.rawQuery("SELECT turn FROM nx_e08_semantic_turn WHERE scope=? AND basis=?",arrayOf(scope,basis)).use{r->r.moveToFirst();r.getInt(0)}
        db.execSQL("UPDATE nx_e08_semantic_turn SET turn=? WHERE scope=? AND basis=?",arrayOf(1-turn,scope,basis))
        val chooseFit=turn==1
        fun fitOne():Boolean{
            val target=db.rawQuery("""SELECT concept,epoch FROM nx_e08_semantic_work WHERE scope=? AND basis=? AND epoch<>attempted AND due<=?
                ORDER BY due,concept LIMIT 1""",arrayOf(scope,basis,now().toString())).use{r->if(r.moveToFirst())r.getString(0) to r.getLong(1) else null}?:return false
            val (concept,epoch)=target
            try{
                val group=cohort(c,db,scope,basis,concept,epoch,get,signal,pageRoom())
                if(!group.ready){
                    db.execSQL("UPDATE nx_e08_semantic_work SET due=? WHERE scope=? AND basis=? AND concept=?",arrayOf(now()+1000L,scope,basis,concept))
                    return true
                }
                var members=group.members
                val historicalExposureUnavailable=NexusE08HeldExposure.seed(db,scope,concept,signal)
                val predecessor=try{priorBank(c,db,scope,basis,concept,get,signal)}
                catch(cancel:OperationCanceledException){throw cancel}
                catch(_:Exception){signal.throwIfCanceled();null}
                var priorWire=predecessor?.wire().orEmpty()
                var submittedExposure=emptyMap<Int,Boolean>()
                fun actualFit():JSONObject {
                    if(members.isEmpty())return JSONObject().put("models",JSONArray())
                    val bySource=members.associateBy{it.pin.getString("source")}
                    require(bySource.size==members.size)
                    submittedExposure=members.associate{entry->
                        signal.throwIfCanceled()
                        entry.image to NexusE08HeldExposure.exposed(db,scope,concept,entry.pin)
                    }
                    val descriptors=members.map{entry->
                        p.copy(entry.pin).put(NexusE08HeldExposure.MARKER,submittedExposure.getValue(entry.image))
                    }
                    return fit(concept,descriptors,priorWire){descriptor->
                        signal.throwIfCanceled()
                        val page=checkNotNull(bySource[descriptor.getString("source")])
                        val live=checkNotNull(member(c,db,scope,basis,page.image,get,signal))
                        val sourcePin=p.copy(descriptor).apply{remove(NexusE08HeldExposure.MARKER)}
                        require(live.digest==page.digest&&p.same(pagePin(live.wire),sourcePin)){"The exact semantic source changed before page staging"}
                        // A spent holdout remains in the exact alias
                        // custody roster, never a new study/held evaluation.
                        p.copy(live.wire).put(NexusE08HeldExposure.MARKER,descriptor.getBoolean(NexusE08HeldExposure.MARKER))
                    }
                }
                var answer:JSONObject
                while(true){
                    signal.throwIfCanceled()
                    try{answer=actualFit();break}
                    catch(cancel:OperationCanceledException){throw cancel}
                    catch(failure:Exception){
                        if(!actualFitWindowRefusal(failure))throw failure
                        // A joint attempt is optional only when the actual
                        // resource grant cannot contain the complete prior.
                        // Learn/retain the fresh candidate without dropping
                        // any previous bank; a later cohort can join it.
                        if(priorWire.isNotEmpty()){priorWire=emptyList();continue}
                        // Normal evidence takes priority on a measured
                        // resource refusal. Optional local controls may
                        // never hide an unvisited ordinary source suffix.
                        members=members.sortedWith(compareBy<Page>{it.hard}.thenBy{it.image})
                        val indices=retryIndices(members.map{it.lane})
                        if(indices.isEmpty())throw failure
                        members=indices.map{members[it]}
                    }
                }
                val result=answer.put("androidCohortPageCount",group.members.size).put("androidFittedPageCount",members.size)
                    .put("androidFullCohortFit",members.size==group.members.size)
                    .put("historicalHeldExposureReceiptsUnavailable",historicalExposureUnavailable)
                if(members.isNotEmpty())require(result.getString("schema")=="asterion.e08-weak-semantic-fit/1"&&result.opt("canonicalWrite")==false)
                val qualified=rows(result.getJSONArray("models")).filter{m->
                    m.optString("schema")=="asterion.e08-weak-semantic-model/1"&&m.optString("concept")==concept&&m.optJSONObject("qualification")?.optBoolean("admitted")==true
                }
                val jointCount=result.optInt("jointPriorModeCount",0)
                val jointIds=result.optJSONArray("jointPriorIds")?.let{a->(0 until a.length()).map(a::getString)}.orEmpty()
                val joint=jointCount>0
                val families=result.optJSONArray("quarantinedFamilies")?:JSONArray()
                val compromised=result.optJSONArray("contaminatedPriorIds")?.let{a->(0 until a.length()).map(a::getString)}.orEmpty()
                if(compromised.isNotEmpty()){
                    require(!joint&&compromised.distinct().size==compromised.size&&compromised.all{p.sha.matches(it)})
                    val submitted=priorWire.associateBy{it.getString("id")}
                    require(compromised.all{id->submitted[id]?.getJSONObject("model")?.let{compromisedMode(it,families)}==true})
                }
                if(joint){
                    val previous=checkNotNull(predecessor)
                    require(priorWire.isNotEmpty()&&jointIds.size==jointCount&&jointIds.distinct().size==jointCount&&
                        qualified.size==result.getJSONArray("models").length()&&jointlyReplacesBank(previous.models,qualified,jointIds.toSet()))
                    // Verify all original prior native pins remain in every
                    // jointly calibrated model's source custody. Android
                    // additionally retains the exact contributor digests.
                    fun pins(model:JSONObject)=listOf("studySources","heldSources").flatMap{key->
                        rows(model.getJSONArray(key)).map{it.getString("source")}
                    }.toSet()
                    val priorSources=previous.models.flatMap{pins(it)}.toSet()
                    require(qualified.all{pins(it).containsAll(priorSources)})
                    if(previous.sources.any{(image,digest)->member(c,db,scope,basis,image,get,signal)?.digest!=digest}){
                        clearCohort(db,scope,basis,concept);return true
                    }
                }else require(jointIds.isEmpty())
                signal.throwIfCanceled()
                if(members.any{m->member(c,db,scope,basis,m.image,get,signal)?.digest!=m.digest}){
                    clearCohort(db,scope,basis,concept);return true
                }
                var activated=false
                db.beginTransactionNonExclusive();try{
                    val current=db.rawQuery("SELECT epoch FROM nx_e08_semantic_work WHERE scope=? AND basis=? AND concept=?",arrayOf(scope,basis,concept)).use{r->r.moveToFirst();r.getLong(0)}
                    require(current>=group.epoch)
                    // Another basis/worker may have committed the same
                    // held family while this optional numerical job ran.
                    // Never publish that result as a fresh qualification.
                    if(members.any{entry->NexusE08HeldExposure.exposed(db,scope,concept,entry.pin)!=submittedExposure[entry.image]}){
                        clearCohort(db,scope,basis,concept);db.setTransactionSuccessful();return true
                    }
                    NexusE08HeldExposure.rememberFit(db,scope,concept,result,signal)
                    db.execSQL("INSERT OR REPLACE INTO nx_e08_semantic_candidate VALUES(?,?,?,?,?)",arrayOf(scope,basis,concept,group.epoch,result.toString()))
                    val prior=db.rawQuery("SELECT model FROM nx_e08_semantic_model WHERE scope=? AND basis=? AND concept=?",arrayOf(scope,basis,concept))
                        .use{r->buildList{while(r.moveToNext())add(JSONObject(r.getString(0)))}}
                    if(joint){
                        val previous=checkNotNull(predecessor)
                        require(modelSet(prior)==modelSet(previous.models)&&activeSources(db,scope,basis,concept)==previous.sources)
                    }
                    retainPrior(db,scope,basis,concept,prior,group.epoch)
                    // A late duplicate bridge invalidates all archived banks
                    // whose actual qualification used both sides, not just
                    // the current active mode. They remain recorded but
                    // cannot silently recover through rollback selection.
                    val lost=prior.any{compromisedMode(it,families)}
                    if(families.length()>0){
                        val invalid=db.rawQuery("SELECT m.bank,m.model FROM nx_e08_semantic_retained_mode m JOIN nx_e08_semantic_retained_bank b ON b.scope=m.scope AND b.basis=m.basis AND b.concept=m.concept AND b.bank=m.bank WHERE m.scope=? AND m.basis=? AND m.concept=? AND b.valid=1",
                            arrayOf(scope,basis,concept)).use{r->buildSet{while(r.moveToNext()){
                                signal.throwIfCanceled();if(compromisedMode(JSONObject(r.getString(1)),families))add(r.getString(0))}}}
                        for(bank in invalid)db.execSQL("UPDATE nx_e08_semantic_retained_bank SET valid=0 WHERE scope=? AND basis=? AND concept=? AND bank=?",
                            arrayOf(scope,basis,concept,bank))
                    }
                    if(lost){
                        require(!joint)
                        db.execSQL("DELETE FROM nx_e08_semantic_model WHERE scope=? AND basis=? AND concept=?",arrayOf(scope,basis,concept))
                        db.execSQL("DELETE FROM nx_e08_semantic_model_source WHERE scope=? AND basis=? AND concept=?",arrayOf(scope,basis,concept))
                        activated=true
                    }
                    val servingPrior=if(lost)emptyList()else prior
                    val sources=members.map{it.image to it.digest}+(if(joint)checkNotNull(predecessor).sources else emptyList())
                    val candidate=retainFit(db,scope,basis,concept,qualified,sources,group.epoch)
                    // Each native bank already accounts for its own study-
                    // selected multiplicity. Distinct independently fitted
                    // banks cannot be unioned without fresh joint validation.
                    val replace=if(candidate!=null&&(if(joint)jointlyReplacesBank(servingPrior,qualified,jointIds.toSet())else replacesBank(servingPrior,qualified))&&
                        (servingPrior.isEmpty()||modelSet(servingPrior)!=modelSet(qualified))&&
                        db.rawQuery("SELECT 1 FROM nx_e08_semantic_retained_bank WHERE scope=? AND basis=? AND concept=? AND bank=? AND valid=1",
                            arrayOf(scope,basis,concept,candidate)).use{it.moveToFirst()})candidate else null
                    if(replace!=null){
                        activateBank(db,scope,basis,concept,replace)
                        activated=true
                    }
                    // A reduced native working set may have fitted fewer
                    // pages than the frozen cohort. Revisit the unfitted
                    // suffix, rather than silently counting it as learned.
                    if(members.size<group.members.size){
                        for(lane in 0..3){
                            val planned=group.members.filter{it.lane==lane&&!it.hard}.map{it.image}
                            val fitted=members.filter{it.lane==lane&&!it.hard}.map{it.image}
                            ordinaryFittedFrontier(planned,fitted)?.let{after->
                                db.execSQL("UPDATE nx_e08_semantic_cohort_lane SET after_image=?,finished=2 WHERE scope=? AND basis=? AND concept=? AND lane=?",
                                    arrayOf(after,scope,basis,concept,lane))
                            }
                        }
                    }
                    when(advanceSweep(db,scope,basis,concept)){
                        SweepResult.ADVANCED->db.execSQL("UPDATE nx_e08_semantic_work SET due=? WHERE scope=? AND basis=? AND concept=?",arrayOf(now()+1000L,scope,basis,concept))
                        SweepResult.WAIT_RESOURCES->db.execSQL("UPDATE nx_e08_semantic_work SET due=? WHERE scope=? AND basis=? AND concept=?",arrayOf(now()+5*60_000L,scope,basis,concept))
                        SweepResult.COMPLETE->{
                            // Edits or new arrivals before a passed cursor
                            // require a new sweep even when the last window
                            // was fitted against a later work epoch.
                            val started=db.rawQuery("SELECT epoch FROM nx_e08_semantic_sweep_epoch WHERE scope=? AND basis=? AND concept=?",
                                arrayOf(scope,basis,concept)).use{r->check(r.moveToFirst());r.getLong(0)}
                            db.execSQL("UPDATE nx_e08_semantic_work SET attempted=? WHERE scope=? AND basis=? AND concept=?",arrayOf(started,scope,basis,concept))
                            db.execSQL("DELETE FROM nx_e08_semantic_sweep_epoch WHERE scope=? AND basis=? AND concept=?",arrayOf(scope,basis,concept))
                        }
                    }
                    clearCohort(db,scope,basis,concept)
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
                if(activated){
                    runCatching{NexusCoreRecognitionReadiness.request(c,changed=true)}
                    runCatching{StandaloneRuntime.invalidateAutomationReadiness()}
                    runCatching{StandaloneRuntime.ownerArtworkAnalysisChoiceChanged()}
                }
                return true
            }catch(cancel:OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();db.execSQL("UPDATE nx_e08_semantic_work SET due=? WHERE scope=? AND basis=? AND concept=?",
                arrayOf(now()+5*60_000L,scope,basis,concept));return true}
        }
        if(chooseFit&&fitOne())return true
        val image=db.rawQuery("SELECT image FROM nx_e08_semantic_pending WHERE scope=? AND basis=? AND due<=? ORDER BY due,image LIMIT 1",arrayOf(scope,basis,now().toString()))
            .use{r->if(r.moveToFirst())r.getInt(0)else null}
        if(image!=null){
            try{index(c,db,scope,basis,image,get(image),signal)}
            catch(cancel:OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();db.execSQL("UPDATE nx_e08_semantic_pending SET due=? WHERE scope=? AND basis=? AND image=?",arrayOf(now()+5*60_000L,scope,basis,image))}
            return true
        }
        return fitOne()||publicationMigrationAdvanced
    }
    fun roster(db:SQLiteDatabase,scope:String,basis:String):String{
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        if(installed(db))db.rawQuery("SELECT id FROM nx_e08_semantic_model WHERE scope=? AND basis=? ORDER BY id",arrayOf(scope,basis)).use{r->
            while(r.moveToNext())digest.update(p.utf8(r.getString(0)+"\n"))
        }
        return p.hex(digest.digest())
    }
    /** A later raw representation must at least retain all previously
     * serving independently qualified canonical concepts. This indexed
     * coverage check prevents one new qualification from erasing rare
     * existing competencies. It is not a claim that different encoders
     * have equal recognition accuracy or calibrated regional ground truth. */
    fun preservesQualifiedConceptCoverage(db:SQLiteDatabase,scope:String,previous:String,next:String):Boolean=
        installed(db)&&!db.rawQuery("""SELECT 1 FROM nx_e08_semantic_model old
            WHERE old.scope=? AND old.basis=? AND NOT EXISTS(SELECT 1 FROM nx_e08_semantic_model fresh
              WHERE fresh.scope=old.scope AND fresh.basis=? AND fresh.concept=old.concept) LIMIT 1""",
            arrayOf(scope,previous,next)).use{it.moveToFirst()}
    fun hasModels(db:SQLiteDatabase,scope:String,basis:String)=installed(db)&&db.rawQuery("""SELECT 1 FROM nx_e08_semantic_model m JOIN nx_e08_semantic_taxonomy t
        ON t.scope=m.scope AND t.basis=m.basis WHERE m.scope=? AND m.basis=? AND t.head<>'' LIMIT 1""",arrayOf(scope,basis)).use{it.moveToFirst()}
    /** A serving generation is independent of observed Gallery output.
     * Saving a partial page must not invalidate its own continuation. */
    private fun inferenceGeneration(db:SQLiteDatabase,scope:String,basis:String):Long{
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_semantic_inference_generation(scope TEXT NOT NULL,basis TEXT NOT NULL,
            generation INTEGER NOT NULL,PRIMARY KEY(scope,basis)) WITHOUT ROWID""")
        for(table in listOf("nx_e08_semantic_model","nx_e08_semantic_taxonomy"))for(event in listOf("INSERT","UPDATE","DELETE")){
            val side=if(event=="DELETE")"OLD" else "NEW"
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS ${table}_serving_$event AFTER $event ON $table
                BEGIN INSERT INTO nx_e08_semantic_inference_generation VALUES($side.scope,$side.basis,1)
                ON CONFLICT(scope,basis) DO UPDATE SET generation=generation+1; END""")
        }
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_semantic_model_keyset ON nx_e08_semantic_model(scope,basis,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_semantic_custody_keyset ON nx_e08_semantic_model_source(scope,basis,id,image)")
        db.execSQL("INSERT OR IGNORE INTO nx_e08_semantic_inference_generation VALUES(?,?,0)",arrayOf(scope,basis))
        return db.rawQuery("SELECT generation FROM nx_e08_semantic_inference_generation WHERE scope=? AND basis=?",arrayOf(scope,basis))
            .use{r->check(r.moveToFirst());r.getLong(0)}
    }

    /** Exact source-disjoint local candidates. Revalidate each contributor
     * against current source authority before a model can participate.
     * Processing windows are acknowledged only when Core commits the
     * corresponding observation page; interruption before that transaction
     * repeats just the uncommitted window. Serving consumes pixels/custody,
     * never original publication tags or artist names. */
    fun observe(c:Context,db:SQLiteDatabase,scope:String,basis:String,query:Source,signal:CancellationSignal,
                get:(Int)->Source?,imageId:Int?=null,externalResume:JSONObject?=null,infer:(JSONObject,JSONArray,JSONArray?)->JSONObject):JSONObject?{
        if(!hasModels(db,scope,basis))return JSONObject().put("schema","nexus.e08-ordinary-semantic-candidates/1")
            .put("source",query.sha).put("bankScope",scope).put("basis",basis).put("sourceExtent",query.projection.getJSONArray("sourceExtent"))
            .put("testedModels",0).put("semanticModelsAvailable",false).put("observations",JSONArray()).put("retrievalComplete",true)
            .put("canonicalWrite",false).put("automaticFilingAuthority",false).put("semanticLabelEstablished",false)
            .also{NexusE08SubjectAssociation.provisionalGeometry(query.projection,it,null)}
        val startEpoch=inferenceGeneration(db,scope,basis)
        val queryPin=p.copy(query.pin).put("partition","query").put("projection",query.projection)
        query.pin.optString("group").takeIf(p.sha::matches)?.let{queryPin.put("duplicateGroup",it)}
        val queryDigest=p.digest(pagePin(queryPin))
        val resumed=if(imageId!=null)db.rawQuery("""SELECT after_model FROM nx_e08_semantic_inference_cursor
            WHERE image_id=? AND scope=? AND basis=? AND source=? AND query_digest=? AND generation=? AND finished=0""",
            arrayOf(imageId.toString(),scope,basis,query.sha,queryDigest,startEpoch.toString())).use{r->if(r.moveToFirst())r.getString(0)else ""}
            else externalResume?.takeIf{it.optString("schema")=="nexus.e08-external-inference-page/1"&&
                it.optString("source")==query.sha&&it.optString("scope")==scope&&it.optString("basis")==basis&&
                it.optString("queryDigest")==queryDigest&&it.optLong("generation",-1)==startEpoch&&!it.optBoolean("finished")}
                ?.optString("through")?.takeIf{it.isEmpty()||p.sha.matches(it)}.orEmpty()
        val observations=linkedMapOf<Triple<String,String,Int>,JSONObject>()
        val contributorCache=HashMap<Int,Pair<String,JSONObject>?>()
        var after=resumed;var tested=0L;var memoryUsed=0L;var complete=true
        val runtime=Runtime.getRuntime()
        // The serialized result, signed receipt, parsed structures and
        // SQLite cursor window coexist. Use a resource-sized output page,
        // not an arbitrary number of semantic concepts.
        val maximum=minOf((runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())).coerceAtLeast(0L)/8L,
            NexusJournalWire.request.toLong()/2L)
        val regions=rows(query.projection.getJSONArray("regions")).associateBy{it.getInt("region")}
        while(true){
            signal.throwIfCanceled()
            val batch=db.rawQuery("SELECT id,model FROM nx_e08_semantic_model WHERE scope=? AND basis=? AND id>? ORDER BY id LIMIT 8",arrayOf(scope,basis,after))
                .use{r->buildList{while(r.moveToNext())add(r.getString(0) to JSONObject(r.getString(1)))}}
            if(batch.isEmpty())break
            val admitted=ArrayList<JSONObject>()
            for((id,model) in batch){
                var seen=false;var invalid=false;var cursor=0
                // Contributor lists can grow with cumulative joint
                // qualification. Never materialize the entire list.
                while(!invalid){
                    signal.throwIfCanceled()
                    val contributors=db.rawQuery("""SELECT image,digest FROM nx_e08_semantic_model_source
                        WHERE scope=? AND basis=? AND id=? AND image>? ORDER BY image LIMIT 64""",
                        arrayOf(scope,basis,id,cursor.toString())).use{r->buildList{while(r.moveToNext())add(r.getInt(0) to r.getString(1))}}
                    if(contributors.isEmpty())break
                    seen=true;cursor=contributors.last().first
                    invalid=contributors.any{(image,digest)->
                        val live=if(contributorCache.containsKey(image))contributorCache[image] else
                            member(c,db,scope,basis,image,get,signal,queueStale=true)?.let{it.digest to pagePin(it.wire)}.also{contributorCache[image]=it}
                        live==null||live.first!=digest||!productionIndependent(queryPin,live.second)
                    }
                    if(contributorCache.size.toLong()*1024>maximum/4)contributorCache.clear()
                }
                if(!seen||invalid)continue
                require(p.digest(model)==id&&model.getJSONObject("qualification").getBoolean("admitted"))
                admitted.add(JSONObject().put("id",id).put("model",model))
            }
            val hits=HashMap<String,MutableList<JSONObject>>()
            val failed=HashSet<String>();val compared=HashSet<String>()
            fun compare(request:List<JSONObject>){
                if(request.isEmpty())return
                val result=try{infer(queryPin,JSONArray(request),null)}
                catch(cancel:OperationCanceledException){throw cancel}
                catch(failure:Exception){
                    if(!actualFitWindowRefusal(failure))throw failure
                    if(request.size==1){failed+=request.single().getString("id");return}
                    val mid=request.size/2
                    compare(request.subList(0,mid));compare(request.subList(mid,request.size));return
                }
                require(result.getString("schema")=="asterion.e08-weak-semantic-observe/1"&&result.opt("canonicalWrite")==false)
                val models=request.associateBy{it.getString("id")}
                for(row in rows(result.getJSONArray("observations"))){
                    val modelId=row.optString("id")
                    val model=models[modelId]?.getJSONObject("model")?:continue
                    val observationScope=model.optString("observationScope","local-candidate")
                    if(observationScope !in setOf("local-candidate","image-candidate")||row.optString("scope")!=observationScope||
                        row.optString("concept")!=model.getString("concept")||row.optString("featureFamily")!=model.optString("featureFamily")||
                        row.opt("canonicalWrite")!=false||row.opt("semanticLabelEstablished")!=false)continue
                    val bounds=row.optJSONArray("sourceBounds")?:continue
                    val regionId=row.optInt("region",Int.MIN_VALUE)
                    val expectedBounds=if(observationScope=="image-candidate"){
                        if(regionId != -1)continue
                        val extent=query.projection.getJSONArray("sourceExtent")
                        JSONArray(listOf(0,0,extent.getLong(1),extent.getLong(0)))
                    }else regions[regionId]?.getJSONArray("sourceBounds")?:continue
                    if(p.canonical(expectedBounds)!=p.canonical(bounds))continue
                    val confidence=row.optDouble("confidence",Double.NaN)
                    if(bounds.length()!=4||!confidence.isFinite()||confidence !in 0.0..1.0)continue
                    hits.getOrPut(modelId){ArrayList()}.add(row)
                }
                compared+=models.keys
            }
            compare(admitted)
            for((id,_) in batch){
                if(id in failed){complete=false;break}
                val page=hits[id].orEmpty().groupBy{Triple(it.getString("concept"),id,it.getInt("region"))}
                    .mapValues{(_,rows)->rows.maxBy{it.optDouble("margin")}}
                val delta=page.values.sumOf{p.utf8(it.toString()).size.toLong()*4L+256L}
                if(memoryUsed+delta>maximum){complete=false;break}
                memoryUsed+=delta;observations.putAll(page)
                if(id in compared)tested++
                // Never advance beyond an uncommitted model, including an
                // individually blocked native result window.
                after=id
            }
            if(!complete)break
        }
        if(startEpoch!=inferenceGeneration(db,scope,basis))return null // no mixed-generation union
        val body=JSONObject().put("schema","nexus.e08-ordinary-semantic-candidates/1").put("source",query.sha)
            .put("bankScope",scope).put("basis",basis).put("sourceExtent",query.projection.getJSONArray("sourceExtent")).put("testedModels",tested)
            .put("semanticModelsAvailable",true).put("observations",JSONArray(observations.values.toList())).put("retrievalComplete",complete)
            .apply{if(imageId!=null)put("retrievalPage",JSONObject().put("schema","nexus.e08-inference-page/1").put("imageId",imageId)
                .put("generation",startEpoch).put("queryDigest",queryDigest).put("after",resumed).put("through",after)
                .put("finished",complete))
                else put("externalRetrievalPage",JSONObject().put("schema","nexus.e08-external-inference-page/1").put("source",query.sha)
                    .put("scope",scope).put("basis",basis).put("generation",startEpoch).put("queryDigest",queryDigest)
                    .put("after",resumed).put("through",after).put("finished",complete))}
            .put("canonicalWrite",false).put("automaticFilingAuthority",false).put("semanticLabelEstablished",false)
        val compact=JSONArray(observations.values.filter{it.optString("scope")=="local-candidate"}.groupBy{it.getString("concept") to it.getInt("region")}
            .map{(key,rows)->JSONObject().put("concept",key.first).put("region",key.second)
                .put("confidence",rows.maxOf{it.getDouble("confidence")})})
        val geometry=if(compact.length()==0)null else try{infer(queryPin,JSONArray(),compact)}
            catch(cancel:OperationCanceledException){throw cancel}
            catch(failure:Exception){signal.throwIfCanceled();body.put("geometryDeferred",true);null}
        // A geometry-only pass reconciles all independently validated model
        // batches in this committed window. It never feeds proposals back
        // into native semantic fitting or the canonical subject projection.
        NexusE08SubjectAssociation.provisionalGeometry(query.projection,body,geometry)
        if(startEpoch!=inferenceGeneration(db,scope,basis))return null
        return body
    }
}
