package com.ailm.android.runtime

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

/** Keep machine observations in history when verified source metadata/bytes change.
 * Do not give legacy observations a digest they never recorded. Owner scores,
 * facets and corrections are deliberately outside the machine evidence package. */
internal object ArtworkAutomaticEvidence {
    const val REAPPROVAL = "precision_rating_reapproval_required"
    private const val HISTORY = "superseded_automatic_artwork_evidence"
    private val fields = listOf("aesthetic_score", "aesthetic_model_source", "automatic_artwork_rating",
        "automatic_rating_origin", "artwork_visual_features_v1")

    /** A retired 0–100 profile imported after the one-time schema reset is
     * not a signed owner decision. In particular its old clear clock must
     * never supersede a real signed Library judgement. */
    fun hasCurrentOwnerScale(metadata:JSONObject):Boolean =
        metadata.optString("precision_overall_scale")==PersonalRating.SCHEMA

    /** A preserved owner score is still displayed, but it does not endorse
     * the replacement's visual evidence until the owner rates it again. */
    fun currentOwnerScore(metadata:JSONObject,stored:Int):Int? {
        if(!PersonalRating.isScore(stored)||!metadata.optBoolean("precision_overall_set",false)||!hasCurrentOwnerScale(metadata)||
            metadata.optBoolean(REAPPROVAL,false))return null
        if(metadata.has("precision_overall_score")){
            val declared=metadata.opt("precision_overall_score") as? Number?:return null
            if(declared.toDouble()!=stored.toDouble())return null
        }
        // Older profiles only recorded the explicit-overall flag and the
        // numeric DB column. Do not lose that valid owner preference.
        return stored
    }

    fun currentOwnerDecision(metadata:JSONObject,stored:Int):PersonalRating.Decision?{
        if(!hasCurrentOwnerScale(metadata)||metadata.optBoolean(REAPPROVAL,false))return null
        val stamp=metadata.optLong("precision_overall_updated_at_ms",0);if(stamp<0)return null
        val score=currentOwnerScore(metadata,stored)
        return when{
            score!=null->PersonalRating.Decision(score,stamp)
            !metadata.optBoolean("precision_overall_set",false)&&stamp>0->PersonalRating.Decision(PersonalRating.UNRATED,stamp)
            else->null
        }
    }

    fun archive(metadata:JSONObject):Boolean {
        val prior = JSONObject()
        for(key in fields) if(metadata.has(key)) prior.put(key, metadata.remove(key))
        val reapproval = metadata.optBoolean("precision_overall_set",false) && !metadata.optBoolean(REAPPROVAL,false)
        if(reapproval) metadata.put(REAPPROVAL,true)
        if(prior.length()==0) return reapproval
        val history = metadata.optJSONArray(HISTORY) ?: JSONArray().also { entries ->
            // Preserve a previously installed unknown value verbatim, but
            // never read it as an active automatic observation.
            if(metadata.has(HISTORY)) entries.put(metadata.get(HISTORY))
        }
        metadata.put(HISTORY,history.put(prior))
        return true
    }

    /** Source mutation and retirement commit or roll back together. No
     * writes are needed when there is no prior automatic observation. */
    fun retire(db:SQLiteDatabase,imageId:Int) {
        check(db.inTransaction())
        val args=arrayOf(imageId.toString())
        val raw=db.rawQuery("SELECT metadata_json FROM fusion_image_profiles WHERE image_id=?",args)
            .use{if(it.moveToFirst())it.getString(0) else null} ?: return
        val metadata=runCatching{JSONObject(raw)}.getOrNull() ?: return
        if(!archive(metadata)) return
        check(db.update("fusion_image_profiles",ContentValues().apply{put("metadata_json",metadata.toString())},
            "image_id=? AND metadata_json=?",arrayOf(args[0],raw))==1){"Artwork evidence changed during source update"}
    }
}
