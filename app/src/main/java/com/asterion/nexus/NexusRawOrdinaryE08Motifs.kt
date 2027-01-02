package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.CancellationSignal
import java.io.File
import android.os.OperationCanceledException
import com.ailm.android.runtime.LocalDatabase
import com.ailm.android.runtime.StandaloneRuntime
import com.ailm.android.runtime.exactReviewSourceRevision
import org.json.JSONArray
import org.json.JSONObject

/**
 * First-use E08 uses the very same unsupervised native motif fitting and
 * held observation as mature E08, but from a frozen acquired raw pyramid.
 * Its ordinary Library input is a pointer to an existing signed training
 * overview, not another original download or labelled/semantic curriculum.
 * Raw and qualified region feature spaces are NEVER mixed.
 */
internal object NexusRawOrdinaryE08Motifs {
    private val p=NexusCorpusProtocol
    private val common=NexusOrdinaryE08Motifs
    private fun rows(a:JSONArray)=List(a.length(),a::getJSONObject)
    private fun exists(db:SQLiteDatabase)=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_e08_raw_motif_sample'",null).use{it.moveToFirst()}
    private fun extensionTables(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_raw_reserved_overview(scope TEXT NOT NULL,image INTEGER NOT NULL,
            sha TEXT NOT NULL,revision TEXT NOT NULL,digest TEXT NOT NULL,overview TEXT NOT NULL,PRIMARY KEY(scope,image)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_raw_legacy_fingerprint(scope TEXT NOT NULL,basis TEXT NOT NULL,image INTEGER NOT NULL,
            projection_digest TEXT NOT NULL,hash TEXT NOT NULL,PRIMARY KEY(scope,basis,image)) WITHOUT ROWID""")
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_e08_raw_legacy_fingerprint_cursor(scope TEXT NOT NULL,basis TEXT NOT NULL,after_image INTEGER NOT NULL,PRIMARY KEY(scope,basis)) WITHOUT ROWID")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_raw_reserved_by_sha ON nx_e08_raw_reserved_overview(scope,sha)")
        db.execSQL("CREATE TABLE IF NOT EXISTS nx_e08_raw_basis_maintenance(scope TEXT PRIMARY KEY,after_basis TEXT NOT NULL)")
    }
    private fun ensureExtensions(db:SQLiteDatabase){
        if(!db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='nx_e08_raw_legacy_fingerprint'",null).use{it.moveToFirst()})extensionTables(db)
    }
    private fun install(db:SQLiteDatabase){
        extensionTables(db)
        if(exists(db)){
            db.execSQL("CREATE TABLE IF NOT EXISTS nx_e08_raw_motif_recovery(scope TEXT PRIMARY KEY,after_image INTEGER NOT NULL)")
            installAssociations(db)
            return
        }
        db.beginTransactionNonExclusive();try{
            db.execSQL("CREATE TABLE IF NOT EXISTS nx_e08_raw_motif_recovery(scope TEXT PRIMARY KEY,after_image INTEGER NOT NULL)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_raw_motif_sample(scope TEXT NOT NULL,image INTEGER NOT NULL,sha TEXT NOT NULL,bytes INTEGER NOT NULL,
                revision TEXT NOT NULL,job TEXT NOT NULL,request_sha TEXT NOT NULL,PRIMARY KEY(scope,image)) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_raw_motif_basis(scope TEXT NOT NULL,basis TEXT NOT NULL,head TEXT NOT NULL,
                frontier INTEGER NOT NULL DEFAULT 0,created INTEGER NOT NULL,PRIMARY KEY(scope,basis)) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_raw_motif_pending(scope TEXT NOT NULL,basis TEXT NOT NULL,image INTEGER NOT NULL,
                due INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,basis,image)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_raw_motif_due ON nx_e08_raw_motif_pending(scope,basis,due,image)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_raw_motif_projection(scope TEXT NOT NULL,basis TEXT NOT NULL,image INTEGER NOT NULL,
                pin TEXT NOT NULL,projection TEXT NOT NULL,job TEXT NOT NULL,done INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(scope,basis,image)) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_raw_motif_source_band(scope TEXT NOT NULL,basis TEXT NOT NULL,partition TEXT NOT NULL,
                band INTEGER NOT NULL,bucket INTEGER NOT NULL,image INTEGER NOT NULL,PRIMARY KEY(scope,basis,partition,band,bucket,image)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_raw_motif_source_image ON nx_e08_raw_motif_source_band(scope,basis,image)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_raw_motif(scope TEXT NOT NULL,basis TEXT NOT NULL,id TEXT NOT NULL,model TEXT NOT NULL,
                a INTEGER NOT NULL,z INTEGER NOT NULL,held INTEGER,held_pin TEXT,held_match TEXT,PRIMARY KEY(scope,basis,id)) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_raw_motif_band(scope TEXT NOT NULL,basis TEXT NOT NULL,band INTEGER NOT NULL,bucket INTEGER NOT NULL,id TEXT NOT NULL,
                PRIMARY KEY(scope,basis,band,bucket,id)) WITHOUT ROWID""")
            db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_raw_motif_band_id ON nx_e08_raw_motif_band(scope,basis,id)")
            for(column in listOf("a","z","held"))db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_raw_motif_fit_$column ON nx_e08_raw_motif(scope,basis,$column)")
            installAssociations(db)
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private fun installAssociations(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_raw_contrast(scope TEXT NOT NULL,basis TEXT NOT NULL,id TEXT NOT NULL,image INTEGER NOT NULL,
            pin_digest TEXT NOT NULL,partition TEXT NOT NULL,matched INTEGER NOT NULL,source_group TEXT NOT NULL,raster TEXT NOT NULL,
            location TEXT NOT NULL,feature_digest TEXT NOT NULL,PRIMARY KEY(scope,basis,id,image)) WITHOUT ROWID""")
        for(col in listOf("source_group","raster","location","feature_digest"))
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS nx_e08_raw_contrast_$col ON nx_e08_raw_contrast(scope,basis,id,$col)")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_raw_contrast_image ON nx_e08_raw_contrast(scope,basis,image)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_raw_contrast_frontier(scope TEXT NOT NULL,basis TEXT NOT NULL,
            after_image INTEGER NOT NULL,PRIMARY KEY(scope,basis)) WITHOUT ROWID""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_raw_contrast_retry(scope TEXT NOT NULL,basis TEXT NOT NULL,
            image INTEGER NOT NULL,due INTEGER NOT NULL,PRIMARY KEY(scope,basis,image)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_raw_contrast_retry_due ON nx_e08_raw_contrast_retry(scope,basis,due,image)")
        // A newly independently qualified raw motif can learn from the
        // already acquired earlier source projections. No full-original
        // replay, and no one-time source frontier that permanently misses
        // knowledge created later.
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_raw_mode_contrast_work(scope TEXT NOT NULL,basis TEXT NOT NULL,id TEXT NOT NULL,
            after_image INTEGER NOT NULL DEFAULT 0,ceiling INTEGER NOT NULL DEFAULT -1,due INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(scope,basis,id)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_raw_mode_contrast_due ON nx_e08_raw_mode_contrast_work(scope,basis,due,id)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nx_e08_raw_mode_seed(scope TEXT NOT NULL,basis TEXT NOT NULL,
            after_id TEXT NOT NULL DEFAULT '',complete INTEGER NOT NULL DEFAULT 0,turn INTEGER NOT NULL DEFAULT 0,
            PRIMARY KEY(scope,basis)) WITHOUT ROWID""")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_e08_raw_new_mode_contrast AFTER UPDATE OF held ON nx_e08_raw_motif
            WHEN OLD.held IS NULL AND NEW.held IS NOT NULL BEGIN
            INSERT OR IGNORE INTO nx_e08_raw_mode_contrast_work(scope,basis,id,due) VALUES(NEW.scope,NEW.basis,NEW.id,CAST(strftime('%s','now') AS INTEGER)*1000); END""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_e08_raw_motif_partition_image ON nx_e08_raw_motif_source_band(scope,basis,partition,image)")

        // No source labels are copied or guessed. Current exact source
        // publisher and explicit owner evidence are resolved on use.
    }
    data class Sample(val image:Int,val sha:String,val bytes:Long,val revision:String,val job:String,val request:String)
    /** A pointer is enrolled only by the actual raw curriculum. The native
     * sample and original/pixel digests will be reopened before it is used. */
    @Synchronized fun enroll(c:Context,scope:String,image:Int,sha:String,bytes:Long,revision:String,job:String,request:String){
        require(image>0&&bytes>0&&listOf(scope,sha,revision,request).all(p.sha::matches)&&p.uuid.matches(job))
        LocalDatabase(c).use{local->
            val db=local.writableDatabase;install(db)
            val s=Sample(image,sha,bytes,revision,job,request)
            if(!current(s)||sample(db,scope,image)==s)return@use
            db.beginTransactionNonExclusive();try{
                db.execSQL("INSERT OR REPLACE INTO nx_e08_raw_motif_sample VALUES(?,?,?,?,?,?,?)",arrayOf(scope,image,sha,bytes,revision,job,request))
                db.execSQL("""INSERT OR REPLACE INTO nx_e08_raw_motif_pending(scope,basis,image,due)
                    SELECT scope,basis,?,0 FROM nx_e08_raw_motif_basis WHERE scope=?""",arrayOf(image,scope))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    /** Holdout images are measured once from the already verified staged
     * original, but never passed to the raw encoder optimizer. Keep only the
     * compact overview and its exact original/locator custody. The ordinary
     * learning worker later projects it with a frozen checkpoint. */
    @Synchronized fun enrollReserved(c:Context,scope:String,image:Int,sha:String,bytes:Long,revision:String,file:File,signal:CancellationSignal){
        require(image>0&&bytes>0&&listOf(scope,sha,revision).all(p.sha::matches))
        signal.throwIfCanceled();require(file.length()==bytes)
        val (w,h)=NexusE08VisualSamples.extent(file,signal)
        val rgb=NexusE08VisualSamples.aperture(file,w,h,NexusE08VisualApertures.Rect(0,0,w,h))
        signal.throwIfCanceled();require(NexusOriginalStore.matches(file,bytes,sha){signal.throwIfCanceled()})
        val pixel=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(rgb))
        val overview=JSONObject().put("source",sha).put("pixelSha256",pixel).put("extent",JSONArray(listOf(h,w)))
            .put("overviewRgb",p.hex(rgb))
        val digest=p.digest(overview);val s=Sample(image,sha,bytes,revision,"exact-reserved-overview",digest)
        LocalDatabase(c).use{local->
            val db=local.writableDatabase;install(db);require(current(s))
            db.beginTransactionNonExclusive();try{
                db.execSQL("INSERT OR REPLACE INTO nx_e08_raw_reserved_overview VALUES(?,?,?,?,?,?)",arrayOf(scope,image,sha,revision,digest,overview.toString()))
                db.execSQL("INSERT OR REPLACE INTO nx_e08_raw_motif_sample VALUES(?,?,?,?,?,?,?)",arrayOf(scope,image,sha,bytes,revision,s.job,digest))
                db.execSQL("""INSERT OR REPLACE INTO nx_e08_raw_motif_pending(scope,basis,image,due)
                    SELECT scope,basis,?,0 FROM nx_e08_raw_motif_basis WHERE scope=?""",arrayOf(image,scope))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    private fun reservedOverview(db:SQLiteDatabase,scope:String,s:Sample):JSONObject?=db.rawQuery(
        "SELECT overview,digest FROM nx_e08_raw_reserved_overview WHERE scope=? AND image=? AND sha=? AND revision=?",
        arrayOf(scope,s.image.toString(),s.sha,s.revision)).use{r->
        if(!r.moveToFirst()||r.getString(1)!=s.request)null else JSONObject(r.getString(0)).takeIf{p.digest(it)==s.request&&it.optString("source")==s.sha}
    }
    private fun sample(db:SQLiteDatabase,scope:String,image:Int):Sample?=db.rawQuery(
        "SELECT sha,bytes,revision,job,request_sha FROM nx_e08_raw_motif_sample WHERE scope=? AND image=?",arrayOf(scope,image.toString())).use{r->
        if(r.moveToFirst())Sample(image,r.getString(0),r.getLong(1),r.getString(2),r.getString(3),r.getString(4))else null
    }
    private fun current(s:Sample):Boolean{
        val live=StandaloneRuntime.nexusRatingSource(s.image)?:return false
        return StandaloneRuntime.e08RawSampleCurrent(s.image,s.sha,s.bytes)&&
            (p.digest(s.image.toString()+":"+live.toString())==s.revision||
                live.sha256==s.sha&&p.digest(s.image.toString()+":"+live.copy(sha256=null).toString())==s.revision)
    }
    private fun permitted(c:Context,roots:Set<String>,signal:CancellationSignal)=try{
        NexusVisualLessonVault.enforceBoundaries(c,roots,emptySet(),signal)
        NexusCreatorPersonalVault.enforceBoundaries(c,roots,emptySet(),signal);true
    }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();false}
    private fun basis(head:JSONObject)=p.digest(head.getString("requestSha256")+":"+head.getString("checkpointSha256"))
    private data class Basis(val key:String,val head:JSONObject,val frontier:Int)
    private fun banks(db:SQLiteDatabase,scope:String)=db.rawQuery("SELECT basis,head,frontier FROM nx_e08_raw_motif_basis WHERE scope=? ORDER BY created DESC,basis",
        arrayOf(scope)).use{r->buildList{while(r.moveToNext())add(Basis(r.getString(0),JSONObject(r.getString(1)),r.getInt(2)))}}
    /** Only legacy missing sample pointers need a single exact Library
     * overview recovery. This scan reads roster metadata, not media.
     * New ordinary Train sources enrol their already acquired samples. */
    private fun recoverRoster(c:Context,db:SQLiteDatabase,scope:String):Boolean{
        if(!NexusE08VisualTraining.ordinaryRawComplete(c))return false
        val after=db.rawQuery("SELECT after_image FROM nx_e08_raw_motif_recovery WHERE scope=?",arrayOf(scope)).use{r->if(r.moveToFirst())r.getInt(0)else 0}
        if(after<0)return false
        val page=StandaloneRuntime.e08RawVerifiedPage(after,NexusE08VisualTraining.ordinaryRawAccount(c),128)
        db.beginTransactionNonExclusive();try{
            for(source in page.originals){
                if(sample(db,scope,source.imageId)!=null)continue
                val live=StandaloneRuntime.nexusRatingSource(source.imageId)?:continue
                if(!StandaloneRuntime.e08SemanticOriginalCurrent(source))continue
                val revision=p.digest(source.imageId.toString()+":"+live.toString())
                // A verified relocation of the same original preserves its
                // reserved measured view. Do not fetch a second original
                // merely because the Gallery identifier changed.
                val retained=db.rawQuery("SELECT overview,digest FROM nx_e08_raw_reserved_overview WHERE scope=? AND sha=? ORDER BY image LIMIT 1",
                    arrayOf(scope,source.sha)).use{r->if(!r.moveToFirst())null else JSONObject(r.getString(0)).takeIf{it.optString("source")==source.sha&&p.digest(it)==r.getString(1)}?.let{it to r.getString(1)}}
                if(retained!=null){
                    db.execSQL("INSERT OR REPLACE INTO nx_e08_raw_reserved_overview VALUES(?,?,?,?,?,?)",
                        arrayOf(scope,source.imageId,source.sha,revision,retained.second,retained.first.toString()))
                }
                db.execSQL("INSERT OR IGNORE INTO nx_e08_raw_motif_sample VALUES(?,?,?,?,?,?,?)",arrayOf(scope,source.imageId,source.sha,source.bytes,
                    revision,if(retained==null)"exact-library-recovery" else "exact-reserved-overview",retained?.second?:source.sha))
                db.execSQL("""INSERT OR IGNORE INTO nx_e08_raw_motif_pending(scope,basis,image)
                    SELECT scope,basis,? FROM nx_e08_raw_motif_basis WHERE scope=?""",arrayOf(source.imageId,scope))
            }
            db.execSQL("INSERT OR REPLACE INTO nx_e08_raw_motif_recovery VALUES(?,?)",arrayOf(scope,if(page.complete)-1 else page.after))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return !page.complete||page.originals.isNotEmpty()
    }
    private fun select(c:Context,db:SQLiteDatabase,scope:String):Basis?{
        val current=NexusE08VisualTraining.head(c)?:return null
        val existing=banks(db,scope).filter{b->NexusCreatorTraining.ordinaryRawHeadPresent(c,b.head)}
        // Freeze one exact raw checkpoint during the ongoing Library
        // curriculum. Never compare a vector from one evolving encoder with
        // a different checkpoint. When the visual pass completes we may
        // learn a new bank; the valid earlier bank is not overwritten.
        val head=existing.firstOrNull()?.takeUnless{NexusE08VisualTraining.ordinaryRawComplete(c)&&it.key!=basis(current)}
        if(head!=null)return head
        val key=basis(current)
        db.execSQL("INSERT OR IGNORE INTO nx_e08_raw_motif_basis(scope,basis,head,created) VALUES(?,?,?,?)",
            arrayOf(scope,key,current.toString(),System.currentTimeMillis()))
        return banks(db,scope).first{it.key==key}
    }
    private fun seed(db:SQLiteDatabase,scope:String,b:Basis){
        if(b.frontier<0)return
        val added=db.rawQuery("SELECT image FROM nx_e08_raw_motif_sample WHERE scope=? AND image>? ORDER BY image LIMIT 128",
            arrayOf(scope,b.frontier.toString())).use{r->buildList{while(r.moveToNext())add(r.getInt(0))}}
        db.beginTransactionNonExclusive();try{
            for(image in added)db.execSQL("INSERT OR IGNORE INTO nx_e08_raw_motif_pending(scope,basis,image) VALUES(?,?,?)",arrayOf(scope,b.key,image))
            db.execSQL("UPDATE nx_e08_raw_motif_basis SET frontier=? WHERE scope=? AND basis=?",arrayOf(added.lastOrNull()?:-1,scope,b.key))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    private fun held(group:String)=p.digest("e08-ordinary-local-holdout/1:$group").substring(0,8).toLong(16)%4==0L
    private fun locator(live:StandaloneRuntime.NexusRatingSource)=p.digest(
        if(live.account!=null&&live.remoteId!=null)"remote:${live.account}:${live.remoteId}"else "locator:${live.uri}")
    private fun pin(s:Sample,overview:JSONObject,projection:JSONObject):JSONObject{
        val group=StandaloneRuntime.e08ReviewSourceFamily(s.sha)
        val live=checkNotNull(StandaloneRuntime.nexusRatingSource(s.image))
        return JSONObject().put("source",s.sha).put("group",group).put("raster",p.digest("raw-sampled-view:"+overview.getString("pixelSha256")))
            .put("location",locator(live)).put("projectionDigest",p.digest(projection)).put("partition",if(held(group))"held" else "study")
            .put("perceptualHash",NexusE08RawRasterFingerprint.fromHex(overview.getString("overviewRgb")))
    }
    private data class Projection(val sample:Sample,val pin:JSONObject,val value:JSONObject,val done:Boolean){
        fun wire()=p.copy(pin).put("projection",value)
    }
    private fun projection(db:SQLiteDatabase,scope:String,basis:String,id:Int):Projection?{
        val s=sample(db,scope,id)?:return null
        val result=db.rawQuery("SELECT pin,projection,job,done FROM nx_e08_raw_motif_projection WHERE scope=? AND basis=? AND image=?",
            arrayOf(scope,basis,id.toString())).use{r->
            if(!r.moveToFirst()||r.getString(2)!=s.job)null else Projection(s,JSONObject(r.getString(0)),JSONObject(r.getString(1)),r.getInt(3)!=0)
        }?:return null
        return result.takeIf{current(s)&&it.pin.getString("source")==s.sha&&
            it.pin.getString("group")==StandaloneRuntime.e08ReviewSourceFamily(s.sha)&&
            StandaloneRuntime.nexusRatingSource(s.image)?.let{live->it.pin.getString("location")==locator(live)}==true&&
            it.pin.getString("projectionDigest")==p.digest(it.value)&&common.validProjection(it.value)}
    }
    private fun semanticSource(db:SQLiteDatabase,scope:String,basis:String,id:Int):NexusE08OrdinarySemantic.Source?=
        projection(db,scope,basis,id)?.let{source->
            val exact=p.copy(source.pin)
            if(!exact.has("perceptualHash"))db.rawQuery("SELECT hash FROM nx_e08_raw_legacy_fingerprint WHERE scope=? AND basis=? AND image=? AND projection_digest=?",
                arrayOf(scope,basis,id.toString(),exact.getString("projectionDigest"))).use{r->if(r.moveToFirst())exact.put("perceptualHash",r.getString(0))}
            NexusE08OrdinarySemantic.Source(source.sample.image,source.sample.sha,source.sample.bytes,exact,source.value)
        }
    /** Recover near-raster custody from already-retained exact curriculum
     * samples without downloading originals or replacing the old numerical
     * raw motif bank. Only affected weak semantic contributors requalify.
     * An inaccessible historical pixel sample stays unknown. */
    private fun recoverLegacyFingerprints(c:Context,db:SQLiteDatabase,scope:String,b:Basis,signal:CancellationSignal):Boolean{
        val after=db.rawQuery("SELECT after_image FROM nx_e08_raw_legacy_fingerprint_cursor WHERE scope=? AND basis=?",arrayOf(scope,b.key))
            .use{if(it.moveToFirst())it.getInt(0)else 0}
        if(after<0)return false
        val page=db.rawQuery("SELECT image,pin,job FROM nx_e08_raw_motif_projection WHERE scope=? AND basis=? AND image>? ORDER BY image LIMIT 8",
            arrayOf(scope,b.key,after.toString()),signal).use{r->buildList{while(r.moveToNext())add(Triple(r.getInt(0),JSONObject(r.getString(1)),r.getString(2)))}}
        for((image,pin,job) in page){
            signal.throwIfCanceled()
            if(!pin.has("perceptualHash")&&p.uuid.matches(job)){
                val s=sample(db,scope,image)
                if(s!=null&&s.job==job&&current(s)){
                    val overview=try{NexusCreatorTraining.ordinaryRawOverview(c,job,s.request,s.sha,signal)}
                        catch(cancel:OperationCanceledException){throw cancel}catch(failure:Exception){
                            signal.throwIfCanceled();if(NexusResidentBudget.retryablePressure(failure))throw failure;null}
                    if(overview!=null&&p.digest("raw-sampled-view:"+overview.getString("pixelSha256"))==pin.getString("raster")&&sample(db,scope,image)==s){
                        val hash=NexusE08RawRasterFingerprint.fromHex(overview.getString("overviewRgb"))
                        db.beginTransactionNonExclusive();try{
                            db.execSQL("INSERT OR REPLACE INTO nx_e08_raw_legacy_fingerprint VALUES(?,?,?,?,?)",
                                arrayOf(scope,b.key,image,pin.getString("projectionDigest"),hash))
                            NexusE08OrdinarySemantic.install(db)
                            db.execSQL("INSERT OR REPLACE INTO nx_e08_semantic_pending(scope,basis,image,due) VALUES(?,?,?,0)",arrayOf(scope,b.key,image))
                            db.setTransactionSuccessful()
                        }finally{db.endTransaction()}
                    }
                }
            }
            db.execSQL("INSERT OR REPLACE INTO nx_e08_raw_legacy_fingerprint_cursor VALUES(?,?,?)",arrayOf(scope,b.key,image))
        }
        if(page.isEmpty())db.execSQL("INSERT OR REPLACE INTO nx_e08_raw_legacy_fingerprint_cursor VALUES(?,?,-1)",arrayOf(scope,b.key))
        return page.isNotEmpty()
    }
    private fun remove(db:SQLiteDatabase,scope:String,basis:String,image:Int){
        db.execSQL("""DELETE FROM nx_e08_raw_contrast WHERE scope=? AND basis=? AND (image=? OR id IN
            (SELECT id FROM nx_e08_raw_motif WHERE scope=? AND basis=? AND (a=? OR z=? OR held=?)))""",
            arrayOf(scope,basis,image,scope,basis,image,image,image))
        db.execSQL("""DELETE FROM nx_e08_raw_motif_band WHERE scope=? AND basis=? AND id IN (
            SELECT id FROM nx_e08_raw_motif WHERE scope=? AND basis=? AND (a=? OR z=?))""",arrayOf(scope,basis,scope,basis,image,image))
        db.execSQL("DELETE FROM nx_e08_raw_motif WHERE scope=? AND basis=? AND (a=? OR z=?)",arrayOf(scope,basis,image,image))
        db.execSQL("UPDATE nx_e08_raw_motif SET held=NULL,held_pin=NULL,held_match=NULL WHERE scope=? AND basis=? AND held=?",arrayOf(scope,basis,image))
        db.execSQL("DELETE FROM nx_e08_raw_motif_source_band WHERE scope=? AND basis=? AND image=?",arrayOf(scope,basis,image))
        db.execSQL("DELETE FROM nx_e08_raw_motif_projection WHERE scope=? AND basis=? AND image=?",arrayOf(scope,basis,image))
        db.execSQL("DELETE FROM nx_e08_raw_legacy_fingerprint WHERE scope=? AND basis=? AND image=?",arrayOf(scope,basis,image))
    }
    private fun candidates(db:SQLiteDatabase,scope:String,basis:String,partition:String,buckets:Set<Pair<Int,Int>>,pivot:Int):List<Int>{
        val ranks=hashMapOf<Int,Int>()
        for((band,bucket) in buckets){
            val args=arrayOf(scope,basis,partition,band.toString(),bucket.toString(),pivot.toString())
            var n=0
            db.rawQuery("""SELECT image FROM nx_e08_raw_motif_source_band WHERE scope=? AND basis=? AND partition=? AND band=? AND bucket=? AND image>=?
                ORDER BY image LIMIT 8""",args).use{r->while(r.moveToNext()){n++;val id=r.getInt(0);ranks[id]=(ranks[id]?:0)+1}}
            if(n<8)db.rawQuery("""SELECT image FROM nx_e08_raw_motif_source_band WHERE scope=? AND basis=? AND partition=? AND band=? AND bucket=? AND image<?
                ORDER BY image LIMIT ?""",args+(8-n).toString()).use{r->while(r.moveToNext()){val id=r.getInt(0);ranks[id]=(ranks[id]?:0)+1}}
        }
        return ranks.entries.sortedWith(compareByDescending<Map.Entry<Int,Int>>{it.value}.thenBy{it.key}).map{it.key}
    }
    private data class Mode(val id:String,val model:JSONObject,val a:Int,val z:Int,val held:Int?,val heldPin:JSONObject?,val heldMatch:JSONObject?){
        fun wire()=JSONObject().put("id",id).put("model",model)
    }
    private fun mode(db:SQLiteDatabase,scope:String,basis:String,id:String):Mode?=db.rawQuery(
        "SELECT model,a,z,held,held_pin,held_match FROM nx_e08_raw_motif WHERE scope=? AND basis=? AND id=?",arrayOf(scope,basis,id)).use{r->
        if(!r.moveToFirst())null else Mode(id,JSONObject(r.getString(0)),r.getInt(1),r.getInt(2),if(r.isNull(3))null else r.getInt(3),
            if(r.isNull(4))null else JSONObject(r.getString(4)),if(r.isNull(5))null else JSONObject(r.getString(5)))
    }
    private fun liveMode(c:Context,db:SQLiteDatabase,scope:String,basis:String,m:Mode,qualified:Boolean,signal:CancellationSignal):Boolean{
        val a=projection(db,scope,basis,m.a)?:return false
        val z=projection(db,scope,basis,m.z)?:return false
        val pins=rows(m.model.getJSONArray("fit"))
        if(!common.validModel(m.model)||p.digest(m.model)!=m.id||pins.size!=2||!p.same(pins[0],a.pin)||!p.same(pins[1],z.pin)||
            !common.disjoint(a.pin,z.pin))return false
        val roots=mutableSetOf(a.sample.sha,z.sample.sha)
        if(m.held==null)return !qualified&&permitted(c,roots,signal)
        val h=projection(db,scope,basis,m.held)?:return false
        roots.add(h.sample.sha)
        return m.heldPin?.let{p.same(it,h.pin)}==true&&common.disjoint(a.pin,h.pin)&&common.disjoint(z.pin,h.pin)&&
            common.validMatch(m.heldMatch,m.id)&&permitted(c,roots,signal)
    }
    private fun modes(db:SQLiteDatabase,scope:String,basis:String,buckets:Set<Pair<Int,Int>>,pivot:String,qualified:Boolean):List<String>{
        val ranks=hashMapOf<String,Int>();val only=if(qualified)" AND m.held IS NOT NULL"else ""
        for((band,bucket) in buckets){
            val args=arrayOf(scope,basis,band.toString(),bucket.toString(),pivot)
            var taken=0
            val base="""FROM nx_e08_raw_motif_band b JOIN nx_e08_raw_motif m ON m.scope=b.scope AND m.basis=b.basis AND m.id=b.id
                WHERE b.scope=? AND b.basis=? AND b.band=? AND b.bucket=? $only"""
            db.rawQuery("SELECT b.id $base AND b.id>=? ORDER BY b.id LIMIT 16",args).use{r->
                while(r.moveToNext()){taken++;val id=r.getString(0);ranks[id]=(ranks[id]?:0)+1}}
            if(taken<16)db.rawQuery("SELECT b.id $base AND b.id<? ORDER BY b.id LIMIT ?",args+(16-taken).toString()).use{r->
                while(r.moveToNext()){val id=r.getString(0);ranks[id]=(ranks[id]?:0)+1}}
        }
        return ranks.entries.sortedWith(compareByDescending<Map.Entry<String,Int>>{it.value}.thenBy{it.key}).map{it.key}
    }
    private fun queryPages(db:SQLiteDatabase,scope:String,basis:String,buckets:Set<Pair<Int,Int>>,
                           signal:CancellationSignal):Sequence<List<String>> = sequence{
        val high=db.rawQuery("SELECT MAX(id) FROM nx_e08_raw_motif WHERE scope=? AND basis=? AND held IS NOT NULL",
            arrayOf(scope,basis),signal).use{if(it.moveToFirst())it.getString(0)else null}?:return@sequence
        yieldAll(common.mergeIndexedLocalityPages(buckets,signal){key,after,window->
            db.rawQuery("""SELECT b.id FROM nx_e08_raw_motif_band b JOIN nx_e08_raw_motif m
                ON m.scope=b.scope AND m.basis=b.basis AND m.id=b.id
                WHERE b.scope=? AND b.basis=? AND b.band=? AND b.bucket=? AND b.id>? AND b.id<=? AND m.held IS NOT NULL
                ORDER BY b.id LIMIT ?""",arrayOf(scope,basis,key.first.toString(),key.second.toString(),after,high,window.toString()),signal)
                .use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
        })
    }
    private fun run(c:Context,b:Basis,operation:String,originals:JSONArray,signal:CancellationSignal,extra:(JSONObject)->Unit={}):JSONObject{
        val payload=JSONObject().put("schema","asterion.e08-raw-ordinary-$operation/1").put("canonicalWrite",false).put("originals",originals)
        extra(payload)
        return NexusCreatorTraining.rawRecognitionApertures(c,b.head,payload,signal).also{
            require(it.getString("rawCheckpointSha256")==b.head.getString("checkpointSha256")&&it.get("heldEncoderUnseenEstablished")==false)
        }
    }
    private fun fitSemantic(c:Context,b:Basis,concept:String,pages:List<JSONObject>,prior:List<JSONObject>,prepare:(JSONObject)->JSONObject,signal:CancellationSignal):JSONObject{
        val payload=JSONObject().put("schema","asterion.e08-raw-ordinary-semantic-paged-fit/1").put("canonicalWrite",false)
            .put("concept",concept).put("originals",JSONArray()).put("allowImageScope",
                NexusCoreRecognitionNative(c).ordinarySemanticScope(concept,signal)=="image")
        if(prior.isNotEmpty())payload.put("priorModels",JSONArray(prior))
        // Request the spatially contextual candidate family on ordinary
        // autonomous fitting, not a separate user-labelled curriculum.
        // Retain the old appearance-only productive path when the additional
        // representation exceeds an actual current device grant.
        fun fit(context:Boolean,discriminative:Boolean,relative:Boolean)=NexusCreatorTraining.rawRecognitionApertures(c,b.head,payload.put("allowContextScope",context).put("allowDiscriminativeFit",discriminative).put("allowRegionalContrast",relative).put("allowDensityStudy",discriminative&&NexusInitiativePower.intensiveReady(c)),signal,pages=pages,preparePage=prepare).also{
            require(it.getString("rawCheckpointSha256")==b.head.getString("checkpointSha256")&&it.get("heldEncoderUnseenEstablished")==false)
        }.getJSONObject("ordinarySemantic")
        // The newest fit adds measured region-relative features and
        // separately balanced/residual study. On a real grant refusal try
        // the previous full discriminative fit, then contextual and finally
        // original directions, without shrinking/restreaming the source.
        return try{fit(true,true,true)}catch(cancel:OperationCanceledException){throw cancel}catch(failure:Exception){
            signal.throwIfCanceled()
            if(!NexusE08OrdinarySemantic.actualFitWindowRefusal(failure))throw failure
            try{fit(true,true,false)}catch(cancel:OperationCanceledException){throw cancel}catch(noRelative:Exception){
                signal.throwIfCanceled()
                if(!NexusE08OrdinarySemantic.actualFitWindowRefusal(noRelative))throw noRelative
                try{fit(true,false,false)}catch(cancel:OperationCanceledException){throw cancel}catch(fallback:Exception){
                    signal.throwIfCanceled()
                    if(!NexusE08OrdinarySemantic.actualFitWindowRefusal(fallback))throw fallback
                    fit(false,false,false)
                }
            }
        }
    }
    private data class Observed(val hits:List<JSONObject>,val tested:Set<String>)
    private fun observe(c:Context,b:Basis,source:JSONObject,phase:String,models:List<Mode>,signal:CancellationSignal):Observed{
        if(models.isEmpty())return Observed(emptyList(),emptySet())
        fun compare(batch:List<Mode>):Observed{
            if(batch.isEmpty())return Observed(emptyList(),emptySet())
            return try{
                val result=run(c,b,"observe",JSONArray().put(source),signal){
                    it.put("phase",phase).put("models",JSONArray(batch.map(Mode::wire)))
                }.getJSONObject("ordinaryMotifs")
                val tested=result.getJSONArray("compared").let{a->(0 until a.length()).map(a::getString).toSet()}
                val hits=rows(result.getJSONArray("matches"))
                require(result.get("canonicalWrite")==false&&tested.all{id->batch.any{it.id==id}}&&
                    hits.all{hit->hit.getString("id") in tested&&common.validMatch(hit,hit.getString("id"))})
                Observed(hits,tested)
            }catch(cancel:OperationCanceledException){throw cancel}
            catch(failure:Exception){
                signal.throwIfCanceled()
                // The exact same fitted modes survive a resource-bound
                // request split. No extra original reads or refitting.
                if(batch.size==1||failure.message?.let{it.contains("E_RESOURCE")||it.contains("E_BUDGET")}!=true)throw failure
                val middle=batch.size/2
                val a=compare(batch.subList(0,middle));val z=compare(batch.subList(middle,batch.size))
                Observed(a.hits+z.hits,a.tested+z.tested)
            }
        }
        return compare(models)
    }
    private fun qualify(c:Context,db:SQLiteDatabase,scope:String,b:Basis,h:Projection,models:List<Mode>,signal:CancellationSignal){
        require(h.pin.getString("partition")=="held"&&current(h.sample))
        val eligible=models.filter{it.held==null&&liveMode(c,db,scope,b.key,it,false,signal)}
        for(hit in observe(c,b,h.wire(),"held",eligible,signal).hits){
            val m=eligible.single{it.id==hit.getString("id")}
            require(common.validMatch(hit,m.id)&&current(h.sample)&&liveMode(c,db,scope,b.key,m,false,signal))
            db.execSQL("UPDATE nx_e08_raw_motif SET held=?,held_pin=?,held_match=? WHERE scope=? AND basis=? AND id=? AND held IS NULL",
                arrayOf(h.sample.image,h.pin.toString(),hit.toString(),scope,b.key,m.id))
        }
    }
    private fun independent(source:JSONObject,m:Mode):Boolean=
        rows(m.model.getJSONArray("fit")).all{common.disjoint(source,it)}&&m.heldPin?.let{common.disjoint(source,it)}==true
    private fun retainContrast(c:Context,db:SQLiteDatabase,scope:String,b:Basis,source:Projection,models:List<Mode>,
                               observed:Observed,signal:CancellationSignal){
        if(!current(source.sample))return
        val matched=observed.hits.map{it.getString("id")}.toSet()
        db.beginTransactionNonExclusive();try{
            for(id in observed.tested){
                signal.throwIfCanceled()
                val m=models.singleOrNull{it.id==id}?:continue
                if(!independent(source.pin,m)||!liveMode(c,db,scope,b.key,m,true,signal))continue
                db.execSQL("INSERT OR IGNORE INTO nx_e08_raw_contrast VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                    arrayOf(scope,b.key,id,source.sample.image,p.digest(source.pin),source.pin.getString("partition"),
                        if(id in matched)1 else 0,source.pin.getString("group"),source.pin.getString("raster"),
                        source.pin.getString("location"),source.pin.getString("projectionDigest")))
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    /** A bounded source-side study sweep reuses already acquired projections.
     * A deterministic additional control batch offers actual nonmatching
     * comparisons outside the similarity shortlist; absence of a match is
     * counted only when native inference explicitly tested that model. */
    private fun studyContrast(c:Context,db:SQLiteDatabase,scope:String,b:Basis,source:Projection,signal:CancellationSignal){
        val query=source.sample.sha
        val pivot=p.digest("raw-contrast:"+query)
        val nearby=modes(db,scope,b.key,common.bands(source.value),pivot,true).take(32)
        val control=db.rawQuery("""SELECT id FROM nx_e08_raw_motif WHERE scope=? AND basis=? AND held IS NOT NULL AND id>=?
            ORDER BY id LIMIT 8""",arrayOf(scope,b.key,pivot)).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
        val wrapped=if(control.size<8)db.rawQuery("""SELECT id FROM nx_e08_raw_motif WHERE scope=? AND basis=? AND held IS NOT NULL AND id<?
            ORDER BY id LIMIT ?""",arrayOf(scope,b.key,pivot,(8-control.size).toString())).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
            else emptyList()
        val selected=(nearby+control+wrapped).distinct().mapNotNull{mode(db,scope,b.key,it)}
            .filter{independent(source.pin,it)&&liveMode(c,db,scope,b.key,it,true,signal)&&
                !db.rawQuery("SELECT 1 FROM nx_e08_raw_contrast WHERE scope=? AND basis=? AND id=? AND image=? AND pin_digest=?",
                    arrayOf(scope,b.key,it.id,source.sample.image.toString(),p.digest(source.pin))).use{r->r.moveToFirst()}}
        if(selected.isNotEmpty())retainContrast(c,db,scope,b,source,selected,observe(c,b,source.wire(),source.pin.getString("partition"),selected,signal),signal)
    }
    private fun deferContrast(db:SQLiteDatabase,scope:String,basis:String,image:Int){
        db.execSQL("INSERT OR REPLACE INTO nx_e08_raw_contrast_retry VALUES(?,?,?,?)",
            arrayOf(scope,basis,image,System.currentTimeMillis()+30*60_000L))
    }
    private fun contrastBackfill(c:Context,db:SQLiteDatabase,scope:String,b:Basis,signal:CancellationSignal):Boolean{
        val after=db.rawQuery("SELECT after_image FROM nx_e08_raw_contrast_frontier WHERE scope=? AND basis=?",arrayOf(scope,b.key)).use{
            if(it.moveToFirst())it.getInt(0)else 0
        }
        val retry=db.rawQuery("SELECT image FROM nx_e08_raw_contrast_retry WHERE scope=? AND basis=? AND due<=? ORDER BY due,image LIMIT 1",
            arrayOf(scope,b.key,System.currentTimeMillis().toString())).use{if(it.moveToFirst())it.getInt(0)else null}
        val next=retry?:if(after<0)null else db.rawQuery("""SELECT image FROM nx_e08_raw_motif_projection WHERE scope=? AND basis=? AND done=1 AND image>?
            ORDER BY image LIMIT 1""",arrayOf(scope,b.key,after.toString())).use{if(it.moveToFirst())it.getInt(0)else null}
        if(next==null){
            if(after>=0)db.execSQL("INSERT OR REPLACE INTO nx_e08_raw_contrast_frontier VALUES(?,?,-1)",arrayOf(scope,b.key))
            return false
        }
        try{
            val source=projection(db,scope,b.key,next)
            if(source!=null&&permitted(c,setOf(source.sample.sha),signal)){NexusPhoneBudget.exclusive(c,signal){
                studyContrast(c,db,scope,b,source,signal)
            }}
            db.delete("nx_e08_raw_contrast_retry","scope=? AND basis=? AND image=?",arrayOf(scope,b.key,next.toString()))
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled();deferContrast(db,scope,b.key,next)}
        if(retry==null)db.execSQL("INSERT OR REPLACE INTO nx_e08_raw_contrast_frontier VALUES(?,?,?)",arrayOf(scope,b.key,next))
        return true
    }
    private fun seedOlderModes(db:SQLiteDatabase,scope:String,basis:String):Boolean{
        db.execSQL("INSERT OR IGNORE INTO nx_e08_raw_mode_seed(scope,basis) VALUES(?,?)",arrayOf(scope,basis))
        val state=db.rawQuery("SELECT after_id,complete FROM nx_e08_raw_mode_seed WHERE scope=? AND basis=?",arrayOf(scope,basis))
            .use{r->check(r.moveToFirst());r.getString(0) to (r.getInt(1)!=0)}
        if(state.second)return false
        val ids=db.rawQuery("""SELECT id FROM nx_e08_raw_motif WHERE scope=? AND basis=? AND held IS NOT NULL AND id>?
            ORDER BY id LIMIT 16""",arrayOf(scope,basis,state.first)).use{r->buildList{while(r.moveToNext())add(r.getString(0))}}
        db.beginTransactionNonExclusive();try{
            for(id in ids)db.execSQL("INSERT OR IGNORE INTO nx_e08_raw_mode_contrast_work(scope,basis,id,due) VALUES(?,?,?,?)",arrayOf(scope,basis,id,System.currentTimeMillis()))
            db.execSQL("UPDATE nx_e08_raw_mode_seed SET after_id=?,complete=? WHERE scope=? AND basis=?",
                arrayOf(ids.lastOrNull()?:state.first,if(ids.size<16)1 else 0,scope,basis))
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
        return true
    }
    private data class ModeBackfill(val id:String,val after:Int,val high:Int)
    private fun modeContrastBackfill(c:Context,db:SQLiteDatabase,scope:String,b:Basis,signal:CancellationSignal):Boolean{
        val seeded=seedOlderModes(db,scope,b.key)
        val work=db.rawQuery("""SELECT id,after_image,ceiling FROM nx_e08_raw_mode_contrast_work
            WHERE scope=? AND basis=? AND due<=? ORDER BY due,id LIMIT 1""",
            arrayOf(scope,b.key,System.currentTimeMillis().toString())).use{r->
            if(r.moveToFirst())ModeBackfill(r.getString(0),r.getInt(1),r.getInt(2))else null}?:return seeded
        val m=mode(db,scope,b.key,work.id)
        fun retire(){db.delete("nx_e08_raw_mode_contrast_work","scope=? AND basis=? AND id=?",arrayOf(scope,b.key,work.id))}
        if(m==null||m.held==null){retire();return true}
        if(!liveMode(c,db,scope,b.key,m,true,signal)){
            db.execSQL("UPDATE nx_e08_raw_mode_contrast_work SET due=? WHERE scope=? AND basis=? AND id=?",
                arrayOf(System.currentTimeMillis()+30L*60_000L,scope,b.key,work.id));return seeded
        }
        val high=if(work.high>=0)work.high else db.rawQuery("""SELECT COALESCE(MAX(image),0) FROM nx_e08_raw_motif_projection
            WHERE scope=? AND basis=? AND done=1""",arrayOf(scope,b.key)).use{r->r.moveToFirst();r.getInt(0)}
        if(work.high<0)db.execSQL("UPDATE nx_e08_raw_mode_contrast_work SET ceiling=? WHERE scope=? AND basis=? AND id=?",
            arrayOf(high,scope,b.key,work.id))
        val near=java.util.TreeSet<Int>()
        val keys=common.bands(m.model.getString("direction"))
        // Exact union of indexed related projections, one work page at a
        // time. Every prior related source up to the frozen frontier can be
        // reached, rather than permanently selecting eight per hash bucket.
        for(partition in listOf("held","study"))for((band,bucket) in keys){
            signal.throwIfCanceled()
            db.rawQuery("""SELECT image FROM nx_e08_raw_motif_source_band WHERE scope=? AND basis=? AND partition=?
                AND band=? AND bucket=? AND image>? AND image<=? ORDER BY image LIMIT 8""",
                arrayOf(scope,b.key,partition,band.toString(),bucket.toString(),work.after.toString(),high.toString()),signal)
                .use{r->while(r.moveToNext()){near.add(r.getInt(0));if(near.size>8)near.pollLast()}}
        }
        val controls=linkedSetOf<Int>()
        // A deterministic distributed comparison sample per locality page,
        // not a claimed census of all negative examples. Independent held
        // and study evidence use current actual partitions.
        if(high>0){
            val pivot=(p.digest("raw-mode-contrast:"+work.id+":"+work.after).substring(0,8).toLong(16)%high.toLong()+1L).toInt()
            for(partition in listOf("held","study")){
                val sampled=linkedSetOf<Int>()
                for((op,edge) in listOf(">=" to pivot,"<" to pivot)){
                    if(sampled.size>=3)break
                    db.rawQuery("""SELECT DISTINCT image FROM nx_e08_raw_motif_source_band
                        WHERE scope=? AND basis=? AND partition=? AND image $op ? AND image<=? ORDER BY image LIMIT ?""",
                        arrayOf(scope,b.key,partition,edge.toString(),high.toString(),(3-sampled.size).toString()),signal)
                        .use{r->while(r.moveToNext())sampled.add(r.getInt(0))}
                }
                controls.addAll(sampled)
            }
        }
        try{
            NexusPhoneBudget.exclusive(c,signal){
                for(id in (near+controls).distinct()){
                    signal.throwIfCanceled()
                    val source=projection(db,scope,b.key,id)?.takeIf{it.done}?:continue
                    if(!independent(source.pin,m)||!permitted(c,setOf(source.sample.sha),signal))continue
                    if(db.rawQuery("SELECT 1 FROM nx_e08_raw_contrast WHERE scope=? AND basis=? AND id=? AND image=? AND pin_digest=?",
                            arrayOf(scope,b.key,m.id,id.toString(),p.digest(source.pin))).use{it.moveToFirst()})continue
                    if(!liveMode(c,db,scope,b.key,m,true,signal))throw IllegalStateException("Exact contrast mode changed")
                    val observed=observe(c,b,source.wire(),source.pin.getString("partition"),listOf(m),signal)
                    retainContrast(c,db,scope,b,source,listOf(m),observed,signal)
                }
            }
            if(near.size<8)retire() else db.execSQL("UPDATE nx_e08_raw_mode_contrast_work SET after_image=?,due=? WHERE scope=? AND basis=? AND id=?",
                arrayOf(near.last(),System.currentTimeMillis(),scope,b.key,work.id))
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled();db.execSQL("UPDATE nx_e08_raw_mode_contrast_work SET due=? WHERE scope=? AND basis=? AND id=?",
            arrayOf(System.currentTimeMillis()+30L*60_000L,scope,b.key,work.id))}
        return true
    }
    /** Actual whole-source metadata, not local subject labels. Owner
     * evidence is a current explicitly resolved sole subject plus its exact
     * native association; absent tags/ownership never become a judgement. */
    private fun ownerIdentity(db:SQLiteDatabase,s:Sample):String?{
        val live=StandaloneRuntime.nexusRatingSource(s.image)?:return null
        val revision=exactReviewSourceRevision(s.image,live)?:return null
        return db.rawQuery("""SELECT n.character_id FROM fusion_native_series_membership n
            JOIN fusion_native_recognition_evidence e ON e.image_id=n.image_id AND e.source_revision=n.source_revision AND e.proof=n.proof
            WHERE n.image_id=? AND n.source_sha=? AND n.source_revision=? AND n.owner_confirmed=1
            AND NOT EXISTS(SELECT 1 FROM fusion_native_series_membership x WHERE x.image_id=n.image_id AND x.subject_index<>n.subject_index)
            AND NOT EXISTS(SELECT 1 FROM fusion_image_subjects x WHERE x.image_id=n.image_id AND
                (x.subject_index<>n.subject_index OR x.status NOT IN ('resolved','corrected','identified-inferred')))""",
            arrayOf(s.image.toString(),s.sha,revision)).use{r->
            if(!r.moveToFirst())null else r.getString(0).takeIf{it.matches(Regex("CH[0-9]+(?:-[0-9]+)?"))&&!r.moveToNext()}
        }?.substringBefore('-')
    }
    private data class Counts(var match:Long=0,var other:Long=0){
        fun add(hit:Boolean){if(hit)match++ else other++}
        fun total()=match+other
    }
    private data class Contrast(val study:Counts=Counts(),val held:Counts=Counts()){
        fun add(isHeld:Boolean,hit:Boolean)=(if(isHeld)held else study).add(hit)
    }
    private fun votes(c:Context,db:SQLiteDatabase,scope:String,b:Basis,m:Mode,query:JSONObject,signal:CancellationSignal):List<JSONObject>{
        val owners=linkedMapOf<String,Contrast>();val topics=linkedMapOf<String,Contrast>()
        val ownerTotal=Contrast();val topicTotal=Contrast()
        val sourceGroups=hashSetOf<String>();val rasters=hashSetOf<String>();val locations=hashSetOf<String>();val featureDigests=hashSetOf<String>()
        db.rawQuery("""SELECT image,pin_digest,partition,matched FROM nx_e08_raw_contrast WHERE scope=? AND basis=? AND id=?
            ORDER BY image""",arrayOf(scope,b.key,m.id),signal).use{r->while(r.moveToNext()){
            signal.throwIfCanceled()
            val source=projection(db,scope,b.key,r.getInt(0))?:continue
            if(p.digest(source.pin)!=r.getString(1)||source.pin.getString("partition")!=r.getString(2)||!common.disjoint(query,source.pin)||
                !independent(source.pin,m)||!permitted(c,setOf(source.sample.sha),signal))continue
            val group=source.pin.getString("group");val raster=source.pin.getString("raster")
            val location=source.pin.getString("location");val feature=source.pin.getString("projectionDigest")
            if(group in sourceGroups||raster in rasters||location in locations||feature in featureDigests)continue
            sourceGroups.add(group);rasters.add(raster);locations.add(location);featureDigests.add(feature)
            val held=r.getString(2)=="held";val hit=r.getInt(3)!=0
            val identity=ownerIdentity(db,source.sample)
            if(identity!=null){ownerTotal.add(held,hit);owners.getOrPut(identity){Contrast()}.add(held,hit)}
            val labels=common.publicationTopics(c,source.sample.sha)
            if(labels.isNotEmpty()){topicTotal.add(held,hit);for(label in labels)topics.getOrPut(label){Contrast()}.add(held,hit)}
        }}
        fun hypotheses(classes:Map<String,Contrast>,all:Contrast,owner:Boolean):List<JSONObject> = classes.mapNotNull{(name,row)->
            val a=row.study;val z=row.held
            val competitors=all.study.total()-a.total();val heldCompetitors=all.held.total()-z.total()
            if(a.match<2||competitors<2||z.match<2||heldCompetitors<2)return@mapNotNull null
            val tpr=(a.match+0.5)/(a.total()+1.0)
            val fpr=(all.study.match-a.match+0.5)/(competitors+1.0)
            val log=kotlin.math.ln(tpr/fpr)
            val heldLift=z.match.toDouble()/z.total()-(all.held.match-z.match).toDouble()/heldCompetitors
            if(!log.isFinite()||log<=0.0||heldLift<=0.0)return@mapNotNull null
            JSONObject().put(if(owner)"identity"else "alias",name).put("motif",m.id)
                .put("basis",if(owner)"owner-confirmed-single-identity-contrast"else "held-publication-topic-contrast")
                .put("studyLogLikelihoodRatio",log).put("heldDiscrimination",heldLift)
                .put("studySources",all.study.total()).put("heldSources",all.held.total())
                .put("sourceLevelOnly",true).put("heldUsedByFit",false).put("confidenceCalibrated",false)
                .put("canonicalWrite",false).put("subjectIdentityEstablished",false)
        }
        return hypotheses(owners,ownerTotal,true)+hypotheses(topics,topicTotal,false)
    }
    /** One targeted source step, resuming from the compact projection on
     * interruption. Each individual unavailable sample is deferred, not a
     * global stall. The sample is from ordinary already studied originals. */
    @Synchronized fun runSlice(c:Context,signal:CancellationSignal):Boolean=LocalDatabase(c).use{local->
        val db=local.writableDatabase
        if(NexusE08VisualTraining.head(c)==null||NexusE08VisualTraining.ordinaryRawPaused(c))return@use false
        install(db)
        val scope=NexusE08VisualTraining.ordinaryRawScope(c)
        val b=select(c,db,scope)?:return@use false
        val recovered=recoverRoster(c,db,scope)
        seed(db,scope,b)
        db.execSQL("INSERT OR IGNORE INTO nx_e08_raw_mode_seed(scope,basis) VALUES(?,?)",arrayOf(scope,b.key))
        val turn=db.rawQuery("SELECT turn FROM nx_e08_raw_mode_seed WHERE scope=? AND basis=?",arrayOf(scope,b.key))
            .use{r->check(r.moveToFirst());r.getInt(0)}
        // Do not starve earlier-source backfill behind millions of fresh
        // samples, or starve those samples behind mature motifs.
        db.execSQL("UPDATE nx_e08_raw_mode_seed SET turn=? WHERE scope=? AND basis=?",arrayOf((turn+1)%5,scope,b.key))
        if(turn==3&&recoverLegacyFingerprints(c,db,scope,b,signal))return@use true
        if(turn==4){
            // Older productive bases remain eligible for targeted taxonomy
            // corrections, contributor recovery and rare-mode maintenance.
            // A durable keyset cursor shares one ordinary worker turn; no
            // fixed count or whole-original restreaming is needed.
            val after=db.rawQuery("SELECT after_basis FROM nx_e08_raw_basis_maintenance WHERE scope=?",arrayOf(scope))
                .use{if(it.moveToFirst())it.getString(0)else ""}
            val older=banks(db,scope).filter{it.key!=b.key&&NexusCreatorTraining.ordinaryRawHeadPresent(c,it.head)}.sortedBy{it.key}
            val prior=older.firstOrNull{it.key>after}?:older.firstOrNull()
            if(prior!=null){
                db.execSQL("INSERT OR REPLACE INTO nx_e08_raw_basis_maintenance VALUES(?,?)",arrayOf(scope,prior.key))
                val changed=NexusPhoneBudget.exclusive(c,signal){
                    NexusE08OrdinarySemantic.runSlice(c,db,scope,prior.key,signal,{id->semanticSource(db,scope,prior.key,id)},
                        {NexusCreatorTraining.rawSemanticPageRoom(c,prior.head,signal)}){concept,pages,previous,prepare->
                        fitSemantic(c,prior,concept,pages,previous,prepare,signal)
                    }
                }
                if(changed)return@use true
            }
        }
        if(turn==2){
            val semantic=NexusPhoneBudget.exclusive(c,signal){
                NexusE08OrdinarySemantic.runSlice(c,db,scope,b.key,signal,{id->semanticSource(db,scope,b.key,id)},{NexusCreatorTraining.rawSemanticPageRoom(c,b.head,signal)}){concept,pages,prior,prepare->
                    fitSemantic(c,b,concept,pages,prior,prepare,signal)
                }
            }
            if(semantic)return@use true
        }
        if(turn==1&&modeContrastBackfill(c,db,scope,b,signal))return@use true
        val image=db.rawQuery("SELECT image FROM nx_e08_raw_motif_pending WHERE scope=? AND basis=? AND due<=? ORDER BY due,image LIMIT 1",
            arrayOf(scope,b.key,System.currentTimeMillis().toString())).use{if(it.moveToFirst())it.getInt(0)else null}?:return@use (try{if(turn!=1&&modeContrastBackfill(c,db,scope,b,signal))true else contrastBackfill(c,db,scope,b,signal)}
            catch(cancel:OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();false})||recovered||NexusPhoneBudget.exclusive(c,signal){
                NexusE08OrdinarySemantic.runSlice(c,db,scope,b.key,signal,{id->semanticSource(db,scope,b.key,id)},{NexusCreatorTraining.rawSemanticPageRoom(c,b.head,signal)}){concept,pages,prior,prepare->
                    fitSemantic(c,b,concept,pages,prior,prepare,signal)
                }
            }
        fun finish(){
            db.execSQL("DELETE FROM nx_e08_raw_motif_pending WHERE scope=? AND basis=? AND image=?",arrayOf(scope,b.key,image))
        }
        val s=sample(db,scope,image)
        if(s==null||!current(s)||!permitted(c,setOf(s.sha),signal)){
            db.beginTransactionNonExclusive();try{remove(db,scope,b.key,image);finish();db.setTransactionSuccessful()}finally{db.endTransaction()};return@use true
        }
        try{
            signal.throwIfCanceled()
            NexusPhoneBudget.exclusive(c,signal){
                fun check(){signal.throwIfCanceled();if(NexusE08VisualTraining.ordinaryRawPaused(c))throw OperationCanceledException()
                    require(scope==NexusE08VisualTraining.ordinaryRawScope(c)&&current(s)&&sample(db,scope,image)==s)}
                check()
                val old=projection(db,scope,b.key,image)
                if(old?.done==true){finish();return@exclusive}
                val source=old?:run{
                    val overview=if(s.job=="exact-reserved-overview"){
                        reservedOverview(db,scope,s)?:error("The exact reserved original overview is unavailable")
                    }else if(s.job=="exact-library-recovery"){
                        StandaloneRuntime.withE08RawVerifiedOriginal(StandaloneRuntime.E08SemanticOriginal(s.image,s.sha,s.bytes),signal){file->
                            val (w,h)=NexusE08VisualSamples.extent(file,signal)
                            val rgb=NexusE08VisualSamples.aperture(file,w,h,NexusE08VisualApertures.Rect(0,0,w,h))
                            val px=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(rgb))
                            JSONObject().put("source",s.sha).put("pixelSha256",px).put("extent",JSONArray().put(h).put(w)).put("overviewRgb",p.hex(rgb))
                        }
                    }else NexusCreatorTraining.ordinaryRawOverview(c,s.job,s.request,s.sha,signal)
                        ?:error("No retained whole-source sample in the exact raw curriculum")
                    val actual=run(c,b,"project",JSONArray().put(overview),signal).getJSONObject("ordinaryMotifs")
                    require(actual.getString("source")==s.sha&&actual.getString("pixelSha256")==overview.getString("pixelSha256"))
                    val value=actual.getJSONObject("projection");require(common.validProjection(value))
                    check()
                    val data=Projection(s,pin(s,overview,value),value,false)
                    require(NexusPhoneBudget.spendable(c.noBackupFilesDir)>p.utf8(value.toString()).size.toLong()*4+4096)
                    db.beginTransactionNonExclusive();try{
                        remove(db,scope,b.key,image)
                        db.execSQL("INSERT INTO nx_e08_raw_motif_projection(scope,basis,image,pin,projection,job) VALUES(?,?,?,?,?,?)",
                            arrayOf(scope,b.key,image,data.pin.toString(),value.toString(),s.job))
                        for((band,bucket) in common.bands(value))db.execSQL("INSERT INTO nx_e08_raw_motif_source_band VALUES(?,?,?,?,?,?)",
                            arrayOf(scope,b.key,data.pin.getString("partition"),band,bucket,image))
                        db.setTransactionSuccessful()
                    }finally{db.endTransaction()}
                    data
                }
                val buckets=common.bands(source.value)
                if(source.pin.getString("partition")=="held"){
                    val eligible=modes(db,scope,b.key,buckets,p.digest("raw-held:"+s.sha),false).asSequence().mapNotNull{mode(db,scope,b.key,it)}.take(32).toList()
                    qualify(c,db,scope,b,source,eligible,signal)
                }else{
                    val existing=modes(db,scope,b.key,buckets,p.digest("raw-study:"+s.sha),true).asSequence().mapNotNull{mode(db,scope,b.key,it)}
                        .filter{liveMode(c,db,scope,b.key,it,true,signal)}.take(24).toList()
                    val observed=observe(c,b,source.wire(),"study",existing,signal)
                    try{retainContrast(c,db,scope,b,source,existing,observed,signal)}
                    catch(cancel:OperationCanceledException){throw cancel}
                    catch(_:Exception){signal.throwIfCanceled();deferContrast(db,scope,b.key,image)}
                    val represented=observed.hits.map{it.getInt("region")}.toSet()
                    val pivot=(p.digest(s.sha).substring(0,8).toLong(16) and Int.MAX_VALUE.toLong()).toInt()
                    val other=candidates(db,scope,b.key,"study",buckets,pivot).asSequence().filter{it!=image}.mapNotNull{projection(db,scope,b.key,it)}
                        .firstOrNull{common.disjoint(it.pin,source.pin)&&permitted(c,setOf(it.sample.sha,s.sha),signal)}
                    if(other!=null){
                        val fitted=run(c,b,"fit",JSONArray().put(other.wire()).put(source.wire()),signal).getJSONObject("ordinaryMotifs")
                        val newModes=mutableListOf<Mode>()
                        for(model in rows(fitted.getJSONArray("models"))){
                            if(model.getJSONArray("fitRows").getInt(1) in represented)continue
                            val pins=rows(model.getJSONArray("fit"));require(common.validModel(model)&&pins.size==2&&p.same(pins[0],other.pin)&&p.same(pins[1],source.pin))
                            check();require(current(other.sample))
                            val key=p.digest(model)
                            db.beginTransactionNonExclusive();try{
                                db.execSQL("INSERT OR IGNORE INTO nx_e08_raw_motif(scope,basis,id,model,a,z) VALUES(?,?,?,?,?,?)",
                                    arrayOf(scope,b.key,key,model.toString(),other.sample.image,image))
                                for((band,bucket) in common.bands(model.getString("direction")))db.execSQL("INSERT OR IGNORE INTO nx_e08_raw_motif_band VALUES(?,?,?,?,?)",arrayOf(scope,b.key,band,bucket,key))
                                db.setTransactionSuccessful()
                            }finally{db.endTransaction()}
                            newModes.add(checkNotNull(mode(db,scope,b.key,key)))
                        }
                        // Reuse a held source's projection against every
                        // candidate in one native request, not one full
                        // checkpoint re-open per fitted local direction.
                        val heldBuckets=newModes.flatMap{common.bands(it.model.getString("direction"))}.toSet()
                        val heldSources=candidates(db,scope,b.key,"held",heldBuckets,pivot).asSequence()
                            .mapNotNull{projection(db,scope,b.key,it)}.filter{common.disjoint(it.pin,source.pin)&&
                                common.disjoint(it.pin,other.pin)&&permitted(c,setOf(s.sha,other.sample.sha,it.sample.sha),signal)}.take(3)
                        for(h in heldSources){
                            val pending=newModes.mapNotNull{mode(db,scope,b.key,it.id)}.filter{it.held==null}
                            if(pending.isEmpty())break
                            qualify(c,db,scope,b,h,pending,signal)
                        }
                    }
                }
                check()
                // A current independent held/study source can contrast
                // genuinely tested already qualified raw motifs.
                try{studyContrast(c,db,scope,b,source,signal)}
                catch(cancel:OperationCanceledException){throw cancel}
                catch(_:Exception){signal.throwIfCanceled();deferContrast(db,scope,b.key,image)}
                check()
                db.beginTransactionNonExclusive();try{
                    db.execSQL("UPDATE nx_e08_raw_motif_projection SET done=1 WHERE scope=? AND basis=? AND image=? AND job=?",arrayOf(scope,b.key,image,s.job))
                    finish();db.setTransactionSuccessful()
                }finally{db.endTransaction()}
            }
            true
        }catch(cancel:OperationCanceledException){throw cancel}
        catch(_:Exception){signal.throwIfCanceled();db.execSQL("UPDATE nx_e08_raw_motif_pending SET due=? WHERE scope=? AND basis=? AND image=?",
            arrayOf(System.currentTimeMillis()+30*60*1000L,scope,b.key,image));false}
    }
    /** First-use recognition actually consumes this ordinary learned local
     * vocabulary. The selected original is staged by the existing Analyze
     * flow; capture only the model's real overview input, once. */
    fun analyze(c:Context,uri:Uri,signal:CancellationSignal):JSONObject{
        // The acquired raw encoder receives only the measured compact RGB
        // overview, not the compressed original in a journal JSON sample.
        // Stage the exact original under actual temporary-storage accounting.
        val maximum=NexusPhoneBudget.spendable(c.cacheDir)
        require(maximum>0){"Waiting for private original analysis storage"}
        return NexusIdentificationEvidence.capture(c,uri,c.cacheDir.canonicalFile,maximum,signal){file,source->
            analyzeStaged(c,file,source,signal)
        }
    }

    /** A frozen ordinary raw checkpoint can discover connected appearance
     * candidates before any semantic models qualify. It is not a full
     * signed E08 task and cannot establish canonical identity or filing. */
    private fun semanticBank(c:Context,db:SQLiteDatabase):Pair<String,Basis>?{
        if(!exists(db))return null
        val scope=NexusE08VisualTraining.ordinaryRawScope(c)
        val candidates=banks(db,scope).filter{b->NexusCreatorTraining.ordinaryRawHeadPresent(c,b.head)}
        val qualified=candidates.filter{b->NexusE08OrdinarySemantic.hasModels(db,scope,b.key)}.asReversed()
        // Keep the earlier productive encoder until a later independently
        // qualified bank retains all its serving concepts. Both banks remain
        // in storage; training later checkpoints proceeds independently.
        var selected=qualified.firstOrNull()
        for(next in qualified.drop(1))if(NexusE08OrdinarySemantic.preservesQualifiedConceptCoverage(db,scope,checkNotNull(selected).key,next.key))selected=next
        return (selected?:candidates.firstOrNull())?.let{scope to it}
    }
    private fun semanticRef(scope:String,b:Basis)=com.ailm.android.runtime.CoreOwnerArtworkAnalysis.Ref(
        p.digest("ordinary-semantic/1:"+scope+":"+b.key),1L)
    fun semanticModelsAvailable(c:Context):Boolean=LocalDatabase(c).use{local->
        val db=local.readableDatabase;val (scope,b)=semanticBank(c,db)?:return@use false
        NexusE08OrdinarySemantic.hasModels(db,scope,b.key)
    }
    fun semanticSelection(c:Context):com.ailm.android.runtime.CoreOwnerArtworkAnalysis.Ref?=LocalDatabase(c).use{local->
        semanticBank(c,local.readableDatabase)?.let{(scope,b)->semanticRef(scope,b)}
    }
    fun semanticRoster(c:Context,expected:com.ailm.android.runtime.CoreOwnerArtworkAnalysis.Ref):String?=LocalDatabase(c).use{local->
        val db=local.readableDatabase;val (scope,b)=semanticBank(c,db)?:return@use null
        if(semanticRef(scope,b)!=expected)return@use null
        NexusE08OrdinarySemantic.roster(db,scope,b.key)
    }
    fun semanticQuery(c:Context,file:File,sha:String,bytes:Long,signal:CancellationSignal,
                      expected:com.ailm.android.runtime.CoreOwnerArtworkAnalysis.Ref?=null,analysisImageId:Int?=null):JSONObject?=LocalDatabase(c).use{local->
        val db=local.writableDatabase;val (scope,b)=semanticBank(c,db)?:return@use null
        ensureExtensions(db)
        if(expected!=null)require(semanticRef(scope,b)==expected){"The qualified ordinary E08 checkpoint changed"}
        signal.throwIfCanceled()
        require(file.length()==bytes&&NexusOriginalStore.matches(file,bytes,sha){signal.throwIfCanceled()})
        val (w,h)=NexusE08VisualSamples.extent(file,signal)
        val sampled=NexusE08VisualSamples.aperture(file,w,h,NexusE08VisualApertures.Rect(0,0,w,h))
        val px=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(sampled))
        val overview=JSONObject().put("source",sha).put("pixelSha256",px).put("extent",JSONArray().put(h).put(w)).put("overviewRgb",p.hex(sampled))
        val projected=run(c,b,"project",JSONArray().put(overview),signal).getJSONObject("ordinaryMotifs")
        val value=projected.getJSONObject("projection")
        require(common.validProjection(value)&&projected.getString("source")==sha&&projected.getString("pixelSha256")==px)
        val pin=JSONObject().put("source",sha).put("group",StandaloneRuntime.e08ReviewSourceFamily(sha))
            .put("raster",p.digest("raw-sampled-view:"+px)).put("location",p.digest("direct-original:"+sha))
            .put("projectionDigest",p.digest(value)).put("partition","query")
            .put("perceptualHash",NexusE08RawRasterFingerprint.compute(sampled))
        val query=NexusE08OrdinarySemantic.Source(0,sha,bytes,pin,value)
        NexusE08OrdinarySemantic.observe(c,db,scope,b.key,query,signal,{id->semanticSource(db,scope,b.key,id)},analysisImageId){source,models,geometry->
            run(c,b,"semantic-observe",JSONArray().put(source),signal){
                it.put("models",models).put("returnGeometry",geometry!=null)
                if(geometry!=null)it.put("geometryObservations",geometry)
            }.getJSONObject("ordinarySemantic")
        }?.also{
            // ImageDecoder may apply EXIF rotation/transpose; the signed
            // E08 original-run frame must not be equated to an oriented
            // rectangle without independently checking identity orientation.
            val normal=runCatching{
                val exif=android.media.ExifInterface(file.absolutePath)
                val orientation=exif.getAttribute(android.media.ExifInterface.TAG_ORIENTATION)
                orientation==null||orientation.toIntOrNull()==android.media.ExifInterface.ORIENTATION_NORMAL
            }.getOrDefault(false)
            it.put("coordinateFrameVerified",normal)
            if(normal)it.put("coordinateFrame","original-top-left-y-down-unrotated")
            if(expected!=null)require(semanticSelection(c)==expected)
        }
    }

    /** A real, decoded presentation frame of an exact verified video.
     * The caller supplies measured RGB only, not the video's title, tags,
     * publisher metadata, guessed duration or predicted labels. This
     * derived locator is never registered as an independent Library original. */
    fun semanticVideoFrame(c:Context,videoSha:String,videoBytes:Long,track:Int,clock:String,ordinal:Long,width:Int,height:Int,
                           rgb:ByteArray,signal:CancellationSignal,resume:JSONObject?):JSONObject?=LocalDatabase(c).use{local->
        require(p.sha.matches(videoSha)&&p.sha.matches(clock)&&videoBytes>0&&track>=0&&ordinal>=0&&width>0&&height>0&&rgb.size==64*64*3)
        val db=local.writableDatabase;val (scope,b)=semanticBank(c,db)?:return@use null
        ensureExtensions(db)
        val pixel=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(rgb))
        val frame=p.digest("verified-video-frame:$videoSha:$track:$clock:$ordinal:$pixel")
        val overview=JSONObject().put("source",frame).put("pixelSha256",pixel).put("extent",JSONArray(listOf(height,width))).put("overviewRgb",p.hex(rgb))
        val actual=run(c,b,"project",JSONArray().put(overview),signal).getJSONObject("ordinaryMotifs")
        val projection=actual.getJSONObject("projection")
        require(actual.getString("source")==frame&&actual.getString("pixelSha256")==pixel&&common.validProjection(projection))
        val pin=JSONObject().put("source",frame).put("group",p.digest("verified-video-original:$videoSha"))
            .put("raster",p.digest("raw-sampled-view:"+pixel)).put("location",p.digest("video-presentation:$videoSha:$track:$clock:$ordinal"))
            .put("projectionDigest",p.digest(projection)).put("partition","query")
            .put("perceptualHash",NexusE08RawRasterFingerprint.compute(rgb))
        val query=NexusE08OrdinarySemantic.Source(0,frame,videoBytes,pin,projection)
        val result=NexusE08OrdinarySemantic.observe(c,db,scope,b.key,query,signal,
            {id->semanticSource(db,scope,b.key,id)},externalResume=resume){candidate,models,geometry->
            run(c,b,"semantic-observe",JSONArray().put(candidate),signal){
                it.put("models",models).put("returnGeometry",geometry!=null)
                if(geometry!=null)it.put("geometryObservations",geometry)
            }.getJSONObject("ordinarySemantic")
        }?:return@use null
        NexusCoreRecognitionNative(c).ordinarySemanticNames(result,signal)
        require(semanticBank(c,db)?.let{it.first==scope&&it.second.key==b.key}==true)
        result.put("originalVideoSha256",videoSha).put("videoTrack",track).put("frameClockDigest",clock)
            .put("frameOrdinal",ordinal).put("sampledRasterSha256",pixel).put("wholeVideoClassification",false)
            .put("coordinateFrame","decoded-display-frame-top-left-y-down").put("coordinateFrameVerified",true)
            .put("producer",semanticRef(scope,b).edition)
            // Ephemeral handoff to the verified video clock owner. It will
            // keep at most its current previous projection, not repeat the
            // numerical field inside every semantic evidence receipt.
            .put("temporalApertureProjection",projection)
    }
    /** Reuse already staged exact original bytes, including when a legacy
     * inline-aperture transport cannot carry the whole compressed image. */
    fun analyzeStaged(c:Context,file:File,source:JSONObject,signal:CancellationSignal):JSONObject{
        val head=NexusE08VisualTraining.head(c)?:error("Train the ordinary visual encoder first.")
        require(file.canonicalFile==file&&file.length()==source.getLong("size"))
            val (w,h)=NexusE08VisualSamples.extent(file,signal)
            val sha=source.getString("sha256")
            val sampled=NexusE08VisualSamples.aperture(file,w,h,NexusE08VisualApertures.Rect(0,0,w,h))
            require(NexusOriginalStore.matches(file,source.getLong("size"),sha){signal.throwIfCanceled()})
            val px=p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(sampled))
            val overview=JSONObject().put("source",sha).put("pixelSha256",px).put("extent",JSONArray().put(h).put(w)).put("overviewRgb",p.hex(sampled))
            return LocalDatabase(c).use{local->
                val db=local.writableDatabase;val scope=NexusE08VisualTraining.ordinaryRawScope(c)
                if(exists(db))ensureExtensions(db)
                val eligible=if(exists(db))banks(db,scope).filter{b->NexusE08OrdinarySemantic.hasModels(db,scope,b.key)||db.rawQuery("SELECT 1 FROM nx_e08_raw_motif WHERE scope=? AND basis=? AND held IS NOT NULL LIMIT 1",
                    arrayOf(scope,b.key)).use{it.moveToFirst()}}else emptyList()
                // Best available verified historical raw bank remains usable
                // while a new frozen raw vocabulary is being acquired.
                val active=semanticBank(c,db)?.second
                val chosen=(listOfNotNull(active)+eligible+Basis(basis(head),head,-1)).distinctBy(Basis::key)
                var failure:Exception?=null
                for(b in chosen){
                    signal.throwIfCanceled()
                    try{
                        val result=run(c,b,"project",JSONArray().put(overview),signal)
                        val actual=result.getJSONObject("ordinaryMotifs")
                        val value=actual.getJSONObject("projection")
                        require(common.validProjection(value)&&actual.getString("pixelSha256")==px&&actual.getString("source")==sha)
                        val query=JSONObject().put("source",sha).put("group",StandaloneRuntime.e08ReviewSourceFamily(sha))
                            .put("raster",p.digest("raw-sampled-view:"+px)).put("location",p.digest("direct-original:"+sha))
                            .put("projectionDigest",p.digest(value)).put("partition","query").put("projection",value)
                            .put("perceptualHash",NexusE08RawRasterFingerprint.compute(sampled))
                        // The first-use learned bank uses the same exact
                        // paged locality merge as the qualified feature bank.
                        // A later eligible mode is no longer hidden behind a
                        // rotating 16-per-bin / 32-total query sample.
                        val strongest=linkedMapOf<Int,JSONObject>()
                        val bestVotes=linkedMapOf<Pair<String,String>,JSONObject>()
                        val runtime=Runtime.getRuntime()
                        val allowance=(runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())).coerceAtLeast(0L)/8L
                        var retainedBytes=0L;var compared=0L;var hold:String?=null
                        fun admit(next:JSONObject,prior:JSONObject?){
                            val delta=p.utf8(next.toString()).size.toLong()*3L+192L-
                                (prior?.let{p.utf8(it.toString()).size.toLong()*3L+192L}?:0L)
                            val total=Math.addExact(retainedBytes,delta)
                            require(total<=allowance){"Actual raw motif result memory grant exhausted"}
                            retainedBytes=total
                        }
                        try{
                            if(exists(db))for(page in queryPages(db,scope,b.key,common.bands(value),signal)){
                                signal.throwIfCanceled()
                                require(scope==NexusE08VisualTraining.ordinaryRawScope(c)&&permitted(c,setOf(sha),signal))
                                val models=page.mapNotNull{mode(db,scope,b.key,it)}.filter{m->
                                    m.heldPin?.let{common.disjoint(query,it)}==true&&liveMode(c,db,scope,b.key,m,true,signal)}
                                if(models.isEmpty())continue
                                val observed=observe(c,b,query,"query",models,signal)
                                compared=Math.addExact(compared,observed.tested.size.toLong())
                                val supported=linkedSetOf<String>()
                                for(hit in observed.hits){
                                    val m=models.singleOrNull{it.id==hit.getString("id")}?:continue
                                    if(!common.validMatch(hit,m.id)||!liveMode(c,db,scope,b.key,m,true,signal))continue
                                    val region=rows(value.getJSONArray("regions")).singleOrNull{it.getInt("region")==hit.getInt("region")}?:continue
                                    val row=p.copy(hit).put("sourceBounds",region.getJSONArray("sourceBounds"))
                                        .put("heldTransferObserved",true).put("semanticLabelEstablished",false).put("canonicalWrite",false)
                                    val regionId=row.getInt("region");val prior=strongest[regionId]
                                    if(prior==null||row.getDouble("margin")>prior.getDouble("margin")){
                                        admit(row,prior);strongest[regionId]=row
                                    }
                                    supported+=m.id
                                }
                                for(id in supported){
                                    val m=models.single{it.id==id}
                                    for(vote in votes(c,db,scope,b,m,query,signal)){
                                        val kind=vote.getString("basis")
                                        val label=if(kind=="owner-confirmed-single-identity-contrast")vote.optString("identity")else vote.optString("alias")
                                        if(label.isBlank())continue
                                        val key=kind to label;val prior=bestVotes[key]
                                        // Correlated motif votes never add
                                        // confidence for the same source-level
                                        // hypothesis. Retain actual strongest.
                                        if(prior==null||vote.getDouble("studyLogLikelihoodRatio")>prior.getDouble("studyLogLikelihoodRatio")){
                                            admit(vote,prior);bestVotes[key]=vote
                                        }
                                    }
                                }
                            }
                        }catch(cancel:OperationCanceledException){throw cancel}
                        catch(failed:Exception){signal.throwIfCanceled();hold=failed.javaClass.simpleName}
                        require(scope==NexusE08VisualTraining.ordinaryRawScope(c)&&permitted(c,setOf(sha),signal))
                        val proposals=strongest.values.filter{row->mode(db,scope,b.key,row.getString("id"))?.let{
                            liveMode(c,db,scope,b.key,it,true,signal)}==true}.sortedBy{it.getInt("region")}
                        val contrastVotes=JSONArray(bestVotes.values.filter{vote->mode(db,scope,b.key,vote.getString("motif"))?.let{
                            liveMode(c,db,scope,b.key,it,true,signal)}==true})
                        val semantic=try{
                            NexusE08OrdinarySemantic.observe(c,db,scope,b.key,
                                NexusE08OrdinarySemantic.Source(0,sha,source.getLong("size"),query,value),signal,{id->semanticSource(db,scope,b.key,id)}){candidate,models,geometry->
                                run(c,b,"semantic-observe",JSONArray().put(candidate),signal){
                                    it.put("models",models).put("returnGeometry",geometry!=null)
                                    if(geometry!=null)it.put("geometryObservations",geometry)
                                }.getJSONObject("ordinarySemantic")
                            }
                        }catch(cancel:OperationCanceledException){throw cancel}catch(_:Exception){signal.throwIfCanceled();null}
                        val candidateEvidence=try{NexusCoreRecognitionNative(c).rawOrdinaryIdentityCandidates(contrastVotes,signal)}
                        catch(cancel:OperationCanceledException){throw cancel}
                        catch(_:Exception){signal.throwIfCanceled();null}
                        val publication=try{NexusCoreRecognitionNative(c).rawPublicationCandidate(sha,source.getLong("size"),signal)}
                        catch(cancel:OperationCanceledException){throw cancel}
                        catch(_:Exception){signal.throwIfCanceled();null}
                        val cosplayer=try{NexusCoreRecognitionNative(c).acquiredCosplayerCandidate(sha,source.getLong("size"),signal)}
                        catch(cancel:OperationCanceledException){throw cancel}
                        catch(_:Exception){signal.throwIfCanceled();null}
                        return@use JSONObject().put("original",source).put("interpretation","review-only-raw-ordinary-motifs")
                            .also{out->
                                candidateEvidence?.put("source",sha)?.let{out.put("ordinaryIdentityCandidates",it)}
                                publication?.let{out.put("publicationIdentityCandidate",it)}
                                cosplayer?.let{out.put("publicationCosplayerCandidate",it)}
                                semantic?.let{out.put("ordinarySemanticCandidates",it)}
                            }
                            .put("rawReview",JSONObject().put("edition",result.getString("edition")).put("rawCheckpointSha256",b.head.getString("checkpointSha256"))
                                 .put("ordinaryMotifs",JSONArray(proposals)).put("ordinaryRegionCount",value.getJSONArray("regions").length())
                                .put("nativeComparisonsObserved",compared).put("localityQueryHold",hold?:JSONObject.NULL)
                                .put("retrievalComplete",false)
                                .put("heldEncoderUnseenEstablished",false).put("semanticLabelEstablished",false).put("canonicalWrite",false))
                            .put("canonicalWrite",false)
                    }catch(cancel:OperationCanceledException){throw cancel}
                    catch(e:Exception){signal.throwIfCanceled();failure=e}
                }
                throw (failure?:IllegalStateException("No retained ordinary raw visual checkpoint."))
            }
    }
}
