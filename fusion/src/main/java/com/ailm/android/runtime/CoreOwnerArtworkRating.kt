package com.ailm.android.runtime

import kotlin.math.round

/** A selected owner edition is authoritative about whether it scored an
 * original. Its abstention is not an absent preference or implicit fallback. */
internal object CoreOwnerArtworkRating {
    enum class Status { LEGACY, HELD, PENDING, ABSTAINED, UNSCORED, SCORED }
    data class Projection(val status:Status,val score:Int?=null){
        init { require((status==Status.SCORED)==(score!=null)&&
            (score==null||score in 0..100)) }
        val permitsLegacy get()=status==Status.LEGACY
        fun caption():String?=when(status){
            Status.LEGACY->null
            Status.HELD->"Suggested rating on hold · check the approved Analysis edition in Core."
            Status.PENDING->"No score from this Analysis edition yet · analyse the exact original."
            Status.ABSTAINED->"Asterion Analysis abstained on this original."
            Status.UNSCORED->"Asterion Analysis recorded evidence without a rating."
            Status.SCORED->"Asterion Analysis suggestion: $score/100"
        }
    }

    data class Observation(val score:Double?,val abstained:Boolean)
    fun project(choice:CoreOwnerArtworkAnalysis.Selection,obs:Observation?):Projection=when(choice){
        CoreOwnerArtworkAnalysis.Selection.Unselected->Projection(Status.LEGACY)
        CoreOwnerArtworkAnalysis.Selection.Held->Projection(Status.HELD)
        is CoreOwnerArtworkAnalysis.Selection.Selected->when{
            obs==null->Projection(Status.PENDING)
            obs.abstained->Projection(Status.ABSTAINED)
            obs.score!=null&&obs.score.isFinite()&&obs.score in 0.0..100.0->Projection(Status.SCORED,round(obs.score).toInt())
            else->Projection(Status.UNSCORED)
        }
    }

    /** The full viewer and the retained-only rating sheet use the same
     * status. Ignore any stale numeric result for a non-scoring state. */
    fun retainedCaption(status:Any?,score:Any?):String?{
        val value=(status as? String)?.let{runCatching{Status.valueOf(it)}.getOrNull()}?:return null
        if(value!=Status.SCORED)return Projection(value).caption()
        val exact=(score as? Int)?.takeIf{it in 0..100}
        return if(exact!=null)Projection(Status.SCORED,exact).caption() else Projection(Status.UNSCORED).caption()
    }
}
