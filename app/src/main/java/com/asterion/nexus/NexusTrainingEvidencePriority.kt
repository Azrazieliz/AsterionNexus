package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import kotlin.math.ln1p
import kotlin.math.ln
import kotlin.math.exp
import kotlin.math.abs
import kotlin.math.sqrt

/** Objective difficulty from actual witnessed native construction steps.
 * It selects old replay order only, not content categories or truth labels.
 * Separate stage baselines avoid comparing incomparable loss magnitudes. */
internal object NexusTrainingEvidencePriority {
    const val FIELD="replayOrdering"
    const val POLICY="observed-objective-learning-progress/2"
    const val LEGACY_POLICY="observed-objective-difficulty/1"
    fun supports(policy:String)=policy==POLICY||policy==LEGACY_POLICY
    private val protocol=NexusCorpusProtocol
    private class Database(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-learning-evidence-priority-v1.sqlite",null,2){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE stage(job TEXT NOT NULL,name TEXT NOT NULL,mean REAL NOT NULL,observations INTEGER NOT NULL,last_step INTEGER NOT NULL,PRIMARY KEY(job,name))")
            db.execSQL("CREATE TABLE evidence(job TEXT NOT NULL,sha TEXT NOT NULL,name TEXT NOT NULL,score REAL NOT NULL,observations INTEGER NOT NULL,PRIMARY KEY(job,sha,name))")
            db.execSQL("CREATE INDEX evidence_job_sha ON evidence(job,sha)")
            createAdaptive(db)
        }
        private fun createAdaptive(db:SQLiteDatabase){
            // The bank is an independently acquired lineage, never a global
            // profile/source label. A fresh acquisition has its own bank.
            db.execSQL("CREATE TABLE course(job TEXT PRIMARY KEY, parent TEXT, bank TEXT NOT NULL)")
            db.execSQL("CREATE TABLE objective_stage(bank TEXT NOT NULL,name TEXT NOT NULL,objective TEXT NOT NULL,mean REAL NOT NULL,observations INTEGER NOT NULL,PRIMARY KEY(bank,name,objective))")
            db.execSQL("CREATE TABLE objective_evidence(bank TEXT NOT NULL,sha TEXT NOT NULL,name TEXT NOT NULL,objective TEXT NOT NULL,last_loss REAL NOT NULL,difficulty REAL NOT NULL,change_score REAL NOT NULL,priority REAL NOT NULL,observations INTEGER NOT NULL,PRIMARY KEY(bank,sha,name,objective))")
            db.execSQL("CREATE INDEX objective_evidence_bank_sha ON objective_evidence(bank,sha)")
            db.execSQL("CREATE TABLE current_objective(bank TEXT NOT NULL,name TEXT NOT NULL,objective TEXT NOT NULL,PRIMARY KEY(bank,name))")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){
            require(old==1&&new==2);createAdaptive(db)
        }
    }
    private data class Evidence(val loss:Double,val difficulty:Double,val change:Double,val count:Long)
    private fun bank(db:SQLiteDatabase,job:String):String?=db.rawQuery("SELECT bank FROM course WHERE job=?",arrayOf(job)).use{
        if(it.moveToFirst())it.getString(0)else null
    }
    private fun relative(loss:Double,reference:Double?):Double=if(reference==null)ln1p(1.0) else if(loss==0.0)0.0 else {
        val z=ln(loss)-ln(maxOf(reference,java.lang.Double.MIN_NORMAL))
        maxOf(z,0.0)+ln1p(exp(-abs(z)))
    }
    /** An observed difficulty remains eligible; repeated unchanged outcomes
     * lose ordering priority rather than excluding the original. A later
     * material change reawakens priority. Loss units stay objective-local. */
    internal fun progressPriority(difficulty:Double,change:Double,observations:Long):Double{
        require(difficulty.isFinite()&&difficulty>=0&&change.isFinite()&&change in 0.0..1.0&&observations>0)
        return difficulty*(1.0+change)/(1.0+ln1p(observations.toDouble())*(1.0-change))+ln1p(1.0)/sqrt(observations.toDouble())
    }
    fun observe(c:Context,job:String,progress:JSONObject,parentJob:String?=null) {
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
                // Keep the historical ordering rows above. New courses
                // also retain actual objective-specific learning signals over
                // their exact authorized predecessor chain.
                val objective=last.optString("objective")
                if(protocol.sha.matches(objective)){
                    require(parentJob==null||parentJob!=job)
                    val currentBank=bank(db,job)
                    val inherited=parentJob?.let{bank(db,it)?:it}?:job
                    if(currentBank==null)db.execSQL("INSERT INTO course(job,parent,bank) VALUES(?,?,?)",arrayOf(job,parentJob,inherited))
                    else require(currentBank==inherited)
                    db.execSQL("INSERT OR REPLACE INTO current_objective(bank,name,objective) VALUES(?,?,?)",arrayOf(inherited,stage,objective))
                    val stagePrior=db.rawQuery("SELECT mean,observations FROM objective_stage WHERE bank=? AND name=? AND objective=?",
                        arrayOf(inherited,stage,objective)).use{if(it.moveToFirst())it.getDouble(0) to it.getLong(1)else null}
                    val nStage=Math.addExact(stagePrior?.second?:0L,1L)
                    val meanPrior=stagePrior?.first
                    val normalized=relative(loss,meanPrior)
                    val nextMean=if(meanPrior==null)loss else meanPrior+(loss-meanPrior)/minOf(nStage,32L)
                    db.execSQL("INSERT OR REPLACE INTO objective_stage(bank,name,objective,mean,observations) VALUES(?,?,?,?,?)",
                        arrayOf(inherited,stage,objective,nextMean,nStage))
                    for(sha in identities){
                        val old=db.rawQuery("SELECT last_loss,difficulty,change_score,observations FROM objective_evidence WHERE bank=? AND sha=? AND name=? AND objective=?",
                            arrayOf(inherited,sha,stage,objective)).use{if(it.moveToFirst())Evidence(it.getDouble(0),it.getDouble(1),it.getDouble(2),it.getLong(3))else null}
                        val n=Math.addExact(old?.count?:0L,1L)
                        val scale=maxOf(loss,old?.loss?:loss,java.lang.Double.MIN_NORMAL)
                        val previous=old?.loss?.div(scale)?:loss/scale
                        val now=loss/scale
                        val difference=abs(now-previous)/(abs(now)+abs(previous)+1e-12)
                        val difficulty=if(old==null)normalized else old.difficulty+(normalized-old.difficulty)/minOf(n,8L)
                        val change=if(old==null)0.0 else (old.change+(difference-old.change)/minOf(n,8L)).coerceIn(0.0,1.0)
                        val priority=progressPriority(difficulty,change,n)
                        db.execSQL("INSERT OR REPLACE INTO objective_evidence(bank,sha,name,objective,last_loss,difficulty,change_score,priority,observations) VALUES(?,?,?,?,?,?,?,?,?)",
                            arrayOf(inherited,sha,stage,objective,loss,difficulty,change,priority,n))
                    }
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }}
    }
    fun selection(c:Context,base:JSONObject,prior:NexusArtworkTrainingSetup.Prior?):JSONObject{
        if(prior==null)return base
        val policy=runCatching{Database(c).use{helper->
            val db=helper.readableDatabase
            val adaptive=bank(db,prior.job)?.let{lineage->db.rawQuery("SELECT 1 FROM objective_evidence WHERE bank=? LIMIT 1",arrayOf(lineage)).use{it.moveToFirst()}}==true
            if(adaptive)POLICY else if(db.rawQuery("SELECT 1 FROM evidence WHERE job=? LIMIT 1",arrayOf(prior.job)).use{it.moveToFirst()})LEGACY_POLICY else null
        }}.getOrNull()
        return if(policy!=null)JSONObject(base.toString()).put(FIELD,policy)else base
    }
    /** One explicit targeted course when the Library has not changed. Its
     * size follows the actual objective-specific observed source population
     * and prioritizes the above-average cases. No fixed corpus/image ceiling,
     * no automatic repeated exhaustive passes. */
    fun targetedReplayCount(c:Context,job:String,available:Long):Long?{
        if(available<=0)return null
        return runCatching{Database(c).use{h->
            val db=h.readableDatabase;val lineage=bank(db,job)?:return@use null
            val population="SELECT e.sha,MAX(e.priority) AS priority FROM objective_evidence e JOIN current_objective s ON e.bank=s.bank AND e.name=s.name AND e.objective=s.objective WHERE e.bank=? GROUP BY e.sha"
            val baseline=db.rawQuery("SELECT COUNT(*),AVG(priority) FROM ($population)",arrayOf(lineage)).use{
                if(!it.moveToFirst()||it.getLong(0)==0L||it.isNull(1))return@use null
                it.getLong(0) to it.getDouble(1)
            }?:return@use null
            if(!baseline.second.isFinite())return@use null
            val priority=db.rawQuery("SELECT COUNT(*) FROM ($population) WHERE priority>CAST(? AS REAL)",arrayOf(lineage,baseline.second.toString())).use{
                require(it.moveToFirst());it.getLong(0)
            }
            // Even a tied observed slate permits one explicitly requested
            // fresh viewpoint. The exact signed ordering breaks ties.
            minOf(available,priority.coerceAtLeast(1L))
        }}.getOrNull()
    }
    class Reader(c:Context,private val job:String,policy:String=LEGACY_POLICY):java.io.Closeable {
        private val helper=Database(c)
        private val adaptiveBank=if(policy==POLICY)bank(helper.readableDatabase,job)else null
        fun score(asset:JSONObject):Double {
            val sha=asset.getString("originalSha256")
            adaptiveBank?.let{lineage->
                val observed=helper.readableDatabase.rawQuery("SELECT MAX(e.priority) FROM objective_evidence e JOIN current_objective s ON e.bank=s.bank AND e.name=s.name AND e.objective=s.objective WHERE e.bank=? AND e.sha=?",arrayOf(lineage,sha)).use{
                    if(it.moveToFirst()&&!it.isNull(0))it.getDouble(0)else null
                }
                return observed?.takeIf{it.isFinite()&&it>=0}?:ln1p(1.0)
            }
            return helper.readableDatabase.rawQuery("SELECT MAX(score) FROM evidence WHERE job=? AND sha=?",arrayOf(job,sha)).use{
                if(it.moveToFirst()&&!it.isNull(0))it.getDouble(0)else ln1p(1.0)
            }.takeIf{it.isFinite()&&it>=0}?:ln1p(1.0)
        }
        override fun close(){helper.close()}
    }
}
