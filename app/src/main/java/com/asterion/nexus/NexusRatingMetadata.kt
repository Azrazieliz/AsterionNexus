package com.asterion.nexus

import com.ailm.android.runtime.PersonalRating
import org.json.JSONArray
import org.json.JSONObject

/** Reconcile the two exact local manual projections without confusing an
 * explicit clear, a nonnegative technical score, or a stale alias with taste.
 * This is a read-only metadata view; no owner event is made from inheritance. */
internal object NexusRatingMetadata {
    data class Result(val score:Int?,val ratings:JSONArray,val state:String)
    private data class Decision(val score:Int,val stamp:Long,val source:String) {
        fun wire(kind:String)=JSONObject().put("score",score).put("kind",kind).put("ratingScale",PersonalRating.SCHEMA)
            .put("updatedAtEpochMs",stamp).put("source",source)
    }
    fun merge(generic:NexusRegistry.RatingDecision?,coreEvidence:JSONObject?):Result{
        val a=generic?.let{Decision(it.score,it.observedAt,"NexusRegistry.exact_rating")}
        val raw=coreEvidence?.optJSONObject("ownerRatingDecision")?:coreEvidence?.optJSONObject("ownerRating")
        val b=raw?.takeIf{it.optString("ratingScale")==PersonalRating.SCHEMA}?.let{
            val score=if(it.isNull("score"))PersonalRating.UNRATED else it.getInt("score")
            if(PersonalRating.isInput(score))Decision(score,it.optLong("updatedAtEpochMs",0),"Fusion.explicit_precision_overall")else null
        }
        val conflict=a!=null&&b!=null&&a.stamp==b.stamp&&a.score!=b.score
        val chosen=if(conflict)null else listOfNotNull(a,b).maxByOrNull{it.stamp}
        val ratings=JSONArray()
        for(row in listOfNotNull(a,b))if(PersonalRating.isScore(row.score))ratings.put(row.wire(if(row==chosen)"owner" else "saved-content-rating"))
        val score=chosen?.score?.takeIf(PersonalRating::isScore)
        return Result(score,ratings,when{conflict->"conflicting-owner-judgements";score!=null->"rated";chosen!=null->"cleared";else->"unknown"})
    }
}
