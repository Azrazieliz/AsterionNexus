package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

/** Calibration-only ledger. This database is never queried as training
 * evidence by the personal authority. A prediction made after genuine
 * judgement cannot become a pre-feedback forecast. */
internal object NexusPreferencePredictionJournal {
    private class Index(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-preference-predictions.db",null,6){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE forecasts(domain TEXT NOT NULL,identity TEXT NOT NULL,cohort TEXT NOT NULL,
                predicted INTEGER NOT NULL,confidence REAL NOT NULL,model_revision INTEGER NOT NULL,support INTEGER NOT NULL,
                reason TEXT NOT NULL,forecast_at INTEGER NOT NULL,feedback INTEGER,feedback_at INTEGER,feedback_event TEXT,
                PRIMARY KEY(domain,identity))""")
            db.execSQL("""CREATE TABLE known_feedback(domain TEXT NOT NULL,identity TEXT NOT NULL,first_at INTEGER NOT NULL,
                first_event TEXT NOT NULL,PRIMARY KEY(domain,identity))""")
            db.execSQL("""CREATE INDEX forecasts_domain_cohort ON forecasts(domain,cohort,feedback)""")
            upgradeV2(db)
            upgradeV3(db)
            upgradeV4(db)
            upgradeV6(db)
        }
        private fun upgradeV2(db:SQLiteDatabase){
            // Missing historical stratification remains unknown, never
            // reconstructed using preferences learned after feedback.
            db.execSQL("ALTER TABLE forecasts ADD COLUMN familiar_subject INTEGER")
            db.execSQL("ALTER TABLE forecasts ADD COLUMN familiar_creator INTEGER")
            db.execSQL("ALTER TABLE forecasts ADD COLUMN familiar_series INTEGER")
            db.execSQL("ALTER TABLE known_feedback ADD COLUMN first_score INTEGER")
            db.execSQL("CREATE INDEX forecasts_identity ON forecasts(identity)")
            db.execSQL("CREATE INDEX known_feedback_identity ON known_feedback(identity,first_at)")
        }
        private fun upgradeV3(db:SQLiteDatabase){
            // Exact prior applicable evidence retained at forecast time.
            // No family or evidence reconstruction for historical rows.
            db.execSQL("ALTER TABLE forecasts ADD COLUMN model_family TEXT")
            db.execSQL("ALTER TABLE forecasts ADD COLUMN evidence_refs TEXT")
            db.execSQL("""CREATE INDEX forecasts_family_calibration ON forecasts(domain,model_family,familiar_subject,confidence,cohort)""")
            db.execSQL("""CREATE TABLE calibration_revisions(domain TEXT PRIMARY KEY,revision INTEGER NOT NULL DEFAULT 0)""")
        }
        private fun upgradeV4(db:SQLiteDatabase){
            // Keep the actual first judgement and pre-feedback forecast.
            // A withdrawal is separate evidence that this work must never
            // contribute an independent calibration outcome again.
            db.execSQL("CREATE TABLE withdrawals(domain TEXT NOT NULL,identity TEXT NOT NULL,observed_at INTEGER NOT NULL,event TEXT NOT NULL,PRIMARY KEY(domain,identity))")
            db.execSQL("CREATE INDEX withdrawals_identity ON withdrawals(identity,observed_at)")
            db.execSQL("CREATE TABLE withdrawal_recovery(singleton INTEGER PRIMARY KEY CHECK(singleton=1),revision INTEGER NOT NULL)")
        }
        /** Keep old observations but never mix an older or unknown model
         * implementation into assessment of the current one. A genuinely
         * still-unrated work can have a first forecast from each generation. */
        private fun upgradeV6(db:SQLiteDatabase){
            db.execSQL("ALTER TABLE forecasts RENAME TO forecasts_before_generation")
            db.execSQL("""CREATE TABLE forecasts(domain TEXT NOT NULL,identity TEXT NOT NULL,cohort TEXT NOT NULL,
                predicted INTEGER NOT NULL,confidence REAL NOT NULL,model_revision INTEGER NOT NULL,support INTEGER NOT NULL,
                reason TEXT NOT NULL,forecast_at INTEGER NOT NULL,feedback INTEGER,feedback_at INTEGER,feedback_event TEXT,
                familiar_subject INTEGER,familiar_creator INTEGER,familiar_series INTEGER,model_family TEXT,evidence_refs TEXT,
                model_generation TEXT NOT NULL,combination TEXT,PRIMARY KEY(domain,identity,model_generation))""")
            val columns="domain,identity,cohort,predicted,confidence,model_revision,support,reason,forecast_at,feedback,feedback_at,feedback_event,familiar_subject,familiar_creator,familiar_series,model_family,evidence_refs"
            db.execSQL("INSERT INTO forecasts($columns,model_generation,combination) SELECT $columns,'legacy-untracked',NULL FROM forecasts_before_generation")
            db.execSQL("DROP TABLE forecasts_before_generation")
            db.execSQL("CREATE INDEX forecasts_identity ON forecasts(identity)")
            db.execSQL("CREATE INDEX forecasts_domain_cohort ON forecasts(domain,model_generation,cohort,feedback)")
            db.execSQL("CREATE INDEX forecasts_family_calibration ON forecasts(domain,model_generation,model_family,familiar_subject,confidence,cohort)")
            db.execSQL("CREATE INDEX forecasts_joint_calibration ON forecasts(domain,model_generation,combination,model_family,familiar_subject,confidence,cohort)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            require(oldVersion in 1..5&&newVersion==6)
            // The prior authorized migration reset obsolete unsigned ratings.
            // Today's implementation change preserves the signed history.
            if(oldVersion<5){
                if(oldVersion==1)upgradeV2(db)
                if(oldVersion<3)upgradeV3(db)
                if(oldVersion<4)upgradeV4(db)
                for(table in listOf("forecasts","known_feedback","withdrawals","withdrawal_recovery","calibration_revisions"))db.execSQL("DELETE FROM $table")
            }
            upgradeV6(db)
        }
    }
    private fun domain(w:NexusPersonalUnderstanding.Work)=w.domain.trim().lowercase(Locale.ROOT)
    private fun content(w:NexusPersonalUnderstanding.Work):String=w.identity.trim()
    private fun generation()=NexusPersonalUnderstanding.PREDICTION_GENERATION
    /** A pre-feedback exact conjunction of observed typed axes. Individual
     * identity/title and owner-technical judgments do not define a treatment
     * conjunction. Never recompute this stratum from later corrected facts. */
    private fun combination(w:NexusPersonalUnderstanding.Work):String?{
        fun n(v:String)=v.trim().lowercase(Locale.ROOT)
        val axes=w.facets.map{Triple(n(it.role),n(it.key),n(it.value))}
            .filter{(role,key,value)->role!="owner-quality-dimension"&&role!="identity"&&
                key !in setOf("title","work","canonical-identity","identity","sha256","filename","path")&&value.isNotBlank()}
            .groupBy{it.first to it.second}.values.mapNotNull{it.distinct().singleOrNull()}
            .sortedWith(compareBy({it.first},{it.second},{it.third}))
        if(axes.size<2)return null
        val exact=JSONObject().put("context",JSONObject(w.context.mapKeys{n(it.key)}.mapValues{n(it.value)}.toSortedMap()))
            .put("axes",JSONArray(axes.map{JSONArray(listOf(it.first,it.second,it.third))})).toString()
        return MessageDigest.getInstance("SHA-256").digest(exact.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
    }
    private fun values(vararg items:Pair<String,Any?>)=ContentValues().apply{for((k,v)in items)when(v){
        is String->put(k,v);is Int->put(k,v);is Long->put(k,v);is Double->put(k,v);is Boolean->put(k,if(v)1 else 0)
        null->putNull(k);else->error("Unsupported journal value")
    }}
    private data class Feedback(val at:Long,val event:String,val score:Int?)
    private fun firstFeedback(db:SQLiteDatabase,domain:String,id:String):Feedback?{
        val exact=id.startsWith("sha:")
        // An exact original rating survives domain/descriptor correction.
        // Non-original work identifiers remain scoped to their domain.
        val filter=if(exact)"identity=?"else "domain=? AND identity=?"
        val args=if(exact)arrayOf(id)else arrayOf(domain,id)
        return db.rawQuery("SELECT first_at,first_event,first_score FROM known_feedback WHERE $filter ORDER BY first_at LIMIT 1",args).use{
            if(it.moveToFirst())Feedback(it.getLong(0),it.getString(1),if(it.isNull(2))null else it.getInt(2))else null
        }
    }
    private fun withdrawal(db:SQLiteDatabase,domain:String,id:String):Long?{
        val exact=id.startsWith("sha:")
        val args=if(exact)arrayOf(id)else arrayOf(domain,id)
        return db.rawQuery("SELECT MIN(observed_at) FROM withdrawals WHERE "+(if(exact)"identity=?"else "domain=? AND identity=?"),args).use{
            if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null
        }
    }
    // During historical repair, a current exact work can be consumed
    // before the background cursor reaches it. Reconcile its retained clear
    // directly, not by absence of a live rating.
    private fun repairExactWithdrawal(c:Context,work:NexusPersonalUnderstanding.Work){
        NexusPersonalUnderstanding.firstExactRatingWithdrawal(c,content(work))?.let{
            feedback(c,work,null,it.eventId,it.observedAt)
        }
    }
    fun remember(c:Context,work:NexusPersonalUnderstanding.Work,estimate:NexusPersonalUnderstanding.Estimate,at:Long=System.currentTimeMillis()){
        require(at>0&&estimate.rating in -100..100&&estimate.confidence.isFinite()&&estimate.confidence in 0.0..1.0)
        if(NexusPersonalUnderstanding.ownerRating(c,work)!=null)return
        repairExactWithdrawal(c,work)
        Index(c).use{h->val db=h.writableDatabase;db.beginTransaction()
            try{
                val d=domain(work);val id=content(work)
                if(firstFeedback(db,d,id)==null&&withdrawal(db,d,id)==null)db.insertWithOnConflict("forecasts",null,values("domain" to d,"identity" to id,"cohort" to work.cohort,
                    "predicted" to estimate.rating,"confidence" to estimate.confidence,"model_revision" to estimate.revision,
                    "support" to estimate.support,"reason" to estimate.reason,"forecast_at" to at,
                    "model_family" to estimate.family,"model_generation" to generation(),"combination" to combination(work),"evidence_refs" to estimate.evidenceReferences.takeIf{it.isNotEmpty()}?.let{JSONArray(it).toString()},
                    "familiar_subject" to estimate.familiarSubject,"familiar_creator" to estimate.familiarCreator,
                    "familiar_series" to estimate.familiarSeries),SQLiteDatabase.CONFLICT_IGNORE)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    /** Actual verified publication binds an earlier discovery forecast to
     * exact original bytes. If feedback arrived just before the binding
     * commit, recover only its independently recorded earlier forecast. */
    fun bindVerifiedOriginal(c:Context,source:NexusPersonalUnderstanding.Work,sha256:String){
        require(sha256.matches(Regex("[0-9a-f]{64}")))
        val from=content(source);val to="sha:"+sha256;val d=domain(source)
        if(from==to)return
        val exactWork=source.copy(identity=to)
        val alreadyRated=NexusPersonalUnderstanding.ownerRating(c,exactWork)!=null
        repairExactWithdrawal(c,exactWork)
        Index(c).use{h->val db=h.writableDatabase;db.beginTransaction()
            try{
                val known=firstFeedback(db,d,to)
                val withdrawn=withdrawal(db,d,to)
                if(known==null&&!alreadyRated||known?.score!=null){
                    db.execSQL("""INSERT INTO forecasts(domain,identity,cohort,predicted,confidence,model_revision,support,reason,forecast_at,
                        familiar_subject,familiar_creator,familiar_series,model_family,evidence_refs,model_generation,combination)
                        SELECT domain,?,cohort,predicted,confidence,model_revision,support,reason,forecast_at,
                            familiar_subject,familiar_creator,familiar_series,model_family,evidence_refs,model_generation,combination FROM forecasts
                        WHERE domain=? AND identity=? AND feedback IS NULL AND forecast_at<?
                        ON CONFLICT(domain,identity,model_generation) DO UPDATE SET cohort=excluded.cohort,predicted=excluded.predicted,
                        confidence=excluded.confidence,model_revision=excluded.model_revision,support=excluded.support,reason=excluded.reason,
                        forecast_at=excluded.forecast_at,familiar_subject=excluded.familiar_subject,familiar_creator=excluded.familiar_creator,
                        familiar_series=excluded.familiar_series,model_family=excluded.model_family,evidence_refs=excluded.evidence_refs,
                        combination=excluded.combination,feedback=NULL,feedback_at=NULL,feedback_event=NULL
                        WHERE excluded.forecast_at<forecasts.forecast_at""",
                        arrayOf<Any>(to,d,from,minOf(known?.at?:Long.MAX_VALUE,withdrawn?:Long.MAX_VALUE)))
                    if((known?.score!=null||withdrawn!=null)&&db.rawQuery("SELECT changes()",null).use{it.moveToFirst();it.getLong(0)>0}){
                        applyFeedback(db,d,to,known)
                        db.execSQL("INSERT OR IGNORE INTO calibration_revisions(domain,revision) VALUES(?,0)",arrayOf(d))
                        db.execSQL("UPDATE calibration_revisions SET revision=revision+1 WHERE domain=?",arrayOf(d))
                    }
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    private fun applyFeedback(db:SQLiteDatabase,domain:String,id:String,first:Feedback?){
        val exact=id.startsWith("sha:")
        val filter=if(exact)"identity=?"else "domain=? AND identity=?"
        val target=if(exact)listOf<Any>(id)else listOf<Any>(domain,id)
        fun observations()=db.rawQuery("SELECT domain,model_generation,feedback,feedback_at,feedback_event FROM forecasts WHERE $filter",
            target.map(Any::toString).toTypedArray()).use{q->
            buildMap{while(q.moveToNext())if(!q.isNull(2))put(q.getString(0) to q.getString(1),Triple(q.getInt(2),q.getLong(3),q.getString(4)))}
        }
        val before=observations()
        // Older imported judgements prevent retrospective scoring.
        if(withdrawal(db,domain,id)!=null){
            db.execSQL("UPDATE forecasts SET feedback=NULL,feedback_at=NULL,feedback_event=NULL WHERE $filter",target.toTypedArray())
        }else if(first!=null){
            if(first.score!=null&&first.at>0L)db.execSQL("""UPDATE forecasts SET feedback=?,feedback_at=?,feedback_event=? WHERE $filter
            AND forecast_at<? AND (feedback_at IS NULL OR feedback_at>?)""",
            (listOf<Any>(first.score,first.at,first.event)+target+listOf(first.at,first.at)).toTypedArray())
            db.execSQL("""UPDATE forecasts SET feedback=NULL,feedback_at=NULL,feedback_event=NULL
                WHERE $filter AND forecast_at>=?""",(target+first.at).toTypedArray())
        }
        val after=observations()
        (before.keys+after.keys).filter{before[it]!=after[it]}.map{it.first}.distinct().forEach{d->
            db.execSQL("INSERT OR IGNORE INTO calibration_revisions(domain,revision) VALUES(?,0)",arrayOf(d))
            db.execSQL("UPDATE calibration_revisions SET revision=revision+1 WHERE domain=?",arrayOf(d))
        }
    }
    fun feedback(c:Context,work:NexusPersonalUnderstanding.Work,score:Int?,eventId:String,observedAt:Long){
        // Zero means the source has genuine owner judgement but no date.
        // Never time-travel it into a forecast outcome; its presence rules
        // out any claim of independently pre-feedback calibration.
        require(eventId.isNotBlank()&&observedAt>=0&&(score==null||score in -100..100))
        val d=domain(work);val id=content(work)
        if(score!=null)repairExactWithdrawal(c,work)
        Index(c).use{h->val db=h.writableDatabase;db.beginTransaction()
            try{
                if(score==null){
                    // Even a delayed historical clear records an exposure:
                    // neither replay nor later numeric changes can resurrect
                    // the original blind-calibration claim.
                    db.insertWithOnConflict("withdrawals",null,values("domain" to d,"identity" to id,"observed_at" to observedAt,
                        "event" to eventId),SQLiteDatabase.CONFLICT_IGNORE)
                    db.execSQL("UPDATE withdrawals SET observed_at=?,event=? WHERE domain=? AND identity=? AND observed_at>?",
                        arrayOf<Any>(observedAt,eventId,d,id,observedAt))
                    applyFeedback(db,d,id,firstFeedback(db,d,id))
                    db.setTransactionSuccessful()
                    return
                }
                // First genuine feedback measures the original forecast.
                // Later changed tastes do not retrospectively make it an error.
                db.insertWithOnConflict("known_feedback",null,values("domain" to d,"identity" to id,"first_at" to observedAt,
                    "first_event" to eventId,"first_score" to score),SQLiteDatabase.CONFLICT_IGNORE)
                db.execSQL("""UPDATE known_feedback SET first_at=?,first_event=?,first_score=? WHERE domain=? AND identity=?
                    AND (first_at>? OR (first_at=? AND first_event=? AND first_score IS NULL))""",
                    arrayOf<Any>(observedAt,eventId,score,d,id,observedAt,observedAt,eventId))
                firstFeedback(db,d,id)?.let{applyFeedback(db,d,id,it)}
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    /** Repair previously ignored explicit clears from retained owner events,
     * in bounded revision order. Never infer withdrawal from missing ratings. */
    fun recoverWithdrawals(c:Context,stop:()->Boolean):Boolean{
        val after=Index(c).use{h->h.readableDatabase.rawQuery("SELECT revision FROM withdrawal_recovery WHERE singleton=1",null).use{
            if(it.moveToFirst())it.getLong(0)else 0L
        }}
        val rows=NexusPersonalUnderstanding.exactRatingWithdrawals(c,after)
        for(row in rows){
            if(stop())return false
            feedback(c,NexusPersonalUnderstanding.Work("Library",row.identity),null,row.eventId,row.observedAt)
            Index(c).use{h->h.writableDatabase.execSQL("INSERT OR IGNORE INTO withdrawal_recovery(singleton,revision) VALUES(1,?)",arrayOf(row.revision))
                h.writableDatabase.execSQL("UPDATE withdrawal_recovery SET revision=? WHERE singleton=1 AND revision<?",arrayOf(row.revision,row.revision))}
        }
        return rows.isNotEmpty()
    }
    fun revision(c:Context,domain:String):Long=Index(c).use{h->
        h.readableDatabase.rawQuery("SELECT revision FROM calibration_revisions WHERE domain=?",
            arrayOf(domain.trim().lowercase(Locale.ROOT))).use{q->if(q.moveToFirst())q.getLong(0)else 0L}
    }
    /** Small domain-level fence for newly opened rating-sort sequences. */
    fun currentStamp(c:Context):String=Index(c).use{h->
        h.readableDatabase.rawQuery("SELECT domain,revision FROM calibration_revisions ORDER BY domain",null).use{q->
            buildList{while(q.moveToNext())add(q.getString(0)+":"+q.getLong(1))}.joinToString("|")
        }
    }
    private data class FamilyKey(val domain:String,val family:String,val familiar:Boolean?,val band:Int,val revision:Long,val joint:String?=null)
    /** Unknown subject is an actual separate evidence scope, especially for
     * audio, documents and unfamiliar media lacking a subject dimension.
     * Do not suppress their later genuine calibration, or equate them to
     * verified unfamiliar/known subjects. */
    internal fun familiarityFilter(familiar:Boolean?):Pair<String,List<String>> =
        if(familiar==null)"familiar_subject IS NULL" to emptyList()
        else "familiar_subject=?" to listOf(if(familiar)"1"else "0")
    private val adjustments=object:LinkedHashMap<FamilyKey,NexusPreferenceCalibration.Adjustment?>(64,0.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<FamilyKey,NexusPreferenceCalibration.Adjustment?>?)=size>128
    }
    /** Relevance calibration adjusts confidence only, never a rating or
     * independent authority. Exact measure is from forecasts that preceded
     * genuine owner feedback on distinct cohorts in this same stratum. */
    fun attenuation(c:Context,domain:String,estimate:NexusPersonalUnderstanding.Estimate,observedRevision:Long?=null,
                    work:NexusPersonalUnderstanding.Work?=null):NexusPreferenceCalibration.Adjustment?{
        val joint=work?.let(::combination)
        val general=attenuationFor(c,domain,estimate,observedRevision,null)
        val specific=joint?.let{attenuationFor(c,domain,estimate,observedRevision,it)}
        // Do not count a positive historical assessment as a rating, and do
        // not conceal demonstrated failure on this exact combination in an
        // otherwise strong population.
        return listOfNotNull(general,specific).minByOrNull{it.factor}
    }
    private fun attenuationFor(c:Context,domain:String,estimate:NexusPersonalUnderstanding.Estimate,observedRevision:Long?,
                               joint:String?):NexusPreferenceCalibration.Adjustment?{
        val family=estimate.family?.takeIf{it.isNotBlank()}?:return null
        val familiar=estimate.familiarSubject
        val d=domain.trim().lowercase(Locale.ROOT)
        // Match the decision's existing uncertainty bands, not an
        // after-the-fact selection of whichever stratum looks worst.
        val band=when{estimate.confidence<0.5->0;estimate.confidence<0.7->1;else->2}
        val key=FamilyKey(d,family,familiar,band,observedRevision?:revision(c,d),joint)
        if(key.revision==0L)return null
        synchronized(adjustments){if(adjustments.containsKey(key))return adjustments[key]}
        val result=Index(c).use{h->
            val db=h.readableDatabase
            val confidenceRange=when(band){0->"confidence<0.5";1->"confidence>=0.5 AND confidence<0.7";else->"confidence>=0.7"}
            val stratum=familiarityFilter(familiar)
            val where="domain=? AND model_generation=? AND model_family=? AND "+stratum.first+" AND feedback IS NOT NULL AND ($confidenceRange)"+
                if(joint!=null)" AND combination=?"else ""
            val args=(listOf(d,generation(),family)+stratum.second+listOfNotNull(joint)).toTypedArray()
            val count=db.rawQuery("SELECT COUNT(DISTINCT cohort) FROM forecasts WHERE $where",args).use{q->q.moveToFirst();q.getInt(0)}
            val all=NexusPreferenceCalibration.Population();val recent=NexusPreferenceCalibration.Population()
            db.rawQuery("""SELECT AVG(ABS(predicted-feedback)),AVG(ABS(feedback)) FROM forecasts WHERE $where
                GROUP BY cohort ORDER BY MAX(feedback_at) DESC,cohort""",args).use{q->
                var n=0
                while(q.moveToNext()){
                    val model=q.getDouble(0);val baseline=q.getDouble(1)
                    all.add(model,baseline);if(n++<count/2+count%2)recent.add(model,baseline)
                }
            }
            NexusPreferenceCalibration.attenuation(all,recent)
        }
        synchronized(adjustments){adjustments[key]=result}
        return result
    }
    private val explorationHistories=object:LinkedHashMap<FamilyKey,NexusPreferenceExplorationEvidence.History?>(64,0.75f,true){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<FamilyKey,NexusPreferenceExplorationEvidence.History?>?)=size>128
    }
    /** Same exact domain, qualified model family and prior uncertainty /
     * familiarity stratum. Only blind forecasts followed by genuine owner
     * feedback contribute; the journal already retracts withdrawn feedback.
     * Cache against its independent calibration revision. */
    fun explorationHistory(c:Context,domain:String,estimate:NexusPersonalUnderstanding.Estimate,observedRevision:Long?=null):NexusPreferenceExplorationEvidence.History? {
        val family=estimate.family?.takeIf{it.isNotBlank()}?:return null
        val familiar=estimate.familiarSubject
        val d=domain.trim().lowercase(Locale.ROOT)
        val band=when{estimate.confidence<0.5->0;estimate.confidence<0.7->1;else->2}
        val key=FamilyKey(d,family,familiar,band,observedRevision?:revision(c,d))
        if(key.revision==0L)return null
        synchronized(explorationHistories){if(explorationHistories.containsKey(key))return explorationHistories[key]}
        val result=Index(c).use{h->
            val db=h.readableDatabase
            val confidenceRange=when(band){0->"confidence<0.5";1->"confidence>=0.5 AND confidence<0.7";else->"confidence>=0.7"}
            val stratum=familiarityFilter(familiar)
            val where="domain=? AND model_generation=? AND model_family=? AND "+stratum.first+" AND feedback IS NOT NULL AND ($confidenceRange)"
            val args=(listOf(d,generation(),family)+stratum.second).toTypedArray()
            val count=db.rawQuery("SELECT COUNT(DISTINCT cohort) FROM forecasts WHERE $where",args).use{q->q.moveToFirst();q.getInt(0)}
            val all=NexusPreferenceExplorationEvidence.Population();val recent=NexusPreferenceExplorationEvidence.Population()
            db.rawQuery("""SELECT AVG(MAX(0,feedback-predicted))/200.0 FROM forecasts WHERE $where
                GROUP BY cohort ORDER BY MAX(feedback_at) DESC,cohort""",args).use{q->
                var n=0
                while(q.moveToNext()){
                    val residual=q.getDouble(0);all.add(residual);if(n++<count/2+count%2)recent.add(residual)
                }
            }
            NexusPreferenceExplorationEvidence.history(all,recent)
        }
        synchronized(explorationHistories){explorationHistories[key]=result}
        return result
    }
    data class Stratum(val groups:Int,val forecasts:Int,val meanAbsoluteError:Double?,val neutralBaselineMae:Double?)
    data class Calibration(val groups:Int,val forecasts:Int,val meanAbsoluteError:Double?,val highConfidenceAbsoluteError:Double?,
        val overall:Stratum, val familiarSubject:Stratum,val unseenSubject:Stratum,val unspecifiedSubject:Stratum,
        val familiarCreator:Stratum,val unseenCreator:Stratum,val familiarSeries:Stratum,val unseenSeries:Stratum)
    fun calibration(c:Context,domain:String):Calibration=Index(c).use{h->
        val filters=listOf("1=1","confidence>=0.7","familiar_subject=1","familiar_subject=0","familiar_subject IS NULL",
            "familiar_creator=1","familiar_creator=0","familiar_series=1","familiar_series=0")
        data class Accumulator(var groups:Int=0,var forecasts:Int=0,var error:Double=0.0,var baseline:Double=0.0){
            fun result()=Stratum(groups,forecasts,if(groups>0)error/groups else null,if(groups>0)baseline/groups else null)
        }
        val summaries=List(filters.size){Accumulator()}
        // One indexed cohort aggregation for all strata; no retained
        // in-memory forecast population or repeated full-domain rescans.
        val fields=filters.joinToString(","){f->
            "COUNT(CASE WHEN $f THEN 1 END),AVG(CASE WHEN $f THEN ABS(predicted-feedback) END),"+
                "AVG(CASE WHEN $f THEN ABS(feedback) END)"}
        h.readableDatabase.rawQuery("SELECT $fields FROM forecasts WHERE domain=? AND model_generation=? AND feedback IS NOT NULL GROUP BY cohort",
            arrayOf(domain.trim().lowercase(Locale.ROOT),generation())).use{q->
            while(q.moveToNext())for(i in summaries.indices){
                val n=q.getInt(3*i)
                if(n>0){val row=summaries[i];row.groups++;row.forecasts+=n;row.error+=q.getDouble(3*i+1);row.baseline+=q.getDouble(3*i+2)}
            }
        }
        val result=summaries.map{it.result()};val overall=result[0]
        Calibration(overall.groups,overall.forecasts,overall.meanAbsoluteError,result[1].meanAbsoluteError,
            overall,result[2],result[3],result[4],result[5],result[6],result[7],result[8])
    }
}
