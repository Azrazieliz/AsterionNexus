package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.Locale
import kotlin.math.abs

/** Calibration-only ledger. This database is never queried as training
 * evidence by the personal authority. A prediction made after genuine
 * judgement cannot become a pre-feedback forecast. */
internal object NexusPreferencePredictionJournal {
    private class Index(c:Context):SQLiteOpenHelper(c.applicationContext,"nexus-preference-predictions.db",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("""CREATE TABLE forecasts(domain TEXT NOT NULL,identity TEXT NOT NULL,cohort TEXT NOT NULL,
                predicted INTEGER NOT NULL,confidence REAL NOT NULL,model_revision INTEGER NOT NULL,support INTEGER NOT NULL,
                reason TEXT NOT NULL,forecast_at INTEGER NOT NULL,feedback INTEGER,feedback_at INTEGER,feedback_event TEXT,
                PRIMARY KEY(domain,identity))""")
            db.execSQL("""CREATE TABLE known_feedback(domain TEXT NOT NULL,identity TEXT NOT NULL,first_at INTEGER NOT NULL,
                first_event TEXT NOT NULL,PRIMARY KEY(domain,identity))""")
            db.execSQL("""CREATE INDEX forecasts_domain_cohort ON forecasts(domain,cohort,feedback)""")
        }
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("No prediction journal migration defined")
    }
    private fun domain(w:NexusPersonalUnderstanding.Work)=w.domain.trim().lowercase(Locale.ROOT)
    private fun content(w:NexusPersonalUnderstanding.Work):String=w.identity.trim()
    private fun values(vararg items:Pair<String,Any?>)=ContentValues().apply{for((k,v)in items)when(v){
        is String->put(k,v);is Int->put(k,v);is Long->put(k,v);is Double->put(k,v);null->putNull(k);else->error("Unsupported journal value")
    }}
    fun remember(c:Context,work:NexusPersonalUnderstanding.Work,estimate:NexusPersonalUnderstanding.Estimate,at:Long=System.currentTimeMillis()){
        require(at>0&&estimate.rating in 0..100&&estimate.confidence.isFinite()&&estimate.confidence in 0.0..1.0)
        // The authority may already have the owner's exact rating even if
        // this ledger was installed later. Never manufacture a forecast.
        if(NexusPersonalUnderstanding.ownerRating(c,work)!=null)return
        Index(c).use{h->val db=h.writableDatabase;db.beginTransaction()
            try{
                val args=arrayOf(domain(work),content(work))
                val known=db.rawQuery("SELECT first_at FROM known_feedback WHERE domain=? AND identity=?",args).use{it.moveToFirst()}
                if(!known)db.insertWithOnConflict("forecasts",null,values("domain" to args[0],"identity" to args[1],"cohort" to work.cohort,
                    "predicted" to estimate.rating,"confidence" to estimate.confidence,"model_revision" to estimate.revision,
                    "support" to estimate.support,"reason" to estimate.reason,"forecast_at" to at),SQLiteDatabase.CONFLICT_IGNORE)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    /** Actual verified publication binds an earlier discovery forecast to
     * its exact original; no estimate is recomputed after the owner rated it.
     * Callers must verify the source work and published receipt first. */
    fun bindVerifiedOriginal(c:Context,source:NexusPersonalUnderstanding.Work,sha256:String){
        require(sha256.matches(Regex("[0-9a-f]{64}")))
        val from=content(source);val to="sha:"+sha256;val d=domain(source)
        if(from==to)return
        val exact=source.copy(identity=to)
        if(NexusPersonalUnderstanding.ownerRating(c,exact)!=null)return
        Index(c).use{h->val db=h.writableDatabase;db.beginTransaction()
            try{
                val known=db.rawQuery("SELECT first_at FROM known_feedback WHERE domain=? AND identity=?",arrayOf(d,to)).use{it.moveToFirst()}
                if(!known)db.execSQL("""INSERT OR IGNORE INTO forecasts(domain,identity,cohort,predicted,confidence,model_revision,support,reason,forecast_at)
                    SELECT domain,?,cohort,predicted,confidence,model_revision,support,reason,forecast_at FROM forecasts
                    WHERE domain=? AND identity=? AND feedback IS NULL""",arrayOf(to,d,from))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    fun feedback(c:Context,work:NexusPersonalUnderstanding.Work,score:Int?,eventId:String,observedAt:Long){
        require(eventId.isNotBlank()&&observedAt>0&&(score==null||score in 0..100))
        if(score==null)return
        val d=domain(work);val id=content(work)
        Index(c).use{h->val db=h.writableDatabase;db.beginTransaction()
            try{
                // Older imported judgements prevent retrospective scoring.
                // Only the earliest genuine subsequent feedback is scored.
                db.insertWithOnConflict("known_feedback",null,values("domain" to d,"identity" to id,"first_at" to observedAt,
                    "first_event" to eventId),SQLiteDatabase.CONFLICT_IGNORE)
                db.execSQL("""UPDATE known_feedback SET first_at=?,first_event=? WHERE domain=? AND identity=? AND first_at>?""",
                    arrayOf<Any>(observedAt,eventId,d,id,observedAt))
                db.execSQL("""UPDATE forecasts SET feedback=?,feedback_at=?,feedback_event=? WHERE domain=? AND identity=?
                    AND forecast_at<? AND (feedback_at IS NULL OR feedback_at>?)""",
                    arrayOf<Any>(score,observedAt,eventId,d,id,observedAt,observedAt))
                // If evidence was imported with an earlier actual judgement,
                // revoke an invalid retrospective calibration observation.
                db.execSQL("""UPDATE forecasts SET feedback=NULL,feedback_at=NULL,feedback_event=NULL
                    WHERE domain=? AND identity=? AND forecast_at>=?""",arrayOf<Any>(d,id,observedAt))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    data class Calibration(val groups:Int,val forecasts:Int,val meanAbsoluteError:Double?,val highConfidenceAbsoluteError:Double?)
    fun calibration(c:Context,domain:String):Calibration=Index(c).use{h->
        val group=linkedMapOf<String,MutableList<Pair<Int,Double>>>()
        h.readableDatabase.rawQuery("SELECT cohort,predicted,feedback,confidence FROM forecasts WHERE domain=? AND feedback IS NOT NULL",
            arrayOf(domain.trim().lowercase(Locale.ROOT))).use{q->
            while(q.moveToNext())group.getOrPut(q.getString(0)){mutableListOf()}.add(abs(q.getInt(1)-q.getInt(2)) to q.getDouble(3))
        }
        val errors=group.values.map{rows->rows.map{it.first}.average()}
        val confident=group.values.mapNotNull{rows->rows.filter{it.second>=0.7}.takeIf{it.isNotEmpty()}?.map{it.first}?.average()}
        Calibration(group.size,group.values.sumOf{it.size},errors.takeIf{it.isNotEmpty()}?.average(),
            confident.takeIf{it.isNotEmpty()}?.average())
    }
}
