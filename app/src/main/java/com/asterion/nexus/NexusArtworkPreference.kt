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
    private class Database(c:Context):SQLiteOpenHelper(c,"nexus-e01-preference.sqlite",null,2){
        override fun onCreate(db:SQLiteDatabase){db.execSQL("CREATE TABLE observations(sha TEXT PRIMARY KEY, rating_sha TEXT NOT NULL, cohort TEXT NOT NULL, score INTEGER NOT NULL CHECK(score BETWEEN 0 AND 100), features TEXT NOT NULL)")}
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){
            require(old==1&&new==2)
            db.execSQL("ALTER TABLE observations ADD COLUMN rating_sha TEXT NOT NULL DEFAULT ''")
            db.execSQL("UPDATE observations SET rating_sha=sha")
        }
    }
    private fun file(c:Context)=AtomicFile(File(c.noBackupFilesDir,"e01-preference-model.json"))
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
    private data class Example(val group:String,val score:Double,val features:DoubleArray)
    private class Stats{
        var n=0;var total=0.0
        val gram=Array(DIM){DoubleArray(DIM)};val xy=DoubleArray(DIM)
        fun add(row:Example){n++;total+=row.score
            for(i in 0 until DIM){xy[i]+=row.features[i]*row.score;for(j in 0 until DIM)gram[i][j]+=row.features[i]*row.features[j]}}
        fun minus(z:Stats)=Stats().also{s->s.n=n-z.n;s.total=total-z.total
            for(i in 0 until DIM){s.xy[i]=xy[i]-z.xy[i];for(j in 0 until DIM)s.gram[i][j]=gram[i][j]-z.gram[i][j]}}
    }
    private fun fit(stats:Stats):DoubleArray?{
        if(stats.n<2)return null
        val ridge=(1 until DIM).sumOf{stats.gram[it][it]}/(DIM-1)*0.01+1e-8
        val matrix=Array(DIM){i->DoubleArray(DIM+1){j->if(j==DIM)stats.xy[i] else stats.gram[i][j]+if(i==j&&i!=0)ridge else 0.0}}
        for(i in 0 until DIM){
            val pivot=(i until DIM).maxByOrNull{abs(matrix[it][i])}?:return null
            if(abs(matrix[pivot][i])<1e-12)return null
            val row=matrix[i];matrix[i]=matrix[pivot];matrix[pivot]=row
            val div=matrix[i][i];for(j in i..DIM)matrix[i][j]/=div
            for(k in 0 until DIM)if(k!=i){val m=matrix[k][i];for(j in i..DIM)matrix[k][j]-=m*matrix[i][j]}
        }
        return DoubleArray(DIM){matrix[it][DIM]}.takeIf{it.all(Double::isFinite)}
    }
    private fun prediction(coefficients:DoubleArray,x:DoubleArray)=(0 until DIM).sumOf{coefficients[it]*x[it]}.coerceIn(0.0,100.0)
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
                val row=ContentValues().apply{put("sha",saved.sha);put("rating_sha",ratingIdentity);put("cohort",cohort(native));put("score",actual);put("features",JSONArray(values.toList()).toString())}
                db.writableDatabase.insertWithOnConflict("observations",null,row,SQLiteDatabase.CONFLICT_REPLACE)
            }
        }
    }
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
    fun summary(c:Context):String=runCatching{
        val model=JSONObject(file(c).readFully().toString(Charsets.UTF_8));val n=model.getInt("samples")
        if(model.optString("state")=="held-out-owner-preference-prediction")
            "$n owner-rated works · held-out error ${String.format(java.util.Locale.ROOT,"%.1f",model.getDouble("heldOutMae"))}/100"
        else "$n owner-rated works · preference still unqualified"
    }.getOrDefault("No learned owner preference yet")
    @Synchronized private fun rebuild(c:Context){
        val examples=mutableListOf<Example>();val registry=NexusRegistry(c)
        Database(c).use{helper->
            val db=helper.writableDatabase
            val changed=mutableListOf<Pair<String,Int>>()
            db.rawQuery("SELECT sha,cohort,score,features,rating_sha FROM observations",null).use{rows->
                while(rows.moveToNext()){
                    val sha=rows.getString(0);val actual=registry.fileRating(rows.getString(4))
                    if(actual!=rows.getInt(2))changed.add(sha to actual)
                    if(actual<0)continue
                    val a=JSONArray(rows.getString(3));require(a.length()==DIM)
                    examples.add(Example(rows.getString(1),actual.toDouble(),DoubleArray(DIM){a.getDouble(it)}))
                }
            }
            for((sha,score) in changed)if(score<0)db.delete("observations","sha=?",arrayOf(sha))else db.execSQL("UPDATE observations SET score=? WHERE sha=?",arrayOf(score,sha))
        }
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
        val groups=examples.groupBy{root(keys(it).first())};val all=Stats();examples.forEach(all::add)
        var error=0.0;var baseline=0.0;var tested=0
        if(groups.size>=2)for(rows in groups.values){
            val holdout=Stats();rows.forEach(holdout::add)
            val training=all.minus(holdout);val model=fit(training)?:continue
            val mean=training.total/training.n
            for(row in rows){error+=abs(prediction(model,row.features)-row.score);baseline+=abs(mean-row.score);tested++}
        }
        val coeff=fit(all)
        val model=if(coeff!=null&&tested==examples.size&&tested>0&&error<baseline){
            JSONObject().put("schema",VERSION).put("samples",all.n).put("cohorts",groups.size)
                .put("heldOutMae",error/tested).put("baselineMae",baseline/tested).put("coefficients",JSONArray(coeff.toList()))
                .put("state","held-out-owner-preference-prediction")
        }else JSONObject().put("schema",VERSION).put("samples",all.n).put("cohorts",groups.size).put("state","unqualified")
        val atomic=file(c);val out=atomic.startWrite()
        try{out.write(model.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(out)}catch(e:Throwable){atomic.failWrite(out);throw e}
    }
    @Synchronized fun snapshot(c:Context):JSONObject?=runCatching{
        JSONObject(file(c).readFully().toString(Charsets.UTF_8)).takeIf{it.getString("schema")==VERSION&&it.getString("state")=="held-out-owner-preference-prediction"}
    }.getOrNull()
    fun prefer(model:JSONObject?,old:JSONObject,oldFull:JSONObject,next:JSONObject,nextFull:JSONObject):Boolean{
        if(model==null||model.optString("schema")!=VERSION||model.optString("state")!="held-out-owner-preference-prediction")return false
        val a=model.getJSONArray("coefficients");require(a.length()==DIM)
        val coefficients=DoubleArray(DIM){a.getDouble(it)}
        val uncertainty=model.getDouble("heldOutMae")
        val left=prediction(coefficients,features(old,oldFull));val right=prediction(coefficients,features(next,nextFull))
        return right-left>uncertainty // A tie or uncertain prediction cannot establish a preference.
    }
}
