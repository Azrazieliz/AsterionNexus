package com.asterion.nexus

import com.ailm.android.runtime.PersonalRating
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.content.ContentValues
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.*
import java.io.File

/** Learn only genuine owner ratings, independently of technical validity.
 * These predictions are optional internal candidate-ranking hypotheses. An
 * unavailable or poorly calibrated learner never substitutes a magic score,
 * writes a rating, rejects a request or declares artistic acceptance. */
internal object NexusArtworkPreference {
    private const val VERSION="nexus.e01-owner-preference/signed-rating-1"
    private const val DIM=12
    private const val LATENT="nexus.e01-learned-visual-preference/signed-rating-1"
    private const val LATENT_BANK="nexus.e01-learned-visual-preference-bank/signed-rating-1"
    private class Database(c:Context):SQLiteOpenHelper(c,"nexus-e01-preference.sqlite",null,6){
        private fun library(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE library_observations(id TEXT PRIMARY KEY, sha TEXT NOT NULL, source TEXT NOT NULL, cohort TEXT NOT NULL, embedding TEXT NOT NULL)")
        }
        private fun shared(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE personal_vectors(k TEXT PRIMARY KEY, sha TEXT NOT NULL, cohort TEXT NOT NULL,
                space TEXT NOT NULL, revision TEXT NOT NULL, receipt TEXT NOT NULL, event TEXT NOT NULL,
                source TEXT, observed INTEGER NOT NULL, exported INTEGER NOT NULL DEFAULT 0, revoked INTEGER NOT NULL DEFAULT 0,
                retry_at INTEGER NOT NULL DEFAULT 0, issue TEXT, withdraw_at INTEGER NOT NULL DEFAULT 0)""")
            db.execSQL("CREATE INDEX personal_vectors_revocation ON personal_vectors(revoked,k)")
        }
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE observations(sha TEXT PRIMARY KEY, rating_sha TEXT NOT NULL, cohort TEXT NOT NULL, score INTEGER CHECK(score IS NULL OR score BETWEEN -100 AND 100), features TEXT NOT NULL,embedding TEXT)")
            library(db);shared(db)
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){
            require(old in 1..5&&new==6)
            if(old==1){
                db.execSQL("ALTER TABLE observations ADD COLUMN rating_sha TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE observations SET rating_sha=sha")
            }
            if(old<3)db.execSQL("ALTER TABLE observations ADD COLUMN embedding TEXT")
            if(old<4)library(db)
            if(old<5)shared(db)
            db.execSQL("CREATE TABLE signed_observations(sha TEXT PRIMARY KEY, rating_sha TEXT NOT NULL, cohort TEXT NOT NULL, score INTEGER CHECK(score IS NULL OR score BETWEEN -100 AND 100), features TEXT NOT NULL,embedding TEXT)")
            db.execSQL("INSERT INTO signed_observations SELECT sha,rating_sha,cohort,NULL,features,embedding FROM observations")
            db.execSQL("DROP TABLE observations")
            db.execSQL("ALTER TABLE signed_observations RENAME TO observations")
        }
    }
    private fun file(c:Context)=AtomicFile(File(c.noBackupFilesDir,"e01-signed-preference-model.json"))
    private fun latentFile(c:Context)=AtomicFile(File(c.noBackupFilesDir,"e01-signed-learned-preference-models.json"))
    internal fun wantsLatent(model:JSONObject?,revision:String,head:String?):Boolean=
        model?.optString("schema")==LATENT&&model.optString("revision")==revision&&model.optString("head")==head
    private fun latent(full:JSONObject):JSONObject?{
        val value=full.optJSONObject("latentPreference")?:return null
        require(value.optString("schema")=="asterion.artwork-learned-preference-features/1"&&
            value.optString("fullRasterSha256")==full.getString("rgbaSha256")&&NexusCorpusProtocol.sha.matches(value.getString("revision"))&&
            value.getString("artworkHead").isNotBlank()&&value.getString("artisticAcceptance")=="unreviewed")
        require(NexusCorpusProtocol.sha.matches(value.getString("projectionRgbaSha256")))
        val shape=value.getJSONArray("nativeLatentShape")
        require(shape.length()==4&&shape.getInt(0)==1&&(1..3).all{shape.getInt(it)>0})
        val features=value.getJSONArray("features")
        require(features.length()==2*min(shape.getInt(1),32)+16&&(0 until features.length()).all{features.getDouble(it).isFinite()})
        return value
    }
    private fun latentBinding(row:JSONObject)=JSONObject().put("revision",row.getString("revision"))
        .put("head",row.getString("artworkHead")).put("latentShape",row.getJSONArray("nativeLatentShape"))
    private fun latentFeatures(row:JSONObject):DoubleArray{
        val a=row.getJSONArray("features")
        return DoubleArray(a.length()+1){i->if(i==0)1.0 else a.getDouble(i-1)}
    }
    private fun features(observed:JSONObject,full:JSONObject):DoubleArray{
        val scale=observed.getJSONArray("scales")
        val pixels=full.getLong("pixels").toDouble()
        require(pixels>0)
        // Bounded observed visual structure, not an authored aesthetic rating.
        // The fit may learn from these signals only if held-out owner judgments
        // support it. Saturation, contrast or detail are never inherently good.
        return doubleArrayOf(1.0,scale.getDouble(0),scale.getDouble(1),scale.getDouble(2),
            observed.getDouble("detailRedistribution"),observed.getDouble("mirrorDifference"),
            observed.getDouble("saturationBoundary"),full.getDouble("meanEdge"),
            full.optDouble("boundaryExcess",0.0).takeIf{it.isFinite()}?:0.0,
            full.getDouble("clippedVisibleFraction"),full.getLong("visible")/pixels,full.getLong("translucent")/pixels)
            .also{require(it.size==DIM&&it.all(Double::isFinite))}
    }
    private fun cohort(native:JSONObject):String{
        val knowledge=native.optJSONArray("artworkKnowledgeEvidence")?:JSONArray()
        val characters=sortedSetOf<String>();val themes=sortedSetOf<String>();val styles=sortedSetOf<String>()
        for(i in 0 until knowledge.length()){
            val source=knowledge.optJSONObject(i)?:continue
            val row=source.optJSONObject("source")?:source
            val id=row.optString("namespace").takeIf{it.isNotBlank()}?:continue
            when(row.optString("profile")){"K01"->characters.add(id);"K03"->themes.add(id);"K04"->styles.add(id)}
        }
        // Revisions of the same Character or Theme are not independent
        // held-out examples. Hold the entire source cohort out together.
        return JSONArray(if(characters.isNotEmpty())characters else if(themes.isNotEmpty())themes else styles).toString()
    }
    internal data class Example(val group:String,val score:Double,val features:DoubleArray)
    private class Stats(val dim:Int){
        var n=0;var total=0.0
        val gram=Array(dim){DoubleArray(dim)};val xy=DoubleArray(dim)
        fun add(row:Example){require(row.features.size==dim);n++;total+=row.score
            for(i in 0 until dim){xy[i]+=row.features[i]*row.score;for(j in 0 until dim)gram[i][j]+=row.features[i]*row.features[j]}}
        fun minus(z:Stats)=Stats(dim).also{s->s.n=n-z.n;s.total=total-z.total
            for(i in 0 until dim){s.xy[i]=xy[i]-z.xy[i];for(j in 0 until dim)s.gram[i][j]=gram[i][j]-z.gram[i][j]}}
    }
    private fun fit(stats:Stats):DoubleArray?{
        if(stats.n<2)return null
        val dim=stats.dim
        val ridge=(1 until dim).sumOf{stats.gram[it][it]}/(dim-1)*0.01+1e-8
        val matrix=Array(dim){i->DoubleArray(dim+1){j->if(j==dim)stats.xy[i] else stats.gram[i][j]+if(i==j&&i!=0)ridge else 0.0}}
        for(i in 0 until dim){
            val pivot=(i until dim).maxByOrNull{abs(matrix[it][i])}?:return null
            if(abs(matrix[pivot][i])<1e-12)return null
            val row=matrix[i];matrix[i]=matrix[pivot];matrix[pivot]=row
            val div=matrix[i][i];for(j in i..dim)matrix[i][j]/=div
            for(k in 0 until dim)if(k!=i){val m=matrix[k][i];for(j in i..dim)matrix[k][j]-=m*matrix[i][j]}
        }
        return DoubleArray(dim){matrix[it][dim]}.takeIf{it.all(Double::isFinite)}
    }
    private fun prediction(coefficients:DoubleArray,x:DoubleArray):Double{
        require(coefficients.size==x.size)
        return x.indices.sumOf{coefficients[it]*x[it]}.coerceIn(-100.0,100.0)
    }
    /** Record a rating only after it has actually been committed to Library. */
    @Synchronized fun record(c:Context,saved:NexusIntegratedResults.Saved,native:JSONObject){
        upsert(c,saved,native)
        rebuild(c)
    }
    private fun upsert(c:Context,saved:NexusIntegratedResults.Saved,native:JSONObject){
        val ratingIdentity=NexusArtworkLibrary.ratingIdentity(c,saved,native)
        val actual=NexusRegistry(c).fileRating(ratingIdentity)
        Database(c).use{db->
            if(!PersonalRating.isScore(actual))db.writableDatabase.execSQL("UPDATE observations SET score=NULL WHERE sha=?",arrayOf(saved.sha))else{
                val full=native.optJSONObject("artworkFullRaster")?:return
                val observation=native.optJSONObject("review")?:return
                require(native.getString("encodedSha256")==saved.sha)
                val values=features(observation,full)
                val acquired=latent(full)
                if(acquired!=null)require(acquired.getString("revision")==saved.revision&&acquired.getString("artworkHead")==native.getString("artworkHead"))
                val row=ContentValues().apply{put("sha",saved.sha);put("rating_sha",ratingIdentity);put("cohort",cohort(native));put("score",actual);put("features",JSONArray(values.toList()).toString())
                    acquired?.let{put("embedding",it.toString())}}
                db.writableDatabase.insertWithOnConflict("observations",null,row,SQLiteDatabase.CONFLICT_REPLACE)
            }
        }
    }
    internal fun libraryRating(c:Context,asset:JSONObject):Int{
        val rights=asset.optJSONObject("memoryRights")?:return PersonalRating.UNRATED
        if(rights.opt("remember")!=true||rights.opt("learn")!=true||rights.optString("rightsReceipt").isBlank())return PersonalRating.UNRATED
        val metadata=asset.getJSONObject("metadata")
        if(metadata.optString("ratingStatus")!="owner-rated"||metadata.optString("ratingScale")!=PersonalRating.SCHEMA)return PersonalRating.UNRATED
        val declared=metadata.opt("effectiveOwnerRating") as? Number?:return PersonalRating.UNRATED
        val actual=NexusRegistry(c).fileRating(asset.getString("originalSha256"))
        // Do not infer a rating from predictions, old suggestions or a
        // different Core/Registry owner rating. Use current exact agreement.
        return actual.takeIf{PersonalRating.isScore(it)&&declared.toInt()==it}?:PersonalRating.UNRATED
    }
    private fun originalEvidence(asset:JSONObject)=JSONObject().also{row->
        for(field in listOf("assetId","assetRevision","originalSha256","provenance","groups","memoryRights"))row.put(field,asset.get(field))
    }
    private fun libraryId(asset:JSONObject,revision:String,head:String)=NexusCorpusProtocol.digest(originalEvidence(asset)
        .put("producer",revision).put("head",head))
    internal fun libraryObserved(c:Context,asset:JSONObject,revision:String,head:String):Boolean{
        val id=libraryId(asset,revision,head)
        return Database(c).use{helper->helper.readableDatabase.rawQuery("SELECT 1 FROM library_observations WHERE id=?",arrayOf(id)).use{it.moveToFirst()}}
    }
    @Synchronized internal fun retainLibraryObservation(c:Context,asset:JSONObject,embedding:JSONObject){
        require(PersonalRating.isScore(libraryRating(c,asset)))
        NexusCorpusEvidence.checkPinned(c,asset)
        val evidence=originalEvidence(asset)
        val sha=asset.getString("originalSha256")
        val keys=(NexusCorpusEvidence.groupingKeys(evidence)+sha).toMutableSet()
        NexusCorpusEvidence.Reader(c).use{reader->reader.keysForShas(listOf(sha)){key->keys.add(key)}}
        require(keys.size>1&&embedding.getString("sourceOriginalSha256")==asset.getString("originalSha256"))
        // Validate the same exact learned feature representation as generated
        // work. The original source SHA and decoded RGBA SHA are distinct.
        checkNotNull(latent(JSONObject().put("rgbaSha256",embedding.getString("fullRasterSha256")).put("latentPreference",embedding)))
        val id=libraryId(asset,embedding.getString("revision"),embedding.getString("artworkHead"))
        Database(c).use{helper->helper.writableDatabase.insertWithOnConflict("library_observations",null,ContentValues().apply{
            put("id",id);put("sha",asset.getString("originalSha256"));put("source",evidence.toString())
            put("cohort",JSONArray(keys.sorted()).toString());put("embedding",embedding.toString())
        },SQLiteDatabase.CONFLICT_REPLACE)}
    }
    /** Bridge already acquired E01 observations into the single personal
     * understanding, without generating a second opinion event or running
     * image generation. The original owner rating remains owned by the
     * ordinary rating/evidence path. Native vectors are bound to their
     * exact encoder revision, byte source and independently retained receipt.
     * Revoked source grants retract only their corresponding representation. */
    private data class SharedVector(val key:String,val sha:String,val cohort:String,val source:JSONObject?,
                                    val embedding:JSONObject,val event:String?=null,val observed:Long=0)
    private fun sharedCohort(source:JSONObject?,raw:String,sha:String):String{
        val exact=source?.optJSONObject("provenance")?.optString("sourceWork")?.takeIf{it.isNotBlank()}
        val groups=runCatching{JSONArray(raw)}.getOrDefault(JSONArray())
        val stable=((0 until groups.length()).mapNotNull{groups.optString(it).takeIf{key->key.isNotBlank()&&key!=sha}}+
            listOfNotNull(exact)).distinct()
        // The shared predictor accepts one independently supported cohort.
        // Overlapping groups cannot safely be reduced to the first sorted
        // key (A+B and B+C might be split across training/evaluation).
        val only=stable.singleOrNull()?:return "visual:unlocalized"
        return if(exact==only)"publisher-work:"+NexusCorpusProtocol.digest(only)
            else "visual-group:"+NexusCorpusProtocol.digest(only)
    }
    private fun visualSpace(row:JSONObject)=
        "E01.artwork.latent/"+NexusCorpusProtocol.digest(latentBinding(row).apply{remove("revision")})
    private fun visualReceipt(sha:String,source:JSONObject?,row:JSONObject)=NexusCorpusProtocol.digest(
        JSONObject().put("schema","nexus.personal.native-artwork-representation/1")
            .put("sourceSha256",sha).put("observation",row).put("sourceGrant",source?:JSONObject.NULL))
    private fun workFor(sha:String,cohort:String)=NexusPersonalUnderstanding.Work("Artworks","sha:$sha",cohort)
    private fun sharedBatch(c:Context,stop:()->Boolean):List<SharedVector>{
        val result=ArrayList<SharedVector>()
        Database(c).use{h->
            val db=h.readableDatabase
            db.rawQuery("""SELECT o.sha,o.rating_sha,o.cohort,o.embedding,v.event,v.observed FROM observations o
                LEFT JOIN personal_vectors v ON v.k='generated:'||o.sha
                WHERE o.embedding IS NOT NULL AND o.sha=o.rating_sha AND (v.exported IS NULL OR v.exported=0)
                AND COALESCE(v.revoked,0)=0 AND COALESCE(v.retry_at,0)<=?
                ORDER BY o.sha LIMIT 16""",arrayOf(System.currentTimeMillis().toString())).use{rows->
                while(rows.moveToNext()&&!stop()){
                    val sha=rows.getString(0);val row=JSONObject(rows.getString(3))
                    result.add(SharedVector("generated:$sha",sha,sharedCohort(null,rows.getString(2),sha),null,row,
                        if(rows.isNull(4))null else rows.getString(4),rows.getLong(5)))
                }
            }
            db.rawQuery("""SELECT o.id,o.sha,o.source,o.cohort,o.embedding,v.event,v.observed FROM library_observations o
                LEFT JOIN personal_vectors v ON v.k='library:'||o.id
                WHERE (v.exported IS NULL OR v.exported=0) AND (v.revoked IS NULL OR v.revoked=0)
                AND COALESCE(v.retry_at,0)<=? ORDER BY o.id LIMIT 16""",arrayOf(System.currentTimeMillis().toString())).use{rows->
                while(rows.moveToNext()&&!stop()){
                    val sha=rows.getString(1);val evidence=JSONObject(rows.getString(2))
                    result.add(SharedVector("library:"+rows.getString(0),sha,sharedCohort(evidence,rows.getString(3),sha),evidence,
                        JSONObject(rows.getString(4)),if(rows.isNull(5))null else rows.getString(5),rows.getLong(6)))
                }
            }
        }
        return result
    }
    private fun liveSource(c:Context,source:JSONObject):Boolean=try{NexusCorpusEvidence.checkPinned(c,source);true}
        catch(e:NexusCorpusProtocol.Denied){if(e.code=="REVOKED")false else throw e}
    private fun liveSource(reader:NexusCorpusEvidence.Reader,source:JSONObject):Boolean=try{NexusCorpusEvidence.checkPinned(reader,source);true}
        catch(e:NexusCorpusProtocol.Denied){if(e.code=="REVOKED")false else throw e}
    private fun revokeVector(c:Context,key:String,sha:String,cohort:String,space:String,revision:String,event:String){
        // Durably reserve a distinct withdrawal event before crossing the
        // authority DB boundary. A replay after process death is identical.
        val withdrawnAt=Database(c).use{h->
            val db=h.writableDatabase
            db.execSQL("UPDATE personal_vectors SET withdraw_at=? WHERE k=? AND event=? AND withdraw_at=0",
                arrayOf(System.currentTimeMillis(),key,event))
            db.rawQuery("SELECT withdraw_at FROM personal_vectors WHERE k=? AND event=?",arrayOf(key,event)).use{
                if(it.moveToFirst())it.getLong(0)else 0L
            }
        }
        if(withdrawnAt==0L)return
        if(event.isNotBlank()&&space.isNotBlank()&&revision.isNotBlank())
            NexusPersonalUnderstanding.retractRepresentation(c,workFor(sha,cohort),space,revision,
                "native-e01-withdraw:"+NexusCorpusProtocol.digest(event+":"+withdrawnAt),withdrawnAt)
        Database(c).use{h->
            val db=h.writableDatabase;db.beginTransactionNonExclusive()
            try{
                db.execSQL("UPDATE personal_vectors SET revoked=1 WHERE k=? AND event=?",arrayOf(key,event))
                // Alternative currently verified grants can recover the same
                // source representation; they never add another rating.
                db.execSQL("UPDATE personal_vectors SET exported=0,event='',observed=0,retry_at=0,withdraw_at=0 WHERE sha=? AND space=? AND revision=? AND revoked=0",
                    arrayOf(sha,space,revision))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    /** Short durable export/revalidation slices. Existing E01 retained
     * records can be reused even if its numerical training is not running. */
    @Synchronized internal fun syncPersonal(c:Context,stop:()->Boolean):Boolean{
        if(stop()||Thread.currentThread().isInterrupted)return false
        var progressed=false
        val prefs=c.getSharedPreferences("nexus-personal-visual-frontier",Context.MODE_PRIVATE)
        val evidenceRevision=NexusCorpusEvidence.revision(c)
        // Recheck stored grants only on source-evidence changes. Scan the
        // bounded retained-vector ledger, never enumerate the Library.
        if(prefs.getString("checked",null)!=evidenceRevision){
            val marker=if(prefs.getString("target",null)==evidenceRevision)prefs.getString("after","").orEmpty()else ""
            val rows=Database(c).use{h->h.readableDatabase.rawQuery("""SELECT k,sha,cohort,space,revision,event,source
                FROM personal_vectors WHERE source IS NOT NULL AND revoked=0 AND k>? ORDER BY k LIMIT 32""",arrayOf(marker)).use{r->
                buildList{while(r.moveToNext())add(List(7){i->r.getString(i)})}
            }}
            var after=marker
            NexusCorpusEvidence.Reader(c).use{reader->
                for(row in rows){
                    if(stop()||Thread.currentThread().isInterrupted)break
                    val live=liveSource(reader,JSONObject(row[6]))
                    if(!live){
                        // Removing the vector cannot delete an independently
                        // recorded rating, preference, or other observation.
                        revokeVector(c,row[0],row[1],row[2],row[3],row[4],row[5])
                        progressed=true
                    }
                    after=row[0]
                    check(prefs.edit().putString("target",evidenceRevision).putString("after",after).commit())
                }
            }
            if(rows.size<32&&(rows.isEmpty()||after==rows.last()[0])&&!stop()&&NexusCorpusEvidence.revision(c)==evidenceRevision){
                check(prefs.edit().putString("checked",evidenceRevision).remove("target").remove("after").commit())
            }
            if(rows.isNotEmpty())progressed=true
        }
        for(value in sharedBatch(c,stop)){
            if(stop()||Thread.currentThread().isInterrupted)break
            // No opinion is emitted. A cleared rating stays unknown in
            // the authority; the existing verified representation can
            // still describe that work for a future supported prediction.
            val source=value.source
            var event=""
            var space=""
            var revision=""
            var receipt=""
            try{
                val row=checkNotNull(latent(JSONObject().put("rgbaSha256",value.embedding.getString("fullRasterSha256"))
                    .put("latentPreference",value.embedding)))
                space=visualSpace(row);revision=row.getString("revision");receipt=visualReceipt(value.sha,source,row)
                val prefix="native-e01:"+NexusCorpusProtocol.digest(value.key+":"+revision+":"+receipt)+":"
                val observed=value.observed.takeIf{value.event?.startsWith(prefix)==true&&it>0}?:System.currentTimeMillis()
                event=prefix+observed
                val pendingWithdrawal=Database(c).use{h->h.readableDatabase.rawQuery(
                    "SELECT withdraw_at FROM personal_vectors WHERE k=? AND event=?",arrayOf(value.key,event)).use{
                        if(it.moveToFirst())it.getLong(0)else 0L
                    }}
                if(pendingWithdrawal>0){revokeVector(c,value.key,value.sha,value.cohort,space,revision,event);progressed=true;continue}
                Database(c).use{h->h.writableDatabase.execSQL("""INSERT OR REPLACE INTO personal_vectors
                    (k,sha,cohort,space,revision,receipt,event,source,observed,exported,revoked)
                    VALUES(?,?,?,?,?,?,?,?,?,0,0)""",arrayOf(value.key,value.sha,value.cohort,space,revision,receipt,event,source?.toString(),observed))}
                if(source!=null){
                    val rights=source.optJSONObject("memoryRights")
                    val authorized=rights!=null&&rights.opt("remember")==true&&rights.opt("learn")==true&&
                        rights.optString("rightsReceipt").isNotBlank()&&row.optString("sourceOriginalSha256")==value.sha
                    if(!authorized||!liveSource(c,source)){
                        revokeVector(c,value.key,value.sha,value.cohort,space,revision,event)
                        progressed=true;continue
                    }
                }
                val array=row.getJSONArray("features")
                val representation=NexusPersonalUnderstanding.Representation(space,revision,value.sha,
                    (0 until array.length()).map{array.getDouble(it)},receipt)
                NexusPersonalUnderstanding.recordRepresentation(c,workFor(value.sha,value.cohort),representation,event,observed)
                // A rights change between export and commit is reconciled
                // immediately rather than leaving a stale active vector.
                if(source!=null&&!liveSource(c,source))revokeVector(c,value.key,value.sha,value.cohort,space,revision,event)
                else Database(c).use{h->h.writableDatabase.execSQL("UPDATE personal_vectors SET exported=1 WHERE k=? AND event=?",arrayOf(value.key,event))}
                progressed=true
            }catch(e:Exception){
                if(stop()||Thread.currentThread().isInterrupted)break
                // Park only the failed source. Other independent native
                // representations can continue; no success or evidence is
                // invented for this export.
                val retry=System.currentTimeMillis()+60_000L
                Database(c).use{h->h.writableDatabase.execSQL("""INSERT INTO personal_vectors
                    (k,sha,cohort,space,revision,receipt,event,source,observed,retry_at,issue)
                    VALUES(?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(k) DO UPDATE SET retry_at=excluded.retry_at,issue=excluded.issue""",
                    arrayOf(value.key,value.sha,value.cohort,space,revision,receipt,event,source?.toString(),
                        event.substringAfterLast(':').toLongOrNull()?:value.observed.takeIf{it>0}?:System.currentTimeMillis(),retry,e.javaClass.simpleName))}
            }
        }
        return progressed
    }
    @Synchronized internal fun rebuildLibraryPreferences(c:Context){rebuild(c)}

    /** Observe new owner ratings made anywhere in the ordinary Library.
     * Page the result index rather than rereading the entire image collection.
     * Only the owner's actual rated E01 products have this common measured
     * representation; unobserved external originals are not fabricated into
     * equivalent feature rows. */
    @Synchronized fun refresh(c:Context,signal:android.os.CancellationSignal){
        val filter=NexusResultIndex.Filter(profile="E01",mediaOnly=true,mime="image/png")
        val prefs=c.getSharedPreferences("e01-signed-preference-observation",Context.MODE_PRIVATE)
        val cursor=prefs.getString("cursor",null)?.let{NexusResultIndex.Cursor.decode(filter.scope(),it)}
        val page=NexusResultIndex.page(c,filter,cursor,16)
        val registry=NexusRegistry(c)
        var changed=false
        val known=Database(c).use{db->db.readableDatabase.rawQuery("SELECT sha,rating_sha,score FROM observations",null).use{rows->
            buildMap{while(rows.moveToNext())put(rows.getString(0),rows.getString(1) to (if(rows.isNull(2))PersonalRating.UNRATED else rows.getInt(2)))}
        }}
        for(item in page.items){
            signal.throwIfCanceled()
            val saved=item.media?:continue
            val identity=runCatching{NexusArtworkLibrary.ratingIdentity(c,saved)}.getOrNull()?:continue
            val rating=registry.fileRating(identity)
            if(!PersonalRating.isScore(rating)||known[saved.sha]==(identity to rating))continue
            val review=runCatching{NexusArtworkLibrary.review(c,saved,signal)}.getOrNull()?:continue
            signal.throwIfCanceled();upsert(c,saved,review.native);changed=true
        }
        if(changed||known.any{(_,rating)->registry.fileRating(rating.first)!=rating.second})rebuild(c)
        signal.throwIfCanceled()
        prefs.edit().putString("cursor",page.next?.encode(filter.scope())).commit()
    }
    internal fun collectionStatus(c:Context,message:String){
        c.getSharedPreferences("e01-signed-preference-observation",Context.MODE_PRIVATE).edit().putString("libraryStatus",message.take(300)).apply()
    }
    fun collectionStatus(c:Context):String?=c.getSharedPreferences("e01-signed-preference-observation",Context.MODE_PRIVATE).getString("libraryStatus",null)
    fun summary(c:Context):String=runCatching{
        val model=JSONObject(file(c).readFully().toString(Charsets.UTF_8));val n=model.getInt("samples")
        val bank=runCatching{JSONObject(latentFile(c).readFully().toString(Charsets.UTF_8))}.getOrNull()
        val library=bank?.optInt("libraryRatedWorks")?:0
        val models=bank?.optJSONArray("models")
        val libraryCurrent=runCatching{bank!=null&&bank.optString("sourceEvidenceRevision")==NexusCorpusEvidence.revision(c)}.getOrDefault(false)
        val qualified=if(models==null)emptyList()else (0 until models.length()).map{models.getJSONObject(it)}
            .filter{it.optString("state")=="held-out-owner-preference-prediction"&&(it.optString("cohortSource")!="library"||libraryCurrent)}
        if(qualified.isNotEmpty()){
            val best=qualified.minBy{it.getDouble("heldOutMae")}
            "$n rated Artwork results + $library rated Library examples · learned visual preference qualified (${qualified.size} source-bound models) · held-out error ${String.format(java.util.Locale.ROOT,"%.1f",best.getDouble("heldOutMae"))} points"
        }else if(model.optString("state")=="held-out-owner-preference-prediction")
            "$n owner-rated works · held-out error ${String.format(java.util.Locale.ROOT,"%.1f",model.getDouble("heldOutMae"))} points"
        else "$n owner-rated works · preference still unqualified"
    }.getOrDefault("No learned owner preference yet")
    @Synchronized private fun rebuild(c:Context){
        val examples=mutableListOf<Example>();val registry=NexusRegistry(c)
        val embeddings=linkedMapOf<String,Pair<JSONObject,MutableList<Example>>>()
        val generatedRatings=mutableSetOf<String>();var libraryRated=0
        val evidenceRevision=NexusCorpusEvidence.revision(c)
        Database(c).use{helper->
            val db=helper.writableDatabase
            val changed=mutableListOf<Pair<String,Int>>()
            db.rawQuery("SELECT sha,cohort,score,features,rating_sha,embedding FROM observations",null).use{rows->
                while(rows.moveToNext()){
                    val sha=rows.getString(0);val actual=registry.fileRating(rows.getString(4))
                    if(actual!=(if(rows.isNull(2))PersonalRating.UNRATED else rows.getInt(2)))changed.add(sha to actual)
                    if(!PersonalRating.isScore(actual))continue
                    generatedRatings.add(rows.getString(4))
                    val a=JSONArray(rows.getString(3));require(a.length()==DIM)
                    examples.add(Example(rows.getString(1),actual.toDouble(),DoubleArray(DIM){a.getDouble(it)}))
                    if(!rows.isNull(5)){
                        val row=JSONObject(rows.getString(5));val binding=latentBinding(row).put("cohortSource","produced")
                        val key=NexusCorpusProtocol.digest(binding);val set=embeddings.getOrPut(key){binding to mutableListOf()}
                        set.second.add(Example(rows.getString(1),actual.toDouble(),latentFeatures(row)))
                    }
                }
            }
            for((sha,score) in changed)if(!PersonalRating.isScore(score))db.execSQL("UPDATE observations SET score=NULL WHERE sha=?",arrayOf(sha))else db.execSQL("UPDATE observations SET score=? WHERE sha=?",arrayOf(score,sha))
            val invalid=mutableListOf<String>()
            val externalSeen=mutableSetOf<String>()
            NexusCorpusEvidence.Reader(c).use{reader->
                db.rawQuery("SELECT id,sha,source,cohort,embedding FROM library_observations",null).use{rows->
                    while(rows.moveToNext()){
                        val sha=rows.getString(1);val actual=registry.fileRating(sha)
                        if(!PersonalRating.isScore(actual)||sha in generatedRatings)continue
                        val source=JSONObject(rows.getString(2))
                        val current=runCatching{NexusCorpusEvidence.checkPinned(reader,source)}.isSuccess
                        if(!current){invalid.add(rows.getString(0));continue}
                        val row=JSONObject(rows.getString(4));require(row.getString("sourceOriginalSha256")==sha)
                        val binding=latentBinding(row).put("cohortSource","library");val key=NexusCorpusProtocol.digest(binding)
                        if(!externalSeen.add("$key/$sha"))continue
                        val set=embeddings.getOrPut(key){binding to mutableListOf()}
                        set.second.add(Example(rows.getString(3),actual.toDouble(),latentFeatures(row)));libraryRated++
                    }
                }
            }
            for(id in invalid)db.delete("library_observations","id=?",arrayOf(id))
        }
        writeModel(file(c),evaluate(examples,DIM,VERSION))
        val models=JSONArray()
        for((binding,rows) in embeddings.values){
            val dim=rows.firstOrNull()?.features?.size?:continue
            if(rows.any{it.features.size!=dim})continue
            val model=evaluate(rows,dim,LATENT)
            binding.keys().forEach{field->model.put(field,binding.get(field))}
            models.put(model)
        }
        require(NexusCorpusEvidence.revision(c)==evidenceRevision){"Artwork source evidence changed while learning owner preferences; retry"}
        writeModel(latentFile(c),JSONObject().put("schema",LATENT_BANK).put("models",models)
            .put("libraryRatedWorks",libraryRated).put("sourceEvidenceRevision",evidenceRevision))
    }
    private fun writeModel(atomic:AtomicFile,model:JSONObject){
        val out=atomic.startWrite()
        try{out.write(model.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(out)}catch(e:Throwable){atomic.failWrite(out);throw e}
    }
    internal fun evaluate(examples:List<Example>,dim:Int,schema:String):JSONObject{
        // Connected cohorts, not just identical selections. A work with A+B
        // must not teach a held-out A+C work through A. Unknown or legacy
        // cohorts are kept together rather than assumed independent.
        val parent=HashMap<String,String>()
        fun keys(e:Example):List<String> = runCatching{
            val a=JSONArray(e.group);(0 until a.length()).map{a.getString(it)}
        }.getOrDefault(emptyList()).ifEmpty{listOf("unlocalized-owner-work")}
        fun root(value:String):String{
            var r=value
            while(parent[r]!=null&&parent[r]!=r)r=checkNotNull(parent[r])
            var i=value
            while(parent[i]!=null&&parent[i]!=r){val next=checkNotNull(parent[i]);parent[i]=r;i=next}
            return r
        }
        for(e in examples){val ids=keys(e);val first=root(ids.first());for(id in ids.drop(1)){val next=root(id);if(next!=first)parent[next]=first}}
        val groups=examples.groupBy{root(keys(it).first())};val all=Stats(dim);examples.forEach(all::add)
        // The entire connected cohort is held out together. For a large
        // actual Library, balance complete cohorts into deterministic folds
        // rather than solving an 81-variable system for every single source
        // work. Every actual rating is still tested once; no data is dropped.
        val folds:List<List<Example>> = if(groups.size<=8)groups.values.toList()else{
            val slots=List(5){mutableListOf<Example>()}
            for(entry in groups.entries.sortedWith(compareByDescending<Map.Entry<String,List<Example>>>{it.value.size}.thenBy{it.key})){
                slots.minBy{it.size}.addAll(entry.value)
            }
            slots
        }
        var error=0.0;var baseline=0.0;var tested=0
        if(groups.size>=2)for(rows in folds){
            val holdout=Stats(dim);rows.forEach(holdout::add)
            val training=all.minus(holdout);val model=fit(training)?:continue
            val mean=training.total/training.n
            for(row in rows){error+=abs(prediction(model,row.features)-row.score);baseline+=abs(mean-row.score);tested++}
        }
        val coeff=fit(all)
        val model=if(coeff!=null&&tested==examples.size&&tested>0&&error<baseline){
            JSONObject().put("schema",schema).put("samples",all.n).put("cohorts",groups.size)
                .put("heldOutMae",error/tested).put("baselineMae",baseline/tested).put("heldOutFolds",folds.size).put("coefficients",JSONArray(coeff.toList()))
                .put("state","held-out-owner-preference-prediction")
        }else JSONObject().put("schema",schema).put("samples",all.n).put("cohorts",groups.size).put("state","unqualified")
        return model
    }
    @Synchronized fun snapshot(c:Context):JSONObject?=runCatching{
        JSONObject(file(c).readFully().toString(Charsets.UTF_8)).takeIf{it.getString("schema")==VERSION&&it.getString("state")=="held-out-owner-preference-prediction"}
    }.getOrNull()
    @Synchronized fun snapshot(c:Context,revision:String,head:String?):JSONObject?{
        val bank=runCatching{JSONObject(latentFile(c).readFully().toString(Charsets.UTF_8)).takeIf{
            it.getString("schema")==LATENT_BANK
        }}.getOrNull()
        val rows=bank?.optJSONArray("models")
        val libraryCurrent=runCatching{bank!=null&&bank.optString("sourceEvidenceRevision")==NexusCorpusEvidence.revision(c)}.getOrDefault(false)
        // The acquired encoder is shared, but independent groups from two
        // different provenance systems are not automatically equivalent.
        // Prefer calibration on actual E01 products once qualified; an
        // independently held-out Library model is a cold-start hypothesis.
        if(rows!=null){
            val models=(0 until rows.length()).map(rows::getJSONObject).filter{model->
                wantsLatent(model,revision,head)&&model.optString("state")=="held-out-owner-preference-prediction"&&
                    (model.optString("cohortSource")!="library"||libraryCurrent)}
            models.firstOrNull{it.optString("cohortSource","produced")=="produced"}?.let{return it}
            models.firstOrNull{it.optString("cohortSource")=="library"}?.let{return it}
        }
        return snapshot(c)
    }
    fun prefer(model:JSONObject?,old:JSONObject,oldFull:JSONObject,next:JSONObject,nextFull:JSONObject):Boolean{
        if(model==null||model.optString("state")!="held-out-owner-preference-prediction")return false
        if(model.optString("schema")==LATENT){
            val a=latent(oldFull)?:return false;val z=latent(nextFull)?:return false
            if(!wantsLatent(model,a.getString("revision"),a.getString("artworkHead"))||!wantsLatent(model,z.getString("revision"),z.getString("artworkHead"))||
                model.getJSONArray("latentShape").toString()!=a.getJSONArray("nativeLatentShape").toString()||
                model.getJSONArray("latentShape").toString()!=z.getJSONArray("nativeLatentShape").toString())return false
            val coefficients=model.getJSONArray("coefficients");val coeff=DoubleArray(coefficients.length()){coefficients.getDouble(it)}
            return prediction(coeff,latentFeatures(z))-prediction(coeff,latentFeatures(a))>model.getDouble("heldOutMae")
        }
        if(model.optString("schema")!=VERSION)return false
        val a=model.getJSONArray("coefficients");require(a.length()==DIM)
        val coefficients=DoubleArray(DIM){a.getDouble(it)}
        val uncertainty=model.getDouble("heldOutMae")
        val left=prediction(coefficients,features(old,oldFull));val right=prediction(coefficients,features(next,nextFull))
        return right-left>uncertainty // A tie or uncertain prediction cannot establish a preference.
    }
}
