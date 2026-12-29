package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.ailm.android.runtime.CoreE08RasterWitness
import com.ailm.android.runtime.CoreOwnerArtworkAnalysis
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.runtime.StandaloneRuntime
import com.ailm.android.runtime.exactReviewSourceRevision
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject

/**
 * Ordinary Library local feature learning. The actual acquired E08 region
 * tensor supplies compact angular directions, even when the subject/term
 * interpretation is incomplete. Learn reusable local prototypes from
 * distinct verified originals; independent source-held retrieval is
 * required before using a motif for ordinary Review. No external annotation
 * or owner tag is required. The visual vocabulary is explicitly unnamed;
 * it cannot certify new K07 names, CH identity, a mask, filing or preference.
 */
internal object NexusOrdinaryE08Motifs {
    private val p=NexusCorpusProtocol
    private const val PROJECTION="asterion.e08-ordinary-region-projection/1"
    private const val MODEL="asterion.e08-ordinary-motif/1"
    private const val TABLE="nx_ordinary_motif_source"
    private fun scope(ref:CoreOwnerArtworkAnalysis.Ref)="${ref.edition}:${ref.authority}"
    private fun request(native:NativePackage,revision:String,mode:String,payload:JSONObject)=JSONObject(native.request(
        payload.put("method","nativeRecognitionConcepts").put("expected",revision).put("mode",mode).toString()))
    private fun rows(a:JSONArray)=List(a.length(),a::getJSONObject)
    fun project(native:NativePackage,revision:String,features:JSONObject):JSONObject=
        request(native,revision,"ordinaryRegionProject",JSONObject().put("features",features)).also{
            require(validProjection(it))
        }

    private fun validProjection(v:JSONObject):Boolean{
        val d=v.optInt("dimension",0);val n=v.optInt("sourceRegionRows",0)
        if(v.optString("schema")!=PROJECTION||v.optString("encoding")!="relative-symmetric-int8/1"||d<2||d>Int.MAX_VALUE/2||n<=0||
            v.opt("semanticLabelEstablished")!=false||v.opt("canonicalWrite")!=false)return false
        val seen=hashSetOf<Int>()
        return rows(v.optJSONArray("regions")?:return false).all{
            val i=it.optInt("region",-1);val wire=it.optString("direction")
            i in 0 until n&&seen.add(i)&&wire.length==2*d&&wire.all{c->c in '0'..'9'||c in 'a'..'f'}
        }
    }

    private fun exists(db:SQLiteDatabase)=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?",arrayOf(TABLE)).use{it.moveToFirst()}
    private fun install(db:SQLiteDatabase){
        if(exists(db))return
        db.beginTransactionNonExclusive();try{
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_frontier(scope TEXT PRIMARY KEY,after_row INTEGER NOT NULL)""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_pending(scope TEXT NOT NULL,image INTEGER NOT NULL,due INTEGER NOT NULL DEFAULT 0,
                ticket TEXT NOT NULL, PRIMARY KEY(scope,image)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_motif_due ON nx_ordinary_motif_pending(scope,due,image)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS $TABLE(scope TEXT NOT NULL,image INTEGER NOT NULL,proof TEXT NOT NULL,revision TEXT NOT NULL,
                sha TEXT NOT NULL,partition TEXT NOT NULL,pin TEXT NOT NULL,projection TEXT NOT NULL,done INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,image)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_motif_sha ON $TABLE(scope,sha)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_source_band(scope TEXT NOT NULL,partition TEXT NOT NULL,band INTEGER NOT NULL,bucket INTEGER NOT NULL,image INTEGER NOT NULL,
                PRIMARY KEY(scope,partition,band,bucket,image)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_motif_source_band_image ON nx_ordinary_motif_source_band(scope,image)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif(scope TEXT NOT NULL,id TEXT NOT NULL,model TEXT NOT NULL,
                a INTEGER NOT NULL,z INTEGER NOT NULL,held INTEGER,held_pin TEXT,held_match TEXT,PRIMARY KEY(scope,id)) WITHOUT ROWID""")
            for(column in listOf("a","z","held"))db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_motif_by_$column ON nx_ordinary_motif(scope,$column)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_band(scope TEXT NOT NULL,band INTEGER NOT NULL,bucket INTEGER NOT NULL,id TEXT NOT NULL,
                PRIMARY KEY(scope,band,bucket,id)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_motif_band_id ON nx_ordinary_motif_band(scope,id)")
            // Rotate the teaching search across busy buckets. A per-slice
            // comparison page is not a permanent source/model ceiling.
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_band_cursor(scope TEXT NOT NULL,partition TEXT NOT NULL,band INTEGER NOT NULL,bucket INTEGER NOT NULL,
                after_image INTEGER NOT NULL,PRIMARY KEY(scope,partition,band,bucket)) WITHOUT ROWID""")
            // Existing rows are seeded by a durable rowid frontier. Subsequent
            // exact observations queue the affected image, not all originals.
            for(op in listOf("INSERT","UPDATE","DELETE")){
                val side=if(op=="DELETE")"OLD" else "NEW"
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_motif_evidence_$op AFTER $op ON fusion_native_recognition_evidence BEGIN
                    INSERT OR REPLACE INTO nx_ordinary_motif_pending(scope,image,due,ticket) VALUES($side.edition||':'||$side.authority,$side.image_id,0,$side.proof);
                    END""")
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private fun seed(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref):Boolean{
        val scope=scope(ref)
        val after=db.rawQuery("SELECT after_row FROM nx_ordinary_motif_frontier WHERE scope=?",arrayOf(scope)).use{if(it.moveToFirst())it.getLong(0)else 0L}
        if(after<0)return false
        val page=db.rawQuery("SELECT rowid,image_id,proof FROM fusion_native_recognition_evidence WHERE edition=? AND authority=? AND rowid>? ORDER BY rowid LIMIT 128",
            arrayOf(ref.edition,ref.authority.toString(),after.toString())).use{r->buildList{while(r.moveToNext())add(Triple(r.getLong(0),r.getInt(1),r.getString(2)))}}
        db.beginTransactionNonExclusive();try{
            page.forEach{(_,image,proof)->db.execSQL("INSERT OR IGNORE INTO nx_ordinary_motif_pending(scope,image,ticket) VALUES(?,?,?)",arrayOf(scope,image,proof))}
            db.execSQL("INSERT OR REPLACE INTO nx_ordinary_motif_frontier VALUES(?,?)",arrayOf(scope,page.lastOrNull()?.first?:-1L))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return page.isNotEmpty()
    }
    private fun held(group:String)=p.digest("e08-ordinary-local-holdout/1:$group").substring(0,8).toLong(16)%4==0L
    private fun location(row:StandaloneRuntime.NexusRatingSource)=p.digest(
        if(row.remoteId!=null&&row.account!=null)"remote:${row.account}:${row.remoteId}" else "locator:${row.uri}")
    private fun raster(v:JSONObject?,sha:String)=CoreE08RasterWitness.key(v,sha)?.let(p::digest)
    private fun sourcePin(sha:String,group:String,raster:String,location:String,projection:JSONObject,partition:String)=JSONObject()
        .put("source",sha).put("group",group).put("raster",raster).put("location",location)
        .put("projectionDigest",p.digest(projection)).put("partition",partition)
    private data class Source(val image:Int,val revision:String,val proof:String,val pin:JSONObject,val projection:JSONObject?,val done:Boolean=false){
        val sha get()=pin.getString("source")
        val group get()=pin.getString("group")
        val partition get()=pin.getString("partition")
        fun wire()=p.copy(pin).put("projection",checkNotNull(projection))
    }
    private fun load(db:SQLiteDatabase,scope:String,id:Int,withProjection:Boolean=false):Source?=db.rawQuery(
        "SELECT revision,proof,pin,"+(if(withProjection)"projection" else "''")+",done FROM $TABLE WHERE scope=? AND image=?",arrayOf(scope,id.toString())).use{r->
        if(!r.moveToFirst())null else {
            val revision=r.getString(0);val proof=r.getString(1);val pin=JSONObject(r.getString(2));val saved=r.getString(3)
            val actual=if(!withProjection)null else if(saved.isNotEmpty())JSONObject(saved) else db.rawQuery(
                "SELECT evidence FROM fusion_native_recognition_evidence WHERE image_id=? AND source_revision=? AND proof=?",
                arrayOf(id.toString(),revision,proof)).use{e->
                if(e.moveToFirst())JSONObject(e.getString(0)).optJSONObject("learnedFeatures")?.optJSONObject("ordinaryRegions")else null
            }
            if(withProjection&&(actual==null||p.digest(actual)!=pin.getString("projectionDigest")||!validProjection(actual)))null
            else Source(id,revision,proof,pin,actual,r.getInt(4)!=0)
        }
    }
    private fun current(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,s:Source):Boolean{
        val live=StandaloneRuntime.nexusRatingSource(s.image)?:return false
        val bytes=live.bytes?:return false
        return s.sha==live.sha256&&bytes>0&&exactReviewSourceRevision(s.image,live)==s.revision&&
            StandaloneRuntime.e08SemanticOriginalCurrent(StandaloneRuntime.E08SemanticOriginal(s.image,s.sha,bytes))&&
            StandaloneRuntime.e08ReviewSourceFamily(s.sha)==s.group&&location(live)==s.pin.getString("location")&&
            s.partition==(if(held(s.group))"held" else "study")&&
            db.rawQuery("""SELECT 1 FROM fusion_native_recognition_evidence WHERE image_id=? AND source_revision=? AND edition=? AND authority=? AND proof=?""",
                arrayOf(s.image.toString(),s.revision,ref.edition,ref.authority.toString(),s.proof)).use{it.moveToFirst()}
    }
    private fun permitted(c:Context,sha:String,signal:CancellationSignal):Boolean=try{
        NexusVisualLessonVault.enforceBoundaries(c,setOf(sha),emptySet(),signal)
        NexusCreatorPersonalVault.enforceBoundaries(c,setOf(sha),emptySet(),signal)
        true
    }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();false}
    private fun disjoint(a:JSONObject,b:JSONObject)=listOf("source","group","raster","location","projectionDigest").all{a.getString(it)!=b.getString(it)}

    private fun byte(v:String,i:Int)=v.substring(2*i,2*i+2).toInt(16).toByte().toInt()
    /** Deterministic angular hash is only a locality index. Actual complete
     * quantized directions, not hash collisions, are compared by native. */
    private fun bands(direction:String):Set<Pair<Int,Int>>{
        val d=direction.length/2;require(d>=2)
        return (0 until 6).map{band->
            var bucket=0
            for(bit in 0 until 12){
                val i=((band*29L+bit*31L)%d).toInt()
                val j=((band*43L+bit*17L+1)%d).toInt().let{if(it==i)(it+1)%d else it}
                if(byte(direction,i)>byte(direction,j))bucket=bucket or (1 shl bit)
            }
            band to bucket
        }.toSet()
    }
    private fun bands(projection:JSONObject)=rows(projection.getJSONArray("regions")).flatMap{bands(it.getString("direction"))}.toSet()
    private fun remove(db:SQLiteDatabase,scope:String,image:Int){
        // No stale motif may survive a changed supporting/held source.
        db.execSQL("""DELETE FROM nx_ordinary_motif_band WHERE scope=? AND id IN (
            SELECT id FROM nx_ordinary_motif WHERE scope=? AND (a=? OR z=?))""",arrayOf(scope,scope,image,image))
        db.execSQL("DELETE FROM nx_ordinary_motif WHERE scope=? AND (a=? OR z=?)",arrayOf(scope,image,image))
        // Losing a held view does not erase the still-current fit.
        db.execSQL("UPDATE nx_ordinary_motif SET held=NULL,held_pin=NULL,held_match=NULL WHERE scope=? AND held=?",arrayOf(scope,image))
        db.execSQL("DELETE FROM nx_ordinary_motif_source_band WHERE scope=? AND image=?",arrayOf(scope,image))
        db.execSQL("DELETE FROM $TABLE WHERE scope=? AND image=?",arrayOf(scope,image))
    }
    private fun retain(db:SQLiteDatabase,scope:String,source:Source,alreadyRetained:Boolean){
        val projection=checkNotNull(source.projection)
        db.execSQL("INSERT INTO $TABLE(scope,image,proof,revision,sha,partition,pin,projection) VALUES(?,?,?,?,?,?,?,?)",arrayOf(scope,source.image,source.proof,source.revision,
            source.sha,source.partition,source.pin.toString(),if(alreadyRetained)"" else projection.toString()))
        for((band,bucket) in bands(projection))db.execSQL("INSERT INTO nx_ordinary_motif_source_band VALUES(?,?,?,?,?)",
            arrayOf(scope,source.partition,band,bucket,source.image))
    }
    private data class Motif(val id:String,val model:JSONObject,val a:Int,val z:Int,val held:Int?,val heldPin:JSONObject?,val heldMatch:JSONObject?){
        fun wire()=JSONObject().put("id",id).put("model",model)
    }
    private fun motif(db:SQLiteDatabase,scope:String,id:String):Motif?=db.rawQuery("SELECT model,a,z,held,held_pin,held_match FROM nx_ordinary_motif WHERE scope=? AND id=?",
        arrayOf(scope,id)).use{r->if(!r.moveToFirst())null else Motif(id,JSONObject(r.getString(0)),r.getInt(1),r.getInt(2),
            if(r.isNull(3))null else r.getInt(3),if(r.isNull(4))null else JSONObject(r.getString(4)),if(r.isNull(5))null else JSONObject(r.getString(5)))}
    private fun validModel(model:JSONObject)=model.optString("schema")==MODEL&&model.opt("heldConsumedByFit")==false&&
        model.opt("semanticLabelEstablished")==false&&model.opt("canonicalWrite")==false&&model.optDouble("cutoff",Double.NaN).let{it in 0.0..1.0}&&
        model.optDouble("fitMinimum",Double.NaN)>model.optDouble("cutoff",Double.NaN)&&model.optDouble("fitCompetition",Double.NaN)<model.optDouble("cutoff",Double.NaN)
    private fun current(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,m:Motif,requireHeld:Boolean):Boolean{
        if(!validModel(m.model)||p.digest(m.model)!=m.id)return false
        val scope=scope(ref)
        val a=load(db,scope,m.a)?:return false;val z=load(db,scope,m.z)?:return false
        val fit=rows(m.model.getJSONArray("fit"))
        if(fit.size!=2||!p.same(fit[0],a.pin)||!p.same(fit[1],z.pin)||!disjoint(a.pin,z.pin)||
            !current(db,ref,a)||!current(db,ref,z))return false
        if(m.held==null)return !requireHeld
        val h=load(db,scope,m.held)?:return false
        return h.partition=="held"&&m.heldPin?.let{p.same(it,h.pin)}==true&&disjoint(a.pin,h.pin)&&disjoint(z.pin,h.pin)&&
            current(db,ref,h)&&validMatch(m.heldMatch,m.id)
    }
    private fun validMatch(hit:JSONObject?,id:String):Boolean{
        if(hit==null||hit.optString("id")!=id||hit.optInt("region",-1)<0)return false
        val a=hit.optDouble("similarity",Double.NaN);val z=hit.optDouble("cutoff",Double.NaN)
        val w=hit.optDouble("wholeControl",Double.NaN);val local=hit.optDouble("localControl",Double.NaN)
        return listOf(a,z,w,local,hit.optDouble("margin",Double.NaN)).all(Double::isFinite)&&a>0&&a>z&&a>w&&a>local&&hit.getDouble("margin")>0
    }
    /** Each locality bucket advances through its own indexed population.
     * Each call admits one bounded working page. A much larger Library can
     * continue to add new independent sources, prototypes and held views. */
    private fun sourceCandidates(db:SQLiteDatabase,scope:String,partition:String,buckets:Set<Pair<Int,Int>>,rotation:Boolean):List<Int>{
        val ranks=hashMapOf<Int,Int>()
        for((band,bucket) in buckets.sortedWith(compareBy({it.first},{it.second}))){
            val after=if(rotation)db.rawQuery("SELECT after_image FROM nx_ordinary_motif_band_cursor WHERE scope=? AND partition=? AND band=? AND bucket=?",
                arrayOf(scope,partition,band.toString(),bucket.toString())).use{if(it.moveToFirst())it.getInt(0)else 0}else 0
            fun page(start:Int)=db.rawQuery("""SELECT image FROM nx_ordinary_motif_source_band
                WHERE scope=? AND partition=? AND band=? AND bucket=? AND image>? ORDER BY image LIMIT 8""",
                arrayOf(scope,partition,band.toString(),bucket.toString(),start.toString())).use{r->buildList{while(r.moveToNext())add(r.getInt(0))}}
            val hits=page(after).ifEmpty{if(after==0)emptyList()else page(0)}
            if(rotation&&hits.isNotEmpty())db.execSQL("INSERT OR REPLACE INTO nx_ordinary_motif_band_cursor VALUES(?,?,?,?,?)",
                arrayOf(scope,partition,band,bucket,hits.last()))
            hits.forEach{image->ranks[image]=(ranks[image]?:0)+1}
        }
        // Ranking of the current sparse retrieval page only, not a claim
        // that every possible source or motif was compared.
        return ranks.entries.sortedWith(compareByDescending<Map.Entry<Int,Int>>{it.value}.thenBy{it.key}).map{it.key}
    }
    private fun motifCandidates(db:SQLiteDatabase,scope:String,buckets:Set<Pair<Int,Int>>,qualified:Boolean,pivot:String):List<String>{
        val ranks=hashMapOf<String,Int>()
        for((band,bucket) in buckets){
            val where=if(qualified)" AND m.held IS NOT NULL" else ""
            db.rawQuery("""SELECT b.id FROM nx_ordinary_motif_band b JOIN nx_ordinary_motif m ON m.scope=b.scope AND m.id=b.id
                WHERE b.scope=? AND b.band=? AND b.bucket=? AND b.id>=? $where ORDER BY b.id LIMIT 16""",
                arrayOf(scope,band.toString(),bucket.toString(),pivot)).use{r->
                var count=0
                while(r.moveToNext()){count++;val id=r.getString(0);ranks[id]=(ranks[id]?:0)+1}
                if(count<16)db.rawQuery("""SELECT b.id FROM nx_ordinary_motif_band b JOIN nx_ordinary_motif m ON m.scope=b.scope AND m.id=b.id
                    WHERE b.scope=? AND b.band=? AND b.bucket=? AND b.id<? $where ORDER BY b.id LIMIT ?""",
                    arrayOf(scope,band.toString(),bucket.toString(),pivot,(16-count).toString())).use{earlier->
                    while(earlier.moveToNext()){val id=earlier.getString(0);ranks[id]=(ranks[id]?:0)+1}
                }
            }
        }
        return ranks.entries.sortedWith(compareByDescending<Map.Entry<String,Int>>{it.value}.thenBy{it.key}).map{it.key}
    }
    private fun observe(native:NativePackage,revision:String,source:JSONObject,phase:String,models:List<Motif>):List<JSONObject>{
        if(models.isEmpty())return emptyList()
        val out=request(native,revision,"ordinaryMotifObserve",JSONObject().put("phase",phase).put("source",source)
            .put("models",JSONArray(models.map(Motif::wire))))
        require(out.get("canonicalWrite")==false)
        return rows(out.getJSONArray("matches")).also{hits->require(hits.all{hit->models.any{validMatch(hit,it.id)}})}
    }
    private fun qualify(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,native:NativePackage,revision:String,h:Source,models:List<Motif>,signal:CancellationSignal){
        val scope=scope(ref)
        require(h.partition=="held"&&current(db,ref,h))
        // Held source search is observational retrieval, independent of
        // fitting but not an independently labelled test of class accuracy.
        val eligible=models.filter{m->m.held==null&&current(db,ref,m,false)}
        for(batch in eligible.chunked(16)){
            signal.throwIfCanceled()
            val hits=observe(native,revision,h.wire(),"held",batch)
            for(hit in hits){
                val m=batch.single{it.id==hit.getString("id")}
                require(current(db,ref,h)&&current(db,ref,m,false))
                db.execSQL("UPDATE nx_ordinary_motif SET held=?,held_pin=?,held_match=? WHERE scope=? AND id=? AND held IS NULL",
                    arrayOf(h.image,h.pin.toString(),hit.toString(),scope,m.id))
            }
        }
    }

    /** Acquisition from the normal retained E08 observations. Every image
     * is processed at most once per exact source/edition; no replay of the
     * original decode. A legacy receipt lacking compact projection can be
     * recovered from the same sealed native task result. */
    @Synchronized fun runSlice(c:Context,signal:CancellationSignal):Boolean=LocalDatabase(c).use{local->
        val engine=NexusCoreRecognitionNative(c)
        val ref=(engine.selection() as? CoreOwnerArtworkAnalysis.Selection.Selected)?.ref?:return@use false
        val scope=scope(ref);val db=local.writableDatabase;install(db)
        val seeded=seed(db,ref)
        val pending=db.rawQuery("SELECT image,ticket FROM nx_ordinary_motif_pending WHERE scope=? AND due<=? ORDER BY due,image LIMIT 1",
            arrayOf(scope,System.currentTimeMillis().toString())).use{if(it.moveToFirst())it.getInt(0) to it.getString(1)else null}?:return@use seeded
        val (id,ticket)=pending
        fun finish(){
            db.execSQL("DELETE FROM nx_ordinary_motif_pending WHERE scope=? AND image=? AND ticket=?",arrayOf(scope,id,ticket))
        }
        fun noSource():Boolean{db.beginTransactionNonExclusive();try{remove(db,scope,id);finish();db.setTransactionSuccessful()}finally{db.endTransaction()};return true}
        try{
            signal.throwIfCanceled()
            val live=StandaloneRuntime.nexusRatingSource(id)?:return@use noSource()
            val sha=live.sha256?.takeIf(p.sha::matches)?:return@use noSource()
            val bytes=live.bytes?.takeIf{it>0}?:return@use noSource()
            val revision=exactReviewSourceRevision(id,live)?:return@use noSource()
            val src=StandaloneRuntime.E08SemanticOriginal(id,sha,bytes)
            val actual=db.rawQuery("""SELECT proof,evidence FROM fusion_native_recognition_evidence WHERE image_id=? AND source_revision=? AND edition=? AND authority=?""",
                arrayOf(id.toString(),revision,ref.edition,ref.authority.toString()),signal).use{r->if(r.moveToFirst())r.getString(0) to JSONObject(r.getString(1))else null}
                ?:return@use noSource()
            val (proof,evidence)=actual
            if(p.digest(evidence)!=proof||evidence.optJSONObject("original")?.optString("sha256")!=sha||
                evidence.getJSONObject("original").getLong("size")!=bytes||!StandaloneRuntime.e08SemanticOriginalCurrent(src)||
                !permitted(c,sha,signal))return@use noSource()
            val raster=raster(evidence.optJSONObject("decodedRasterWitness"),sha)?:return@use noSource()
            val previous=load(db,scope,id)
            if(previous!=null&&previous.done&&previous.proof==proof&&current(db,ref,previous)){finish();return@use true}
            val group=StandaloneRuntime.e08ReviewSourceFamily(sha);val partition=if(held(group))"held" else "study"
            fun checkLive(){
                signal.throwIfCanceled()
                require(engine.selection()==CoreOwnerArtworkAnalysis.Selection.Selected(ref)&&live.matchesRevision(StandaloneRuntime.nexusRatingSource(id))&&
                    StandaloneRuntime.e08SemanticOriginalCurrent(src)&&StandaloneRuntime.e08ReviewSourceFamily(sha)==group&&
                    db.rawQuery("SELECT 1 FROM fusion_native_recognition_evidence WHERE image_id=? AND source_revision=? AND edition=? AND authority=? AND proof=?",
                        arrayOf(id.toString(),revision,ref.edition,ref.authority.toString(),proof)).use{it.moveToFirst()})
            }
            checkLive()
            NexusPhoneBudget.exclusive(c,signal){engine.ordinaryMotifSession(ref,signal,::checkLive){native,producerRevision,replay->
                val retainedProjection=evidence.optJSONObject("learnedFeatures")?.optJSONObject("ordinaryRegions")?.takeIf(::validProjection)
                val projection=retainedProjection?:replay(proof,evidence)
                if(projection==null||!validProjection(projection)||projection.getJSONArray("regions").length()<2){
                    noSource();return@ordinaryMotifSession
                }
                checkLive()
                val source=Source(id,revision,proof,sourcePin(sha,group,raster,location(live),projection,partition),projection)
                val available=NexusPhoneBudget.spendable(c.noBackupFilesDir)
                require(available>p.utf8(projection.toString()).size.toLong()*4L+4096L){"Ordinary E08 projection storage deferred"}
                val buckets=bands(projection)
                // Publish compact source once. If a later native step is
                // interrupted, it remains a searchable exact observation;
                // pending work stays in the queue until genuine completion.
                db.beginTransactionNonExclusive();try{
                    if(previous==null||!p.same(previous.pin,source.pin)){
                        remove(db,scope,id);retain(db,scope,source,retainedProjection!=null)
                    }else{
                        db.execSQL("UPDATE $TABLE SET proof=?,revision=?,projection=? WHERE scope=? AND image=?",
                            arrayOf(proof,revision,if(retainedProjection!=null)"" else projection.toString(),scope,id))
                    }
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
                if(previous?.done==true&&p.same(previous.pin,source.pin)){checkLive();finish();return@ordinaryMotifSession}
                if(partition=="held"){
                    val candidates=motifCandidates(db,scope,buckets,false,p.digest("held:"+sha)).asSequence().mapNotNull{motif(db,scope,it)}
                        .filter{it.held==null}.take(32).toList()
                    qualify(db,ref,native,producerRevision,source,candidates,signal)
                }else{
                    // Avoid redundant new modes for the actual region rows
                    // already explained by a current transferable motif.
                    val existing=motifCandidates(db,scope,buckets,true,p.digest("study:"+sha)).asSequence().mapNotNull{motif(db,scope,it)}
                        .filter{current(db,ref,it,true)}.take(32).toList()
                    val represented=observe(native,producerRevision,source.wire(),"study",existing).map{it.getInt("region")}.toSet()
                    val candidates=sourceCandidates(db,scope,"study",buckets,true).asSequence().filter{it!=id}.mapNotNull{load(db,scope,it,true)}
                        .filter{disjoint(source.pin,it.pin)&&current(db,ref,it)}.take(4).toList()
                    // A small independent work page; modes grow on demand
                    // from every newly arriving/resolved source over time.
                    for(other in candidates){
                        signal.throwIfCanceled()
                        val fit=request(native,producerRevision,"ordinaryMotifFit",JSONObject().put("sources",JSONArray().put(other.wire()).put(source.wire())))
                        require(fit.get("canonicalWrite")==false)
                        var added=false
                        for(m in rows(fit.getJSONArray("models"))){
                            require(validModel(m))
                            val pins=rows(m.getJSONArray("fit"));require(pins.size==2&&p.same(pins[0],other.pin)&&p.same(pins[1],source.pin))
                            if(m.getJSONArray("fitRows").getInt(1) in represented)continue
                            checkLive();require(current(db,ref,other))
                            val key=p.digest(m)
                            db.beginTransactionNonExclusive();try{
                                db.execSQL("INSERT OR IGNORE INTO nx_ordinary_motif(scope,id,model,a,z) VALUES(?,?,?,?,?)",
                                    arrayOf(scope,key,m.toString(),other.image,id))
                                for((band,bucket) in bands(m.getString("direction")))db.execSQL("INSERT OR IGNORE INTO nx_ordinary_motif_band VALUES(?,?,?,?)",
                                    arrayOf(scope,band,bucket,key))
                                db.setTransactionSuccessful()
                            }finally{db.endTransaction()}
                            // Held sources may precede the fit pair in the
                            // Library. Retrieve a different prepartitioned
                            // held view; never refit on evaluation data.
                            val ready=checkNotNull(motif(db,scope,key))
                            for(h in sourceCandidates(db,scope,"held",bands(m.getString("direction")),true).asSequence()
                                .mapNotNull{load(db,scope,it,true)}.filter{current(db,ref,it)&&disjoint(it.pin,other.pin)&&disjoint(it.pin,source.pin)}.take(4)){
                                qualify(db,ref,native,producerRevision,h,listOf(ready),signal)
                                if(motif(db,scope,key)?.held!=null)break
                            }
                            added=true
                        }
                        if(added)break
                    }
                }
                checkLive();require(permitted(c,sha,signal))
                db.beginTransactionNonExclusive();try{
                    db.execSQL("UPDATE $TABLE SET done=1 WHERE scope=? AND image=? AND proof=?",arrayOf(scope,id,proof))
                    finish();db.setTransactionSuccessful()
                }finally{db.endTransaction()}
            }}
            true
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled();db.execSQL("UPDATE nx_ordinary_motif_pending SET due=? WHERE scope=? AND image=? AND ticket=?",
            arrayOf(System.currentTimeMillis()+30*60*1000L,scope,id,ticket));seeded}
    }

    /** Ordinary native E08 can consult learned local visual vocabulary
     * during its existing feature projection; no model-specific original
     * transfer or additional decode. Results remain unlabelled region cues. */
    fun suggest(c:Context,native:NativePackage,revision:String,ref:CoreOwnerArtworkAnalysis.Ref,sha:String,bytes:Long,
                rasterWitness:JSONObject?,projection:JSONObject,signal:CancellationSignal):JSONObject?=LocalDatabase(c).use{local->
        val db=local.readableDatabase;if(!exists(db)||!validProjection(projection))return@use null
        val scope=scope(ref);val group=StandaloneRuntime.e08ReviewSourceFamily(sha)
        val rs=raster(rasterWitness,sha)?:return@use null
        val src=StandaloneRuntime.e08SemanticOriginal(sha,Long.MAX_VALUE)?.takeIf{it.bytes==bytes}?:return@use null
        val originalLocation=StandaloneRuntime.nexusRatingSource(src.imageId)?:return@use null
        if(!StandaloneRuntime.e08SemanticOriginalCurrent(src)||!permitted(c,sha,signal))return@use null
        val pin=sourcePin(sha,group,rs,location(originalLocation),projection,"query")
        val candidates=motifCandidates(db,scope,bands(projection),true,p.digest("query:"+sha)).asSequence().mapNotNull{motif(db,scope,it)}
            .filter{m->m.heldPin?.let{disjoint(pin,it)}==true&&current(db,ref,m,true)}.take(32).toList()
        val hits=mutableListOf<JSONObject>()
        for(batch in candidates.chunked(16)){
            signal.throwIfCanceled()
            for(hit in observe(native,revision,p.copy(pin).put("projection",projection),"query",batch)){
                val m=batch.single{it.id==hit.getString("id")}
                if(current(db,ref,m,true))hits.add(p.copy(hit).put("heldSource",m.heldPin!!.getString("source"))
                    .put("heldTransferObserved",true).put("semanticLabelEstablished",false))
            }
        }
        val strongest=hits.groupBy{it.getInt("region")}.values.mapNotNull{it.maxByOrNull{r->r.getDouble("margin")}}
        if(strongest.isEmpty())return@use null
        JSONObject().put("schema","nexus.core-ordinary-motif-evidence/1").put("source",sha).put("bytes",bytes)
            .put("producer",ref.edition).put("observations",JSONArray(strongest)).put("retrievalComplete",false)
            .put("provisionalOnly",true).put("semanticLabelEstablished",false).put("independentlyCalibrated",false)
            .put("subjectIdentityEstablished",false).put("canonicalWrite",false).put("automaticFilingAuthority",false)
    }
}
