package com.asterion.nexus

import kotlin.math.roundToInt

/** A ranking is a contextual decision, never the owner's appreciation,
 * a rating label, reference suitability proof, or acquisition authority. */
internal object NexusDecisionPreference {
    data class Recommendation(val priority:Int,val reason:String)
    private fun supported(owner:Int?,prediction:Int?,confidence:Double?):Double? {
        require(owner==null||owner in -100..100)
        require(prediction==null||prediction in -100..100)
        return owner?.toDouble()?:prediction?.let{rating->confidence?.takeIf{it.isFinite()&&it>0.0&&it<=1.0}?.let{rating*it}}
    }
    fun recommendation(owner:Int?,prediction:Int?,confidence:Double?,search:Boolean,interest:Boolean,
                       explicitCandidate:Boolean,selectedCohorts:Int):Recommendation {
        val appreciation=supported(owner,prediction,confidence)
        // Bounded context only resolves comparable relevance. A known negative
        // remains below an otherwise unknown candidate even if many related
        // acquisitions exist. Explicit search results remain available.
        val context=(if(search)8 else 0)+(if(interest)6 else 0)+(if(explicitCandidate)12 else 0)+
            selectedCohorts.coerceIn(0,4)
        val rank=(appreciation?.times(100.0)?.roundToInt()?:0)+context+10_001
        val basis=when{
            owner!=null->"Your own judgment"
            appreciation!=null->"Supported personal appreciation estimate"
            else->"Exploration — appreciation not yet established"
        }
        val reason=when{
            explicitCandidate->"Previously preferred recommendation · $basis"
            selectedCohorts>0->"Related to deliberate selection · $basis"
            else->basis
        }
        return Recommendation(rank,reason)
    }
    /** Only for already eligible local results. An unknown stays unknown
     * and cannot be treated as owner dislike. Caller retains exact reference
     * validation and the user's final selection. */
    fun referenceOrder(owner:Int?,prediction:Int?,confidence:Double?):Double =
        supported(owner,prediction,confidence)?:0.0
}
