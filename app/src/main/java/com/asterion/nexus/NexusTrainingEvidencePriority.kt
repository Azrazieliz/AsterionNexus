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
    const val POLICY="observed-exact-view-learning-progress/3"
    const val DIRECTION_POLICY="observed-signed-view-resource-time-yield/6"
    const val COVERAGE_POLICY="observed-directional-coverage-yield/7"
    const val TIME_POLICY="observed-exact-view-resource-time-yield/5"
    const val RESOURCE_POLICY="observed-exact-view-resource-yield/4"
    const val PREVIOUS_POLICY="observed-objective-learning-progress/2"
    const val LEGACY_POLICY="observed-objective-difficulty/1"
    fun exact(policy:String)=policy==POLICY||policy==RESOURCE_POLICY||policy==TIME_POLICY||policy==DIRECTION_POLICY||policy==COVERAGE_POLICY
    fun supports(policy:String)=exact(policy)||policy==PREVIOUS_POLICY||policy==LEGACY_POLICY
    private val protocol=NexusCorpusProtocol
    private class Database(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-learning-evidence-priority-v1.sqlite",null,6){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE stage(job TEXT NOT NULL,name TEXT NOT NULL,mean REAL NOT NULL,observations INTEGER NOT NULL,last_step INTEGER NOT NULL,PRIMARY KEY(job,name))")
            db.execSQL("CREATE TABLE evidence(job TEXT NOT NULL,sha TEXT NOT NULL,name TEXT NOT NULL,score REAL NOT NULL,observations INTEGER NOT NULL,PRIMARY KEY(job,sha,name))")
            db.execSQL("CREATE INDEX evidence_job_sha ON evidence(job,sha)")
            createAdaptive(db);createExactViews(db);createResources(db);createDirectional(db);createCourseProgress(db)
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
        private fun createExactViews(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE exact_view_evidence(bank TEXT NOT NULL,sha TEXT NOT NULL,name TEXT NOT NULL,objective TEXT NOT NULL,difficulty REAL NOT NULL,paired_change REAL NOT NULL,priority REAL NOT NULL,observations INTEGER NOT NULL,paired INTEGER NOT NULL,views INTEGER NOT NULL,PRIMARY KEY(bank,sha,name,objective))")
            db.execSQL("CREATE INDEX exact_view_bank_sha ON exact_view_evidence(bank,sha)")
            db.execSQL("CREATE TABLE prepared_view(bank TEXT NOT NULL,sha TEXT NOT NULL,name TEXT NOT NULL,objective TEXT NOT NULL,view TEXT NOT NULL,last_loss REAL NOT NULL,PRIMARY KEY(bank,sha,name,objective,view))")
        }
        private fun createResources(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE resource_stage(bank TEXT NOT NULL,name TEXT NOT NULL,objective TEXT NOT NULL,mean_work REAL NOT NULL,mean_ns REAL NOT NULL,observations INTEGER NOT NULL,PRIMARY KEY(bank,name,objective))")
            db.execSQL("CREATE TABLE resource_evidence(bank TEXT NOT NULL,sha TEXT NOT NULL,name TEXT NOT NULL,objective TEXT NOT NULL,mean_work REAL NOT NULL,mean_ns REAL NOT NULL,observations INTEGER NOT NULL,PRIMARY KEY(bank,sha,name,objective))")
        }
        private fun createDirectional(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE directional_evidence(bank TEXT NOT NULL,sha TEXT NOT NULL,name TEXT NOT NULL,objective TEXT NOT NULL,net_gain REAL NOT NULL,regression REAL NOT NULL,paired INTEGER NOT NULL,priority REAL NOT NULL,PRIMARY KEY(bank,sha,name,objective))")
        }
        private fun createCourseProgress(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE course_direction(job TEXT NOT NULL,sha TEXT NOT NULL,name TEXT NOT NULL,objective TEXT NOT NULL,gain REAL NOT NULL,regression REAL NOT NULL,paired INTEGER NOT NULL,PRIMARY KEY(job,sha,name,objective))")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){
            require(old in 1..5&&new==6)
            if(old==1)createAdaptive(db)
            if(old<=2){
                createExactViews(db)
                // Historical different-window changes cannot establish paired progress.
                db.execSQL("INSERT INTO exact_view_evidence(bank,sha,name,objective,difficulty,paired_change,priority,observations,paired,views) SELECT bank,sha,name,objective,difficulty,0,difficulty,observations,0,0 FROM objective_evidence")
            }
            // Historical unmetered steps are not assigned invented costs.
            if(old<=3)createResources(db)
            // Historical absolute loss changes carry no direction, so no
            // old oscillation is retroactively labelled improvement.
            if(old<=4)createDirectional(db)
            createCourseProgress(db)
        }
    }
    private val resourceJoin=" LEFT JOIN resource_evidence r ON r.bank=e.bank AND r.sha=e.sha AND r.name=e.name AND r.objective=e.objective LEFT JOIN resource_stage w ON w.bank=e.bank AND w.name=e.name AND w.objective=e.objective"
    // Compare actual numerical work only against the same objective's own
    // observed work baseline. Keep costly hard cases eligible; this is a
    // bounded ordering adjustment, not a quality score or acceptance gate.
    private val resourceScore="CASE WHEN r.mean_work>0 AND w.mean_work>0 THEN e.priority*(0.5+w.mean_work/(w.mean_work+r.mean_work)) ELSE e.priority END"
    // Wall time is real observed native numerical duration, including the
    // selected heterogeneous route. Keep objective-local work as a stable
    // independent denominator; the adjustment is advisory, never an
    // eligibility filter or a claim of quality. Legacy /4 keeps its wire.
    private val timeScore="CASE WHEN r.mean_work>0 AND w.mean_work>0 AND r.mean_ns>0 AND w.mean_ns>0 THEN e.priority*(0.5+0.5*(w.mean_work/(w.mean_work+r.mean_work)+w.mean_ns/(w.mean_ns+r.mean_ns))) ELSE ($resourceScore) END"
    private val directionJoin=" LEFT JOIN directional_evidence d ON d.bank=e.bank AND d.sha=e.sha AND d.name=e.name AND d.objective=e.objective"
    private val directionalTimeScore=timeScore.replace("e.priority","(CASE WHEN d.paired>0 THEN d.priority ELSE e.priority END)")
    // The actual optimizer-observation count for each current objective is
    // already retained. This small-stage join favors relatively under-
    // studied objectives only when the same-view observations establish
    // positive net progress (and not recurrent worsening). It does not
    // manufacture a rare class or equate exposure with learned quality.
    private val coverageJoin=" LEFT JOIN objective_stage coverage ON coverage.bank=e.bank AND coverage.name=e.name AND coverage.objective=e.objective"+
        " LEFT JOIN (SELECT o.bank,AVG(o.observations) AS typical FROM objective_stage o JOIN current_objective s ON o.bank=s.bank AND o.name=s.name AND o.objective=s.objective GROUP BY o.bank) coverage_bank ON coverage_bank.bank=e.bank"
    private val coverageTimeScore="($directionalTimeScore)*(CASE WHEN d.paired>0 AND d.net_gain>0 AND d.net_gain>d.regression AND coverage.observations>0 AND coverage_bank.typical>0 THEN 1.0+0.5*d.net_gain*coverage_bank.typical/(coverage_bank.typical+coverage.observations) ELSE 1.0 END)"
    internal fun coveragePriority(base:Double,gain:Double?,regression:Double?,stageObservations:Double?,typical:Double?):Double{
        require(base.isFinite()&&base>=0)
        if(gain==null||regression==null||stageObservations==null||typical==null||
            !gain.isFinite()||gain<=0||gain>1||!regression.isFinite()||regression<0||gain<=regression||
            !stageObservations.isFinite()||stageObservations<=0||!typical.isFinite()||typical<=0)return base
        val scale=maxOf(typical,stageObservations);val relative=(typical/scale)/(typical/scale+stageObservations/scale)
        return base*(1.0+0.5*gain*relative)
    }
    private fun hasDirectional(db:SQLiteDatabase,bank:String)=db.rawQuery("SELECT 1 FROM directional_evidence WHERE bank=? AND paired>0 LIMIT 1",arrayOf(bank)).use{it.moveToFirst()}
    internal fun timePriority(priority:Double,baselineWork:Double?,actualWork:Double?,baselineNs:Double?,actualNs:Double?):Double{
        require(priority.isFinite()&&priority>=0)
        fun ratio(a:Double?,z:Double?):Double?{
            if(a==null||z==null||!a.isFinite()||!z.isFinite()||a<=0||z<=0)return null
            val scale=maxOf(a,z);return (a/scale)/(a/scale+z/scale)
        }
        val work=ratio(baselineWork,actualWork)?:return priority
        val time=ratio(baselineNs,actualNs)?:return priority*(0.5+work)
        return priority*(0.5+0.5*(work+time))
    }
    internal fun resourcePriority(priority:Double,baseline:Double?,actual:Double?):Double{
        require(priority.isFinite()&&priority>=0)
        if(baseline==null||actual==null||!baseline.isFinite()||!actual.isFinite()||baseline<=0||actual<=0)return priority
        val scale=maxOf(baseline,actual);val left=baseline/scale;val right=actual/scale
        return priority*(0.5+left/(left+right))
    }
    private fun hasResource(db:SQLiteDatabase,bank:String):Boolean=db.rawQuery("SELECT 1 FROM resource_evidence WHERE bank=? LIMIT 1",arrayOf(bank)).use{it.moveToFirst()}
    private fun retainCost(db:SQLiteDatabase,table:String,keys:List<String>,work:Double,elapsed:Double){
        require(table in setOf("resource_stage","resource_evidence"))
        val columns=if(table=="resource_stage")listOf("bank","name","objective")else listOf("bank","sha","name","objective")
        require(keys.size==columns.size&&work>0&&elapsed>0)
        val old=db.rawQuery("SELECT mean_work,mean_ns,observations FROM $table WHERE "+columns.joinToString(" AND "){"$it=?"},keys.toTypedArray()).use{
            if(it.moveToFirst())Triple(it.getDouble(0),it.getDouble(1),it.getLong(2))else null}
        val n=Math.addExact(old?.third?:0L,1L);val divisor=minOf(n,32L)
        val mw=old?.let{it.first+(work-it.first)/divisor}?:work;val mt=old?.let{it.second+(elapsed-it.second)/divisor}?:elapsed
        db.execSQL("INSERT OR REPLACE INTO $table ("+columns.joinToString(",")+",mean_work,mean_ns,observations) VALUES ("+List(columns.size+3){"?"}.joinToString(",")+")",(keys+listOf(mw,mt,n)).toTypedArray())
    }
    private data class Evidence(val loss:Double,val difficulty:Double,val change:Double,val count:Long)
    private data class ExactEvidence(val difficulty:Double,val change:Double,val count:Long,val paired:Long,val views:Long)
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
    internal fun pairedChange(previousView:String?,currentView:String?,previousLoss:Double?,loss:Double):Double?{
        if(previousView==null||currentView==null||previousView!=currentView||previousLoss==null)return null
        require(previousLoss.isFinite()&&previousLoss>=0&&loss.isFinite()&&loss>=0)
        val scale=maxOf(loss,previousLoss,java.lang.Double.MIN_NORMAL)
        val before=previousLoss/scale;val now=loss/scale
        return abs(now-before)/(abs(now)+abs(before)+1e-12)
    }
    internal fun signedPairedChange(previousView:String?,currentView:String?,previousLoss:Double?,loss:Double):Double?{
        if(previousView==null||currentView==null||previousView!=currentView||previousLoss==null)return null
        require(previousLoss.isFinite()&&previousLoss>=0&&loss.isFinite()&&loss>=0)
        val scale=maxOf(loss,previousLoss,java.lang.Double.MIN_NORMAL)
        val before=previousLoss/scale;val now=loss/scale
        return (before-now)/(abs(now)+abs(before)+1e-12)
    }
    /** Actual improvement, not absolute movement. Regressing/oscillating
     * evidence remains eligible for diagnosis but cannot masquerade as
     * sustained competence gained. This only changes advisory replay order. */
    internal fun directionalPriority(difficulty:Double,netGain:Double,regression:Double,observations:Long):Double{
        require(netGain.isFinite()&&netGain in -1.0..1.0&&regression.isFinite()&&regression in 0.0..1.0)
        return progressPriority(difficulty,netGain.coerceAtLeast(0.0),observations)+
            0.25*difficulty*regression/sqrt(observations.toDouble())
    }
    /** New numerical slices publish the exact committed optimizer steps,
     * not merely their final sample. Older signed progress keeps its original
     * one-step fallback. An empty new receipt is not a request to relearn. */
    internal fun observations(progress:JSONObject):List<JSONObject>{
        val batch=progress.optJSONObject("stepTeachingObservations")
            ?:return listOfNotNull(progress.optJSONObject("last"))
        require(batch.getString("schema")=="asterion.native-teaching-step-observations/1"&&
            batch.get("independentQualityVerified")==false)
        val rows=batch.getJSONArray("steps")
        val end=progress.getLong("step")
        var previous=0L
        return (0 until rows.length()).map{i->
            val row=rows.getJSONObject(i);val step=row.getLong("step")
            require(step>previous&&step<=end)
            previous=step
            row
        }
    }
    fun observe(c:Context,job:String,progress:JSONObject,parentJob:String?=null) {
        // This is acquisition guidance, not an independent evaluation.
        // Failure to store advisory difficulty must never undo learned state.
        runCatching{val observations=observations(progress)
            if(observations.isEmpty())return@runCatching
            NexusArtworkLocalizedReplay.observe(c,job,observations)
            Database(c).use{helper->val db=helper.writableDatabase
            db.beginTransactionNonExclusive()
            try{
                for(last in observations){
                val step=last.optLong("step",-1L)
                val stage=last.optString("stage")
                val loss=last.optDouble("loss",Double.NaN)
                val roots=last.optJSONArray("evidence")?:continue
                if(step<=0||stage.isBlank()||!loss.isFinite()||loss<0||last.optBoolean("optimizerSkipped"))continue
                val identities=(0 until roots.length()).mapNotNull{roots.opt(it) as? String}.filter(protocol.sha::matches).distinct()
                if(identities.isEmpty())continue
                val prior=db.rawQuery("SELECT mean,observations,last_step FROM stage WHERE job=? AND name=?",arrayOf(job,stage)).use{
                    if(it.moveToFirst())Triple(it.getDouble(0),it.getLong(1),it.getLong(2))else null
                }
                if(prior!=null&&step<=prior.third)continue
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
                    val numericalWork=last.optLong("numericalWorkUnits",-1L).toDouble()
                    val numericalTime=last.optLong("numericalElapsedNanoseconds",-1L).toDouble()
                    val metered=numericalWork>0&&numericalTime>0
                    if(metered)retainCost(db,"resource_stage",listOf(inherited,stage,objective),numericalWork,numericalTime)
                    for(sha in identities){
                        if(metered)retainCost(db,"resource_evidence",listOf(inherited,sha,stage,objective),numericalWork,numericalTime)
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
                        // Separate exact prepared-view comparisons from
                        // different-crop/clock novelty at original level.
                        val exact=db.rawQuery("SELECT difficulty,paired_change,observations,paired,views FROM exact_view_evidence WHERE bank=? AND sha=? AND name=? AND objective=?",
                            arrayOf(inherited,sha,stage,objective)).use{if(it.moveToFirst())ExactEvidence(it.getDouble(0),it.getDouble(1),it.getLong(2),it.getLong(3),it.getLong(4))else null}
                        val actualView=last.optString("preparedViewDigest").takeIf(protocol.sha::matches)
                        val beforeView=actualView?.let{view->db.rawQuery("SELECT last_loss FROM prepared_view WHERE bank=? AND sha=? AND name=? AND objective=? AND view=?",
                            arrayOf(inherited,sha,stage,objective,view)).use{if(it.moveToFirst())it.getDouble(0)else null}}
                        val paired=pairedChange(actualView.takeIf{beforeView!=null},actualView,beforeView,loss)
                        val newView=actualView!=null&&beforeView==null
                        if(actualView!=null)db.execSQL("INSERT OR REPLACE INTO prepared_view(bank,sha,name,objective,view,last_loss) VALUES(?,?,?,?,?,?)",
                            arrayOf(inherited,sha,stage,objective,actualView,loss))
                        val exactN=Math.addExact(exact?.count?:0L,1L)
                        val pairN=Math.addExact(exact?.paired?:0L,if(paired!=null)1L else 0L)
                        val viewN=Math.addExact(exact?.views?:0L,if(newView)1L else 0L)
                        val exactDifficulty=if(exact==null)normalized else exact.difficulty+(normalized-exact.difficulty)/minOf(exactN,8L)
                        val oldSignal=exact?.change?:0.0
                        val pairSignal=if(paired==null)oldSignal else (oldSignal+(paired-oldSignal)/minOf(pairN,8L)).coerceIn(0.0,1.0)
                        val exactPriority=progressPriority(exactDifficulty,pairSignal,exactN)+if(newView)ln1p(1.0)/sqrt(viewN.toDouble()) else 0.0
                        db.execSQL("INSERT OR REPLACE INTO exact_view_evidence(bank,sha,name,objective,difficulty,paired_change,priority,observations,paired,views) VALUES(?,?,?,?,?,?,?,?,?,?)",
                            arrayOf(inherited,sha,stage,objective,exactDifficulty,pairSignal,exactPriority,exactN,pairN,viewN))
                        val signed=signedPairedChange(actualView.takeIf{beforeView!=null},actualView,beforeView,loss)
                        if(signed!=null){
                            val local=db.rawQuery("SELECT gain,regression,paired FROM course_direction WHERE job=? AND sha=? AND name=? AND objective=?",
                                arrayOf(job,sha,stage,objective)).use{if(it.moveToFirst())Triple(it.getDouble(0),it.getDouble(1),it.getLong(2))else null}
                            val n=Math.addExact(local?.third?:0L,1L)
                            val mean=local?.first?:0.0;val bad=local?.second?:0.0
                            // Cumulative, not fading, within this exact course:
                            // earlier regressions cannot be forgotten by the
                            // inherited bank's moving average.
                            db.execSQL("INSERT OR REPLACE INTO course_direction(job,sha,name,objective,gain,regression,paired) VALUES(?,?,?,?,?,?,?)",
                                arrayOf(job,sha,stage,objective,mean+(signed-mean)/n,bad+((-signed).coerceAtLeast(0.0)-bad)/n,n))
                        }
                        val direction=db.rawQuery("SELECT net_gain,regression,paired FROM directional_evidence WHERE bank=? AND sha=? AND name=? AND objective=?",
                            arrayOf(inherited,sha,stage,objective)).use{if(it.moveToFirst())Triple(it.getDouble(0),it.getDouble(1),it.getLong(2))else null}
                        if(signed!=null||direction!=null){
                            val pairs=Math.addExact(direction?.third?:0L,if(signed!=null)1L else 0L)
                            val oldGain=direction?.first?:0.0;val oldRegression=direction?.second?:0.0
                            val divisor=minOf(pairs.coerceAtLeast(1L),8L)
                            val gain=if(signed==null)oldGain else (oldGain+(signed-oldGain)/divisor).coerceIn(-1.0,1.0)
                            val regression=if(signed==null)oldRegression else (oldRegression+((-signed).coerceAtLeast(0.0)-oldRegression)/divisor).coerceIn(0.0,1.0)
                            val directed=directionalPriority(exactDifficulty,gain,regression,exactN)+if(newView)ln1p(1.0)/sqrt(viewN.toDouble()) else 0.0
                            db.execSQL("INSERT OR REPLACE INTO directional_evidence(bank,sha,name,objective,net_gain,regression,paired,priority) VALUES(?,?,?,?,?,?,?,?)",
                                arrayOf(inherited,sha,stage,objective,gain,regression,pairs,directed))
                        }
                    }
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
            val lineage=bank(db,prior.job)
            val exact=lineage?.let{db.rawQuery("SELECT 1 FROM exact_view_evidence WHERE bank=? LIMIT 1",arrayOf(it)).use{row->row.moveToFirst()}}==true
            val adaptive=lineage?.let{db.rawQuery("SELECT 1 FROM objective_evidence WHERE bank=? LIMIT 1",arrayOf(it)).use{row->row.moveToFirst()}}==true
            if(exact&&lineage!=null&&hasDirectional(db,lineage))COVERAGE_POLICY
            else if(exact&&lineage!=null&&hasResource(db,lineage))TIME_POLICY else if(exact)POLICY else if(adaptive)PREVIOUS_POLICY else if(db.rawQuery("SELECT 1 FROM evidence WHERE job=? LIMIT 1",arrayOf(prior.job)).use{it.moveToFirst()})LEGACY_POLICY else null
        }}.getOrNull()
        return if(policy!=null)JSONObject(base.toString()).put(FIELD,policy)else base
    }
    /** All six stages must have exact same-view paired observations. A
     * codec-dominant or tied course uses ordinary shared supervision. */
    fun soundFocus(c:Context,job:String):JSONObject?=runCatching{Database(c).use{h->
        val db=h.readableDatabase;val lineage=bank(db,job)?:return@use null
        val rows=db.rawQuery("SELECT e.name,e.objective,AVG(e.priority),SUM(e.paired),COUNT(*) FROM exact_view_evidence e JOIN current_objective s ON e.bank=s.bank AND e.name=s.name AND e.objective=s.objective WHERE e.bank=? GROUP BY e.name,e.objective ORDER BY e.name",arrayOf(lineage)).use{r->
            buildList{while(r.moveToNext()){
                val stage=r.getString(0).removePrefix("stage-").toIntOrNull()?:continue
                if(r.isNull(2)||r.isNull(3)||!protocol.sha.matches(r.getString(1)))continue
                add(NexusSoundReplayFocus.Evidence(stage,r.getDouble(2),r.getLong(3),r.getLong(4),r.getString(1)))
            }}
        }
        NexusSoundReplayFocus.choose(rows)?.let{NexusSoundReplayFocus.marker(it,rows)}
    }}.getOrNull()
    /** One explicit targeted course when the Library has not changed. Its
     * size follows the actual objective-specific observed source population
     * and prioritizes the above-average cases. No fixed corpus/image ceiling,
     * no automatic repeated exhaustive passes. */
    fun targetedReplayCount(c:Context,job:String,available:Long,soundGroup:String?=null,animationGroup:String?=null,allowTiedDiagnostic:Boolean=true):Long?{
        if(available<=0)return null
        val localizedTarget=NexusArtworkLocalizedReplay.targetCount(c,job,available)
        return runCatching{Database(c).use{h->
            val db=h.readableDatabase;val lineage=bank(db,job)?:return@use localizedTarget
            if(!hasDirectional(db,lineage)&&localizedTarget!=null)return@use localizedTarget
            require(soundGroup==null||animationGroup==null)
            val roles=soundGroup?.let{NexusSoundReplayFocus.stages(it)}?:animationGroup?.let{NexusAnimationReplayFocus.stages(it)}.orEmpty()
            require((soundGroup==null&&animationGroup==null)||roles.isNotEmpty())
            val clause=if(roles.isEmpty())"" else " AND e.name IN ("+roles.joinToString(","){"?"}+")"
            val args=(listOf(lineage)+roles).toTypedArray()
            val directed=hasDirectional(db,lineage);val metered=directed||hasResource(db,lineage)
            val score=if(directed)coverageTimeScore else if(metered)timeScore else "e.priority"
            val population="SELECT e.sha,MAX($score) AS priority FROM exact_view_evidence e JOIN current_objective s ON e.bank=s.bank AND e.name=s.name AND e.objective=s.objective"+
                (if(metered)resourceJoin else "")+(if(directed)directionJoin+coverageJoin else "")+" WHERE e.bank=?$clause GROUP BY e.sha"
            val baseline=db.rawQuery("SELECT COUNT(*),AVG(priority) FROM ($population)",args).use{
                if(!it.moveToFirst()||it.getLong(0)==0L||it.isNull(1))return@use null
                it.getLong(0) to it.getDouble(1)
            }?:return@use null
            if(!baseline.second.isFinite())return@use null
            val priority=db.rawQuery("SELECT COUNT(*) FROM ($population) WHERE priority>CAST(? AS REAL)",args+baseline.second.toString()).use{
                require(it.moveToFirst());it.getLong(0)
            }
            // Even a tied observed slate permits one explicitly requested
            // fresh viewpoint. The exact signed ordering breaks ties.
            minOf(available,if(allowTiedDiagnostic)priority.coerceAtLeast(1L) else priority).takeIf{it>0}
        }}.getOrNull()?:localizedTarget
    }
    /** Unattended courses need current-course same-objective, same-view
     * evidence of improvement rather than historical improvements or tied
     * difficulty. Reuse the exact objective roster; never restart a full
     * population purely because the Library is unchanged. */
    fun automaticReplayCount(c:Context,job:String,available:Long,firstCourse:Boolean=false,soundGroup:String?=null,animationGroup:String?=null):Long?{
        if(available<=1)return null
        val useful=runCatching{Database(c).use{h->
            val db=h.readableDatabase;val lineage=bank(db,job)?:return@use 0L
            require(soundGroup==null||animationGroup==null)
            val roles=soundGroup?.let{NexusSoundReplayFocus.stages(it)}?:animationGroup?.let{NexusAnimationReplayFocus.stages(it)}.orEmpty()
            require((soundGroup==null&&animationGroup==null)||roles.isNotEmpty())
            val clause=if(roles.isEmpty())"" else " AND d.name IN ("+roles.joinToString(","){"?"}+")"
            db.rawQuery("SELECT COUNT(DISTINCT d.sha) FROM course_direction d JOIN current_objective o ON o.bank=? AND d.name=o.name AND d.objective=o.objective WHERE d.job=? AND d.paired>0 AND d.gain>d.regression AND d.gain>0"+clause,
                (listOf(lineage,job)+roles).toTypedArray()).use{require(it.moveToFirst());it.getLong(0)}
        }}.getOrNull()?:return null
        // The first complete pass may not revisit enough identical views
        // to provide a directional estimate. Admit a single actual
        // above-average difficulty diagnostic on this accepted population;
        // once that targeted course has run, historical difficulty alone
        // cannot spend another night. Subsequent courses need fresh paired
        // gains from the just-completed course.
        val directed=targetedReplayCount(c,job,available,soundGroup,animationGroup,allowTiedDiagnostic=false)?:return null
        if(useful<=0)return if(firstCourse)minOf(directed,available-1).takeIf{it>0}else null
        return minOf(useful,directed,available-1).takeIf{it>0}
    }

    class Reader(c:Context,private val job:String,private val policy:String=LEGACY_POLICY,private val soundGroup:String?=null,private val animationGroup:String?=null):java.io.Closeable {
        private val helper=Database(c)
        private val localized=NexusArtworkLocalizedReplay.Reader(c,job)
        private val adaptiveBank=if(exact(policy)||policy==PREVIOUS_POLICY)bank(helper.readableDatabase,job)else null
        fun score(asset:JSONObject):Double=scores(listOf(asset))[0]
        /** Evaluate actual witnessed evidence for an entire admitted metadata
         * page with one grouped query per evidence bank. The original score
         * and ordered replay frontier are unchanged, including duplicate SHA
         * aliases, absent witnesses and ties. No media is decoded. */
        fun scores(assets:List<JSONObject>):DoubleArray {
            val shas=assets.map{it.getString("originalSha256").also{sha->require(protocol.sha.matches(sha))}}
            val generic=genericScores(shas)
            val local=localized.priorities(shas)
            return DoubleArray(shas.size){i->
                val sha=shas[i];val observed=generic[sha]?:ln1p(1.0);val detail=local[sha]
                if(!localized.available)observed
                else if(policy==DIRECTION_POLICY||policy==COVERAGE_POLICY)observed/(1.0+observed)+(detail?.let{0.5+0.5*it/(1.0+it)}?:0.0)
                else detail?.let{1.0+it/(1.0+it)}?:observed/(1.0+observed)
            }
        }
        fun adapter()=object:org.asterion.runtime.NexusCorpusStore.ArtworkPriority {
            override fun score(verifiedAsset:JSONObject)=this@Reader.score(verifiedAsset)
            override fun scores(verifiedAssets:MutableList<JSONObject>)=this@Reader.scores(verifiedAssets)
        }
        private fun genericScores(shas:List<String>):Map<String,Double>{
            val result=HashMap<String,Double>()
            for(group in shas.distinct().chunked(256)){
                val marks=group.joinToString(","){"?"}
                val lineage=adaptiveBank
                val query:String;val args:Array<String>
                if(lineage!=null){
                    val table=if(exact(policy))"exact_view_evidence" else "objective_evidence"
                    val roles=if(exact(policy))(soundGroup?.let{NexusSoundReplayFocus.stages(it)}?:animationGroup?.let{NexusAnimationReplayFocus.stages(it)}.orEmpty())else emptyList()
                    val clause=if(roles.isEmpty())"" else " AND e.name IN ("+roles.joinToString(","){"?"}+")"
                    val coverage=policy==COVERAGE_POLICY
                    val directed=policy==DIRECTION_POLICY||coverage
                    val metered=directed||policy==RESOURCE_POLICY||policy==TIME_POLICY
                    val score=when(policy){COVERAGE_POLICY->coverageTimeScore;DIRECTION_POLICY->directionalTimeScore;TIME_POLICY->timeScore;RESOURCE_POLICY->resourceScore;else->"e.priority"}
                    query="SELECT e.sha,MAX($score) FROM $table e JOIN current_objective s ON e.bank=s.bank AND e.name=s.name AND e.objective=s.objective"+
                        (if(metered)resourceJoin else "")+(if(directed)directionJoin else "")+(if(coverage)coverageJoin else "")+" WHERE e.bank=? AND e.sha IN ($marks)$clause GROUP BY e.sha"
                    args=(listOf(lineage)+group+roles).toTypedArray()
                }else{
                    query="SELECT sha,MAX(score) FROM evidence WHERE job=? AND sha IN ($marks) GROUP BY sha"
                    args=(listOf(job)+group).toTypedArray()
                }
                helper.readableDatabase.rawQuery(query,args).use{rows->
                    while(rows.moveToNext())if(!rows.isNull(1)){
                        val v=rows.getDouble(1);if(v.isFinite()&&v>=0)result[rows.getString(0)]=v
                    }
                }
            }
            return result
        }
        override fun close(){try{localized.close()}finally{helper.close()}}
    }
}
