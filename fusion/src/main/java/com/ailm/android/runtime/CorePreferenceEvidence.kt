package com.ailm.android.runtime

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject

/** Exact, factual observations only. This port cannot manufacture an owner
 * score from an Analysis quality estimate, a favourite, or an automation result. */
object CorePreferenceEvidence {
    data class Facet(val role:String,val key:String,val value:String)
    data class Work(val sha:String,val facets:List<Facet>)
    data class OwnerEvent(val work:Work,val score:Int?,val time:Long,val dimension:String?=null)
    interface Port {
        fun prediction(work:Work):Prediction?
        fun revision():Long
        fun nudge()
        fun record(event:OwnerEvent)
        fun correct(work:Work,revision:Long,observedAt:Long)
    }
    data class Prediction(val score:Int,val confidence:Double,val examples:Int,val revision:Long)
    @Volatile var port:Port?=null
    internal fun install(db:SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS core_preference_dirty(revision INTEGER PRIMARY KEY AUTOINCREMENT,image_id INTEGER UNIQUE NOT NULL,observed_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS core_preference_cursor(singleton INTEGER PRIMARY KEY CHECK(singleton=1),last_id INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS core_preference_events(id INTEGER PRIMARY KEY AUTOINCREMENT,sha TEXT NOT NULL,score INTEGER NOT NULL,observed_at INTEGER NOT NULL,dimension TEXT NOT NULL DEFAULT '',UNIQUE(sha,observed_at,dimension,score))")
        // Track corrections without enumerating the Library. Profile changes
        // are handled by the actual owner/recognition entry; canonical tags,
        // subject identities and exact-original fingerprints can also change
        // independently in other transactional paths.
        for(table in listOf("fusion_image_canonical_tags","fusion_image_subjects","fusion_image_fingerprints")) {
            for(op in listOf("INSERT","UPDATE","DELETE")){
                val row=if(op=="DELETE")"OLD" else "NEW"
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS core_pref_${table}_${op.lowercase()} AFTER $op ON $table
                    WHEN EXISTS(SELECT 1 FROM fusion_image_profiles p WHERE p.image_id=$row.image_id AND
                        (p.metadata_json LIKE '%"precision_overall_updated_at_ms"%' OR p.metadata_json LIKE '%"rating_dimensions_updated_at_ms"%'))
                    BEGIN
                    INSERT OR REPLACE INTO core_preference_dirty(image_id,observed_at) VALUES($row.image_id,CAST((julianday('now')-2440587.5)*86400000 AS INTEGER));
                    END""")
            }
        }
    }
    internal fun dirty(db:SQLiteDatabase,image:Int){
        db.execSQL("INSERT OR REPLACE INTO core_preference_dirty(image_id,observed_at) VALUES(?,?)",arrayOf(image,System.currentTimeMillis()))
    }
    internal fun capture(db:SQLiteDatabase,image:Int,sha:String?,score:Int,time:Long,dimension:String?=null){
        dirty(db,image)
        if(sha!=null&&sha.matches(Regex("[0-9a-f]{64}"))&&time>0)
            db.execSQL("INSERT OR IGNORE INTO core_preference_events(sha,score,observed_at,dimension) VALUES(?,?,?,?)",
                arrayOf(sha,score,time,dimension.orEmpty()))
    }
}
