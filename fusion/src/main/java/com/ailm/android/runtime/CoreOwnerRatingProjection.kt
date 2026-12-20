package com.ailm.android.runtime

/** No numeric result is a real outcome, not permission to display a different
 * model or a cached-thumbnail prediction in its place. Manual ratings are
 * owned by the user and are deliberately outside this projection. */
internal data class CoreOwnerRatingProjection private constructor(
    val score:Int?, val label:String?,
) {
    val permitsLegacy get() = label == null
    companion object {
        fun observe(selected:Boolean, held:Boolean, observed:Boolean, abstained:Boolean,
                    rawScore:Double?):CoreOwnerRatingProjection {
            if(held) return CoreOwnerRatingProjection(null,"Asterion Analysis is waiting for its approved file. No substitute score is shown.")
            if(!selected) return CoreOwnerRatingProjection(null,null)
            if(!observed) return CoreOwnerRatingProjection(null,"No saved Asterion Analysis score for this original.")
            if(abstained) return CoreOwnerRatingProjection(null,"Asterion Analysis abstained on this original.")
            val score=rawScore?.takeIf { it.isFinite() && it in 0.0..100.0 }?.let { kotlin.math.round(it).toInt() }
                ?:return CoreOwnerRatingProjection(null,"Asterion Analysis returned observations without a rating.")
            return CoreOwnerRatingProjection(score,"Asterion Analysis suggestion: $score/100")
        }
    }
}
