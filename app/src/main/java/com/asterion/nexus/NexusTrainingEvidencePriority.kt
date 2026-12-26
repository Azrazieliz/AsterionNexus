package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import kotlin.math.ln1p
import kotlin.math.ln
import kotlin.math.exp
import kotlin.math.abs

/** Objective difficulty from actual witnessed native construction steps.
 * It selects old replay order only, not content categories or truth labels.
 * Separate stage baselines avoid comparing incomparable loss magnitudes. */
internal object NexusTrainingEvidencePriority {
    const val FIELD="replayOrdering"
    const val POLICY="observed-objective-difficulty/1"
    private val protocol=NexusCorpusProtocol
    private class Database(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-learning-evidence-priority-v1.sqlite",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE stage(job TEXT NOT NULL,name TEXT NOT NULL,mean REAL NOT NULL,observations INTEGER NOT NULL,last_step INTEGER NOT NULL,PRIMARY KEY(job,name))")
            db.execSQL("CREATE TABLE evidence(job TEXT NOT NULL,sha TEXT NOT NULL,name TEXT NOT NULL,score REAL NOT NULL,observations INTEGER NOT NULL,PRIMARY KEY(job,sha,name))")
            db.execSQL("CREATE INDEX evidence_job_sha ON evidence(job,sha)")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int)=error("No priority schema migration")
    }
    fun observe(c:Context,job:String,progress:JSONObject) {
        val last=progress.optJSONObject("last")?:return
        val step=last.optLong("step",-1L)
        val stage=last.optString("stage")
        val loss=last.optDouble("loss",Double.NaN)
        val roots=last.optJSONArray("evidence")?:return
        if(step<=0||stage.isBlank()||!loss.isFinite()||loss<0||last.optBoolean("optimizerSkipped"))return
        val identities=(0 until roots.length()).mapNotNull{roots.opt(it) as? String}.filter(protocol.sha::matches).distinct()
        if(identities.isEmpty())return
        // This is acquisition guidance, not an independent evaluation.
        // Failure to store advisory difficulty must never undo learned state.
        runCatching{Database(c).use{helper->val db=helper.writableDatabase
            db.beginTransactionNonExclusive()
            try{
                val prior=db.rawQuery("SELECT mean,observations,last_step FROM stage WHERE job=? AND name=?",arrayOf(job,stage)).use{
                    if(it.moveToFirst())Triple(it.getDouble(0),it.getLong(1),it.getLong(2))else null
                }
                if(prior!=null&&step<=prior.third)return@use
                val count=(prior?.second?:0L)+1L
                val reference=prior?.first
                // The first observation has no comparative evidence. Then
                // use a scale-relative log loss, not an invented class label.
                val score=if(reference==null)ln1p(1.0) else if(loss==0.0)0.0 else{
                    val z=ln(loss)-ln(maxOf(reference,java.lang.Double.MIN_NORMAL))
                    maxOf(z,0.0)+ln1p(exp(-abs(z)))
                }
                val mean=if(reference==null)loss else reference+(loss-reference)/minOf(count,32L)
                db.execSQL("INSERT OR REPLACE INTO stage(job,name,mean,observations,last_step) VALUES(?,?,?,?,?)",
                    arrayOf(job,stage,mean,count,step))
                for(sha in identities){
                    val old=db.rawQuery("SELECT score,observations FROM evidence WHERE job=? AND sha=? AND name=?",arrayOf(job,sha,stage)).use{
                        if(it.moveToFirst())it.getDouble(0) to it.getLong(1) else null
                    }
                    val n=(old?.second?:0L)+1L
                    val next=if(old==null)score else old.first+(score-old.first)/minOf(n,8L)
                    db.execSQL("INSERT OR REPLACE INTO evidence(job,sha,name,score,observations) VALUES(?,?,?,?,?)",arrayOf(job,sha,stage,next,n))
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }}
    }
    fun selection(c:Context,base:JSONObject,prior:NexusArtworkTrainingSetup.Prior?):JSONObject{
        if(prior==null)return base
        val available=runCatching{Database(c).use{helper->helper.readableDatabase.rawQuery(
            "SELECT 1 FROM evidence WHERE job=? LIMIT 1",arrayOf(prior.job)).use{it.moveToFirst()}}}.getOrDefault(false)
        return if(available)JSONObject(base.toString()).put(FIELD,POLICY)else base
    }
    class Reader(c:Context,private val job:String):java.io.Closeable {
        private val helper=Database(c)
        fun score(asset:JSONObject):Double {
            val sha=asset.getString("originalSha256")
            return helper.readableDatabase.rawQuery("SELECT MAX(score) FROM evidence WHERE job=? AND sha=?",arrayOf(job,sha)).use{
                if(it.moveToFirst()&&!it.isNull(0))it.getDouble(0)else ln1p(1.0)
            }.takeIf{it.isFinite()&&it>=0}?:ln1p(1.0)
        }
        override fun close(){helper.close()}
    }
}
