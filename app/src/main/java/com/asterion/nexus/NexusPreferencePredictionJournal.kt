package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.Locale

/** Calibration-only ledger. This database is never queried as training
 * evidence by the personal authority. A prediction made after genuine
 * judgement cannot become a pre-feedback forecast. */
internal object NexusPreferencePredictionJournal {
    private class Index(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-preference-predictions.db",null,2){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE forecasts(domain TEXT NOT NULL,identity TEXT NOT NULL,cohort TEXT NOT NULL,
                predicted INTEGER NOT NULL,confidence REAL NOT NULL,model_revision INTEGER NOT NULL,support INTEGER NOT NULL,
                reason TEXT NOT NULL,forecast_at INTEGER NOT NULL,feedback INTEGER,feedback_at INTEGER,feedback_event TEXT,
                PRIMARY KEY(domain,identity))""")
            db.execSQL("""CREATE TABLE known_feedback(domain TEXT NOT NULL,identity TEXT NOT NULL,first_at INTEGER NOT NULL,
                first_event TEXT NOT NULL,PRIMARY KEY(domain,identity))""")
            db.execSQL("""CREATE INDEX forecasts_domain_cohort ON forecasts(domain,cohort,feedback)""")
            upgrade(db)
        }
        private fun upgrade(db:SQLiteDatabase){
            // Missing historical stratification remains unknown, never
            // reconstructed using preferences learned after feedback.
            db.execSQL("ALTER TABLE forecasts ADD COLUMN familiar_subject INTEGER")
            db.execSQL("ALTER TABLE forecasts ADD COLUMN familiar_creator INTEGER")
            db.execSQL("ALTER TABLE forecasts ADD COLUMN familiar_series INTEGER")
            db.execSQL("ALTER TABLE known_feedback ADD COLUMN first_score INTEGER")
            db.execSQL("CREATE INDEX forecasts_identity ON forecasts(identity)")
            db.execSQL("CREATE INDEX known_feedback_identity ON known_feedback(identity,first_at)")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
            require(oldVersion==1&&newVersion==2)
            upgrade(db)
        }
    }
    private fun domain(w:NexusPersonalUnderstanding.Work)=w.domain.trim().lowercase(Locale.ROOT)
    private fun content(w:NexusPersonalUnderstanding.Work):String=w.identity.trim()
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
    fun remember(c:Context,work:NexusPersonalUnderstanding.Work,estimate:NexusPersonalUnderstanding.Estimate,at:Long=System.currentTimeMillis()){
        require(at>0&&estimate.rating in 0..100&&estimate.confidence.isFinite()&&estimate.confidence in 0.0..1.0)
        if(NexusPersonalUnderstanding.ownerRating(c,work)!=null)return
        Index(c).use{h->val db=h.writableDatabase;db.beginTransaction()
            try{
                val d=domain(work);val id=content(work)
                if(firstFeedback(db,d,id)==null)db.insertWithOnConflict("forecasts",null,values("domain" to d,"identity" to id,"cohort" to work.cohort,
                    "predicted" to estimate.rating,"confidence" to estimate.confidence,"model_revision" to estimate.revision,
                    "support" to estimate.support,"reason" to estimate.reason,"forecast_at" to at,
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
        val alreadyRated=NexusPersonalUnderstanding.ownerRating(c,source.copy(identity=to))!=null
        Index(c).use{h->val db=h.writableDatabase;db.beginTransaction()
            try{
                val known=firstFeedback(db,d,to)
                if(known==null&&!alreadyRated||known?.score!=null){
                    db.execSQL("""INSERT OR IGNORE INTO forecasts(domain,identity,cohort,predicted,confidence,model_revision,support,reason,forecast_at,
                        familiar_subject,familiar_creator,familiar_series)
                        SELECT domain,?,cohort,predicted,confidence,model_revision,support,reason,forecast_at,
                            familiar_subject,familiar_creator,familiar_series FROM forecasts
                        WHERE domain=? AND identity=? AND feedback IS NULL AND forecast_at<?""",
                        arrayOf<Any>(to,d,from,known?.at?:Long.MAX_VALUE))
                    if(known?.score!=null)applyFeedback(db,d,to,known)
                }
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    private fun applyFeedback(db:SQLiteDatabase,domain:String,id:String,first:Feedback){
        val exact=id.startsWith("sha:")
        val filter=if(exact)"identity=?"else "domain=? AND identity=?"
        val target=if(exact)listOf<Any>(id)else listOf<Any>(domain,id)
        // Older imported judgements prevent retrospective scoring.
        if(first.score!=null)db.execSQL("""UPDATE forecasts SET feedback=?,feedback_at=?,feedback_event=? WHERE $filter
            AND forecast_at<? AND (feedback_at IS NULL OR feedback_at>?)""",
            (listOf<Any>(first.score,first.at,first.event)+target+listOf(first.at,first.at)).toTypedArray())
        db.execSQL("""UPDATE forecasts SET feedback=NULL,feedback_at=NULL,feedback_event=NULL
            WHERE $filter AND forecast_at>=?""",(target+first.at).toTypedArray())
    }
    fun feedback(c:Context,work:NexusPersonalUnderstanding.Work,score:Int?,eventId:String,observedAt:Long){
        require(eventId.isNotBlank()&&observedAt>0&&(score==null||score in 0..100))
        if(score==null)return
        val d=domain(work);val id=content(work)
        Index(c).use{h->val db=h.writableDatabase;db.beginTransaction()
            try{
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
                "AVG(CASE WHEN $f THEN ABS(50-feedback) END)"}
        h.readableDatabase.rawQuery("SELECT $fields FROM forecasts WHERE domain=? AND feedback IS NOT NULL GROUP BY cohort",
            arrayOf(domain.trim().lowercase(Locale.ROOT))).use{q->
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
