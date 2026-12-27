package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

/** Exact original native reconstruction views, not generated pictures or
 * owner ratings. The immutable construction grant remains the sole teacher. */
internal object NexusArtworkLocalizedReplay {
    const val POLICY="asterion.artwork-localized-reconstruction-replay/1"
    const val FOCUS="asterion.independent-packed-artwork-correction/1"
    private val p=NexusCorpusProtocol
    private class Database(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-artwork-localized-replay-v1.sqlite",null,1) {
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE local_view(job TEXT NOT NULL, sha TEXT NOT NULL, revision TEXT NOT NULL, operation TEXT NOT NULL, seed INTEGER NOT NULL, epoch INTEGER NOT NULL, window INTEGER NOT NULL, view TEXT NOT NULL, step INTEGER NOT NULL, loss REAL NOT NULL, wire TEXT NOT NULL, PRIMARY KEY(job,sha,revision,operation,seed,epoch,window))")
            db.execSQL("CREATE INDEX local_view_difficulty ON local_view(job,sha,loss DESC)")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int)=error("Unexpected localized Artwork evidence schema")
    }
    internal fun exact(row:JSONObject,roots:List<String>,view:String):Boolean{
        return row.optString("schema")==POLICY&&row.optString("sourceSha256") in roots&&p.sha.matches(row.optString("sourceSha256"))&&
            p.sha.matches(row.optString("sourceRevision"))&&p.sha.matches(view)&&row.optString("preparedViewDigest")==view&&
            row.optString("operation").startsWith("acquire/prepare/observe/image/")&&row.optString("operation").endsWith("/artwork-texture")&&
            row.optLong("visitSeed",-1L)>=0&&row.optLong("detailEpoch",-1L) in 0..Long.MAX_VALUE/2&&row.optLong("selectedWindow",-1L)>=0&&
            row.optDouble("reconstructionLoss",Double.NaN).let{it.isFinite()&&it>=0.0}&&
            (!row.has("objectiveOutput")||row.optString("objectiveOutput")=="packed_texture_reconstruction"&&p.sha.matches(row.optString("localObjectiveDigest"))&&
                row.optJSONArray("codecRoute")?.let{arr->(0 until arr.length()).map{arr.optString(it)}.let{ids->ids.distinct().size==ids.size&&ids.all{it.matches(Regex("[A-Za-z0-9._-]+"))}}}==true)
    }
    fun observe(c:Context,job:String,observations:List<JSONObject>){
        val valid=observations.mapNotNull{step->
            val row=step.optJSONObject("artworkLocalizedReconstruction")?:return@mapNotNull null
            val roots=step.optJSONArray("evidence")?:return@mapNotNull null
            val at=step.optLong("step",-1L)
            if(at<=0||step.optBoolean("optimizerSkipped")||!exact(row,(0 until roots.length()).map{roots.optString(it)},step.optString("preparedViewDigest")))return@mapNotNull null
            at to row
        }
        if(valid.isEmpty())return
        runCatching{Database(c).use{helper->val db=helper.writableDatabase;db.beginTransactionNonExclusive()
            try{for((step,row) in valid){
                val key=arrayOf(job,row.getString("sourceSha256"),row.getString("sourceRevision"),row.getString("operation"),row.getLong("visitSeed").toString(),row.getLong("detailEpoch").toString(),row.getLong("selectedWindow").toString())
                val previous=db.rawQuery("SELECT step FROM local_view WHERE job=? AND sha=? AND revision=? AND operation=? AND seed=? AND epoch=? AND window=?",key).use{if(it.moveToFirst())it.getLong(0)else 0L}
                if(step<=previous)continue
                db.execSQL("INSERT OR REPLACE INTO local_view(job,sha,revision,operation,seed,epoch,window,view,step,loss,wire) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
                    arrayOf(job,row.getString("sourceSha256"),row.getString("sourceRevision"),row.getString("operation"),row.getLong("visitSeed"),row.getLong("detailEpoch"),row.getLong("selectedWindow"),row.getString("preparedViewDigest"),step,row.getDouble("reconstructionLoss"),row.toString()))
            };db.setTransactionSuccessful()}finally{db.endTransaction()}
        }}
    }
    /** The same actual codec L1 objective has a common scale. Keep one
     * hardest witnessed view per original, preserving every exact view row. */
    class Reader(c:Context,private val job:String):java.io.Closeable {
        private val helper=Database(c)
        val available=helper.readableDatabase.rawQuery("SELECT 1 FROM local_view WHERE job=? LIMIT 1",arrayOf(job)).use{it.moveToFirst()}
        fun priority(sha:String):Double?=helper.readableDatabase.rawQuery("SELECT MAX(loss) FROM local_view WHERE job=? AND sha=?",arrayOf(job,sha)).use{
            if(it.moveToFirst()&&!it.isNull(0))it.getDouble(0).takeIf{v->v.isFinite()&&v>=0}else null
        }
        fun priorities(shas:List<String>):Map<String,Double>{
            val result=HashMap<String,Double>()
            if(!available)return result
            // SQLite bind grants bound one query, not the number of eligible
            // originals. Batches keep original-local evidence exact.
            for(group in shas.distinct().chunked(256)){
                val marks=group.joinToString(","){"?"}
                helper.readableDatabase.rawQuery("SELECT sha,MAX(loss) FROM local_view WHERE job=? AND sha IN ($marks) GROUP BY sha",
                    (listOf(job)+group).toTypedArray()).use{rows->
                    while(rows.moveToNext())if(!rows.isNull(1)){
                        val v=rows.getDouble(1);if(v.isFinite()&&v>=0)result[rows.getString(0)]=v
                    }
                }
            }
            return result
        }
        override fun close(){helper.close()}
    }
    fun targetCount(c:Context,job:String,count:Long):Long?=runCatching{Database(c).use{h->
        if(count<=0)return@use null
        val db=h.readableDatabase
        val population="SELECT sha,MAX(loss) AS difficulty FROM local_view WHERE job=? GROUP BY sha"
        val average=db.rawQuery("SELECT AVG(difficulty) FROM ($population)",arrayOf(job)).use{if(it.moveToFirst()&&!it.isNull(0))it.getDouble(0)else null}?:return@use null
        if(!average.isFinite())return@use null
        val n=db.rawQuery("SELECT COUNT(*) FROM ($population) WHERE difficulty>CAST(? AS REAL)",arrayOf(job,average.toString())).use{check(it.moveToFirst());it.getLong(0)}
        minOf(count,n.coerceAtLeast(1L))
    }}.getOrNull()
    /** Exact plan is frozen with the training job. Fit its actual serialized
     * source references in host metadata headroom, not a fixed image cap. */
    fun plan(c:Context,job:String,revision:String,count:Long,maximumBytes:Long,current:(String)->Boolean):JSONObject?=runCatching{Database(c).use{h->
        if(count<=0||maximumBytes<=0)return@use null
        val views=JSONObject();var bytes=256L
        // This is a covering index by job/sha/loss; no pixels or tensors
        // are reopened until the construction sample is actually selected.
        h.readableDatabase.rawQuery("SELECT sha,wire FROM local_view WHERE job=? AND revision=? ORDER BY loss DESC,sha,epoch,window",arrayOf(job,revision)).use{cursor->
            while(views.length().toLong()<count&&cursor.moveToNext()){
                val sha=cursor.getString(0);if(views.has(sha)||!current(sha))continue
                val wire=cursor.getString(1);val size=Math.addExact(wire.toByteArray(Charsets.UTF_8).size.toLong(),sha.length.toLong()+8L)
                if(Math.addExact(bytes,size)>maximumBytes)break
                views.put(sha,JSONObject(wire));bytes+=size
            }
        }
        if(views.length()==0)null else JSONObject().put("schema",POLICY).put("sourceRevision",revision).put("views",views).apply{
            if(views.keys().asSequence().all{views.getJSONObject(it).optString("objectiveOutput")=="packed_texture_reconstruction"})put("focus",FOCUS)
        }
    }}.getOrNull()
}
