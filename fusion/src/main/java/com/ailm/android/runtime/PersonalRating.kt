package com.ailm.android.runtime

/** Universal owner appreciation. Zero is neutral; technical quality and
 * recognition confidence are different measurements. Only legacy Int APIs
 * use UNRATED, deliberately outside the entire signed score range. */
object PersonalRating {
    const val MIN=-100
    const val MAX=100
    const val UNRATED=-101
    const val DEFAULT_LOW=-50
    /** Owner's automatic deletion policy. This is intentionally independent
     * of the arbitrary threshold used to inspect/filter Review candidates. */
    const val AUTOMATIC_DELETE_BELOW=-50
    @JvmStatic fun automaticallyLow(value:Int)=isScore(value)&&value<AUTOMATIC_DELETE_BELOW
    const val SCHEMA="asterion.personal-rating.signed/1"
    @JvmStatic fun isScore(value:Int)=value in MIN..MAX
    @JvmStatic fun isInput(value:Int)=isScore(value)||value==UNRATED
    fun value(value:Int):Int?=value.takeIf(::isScore)
    /** A clear is a real timestamped decision; null means no current decision. */
    data class Decision(val score:Int,val observedAt:Long){
        init{require(PersonalRating.isInput(score)&&observedAt>=0)}
    }
}
