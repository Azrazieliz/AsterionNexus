package com.ailm.android.runtime

import org.json.JSONObject

/** Actual owner decisions are different from model predictions. Exact
 * provider-revision Registry claims may exist before their SHA association.
 * Compare all current authorities by observation time, including a genuine
 * clear. Contradictory simultaneous claims cannot authorize removal. */
internal object ArtworkPolicyRatingAuthority {
    data class Result(val local:PersonalRating.Decision?,val shared:CorePreferenceEvidence.OwnerJudgement?,
                      val exact:List<PersonalRating.Decision>,val decision:PersonalRating.Decision?,
                      val conflicted:Boolean)
    fun resolve(metadata:JSONObject?,stored:Int?,shared:CorePreferenceEvidence.OwnerJudgement?,
                selected:List<PersonalRating.Decision>):Result {
        val local=if(metadata!=null&&stored!=null)ArtworkAutomaticEvidence.currentOwnerDecision(metadata,stored)else null
        val exact=selected.distinct().sortedWith(compareBy<PersonalRating.Decision>{it.observedAt}.thenBy{it.score})
        val sharedDecision=shared?.let{
            if(it.observedAt<0L||it.score!=null&&!PersonalRating.isScore(it.score))
                return Result(local,shared,exact,null,true)
            PersonalRating.Decision(it.score?:PersonalRating.UNRATED,it.observedAt)
        }
        val decisions=exact+listOfNotNull(local,sharedDecision)
        val latest=decisions.maxOfOrNull{it.observedAt}
        val scores=decisions.filter{it.observedAt==latest}.map{it.score}.distinct()
        val resolved=if(latest!=null)scores.singleOrNull()?.let{PersonalRating.Decision(it,latest)}else null
        var conflict=scores.size>1
        if(metadata!=null&&ArtworkAutomaticEvidence.hasCurrentOwnerScale(metadata)){
            val replaced=metadata.optBoolean(ArtworkAutomaticEvidence.REAPPROVAL,false)
            val malformed=metadata.optBoolean("precision_overall_set",false)&&local==null&&!replaced
            // The old replaced-source profile is not current evidence. Only
            // an actual current exact/SHA decision, including a clear, can
            // resolve it. A corrupt current signed claim needs a demonstrably
            // newer independent decision rather than a weaker prediction.
            if(replaced&&resolved==null)conflict=true
            if(malformed){
                val stamp=metadata.optLong("precision_overall_updated_at_ms",-1L)
                if(stamp<0L||resolved==null||resolved.observedAt<=stamp)conflict=true
            }
        }
        return Result(local,shared,exact,resolved,conflict)
    }
}
