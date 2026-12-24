package com.asterion.nexus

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
    private const val VERSION="nexus.e01-owner-preference/1"
    private const val DIM=12
    private const val LATENT="nexus.e01-learned-visual-preference/1"
    private const val LATENT_BANK="nexus.e01-learned-visual-preference-bank/1"
    private class Database(c:Context):SQLiteOpenHelper(c,"nexus-e01-preference.sqlite",null,4){
        private fun library(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE library_observations(id TEXT PRIMARY KEY, sha TEXT NOT NULL, source TEXT NOT NULL, cohort TEXT NOT NULL, embedding TEXT NOT NULL)")
        }
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE observations(sha TEXT PRIMARY KEY, rating_sha TEXT NOT NULL, cohort TEXT NOT NULL, score INTEGER NOT NULL CHECK(score BETWEEN 0 AND 100), features TEXT NOT NULL,embedding TEXT)")
            library(db)
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){
            require(old in 1..3&&new==4)
            if(old==1){
                db.execSQL("ALTER TABLE observations ADD COLUMN rating_sha TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE observations SET rating_sha=sha")
            }
            if(old<3)db.execSQL("ALTER TABLE observations ADD COLUMN embedding TEXT")
            library(db)
        }
    }
    private fun file(c:Context)=AtomicFile(File(c.noBackupFilesDir,"e01-preference-model.json"))
    private fun latentFile(c:Context)=AtomicFile(File(c.noBackupFilesDir,"e01-learned-preference-models.json"))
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
        return x.indices.sumOf{coefficients[it]*x[it]}.coerceIn(0.0,100.0)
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
            if(actual<0)db.writableDatabase.delete("observations","sha=?",arrayOf(saved.sha))else{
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
        val rights=asset.optJSONObject("memoryRights")?:return -1
        if(rights.opt("remember")!=true||rights.opt("learn")!=true||rights.optString("rightsReceipt").isBlank())return -1
        val metadata=asset.getJSONObject("metadata")
        if(metadata.optString("ratingStatus")!="owner-rated")return -1
        val declared=metadata.opt("effectiveOwnerRating") as? Number?:return -1
        val actual=NexusRegistry(c).fileRating(asset.getString("originalSha256"))
        // Do not infer a rating from predictions, old suggestions or a
        // different Core/Registry owner rating. Use current exact agreement.
        return actual.takeIf{it in 0..100&&declared.toInt()==it}?:-1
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
        require(libraryRating(c,asset)>=0)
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
    @Synchronized internal fun rebuildLibraryPreferences(c:Context){rebuild(c)}

    /** Observe new owner ratings made anywhere in the ordinary Library.
     * Page the result index rather than rereading the entire image collection.
     * Only the owner's actual rated E01 products have this common measured
     * representation; unobserved external originals are not fabricated into
     * equivalent feature rows. */
    @Synchronized fun refresh(c:Context,signal:android.os.CancellationSignal){
        val filter=NexusResultIndex.Filter(profile="E01",mediaOnly=true,mime="image/png")
        val prefs=c.getSharedPreferences("e01-preference-observation",Context.MODE_PRIVATE)
        val cursor=prefs.getString("cursor",null)?.let{NexusResultIndex.Cursor.decode(filter.scope(),it)}
        val page=NexusResultIndex.page(c,filter,cursor,16)
        val registry=NexusRegistry(c)
        var changed=false
        val known=Database(c).use{db->db.readableDatabase.rawQuery("SELECT sha,rating_sha,score FROM observations",null).use{rows->
            buildMap{while(rows.moveToNext())put(rows.getString(0),rows.getString(1) to rows.getInt(2))}
        }}
        for(item in page.items){
            signal.throwIfCanceled()
            val saved=item.media?:continue
            val identity=runCatching{NexusArtworkLibrary.ratingIdentity(c,saved)}.getOrNull()?:continue
            val rating=registry.fileRating(identity)
            if(rating<0||known[saved.sha]==(identity to rating))continue
            val review=runCatching{NexusArtworkLibrary.review(c,saved,signal)}.getOrNull()?:continue
            signal.throwIfCanceled();upsert(c,saved,review.native);changed=true
        }
        if(changed||known.any{(_,rating)->registry.fileRating(rating.first)!=rating.second})rebuild(c)
        signal.throwIfCanceled()
        prefs.edit().putString("cursor",page.next?.encode(filter.scope())).commit()
    }
    internal fun collectionStatus(c:Context,message:String){
        c.getSharedPreferences("e01-preference-observation",Context.MODE_PRIVATE).edit().putString("libraryStatus",message.take(300)).apply()
    }
    fun collectionStatus(c:Context):String?=c.getSharedPreferences("e01-preference-observation",Context.MODE_PRIVATE).getString("libraryStatus",null)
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
            "$n rated Artwork results + $library rated Library examples · learned visual preference qualified (${qualified.size} source-bound models) · held-out error ${String.format(java.util.Locale.ROOT,"%.1f",best.getDouble("heldOutMae"))}/100"
        }else if(model.optString("state")=="held-out-owner-preference-prediction")
            "$n owner-rated works · held-out error ${String.format(java.util.Locale.ROOT,"%.1f",model.getDouble("heldOutMae"))}/100"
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
                    if(actual!=rows.getInt(2))changed.add(sha to actual)
                    if(actual<0)continue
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
            for((sha,score) in changed)if(score<0)db.delete("observations","sha=?",arrayOf(sha))else db.execSQL("UPDATE observations SET score=? WHERE sha=?",arrayOf(score,sha))
            val invalid=mutableListOf<String>()
            val externalSeen=mutableSetOf<String>()
            NexusCorpusEvidence.Reader(c).use{reader->
                db.rawQuery("SELECT id,sha,source,cohort,embedding FROM library_observations",null).use{rows->
                    while(rows.moveToNext()){
                        val sha=rows.getString(1);val actual=registry.fileRating(sha)
                        if(actual<0||sha in generatedRatings)continue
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
