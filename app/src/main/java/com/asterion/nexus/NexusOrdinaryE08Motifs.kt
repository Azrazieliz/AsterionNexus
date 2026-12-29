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

    internal fun validProjection(v:JSONObject):Boolean{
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
    private fun installTopics(db:SQLiteDatabase){
        if(db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_ordinary_motif_support'",null).use{it.moveToFirst()})return
        db.beginTransactionNonExclusive();try{
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_source_topic(scope TEXT NOT NULL,image INTEGER NOT NULL,topic TEXT NOT NULL,
                PRIMARY KEY(scope,image,topic)) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_support(scope TEXT NOT NULL,id TEXT NOT NULL,image INTEGER NOT NULL,
                partition TEXT NOT NULL,matched INTEGER NOT NULL,group_key TEXT NOT NULL,raster TEXT NOT NULL,location TEXT NOT NULL,
                feature_digest TEXT NOT NULL,PRIMARY KEY(scope,id,image)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_motif_support_image ON nx_ordinary_motif_support(scope,image)")
            for(column in listOf("group_key","raster","location","feature_digest"))
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS nx_ordinary_motif_support_$column ON nx_ordinary_motif_support(scope,id,$column)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_topics(scope TEXT NOT NULL,id TEXT NOT NULL,epoch INTEGER NOT NULL DEFAULT 0,
                accepted INTEGER NOT NULL DEFAULT -1,due INTEGER NOT NULL DEFAULT 0,result TEXT,PRIMARY KEY(scope,id)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_motif_topics_due ON nx_ordinary_motif_topics(scope,due,id)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_ordinary_motif_topic_index(scope TEXT NOT NULL, topic TEXT NOT NULL,id TEXT NOT NULL,
                PRIMARY KEY(scope,topic,id)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_ordinary_motif_topic_index_id ON nx_ordinary_motif_topic_index(scope,id)")
            // Changes to a source also invalidate its dependent contextual
            // model (before the replacement observation is admitted).
            for(op in listOf("INSERT","UPDATE","DELETE")){
                val side=if(op=="DELETE")"OLD" else "NEW"
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_motif_evidence_topics_$op AFTER $op ON fusion_native_recognition_evidence BEGIN
                    UPDATE nx_ordinary_motif_topics SET epoch=epoch+1,due=0 WHERE scope=$side.edition||':'||$side.authority AND id IN (
                        SELECT id FROM nx_ordinary_motif_support s WHERE s.scope=$side.edition||':'||$side.authority AND s.image=$side.image_id);
                    END""")
            }
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_motif_source_topics_update AFTER UPDATE OF active,uri,size_bytes,modified_at_ms,last_modified_ms ON images
                WHEN OLD.active IS NOT NEW.active OR OLD.uri IS NOT NEW.uri OR OLD.size_bytes IS NOT NEW.size_bytes OR
                     OLD.modified_at_ms IS NOT NEW.modified_at_ms OR OLD.last_modified_ms IS NOT NEW.last_modified_ms BEGIN
                UPDATE nx_ordinary_motif_topics SET epoch=epoch+1,due=0 WHERE EXISTS (
                    SELECT 1 FROM nx_ordinary_motif_support s WHERE s.scope=nx_ordinary_motif_topics.scope AND s.id=nx_ordinary_motif_topics.id AND s.image=NEW.image_id);
                INSERT OR REPLACE INTO nx_ordinary_motif_pending(scope,image,due,ticket) SELECT scope,image,0,proof FROM $TABLE WHERE image=NEW.image_id;
                END""")
            // Only a changed ordinary comparison/topic dirties its own
            // contextual model. Foreground recognition reads the retained
            // exact association rather than rescanning the growing corpus.
            for(op in listOf("INSERT","DELETE")){
                val side=if(op=="DELETE")"OLD" else "NEW"
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_motif_support_topics_$op AFTER $op ON nx_ordinary_motif_support
                    WHEN EXISTS(SELECT 1 FROM nx_ordinary_motif_source_topic t WHERE t.scope=$side.scope AND t.image=$side.image) BEGIN
                    INSERT OR IGNORE INTO nx_ordinary_motif_topics(scope,id) VALUES($side.scope,$side.id);
                    UPDATE nx_ordinary_motif_topics SET epoch=epoch+1,due=0 WHERE scope=$side.scope AND id=$side.id;
                    END""")
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_ordinary_motif_topic_changed_$op AFTER $op ON nx_ordinary_motif_source_topic BEGIN
                    INSERT OR IGNORE INTO nx_ordinary_motif_topics(scope,id) SELECT scope,id FROM nx_ordinary_motif_support
                        WHERE scope=$side.scope AND image=$side.image;
                    UPDATE nx_ordinary_motif_topics SET epoch=epoch+1,due=0 WHERE scope=$side.scope AND id IN (
                        SELECT id FROM nx_ordinary_motif_support WHERE scope=$side.scope AND image=$side.image);
                    END""")
            }
            // On an existing installation, ordinary source rows may predate
            // this independent topic study. Reuse exact retained projections.
            db.execSQL("UPDATE $TABLE SET done=0")
            db.execSQL("""INSERT OR IGNORE INTO nx_ordinary_motif_pending(scope,image,ticket)
                SELECT scope,image,proof FROM $TABLE""")
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private fun install(db:SQLiteDatabase){
        if(exists(db)){installTopics(db);return}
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
        installTopics(db)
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
    private fun perceptual(db:SQLiteDatabase,image:Int,sha:String)=db.rawQuery(
        "SELECT perceptual_hash FROM fusion_image_fingerprints WHERE image_id=? AND sha256=?",arrayOf(image.toString(),sha)).use{r->
        if(r.moveToFirst())r.getString(0)?.lowercase()?.takeIf{it.isNotBlank()&&it.all{b->b in '0'..'9'||b in 'a'..'f'}}else null
    }
    private fun sourcePin(sha:String,group:String,raster:String,location:String,projection:JSONObject,partition:String,phash:String?)=JSONObject()
        .put("source",sha).put("group",group).put("raster",raster).put("location",location)
        .put("projectionDigest",p.digest(projection)).put("partition",partition)
        .apply{phash?.let{put("perceptualHash",it)}}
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
            perceptual(db,s.image,s.sha)==s.pin.optString("perceptualHash").takeIf(String::isNotEmpty)&&s.partition==(if(held(s.group))"held" else "study")&&
            db.rawQuery("""SELECT 1 FROM fusion_native_recognition_evidence WHERE image_id=? AND source_revision=? AND edition=? AND authority=? AND proof=?""",
                arrayOf(s.image.toString(),s.revision,ref.edition,ref.authority.toString(),s.proof)).use{it.moveToFirst()}
    }
    private fun permitted(c:Context,sha:String,signal:CancellationSignal)=permitted(c,setOf(sha),signal)
    private fun permitted(c:Context,roots:Set<String>,signal:CancellationSignal):Boolean=try{
        NexusVisualLessonVault.enforceBoundaries(c,roots,emptySet(),signal)
        NexusCreatorPersonalVault.enforceBoundaries(c,roots,emptySet(),signal)
        true
    }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();false}
    /** One batched live scope check in the common case. A reserved source
     * only withdraws its related modes, not the independent whole vocabulary. */
    private fun permittedMotifs(c:Context,models:List<Motif>,signal:CancellationSignal):List<Motif>{
        if(models.isEmpty())return emptyList()
        val roots=models.flatMap{m->rows(m.model.getJSONArray("fit")).map{it.getString("source")}+
            listOfNotNull(m.heldPin?.getString("source"))}.toSet()
        if(permitted(c,roots,signal))return models
        if(models.size==1)return emptyList()
        val middle=models.size/2
        return permittedMotifs(c,models.subList(0,middle),signal)+permittedMotifs(c,models.subList(middle,models.size),signal)
    }
    internal fun disjoint(a:JSONObject,b:JSONObject):Boolean{
        if(listOf("source","group","raster","location","projectionDigest").any{a.getString(it)==b.getString(it)})return false
        val x=a.optString("perceptualHash");val y=b.optString("perceptualHash")
        if(x.isNotEmpty()&&x.length==y.length){
            val distance=x.indices.sumOf{i->Integer.bitCount(x[i].digitToInt(16) xor y[i].digitToInt(16))}
            if(distance<=4)return false // ordinary near-variant exclusion, never a deletion
        }
        return true
    }

    private fun byte(v:String,i:Int)=v.substring(2*i,2*i+2).toInt(16).toByte().toInt()
    /** Deterministic angular hash is only a locality index. Actual complete
     * quantized directions, not hash collisions, are compared by native. */
    internal fun bands(direction:String):Set<Pair<Int,Int>>{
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
    internal fun bands(projection:JSONObject)=rows(projection.getJSONArray("regions")).flatMap{bands(it.getString("direction"))}.toSet()
    private fun remove(db:SQLiteDatabase,scope:String,image:Int){
        db.execSQL("""DELETE FROM nx_ordinary_motif_support WHERE scope=? AND (image=? OR id IN (
            SELECT id FROM nx_ordinary_motif WHERE scope=? AND (a=? OR z=?)))""",arrayOf(scope,image,scope,image,image))
        db.execSQL("DELETE FROM nx_ordinary_motif_source_topic WHERE scope=? AND image=?",arrayOf(scope,image))
        db.execSQL("""DELETE FROM nx_ordinary_motif_topic_index WHERE scope=? AND id IN (
            SELECT id FROM nx_ordinary_motif WHERE scope=? AND (a=? OR z=?))""",arrayOf(scope,scope,image,image))
        db.execSQL("""DELETE FROM nx_ordinary_motif_topics WHERE scope=? AND id IN (
            SELECT id FROM nx_ordinary_motif WHERE scope=? AND (a=? OR z=?))""",arrayOf(scope,scope,image,image))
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
    internal fun validModel(model:JSONObject)=model.optString("schema")==MODEL&&model.opt("heldConsumedByFit")==false&&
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
    internal fun validMatch(hit:JSONObject?,id:String):Boolean{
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
    /** Optional weak metadata from ordinary verified source publications, not
     * independent regional annotations; no ownership, likes, previous
     * suggestions or auto-generated classification is treated as a tag.
     * Intersect multiple retained publisher contexts rather than choosing an
     * arbitrary conflicting one. Whole-work tags remain whole-work topics. */
    private fun publicationTopics(c:Context,sha:String):Set<String>{
        val contexts=NexusDownloadV11Store(c).use{it.workContextsForDigest(sha)}
            .filter{it.module=="Artworks"}
            .mapNotNull{context->
                val meta=runCatching{JSONObject(context.metadata)}.getOrNull()?:return@mapNotNull null
                // Only an actual attributed publication URL, not a local
                // filename, title guess, inferred tag or personal preference.
                val url=meta.optString("workUrl")
                if(NexusPublicIdentityLead.publisher(url)==null)return@mapNotNull null
                val tags=meta.optJSONArray("tags")?:return@mapNotNull null
                (0 until tags.length()).mapNotNull{index->
                    (tags.opt(index) as? String)?.trim()?.takeIf{it.isNotBlank()&&it.none(Char::isISOControl)}
                }.toSet()
            }
        return contexts.reduceOrNull{left,right->left.intersect(right)}.orEmpty()
    }
    private fun retainTopics(db:SQLiteDatabase,scope:String,source:Source,topics:Set<String>){
        val prior=db.rawQuery("SELECT topic FROM nx_ordinary_motif_source_topic WHERE scope=? AND image=?",
            arrayOf(scope,source.image.toString())).use{r->buildSet{while(r.moveToNext())add(r.getString(0))}}
        for(topic in prior-topics)db.execSQL("DELETE FROM nx_ordinary_motif_source_topic WHERE scope=? AND image=? AND topic=?",arrayOf(scope,source.image,topic))
        for(topic in topics-prior)db.execSQL("INSERT OR IGNORE INTO nx_ordinary_motif_source_topic VALUES(?,?,?)",
            arrayOf(scope,source.image,topic))
    }
    private fun comparison(db:SQLiteDatabase,scope:String,id:String,source:Source,matched:Boolean){
        // Repeated or byte/pixel/feature/location aliases may not strengthen
        // a statistical association merely through another catalogue row.
        db.execSQL("INSERT OR IGNORE INTO nx_ordinary_motif_support VALUES(?,?,?,?,?,?,?,?,?)",arrayOf(scope,id,source.image,
            source.partition,if(matched)1 else 0,source.group,source.pin.getString("raster"),
            source.pin.getString("location"),source.pin.getString("projectionDigest")))
    }
    private data class Observation(val hits:List<JSONObject>,val compared:Set<String>)
    private fun observe(native:NativePackage,revision:String,source:JSONObject,phase:String,models:List<Motif>):Observation{
        if(models.isEmpty())return Observation(emptyList(),emptySet())
        val out=request(native,revision,"ordinaryMotifObserve",JSONObject().put("phase",phase).put("source",source)
            .put("models",JSONArray(models.map(Motif::wire))))
        require(out.get("canonicalWrite")==false)
        val tested=out.getJSONArray("compared").let{a->(0 until a.length()).map(a::getString).toSet()}
        require(tested.all{id->models.any{it.id==id}})
        val hits=rows(out.getJSONArray("matches"))
        require(hits.all{hit->hit.getString("id") in tested&&models.any{validMatch(hit,it.id)}})
        return Observation(hits,tested)
    }
    private fun retainComparisons(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,source:Source,observed:Observation,models:List<Motif>){
        val scope=scope(ref);val hits=observed.hits.map{it.getString("id")}.toSet()
        require(current(db,ref,source))
        db.beginTransactionNonExclusive();try{
            for(id in observed.compared){
                val m=models.single{it.id==id}
                if(current(db,ref,m,false))comparison(db,scope,id,source,id in hits)
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }

    /** Source-level associations are fitted by actual ordinary visual
     * match/contrast observations. SQL aggregates exact distinct sources
     * without loading feature vectors, publication texts or entire Library
     * into memory. The native ranker uses study lift only and separately
     * corroborates on prepartitioned held source topics. */
    private fun weakTopics(db:SQLiteDatabase,scope:String,m:Motif,native:NativePackage,revision:String):JSONArray{
        val basis="""FROM nx_ordinary_motif_support s JOIN $TABLE r ON r.scope=s.scope AND r.image=s.image
            JOIN images i ON i.image_id=r.image AND i.active=1
            JOIN fusion_image_fingerprints f ON f.image_id=i.image_id AND f.sha256=r.sha AND f.source_size_bytes=i.size_bytes AND
                (f.source_modified_ms=(CASE WHEN i.modified_at_ms>0 THEN i.modified_at_ms WHEN i.last_modified_ms>0 THEN i.last_modified_ms ELSE 0 END) OR
                 (f.source_modified_ms IS NULL AND f.updated_at_ms>=i.scanned_at_ms))
            JOIN fusion_native_recognition_evidence e ON e.image_id=r.image AND e.source_revision=r.revision AND e.proof=r.proof
                AND (e.edition||':'||e.authority)=r.scope"""
        val where=" WHERE s.scope=? AND s.id=?"
        val args=arrayOf(scope,m.id)
        fun key(partition:String,matched:Boolean)=(if(partition=="held")"held" else "study")+(if(matched)"Match" else "Other")
        val totals=JSONObject().put("studyMatch",0).put("studyOther",0).put("heldMatch",0).put("heldOther",0)
        db.rawQuery("""SELECT s.partition,s.matched,COUNT(*) $basis $where
            AND EXISTS(SELECT 1 FROM nx_ordinary_motif_source_topic t WHERE t.scope=s.scope AND t.image=s.image)
            GROUP BY s.partition,s.matched""",args).use{r->while(r.moveToNext())totals.put(key(r.getString(0),r.getInt(1)!=0),r.getLong(2))}
        if(totals.getLong("studyMatch")<2||totals.getLong("studyOther")<2||totals.getLong("heldMatch")<1||totals.getLong("heldOther")<1)return JSONArray()
        val tags=linkedMapOf<String,JSONObject>()
        db.rawQuery("""SELECT t.topic,s.partition,s.matched,COUNT(*) $basis
            JOIN nx_ordinary_motif_source_topic t ON t.scope=s.scope AND t.image=s.image $where GROUP BY t.topic,s.partition,s.matched""",
            args).use{r->while(r.moveToNext()){
                val topic=r.getString(0)
                val row=tags.getOrPut(topic){JSONObject().put("topic",topic).put("studyMatch",0).put("studyOther",0).put("heldMatch",0).put("heldOther",0)}
                row.put(key(r.getString(1),r.getInt(2)!=0),r.getLong(3))
            }}
        val actual=request(native,revision,"ordinaryMotifTopics",JSONObject().put("totals",totals).put("topics",JSONArray(tags.values.toList())))
        require(actual.get("semanticLabelEstablished")==false&&actual.get("heldUsedByFit")==false&&actual.get("canonicalWrite")==false)
        return actual.getJSONArray("topics")
    }
    private var topicTurn=false
    private fun topicSlice(c:Context,db:SQLiteDatabase,engine:NexusCoreRecognitionNative,ref:CoreOwnerArtworkAnalysis.Ref,signal:CancellationSignal):Boolean{
        val scope=scope(ref)
        val pending=db.rawQuery("""SELECT t.id,t.epoch FROM nx_ordinary_motif_topics t JOIN nx_ordinary_motif m ON m.scope=t.scope AND m.id=t.id
            WHERE t.scope=? AND t.epoch<>t.accepted AND t.due<=? AND m.held IS NOT NULL ORDER BY t.due,t.id LIMIT 1""",
            arrayOf(scope,System.currentTimeMillis().toString())).use{r->if(r.moveToFirst())r.getString(0) to r.getLong(1)else null}?:return false
        val (id,epoch)=pending;val m=motif(db,scope,id)?:return false
        fun check(){
            signal.throwIfCanceled()
            require(engine.selection()==CoreOwnerArtworkAnalysis.Selection.Selected(ref)&&current(db,ref,m,true)&&permittedMotifs(c,listOf(m),signal).isNotEmpty()&&
                db.rawQuery("SELECT 1 FROM nx_ordinary_motif_topics WHERE scope=? AND id=? AND epoch=?",arrayOf(scope,id,epoch.toString())).use{it.moveToFirst()})
        }
        try{
            check()
            val found=NexusPhoneBudget.exclusive(c,signal){engine.ordinaryMotifSession(ref,signal,::check){native,revision,_->
                weakTopics(db,scope,m,native,revision)
            }}
            check()
            db.beginTransactionNonExclusive();try{
                check()
                db.execSQL("UPDATE nx_ordinary_motif_topics SET result=?,accepted=? WHERE scope=? AND id=? AND epoch=?",
                    arrayOf(found.toString(),epoch,scope,id,epoch))
                db.execSQL("DELETE FROM nx_ordinary_motif_topic_index WHERE scope=? AND id=?",arrayOf(scope,id))
                for(topic in rows(found)){
                    val name=NexusK07Wikidata.normalized(topic.getString("topic"))
                    if(name.isNotEmpty())db.execSQL("INSERT OR IGNORE INTO nx_ordinary_motif_topic_index VALUES(?,?,?)",arrayOf(scope,name,id))
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            return true
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled();db.execSQL("UPDATE nx_ordinary_motif_topics SET due=? WHERE scope=? AND id=? AND epoch=?",
            arrayOf(System.currentTimeMillis()+30*60*1000L,scope,id,epoch));return false}
    }
    private fun cachedTopics(db:SQLiteDatabase,scope:String,id:String):JSONArray?=
        db.rawQuery("SELECT result FROM nx_ordinary_motif_topics WHERE scope=? AND id=? AND accepted=epoch AND result IS NOT NULL",
            arrayOf(scope,id)).use{r->if(r.moveToFirst())JSONArray(r.getString(0))else null}

    private fun qualify(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,native:NativePackage,revision:String,h:Source,models:List<Motif>,signal:CancellationSignal){
        val scope=scope(ref)
        require(h.partition=="held"&&current(db,ref,h))
        // Held source search is observational retrieval, independent of
        // fitting but not an independently labelled test of class accuracy.
        val eligible=models.filter{m->current(db,ref,m,false)}
        for(batch in eligible.chunked(16)){
            signal.throwIfCanceled()
            val observed=observe(native,revision,h.wire(),"held",batch)
            retainComparisons(db,ref,h,observed,batch)
            for(hit in observed.hits){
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
        topicTurn=!topicTurn
        if(topicTurn&&topicSlice(c,db,engine,ref,signal))return@use true
        val pending=db.rawQuery("SELECT image,ticket FROM nx_ordinary_motif_pending WHERE scope=? AND due<=? ORDER BY due,image LIMIT 1",
            arrayOf(scope,System.currentTimeMillis().toString())).use{if(it.moveToFirst())it.getInt(0) to it.getString(1)else null}
            ?:return@use (if(!topicTurn)topicSlice(c,db,engine,ref,signal)||seeded else seeded)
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
                val source=Source(id,revision,proof,sourcePin(sha,group,raster,location(live),projection,partition,perceptual(db,id,sha)),projection)
                val available=NexusPhoneBudget.spendable(c.noBackupFilesDir)
                require(available>p.utf8(projection.toString()).size.toLong()*4L+4096L){"Ordinary E08 projection storage deferred"}
                val buckets=bands(projection)
                val topics=try{publicationTopics(c,sha)}catch(cancel:OperationCanceledException){throw cancel}
                    catch(_:Exception){signal.throwIfCanceled();emptySet()}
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
                    retainTopics(db,scope,source,topics)
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
                if(previous?.done==true&&p.same(previous.pin,source.pin)){checkLive();finish();return@ordinaryMotifSession}
                if(partition=="held"){
                    val candidates=motifCandidates(db,scope,buckets,false,p.digest("held:"+sha)).asSequence().mapNotNull{motif(db,scope,it)}
                        .filter{current(db,ref,it,false)}.take(32).toList()
                    qualify(db,ref,native,producerRevision,source,permittedMotifs(c,candidates,signal),signal)
                }else{
                    // Avoid redundant new modes for the actual region rows
                    // already explained by a current transferable motif.
                    val existing=motifCandidates(db,scope,buckets,false,p.digest("study:"+sha)).asSequence().mapNotNull{motif(db,scope,it)}
                        .filter{current(db,ref,it,false)}.take(32).toList()
                    val allowed=permittedMotifs(c,existing,signal)
                    val observed=observe(native,producerRevision,source.wire(),"study",allowed)
                    retainComparisons(db,ref,source,observed,allowed)
                    val qualified=allowed.filter{it.held!=null}.map{it.id}.toSet()
                    val represented=observed.hits.filter{it.getString("id") in qualified}.map{it.getInt("region")}.toSet()
                    val candidates=sourceCandidates(db,scope,"study",buckets,true).asSequence().filter{it!=id}.mapNotNull{load(db,scope,it,true)}
                        .filter{disjoint(source.pin,it.pin)&&current(db,ref,it)}.take(4).toList()
                    // A small independent work page; modes grow on demand
                    // from every newly arriving/resolved source over time.
                    for(other in candidates){
                        signal.throwIfCanceled()
                        if(!permitted(c,setOf(source.sha,other.sha),signal))continue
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
                                // Native fit already measured these exact
                                // reciprocal local matches on the fit-only
                                // views, before any topic lookup.
                                comparison(db,scope,key,other,true);comparison(db,scope,key,source,true)
                                db.setTransactionSuccessful()
                            }finally{db.endTransaction()}
                            // Held sources may precede the fit pair in the
                            // Library. Retrieve a different prepartitioned
                            // held view; never refit on evaluation data.
                            val ready=checkNotNull(motif(db,scope,key))
                            for(h in sourceCandidates(db,scope,"held",bands(m.getString("direction")),true).asSequence()
                                .mapNotNull{load(db,scope,it,true)}.filter{current(db,ref,it)&&disjoint(it.pin,other.pin)&&disjoint(it.pin,source.pin)}.take(4)){
                                if(!permitted(c,setOf(source.sha,other.sha,h.sha),signal))continue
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

    /** A later exact owner-corrected taxonomy proposal can inherit the
     * independent ordinary visual recurrence which supported its source,
     * without implying that the visual pattern already localized that label
     * or discovered its canonical family. No manual annotation is required
     * for the recurrence itself. */
    fun taxonomyContext(db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,sha:String,expected:String,signal:CancellationSignal):JSONObject?{
        if(!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_ordinary_motif_support'",null).use{it.moveToFirst()})return null
        val scope=scope(ref);val name=NexusK07Wikidata.normalized(expected)
        return db.rawQuery("""SELECT s.id,r.image FROM nx_ordinary_motif_support s JOIN $TABLE r ON r.scope=s.scope AND r.image=s.image
            JOIN nx_ordinary_motif m ON m.scope=s.scope AND m.id=s.id WHERE s.scope=? AND r.sha=? AND s.matched=1 AND m.held IS NOT NULL ORDER BY s.id""",
            arrayOf(scope,sha),signal).use{r->
            while(r.moveToNext()){
                signal.throwIfCanceled()
                val m=motif(db,scope,r.getString(0))?:continue
                val source=load(db,scope,r.getInt(1))?:continue
                if(!current(db,ref,source)||!current(db,ref,m,true))continue
                val topics=cachedTopics(db,scope,m.id)?:continue
                val label=rows(topics).singleOrNull{NexusK07Wikidata.normalized(it.getString("topic"))==name}?:continue
                return@use JSONObject().put("schema","nexus.k07-ordinary-source-topic-context/1").put("motif",m.id)
                    .put("source",source.pin).put("fit",m.model.getJSONArray("fit")).put("fitRows",m.model.getJSONArray("fitRows"))
                    .put("heldSource",m.heldPin).put("heldLocalMatch",m.heldMatch).put("topicAssociation",label)
                    .put("familyAttributionEstablished",false).put("semanticLabelEstablished",false)
                    .put("independentlyCalibrated",false).put("canonicalWrite",false)
            };null
        }
    }

    /** Ordinary, unsigned whole-source topics are consultable in existing
     * living K07 Q&A without becoming (or replacing) signed canonical facts.
     * The owner does not have to create a regional annotation to discover
     * these hypotheses. Exact-name queries use the incremental topic index. */
    fun exactQuestions(c:Context,text:String,signal:CancellationSignal):List<NexusKnowledgeQuestionSearch.Fact> = LocalDatabase(c).use{local->
        val db=local.readableDatabase
        if(!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_ordinary_motif_topic_index'",null).use{it.moveToFirst()})return@use emptyList()
        val ref=(NexusCoreRecognitionNative(c).selection() as? CoreOwnerArtworkAnalysis.Selection.Selected)?.ref?:return@use emptyList()
        val scope=scope(ref);val name=NexusK07Wikidata.normalized(text)
        val out=mutableListOf<NexusKnowledgeQuestionSearch.Fact>()
        db.rawQuery("""SELECT i.id FROM nx_ordinary_motif_topic_index i JOIN nx_ordinary_motif_topics t ON t.scope=i.scope AND t.id=i.id
            WHERE i.scope=? AND i.topic=? AND t.accepted=t.epoch ORDER BY i.id""",arrayOf(scope,name),signal).use{r->
            while(r.moveToNext()){
                signal.throwIfCanceled()
                val m=motif(db,scope,r.getString(0))?:continue
                if(!current(db,ref,m,true)||permittedMotifs(c,listOf(m),signal).isEmpty())continue
                val topics=cachedTopics(db,scope,m.id)?:continue
                for(topic in rows(topics).filter{NexusK07Wikidata.normalized(it.getString("topic"))==name}){
                    val label=topic.getString("topic")
                    val detail="$label · ordinary local pattern, source-topic association only; study tagged matches "+
                        topic.getLong("studyTopicMatches")+"/"+topic.getLong("studyTaggedMatches")+
                        ", compared other tagged works "+topic.getLong("studyTopicOther")+"/"+topic.getLong("studyTaggedOther")+
                        "; held tagged matches "+topic.getLong("heldTopicMatches")+"/"+topic.getLong("heldTaggedMatches")+
                        ", held comparison "+topic.getLong("heldTopicOther")+"/"+topic.getLong("heldTaggedOther")+
                        ". No local label, identity or canonical family established."
                    out.add(NexusKnowledgeQuestionSearch.Fact("Unaccepted ordinary Library concept association",detail,m.id,"/ordinaryVisualMotifs/associatedPublicationTopics"))
                }
            }
        }
        require(NexusCoreRecognitionNative(c).selection()==CoreOwnerArtworkAnalysis.Selection.Selected(ref))
        out
    }

    /** Whole-work recognition from a learned visual occurrence, not a local
     * identity claim. Owner-confirmed single-identity originals provide an
     * independent class population; all other confirmed characters provide
     * actual contrast, never labels assigned by E08 itself. A source must
     * still carry its precise earlier native observation and owner decision.
     * Fit only on study-source counts and separately assess held positives
     * and competitors. A held observation is not used to tune a threshold. */
    private fun identityContrasts(c:Context,db:SQLiteDatabase,ref:CoreOwnerArtworkAnalysis.Ref,m:Motif,
                                  queryPin:JSONObject,signal:CancellationSignal):List<JSONObject>{
        data class Counts(var hit:Long=0,var other:Long=0)
        data class ClassCounts(val study:Counts=Counts(),val hold:Counts=Counts())
        val classes=linkedMapOf<String,ClassCounts>()
        // Exact source aliases are unique in the support table. For near
        // variants, pigeonhole indexing in five disjoint bit partitions
        // avoids comparing every source with every earlier source: a
        // distance <=4 necessarily shares at least one of five partitions.
        val near=hashMapOf<Triple<Int,Int,String>,MutableSet<String>>()
        fun buckets(hash:String)=List(5){part->
            Triple(hash.length,part,hash.substring(hash.length*part/5,hash.length*(part+1)/5))
        }
        fun repeated(hash:String):Boolean{
            if(hash.isBlank())return false
            return buckets(hash).any{bucket->near[bucket]?.any{prior->
                hash.indices.sumOf{i->Integer.bitCount(hash[i].digitToInt(16) xor prior[i].digitToInt(16))}<=4
            }==true}
        }
        fun remember(hash:String){
            if(hash.isNotBlank())for(bucket in buckets(hash))near.getOrPut(bucket){hashSetOf()}.add(hash)
        }
        val study=Counts();val hold=Counts()
        val scope=scope(ref)
        // Membership is authoritative only with an owner confirmation of
        // the unchanged source. Multi-character works cannot teach a single
        // identity from this whole-work visual cue. Historical or inferred
        // memberships, absent character labels and original-character
        // judgments are never counted as a different named character.
        val sql="""SELECT s.image,s.matched,n.character_id,n.series_code FROM nx_ordinary_motif_support s
            JOIN $TABLE r ON r.scope=s.scope AND r.image=s.image
            JOIN fusion_native_series_membership n ON n.image_id=s.image AND n.source_sha=r.sha
                AND n.source_revision=r.revision AND n.proof=r.proof AND n.owner_confirmed=1
            WHERE s.scope=? AND s.id=? AND NOT EXISTS(SELECT 1 FROM fusion_native_series_membership x
                WHERE x.image_id=s.image AND x.subject_index<>n.subject_index)
            AND NOT EXISTS(SELECT 1 FROM fusion_image_subjects x WHERE x.image_id=s.image
                AND (x.subject_index<>n.subject_index OR x.status NOT IN ('resolved','corrected','identified-inferred')))
            ORDER BY CASE s.partition WHEN 'study' THEN 0 ELSE 1 END,s.image"""
        db.rawQuery(sql,arrayOf(scope,m.id),signal).use{r->while(r.moveToNext()){
            signal.throwIfCanceled()
            val source=load(db,scope,r.getInt(0))?:continue
            val hash=source.pin.optString("perceptualHash")
            if(!disjoint(queryPin,source.pin)||!current(db,ref,source)||repeated(hash)||!permitted(c,source.sha,signal))continue
            val identity=r.getString(2);val series=r.getString(3)
            if(!identity.matches(Regex("CH[0-9]+(?:-[0-9]+)?"))||!series.matches(Regex("SE[0-9]+(?:-[0-9]+)?")))continue
            remember(hash)
            // Distinct forms of one Character are not competing people.
            val row=classes.getOrPut(identity.substringBefore('-')){ClassCounts()}
            val total=if(source.partition=="held")hold else study
            val count=if(source.partition=="held")row.hold else row.study
            if(r.getInt(1)!=0){count.hit++;total.hit++}else{count.other++;total.other++}
        }}
        // Fit a smoothed likelihood-ratio classifier for a positive visual
        // occurrence. Evaluate independent identity positives AND explicit
        // competing identities, including false positives, not simply
        // whether one similar held original was retrieved.
        fun contrast(pos:Counts,total:Counts):JSONObject{
            val tp=pos.hit;val fn=pos.other;val fp=total.hit-tp;val tn=total.other-fn
            return JSONObject().put("trueMatches",tp).put("missedIdentity",fn).put("competingMatches",fp).put("competingMisses",tn)
        }
        return classes.mapNotNull{(identity,row)->
            val a=row.study;val z=row.hold
            val positives=a.hit+a.other;val competitors=study.hit+study.other-positives
            val heldPos=z.hit+z.other;val heldOther=hold.hit+hold.other-heldPos
            if(a.hit<2||competitors<2||z.hit<1||heldOther<1||heldPos<1)return@mapNotNull null
            val competingHits=study.hit-a.hit;val heldCompetingHits=hold.hit-z.hit
            val tpr=(a.hit+0.5)/(positives+1.0);val fpr=(competingHits+0.5)/(competitors+1.0)
            val likelihood=kotlin.math.ln(tpr/fpr)
            val heldTpr=z.hit.toDouble()/heldPos;val heldFpr=heldCompetingHits.toDouble()/heldOther
            if(!likelihood.isFinite()||likelihood<=0||heldTpr<=heldFpr)return@mapNotNull null
            JSONObject().put("identity",identity).put("motif",m.id).put("studyLogLikelihoodRatio",likelihood)
                .put("study",contrast(a,study)).put("held",contrast(z,hold)).put("heldDiscrimination",heldTpr-heldFpr)
                .put("basis","owner-confirmed-single-identity-contrast").put("heldUsedByFit",false)
                .put("confidenceCalibrated",false).put("canonicalWrite",false)
        }.sortedByDescending{it.getDouble("studyLogLikelihoodRatio")}
    }

    /** Keep a publication association independent of this query as well as
     * its fitted motif. Matching the same Library original again must never
     * manufacture held transfer. */
    private fun topicIndependent(db:SQLiteDatabase,scope:String,id:String,pin:JSONObject,signal:CancellationSignal):Boolean{
        val args=arrayOf(scope,id)
        for((column,key) in listOf("group_key" to "group","raster" to "raster","location" to "location","feature_digest" to "projectionDigest")){
            if(db.rawQuery("SELECT 1 FROM nx_ordinary_motif_support WHERE scope=? AND id=? AND $column=?",
                    args+pin.getString(key),signal).use{it.moveToFirst()})return false
        }
        if(db.rawQuery("""SELECT 1 FROM nx_ordinary_motif_support s JOIN $TABLE r ON r.scope=s.scope AND r.image=s.image
            WHERE s.scope=? AND s.id=? AND r.sha=?""",args+pin.getString("source"),signal).use{it.moveToFirst()})return false
        val hash=pin.optString("perceptualHash")
        if(hash.isEmpty())return true
        return db.rawQuery("""SELECT f.perceptual_hash FROM nx_ordinary_motif_support s JOIN $TABLE r ON r.scope=s.scope AND r.image=s.image
            JOIN fusion_image_fingerprints f ON f.image_id=r.image AND f.sha256=r.sha
            WHERE s.scope=? AND s.id=? AND length(f.perceptual_hash)=?""",args+hash.length.toString(),signal).use{r->
            while(r.moveToNext()){
                signal.throwIfCanceled();val other=r.getString(0).lowercase()
                if(other.length==hash.length&&other.all{it in '0'..'9'||it in 'a'..'f'}&&
                    hash.indices.sumOf{i->Integer.bitCount(hash[i].digitToInt(16) xor other[i].digitToInt(16))}<=4)return@use false
            }
            true
        }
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
        val pin=sourcePin(sha,group,rs,location(originalLocation),projection,"query",perceptual(db,src.imageId,sha))
        val candidates=motifCandidates(db,scope,bands(projection),true,p.digest("query:"+sha)).asSequence().mapNotNull{motif(db,scope,it)}
            .filter{m->m.heldPin?.let{disjoint(pin,it)}==true&&current(db,ref,m,true)}.take(32).toList()
        val hits=mutableListOf<JSONObject>()
        val identityVotes=mutableListOf<JSONObject>()
        for(batch in permittedMotifs(c,candidates,signal).chunked(16)){
            signal.throwIfCanceled()
            for(hit in observe(native,revision,p.copy(pin).put("projection",projection),"query",batch).hits){
                val m=batch.single{it.id==hit.getString("id")}
                if(current(db,ref,m,true)){
                    val row=p.copy(hit).put("heldSource",m.heldPin!!.getString("source"))
                        .put("heldTransferObserved",true).put("semanticLabelEstablished",false)
                    try{
                        identityVotes.addAll(identityContrasts(c,db,ref,m,pin,signal))
                        cachedTopics(db,scope,m.id)?.takeIf{it.length()>0}?.let{topics->
                            row.put("associatedPublicationTopics",topics)
                            if(topicIndependent(db,scope,m.id,pin,signal)) for(topic in rows(topics)){
                                identityVotes.add(JSONObject().put("alias",topic.getString("topic")).put("motif",m.id)
                                    .put("studyLogLikelihoodRatio",topic.getDouble("studySmoothedLogLift"))
                                    .put("basis","held-publication-topic-contrast").put("association",topic)
                                    .put("heldUsedByFit",false).put("confidenceCalibrated",false).put("canonicalWrite",false))
                            }
                        }
                    }
                    catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled()}
                    hits.add(row)
                }
            }
        }
        val strongest=hits.groupBy{it.getInt("region")}.values.mapNotNull{it.maxByOrNull{r->r.getDouble("margin")}}
        if(strongest.isEmpty())return@use null
        JSONObject().put("schema","nexus.core-ordinary-motif-evidence/1").put("source",sha).put("bytes",bytes)
            .put("producer",ref.edition).put("observations",JSONArray(strongest)).put("identityRetrievalVotes",JSONArray(identityVotes)).put("retrievalComplete",false)
            .put("provisionalOnly",true).put("semanticLabelEstablished",false).put("independentlyCalibrated",false)
            .put("subjectIdentityEstablished",false).put("canonicalWrite",false).put("automaticFilingAuthority",false)
    }
}
