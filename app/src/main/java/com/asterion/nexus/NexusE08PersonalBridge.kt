package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import android.os.CancellationSignal
import com.ailm.android.runtime.CoreNativePersonalEvidence
import com.ailm.android.runtime.StandaloneRuntime
import org.json.JSONObject

/**
 * Reuse the native Analysis graph's *already acquired* whole-original
 * numerical features for personal generalisation. This receipt is observed
 * content, never evidence of personal appreciation. No E01 training or
 * new image read is needed, including on an independently selected E08.
 */
internal object NexusE08PersonalBridge {
    private val digest=Regex("[0-9a-f]{64}")
    private class Protection(c:Context):SQLiteOpenHelper(c,"personal-e08-protected.sqlite",null,1){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE protected(sha TEXT NOT NULL,receipt TEXT NOT NULL,observed INTEGER NOT NULL,verified INTEGER NOT NULL DEFAULT 0,due INTEGER NOT NULL DEFAULT 0,done INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(sha,receipt))")
            db.execSQL("CREATE INDEX protected_due ON protected(done,due,observed)")
        }
        override fun onUpgrade(db:SQLiteDatabase,a:Int,b:Int)=error("No unknown protection migration")
    }
    /** Called only after actual signed custody commits or an exact protected
     * boundary is observed. No unavailable/temporary result revokes evidence.
     * Retain a small durable commitment, never another image or original. */
    fun recordProtected(c:Context,shas:Set<String>,receipt:String,confirmed:Boolean=true):Boolean {
        if(shas.isEmpty())return true
        require(digest.matches(receipt)&&shas.all(digest::matches))
        return try {
            Protection(c).use{h->val db=h.writableDatabase;db.beginTransactionNonExclusive()
                try{for(sha in shas){
                    val at=System.currentTimeMillis()
                    db.execSQL("INSERT OR IGNORE INTO protected(sha,receipt,observed,verified) VALUES(?,?,?,?)",
                        arrayOf(sha,receipt,at,if(confirmed)1 else 0))
                    if(confirmed)db.execSQL("UPDATE protected SET verified=1,observed=?,due=0 WHERE sha=? AND receipt=? AND verified=0",
                        arrayOf(at,sha,receipt))
                }
                    db.setTransactionSuccessful()
                }finally{db.endTransaction()}
            }
            true
        }catch(e:Exception){Log.w("NexusE08Personal","Protection event deferred; exact live custody is checked before export",e);false}
    }
    private data class Withdrawal(val sha:String,val receipt:String,val at:Long,val confirmed:Boolean)
    private fun protectNow(c:Context,sha:String):Boolean {
        val signal=CancellationSignal()
        return try{
            NexusVisualLessonVault.enforceBoundaries(c,setOf(sha),emptySet(),signal)
            NexusCreatorPersonalVault.enforceBoundaries(c,setOf(sha),emptySet(),signal)
            false
        }catch(e:NexusVisualLesson.Problem){e.exactBoundaryConflict}
        catch(e:NexusCreatorLessonSet.Problem){e.exactBoundaryConflict}
        catch(e:Exception){false}
    }
    private fun withdraw(c:Context,stop:()->Boolean):Boolean {
        val rows=Protection(c).use{h->h.readableDatabase.rawQuery("SELECT sha,receipt,observed,verified FROM protected WHERE done=0 AND due<=? ORDER BY verified DESC,observed LIMIT 16",arrayOf(System.currentTimeMillis().toString())).use{r->
            buildList{while(r.moveToNext())add(Withdrawal(r.getString(0),r.getString(1),r.getLong(2),r.getInt(3)==1))}
        }}
        var progress=false
        for(row in rows){
            if(stop())break
            if(!row.confirmed&&!protectNow(c,row.sha)){
                Protection(c).use{it.writableDatabase.execSQL("UPDATE protected SET due=? WHERE sha=? AND receipt=? AND verified=0",
                    arrayOf(System.currentTimeMillis()+3600_000L,row.sha,row.receipt))}
                continue
            }
            // Unconfirmed pre-commit intent is admitted only after actual
            // existing protected custody is rechecked. This survives death
            // between the signed save and the separate DB acknowledgement.
            val at=if(row.confirmed)row.at else System.currentTimeMillis()
            if(!row.confirmed)Protection(c).use{it.writableDatabase.execSQL("UPDATE protected SET verified=1,observed=? WHERE sha=? AND receipt=? AND verified=0",
                arrayOf(at,row.sha,row.receipt))}
            NexusPersonalUnderstanding.retractRepresentationsForSource(c,row.sha,"E08.whole-original.project/",row.receipt,at)
            Protection(c).use{it.writableDatabase.execSQL("UPDATE protected SET done=1 WHERE sha=? AND receipt=?",arrayOf(row.sha,row.receipt))}
            progress=true
        }
        return progress
    }
    private fun export(c:Context,row:CoreNativePersonalEvidence.Source,stop:()->Boolean):Boolean{
        if(stop())return false
        if(!digest.matches(row.sha)||!digest.matches(row.edition)||!digest.matches(row.proof))return true
        val original=JSONObject(row.evidence)
        if(NexusCorpusProtocol.digest(original)!=row.proof||original.optString("schema")!="nexus.core-native-recognition/1"||
            original.optJSONObject("original")?.optString("sha256")!=row.sha||
            (original.optJSONObject("original")?.optLong("size")?:0L)<=0L)return true
        val witness=original.optJSONObject("checkpoint")?:return true
        if(witness.opt("recoveredActualBytes")!=true||witness.opt("newExecution")!=false||
            witness.optString("task")!=original.optString("task")||witness.optString("checkpoint").isBlank())return true
        val features=row.recovered?.let(::JSONObject)?:original.optJSONObject("learnedFeatures")?:return true
        val vector=features.optJSONArray("image")?:return true
        if(vector.length()==0)return true
        val values=(0 until vector.length()).map{vector.getDouble(it)}
        if(values.any{!it.isFinite()})return true
        // Honor the same lesson/held-out boundary as ordinary E08 capture.
        val signal=CancellationSignal()
        if(stop())return false
        try{
            NexusVisualLessonVault.enforceBoundaries(c,setOf(row.sha),emptySet(),signal)
            NexusCreatorPersonalVault.enforceBoundaries(c,setOf(row.sha),emptySet(),signal)
        }catch(e:NexusVisualLesson.Problem){
            if(!e.exactBoundaryConflict)return false
            return recordProtected(c,setOf(row.sha),NexusCorpusProtocol.digest("native-e08-exact-holdout:"+row.proof+":"+row.sha))
        }catch(e:NexusCreatorLessonSet.Problem){
            if(!e.exactBoundaryConflict)return false
            return recordProtected(c,setOf(row.sha),NexusCorpusProtocol.digest("native-e08-exact-holdout:"+row.proof+":"+row.sha))
        }
        if(stop()||features.opt("learningAllowed")!=true)return false
        val descriptors=NexusDownloadV11Store(c).use{it.workContextsForDigest(row.sha)}
        val selected=descriptors.groupBy{it.module}.entries.singleOrNull()
        val domain=selected?.key?.takeIf{it=="Artworks"||it=="Cosplays"}?:"Artworks"
        val cohort=selected?.value.orEmpty().mapNotNull{it.cohort}.distinct().singleOrNull()?: "visual:unlocalized"
        val receipt=NexusCorpusProtocol.digest(JSONObject().put("schema","nexus.personal.native-e08/1")
            .put("proof",row.proof).put("edition",row.edition).put("authority",row.authority)
            .put("source",row.sha).put("embedding",vector))
        val space="E08.whole-original.project/1/"+values.size
        val work=NexusPersonalUnderstanding.Work(domain,"sha:"+row.sha,cohort)
        val representation=NexusPersonalUnderstanding.Representation(space,row.edition,row.sha,values,receipt)
        // Each outbox generation is replayable, even across a crash between
        // authority commit and Core acknowledgement.
        val event="native-e08:"+NexusCorpusProtocol.digest(receipt+":"+row.observedAt+":"+row.generation)
        NexusPersonalUnderstanding.recordRepresentation(c,work,representation,event,row.observedAt)
        return true
    }
    fun advance(c:Context,stop:()->Boolean):Boolean {
        val revoked=withdraw(c,stop)
        if(stop())return revoked
        return StandaloneRuntime.personalNativeSlice(c,stop){row->export(c,row,stop)}||revoked
    }
}
