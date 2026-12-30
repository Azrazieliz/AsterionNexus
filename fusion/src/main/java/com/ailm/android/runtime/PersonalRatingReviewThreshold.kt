package com.ailm.android.runtime

import android.content.Context

/** One signed-scale advisory Review threshold, shared by artwork and
 * ordinary file Review. Changing it is not a rating or disposal decision. */
object PersonalRatingReviewThreshold {
    private const val STORE="nexus-personal-review-signed-v1"
    private const val KEY="below"
    fun read(c:Context):Int=c.applicationContext.getSharedPreferences(STORE,Context.MODE_PRIVATE)
        .getInt(KEY,PersonalRating.DEFAULT_LOW).takeIf(PersonalRating::isScore)?:PersonalRating.DEFAULT_LOW
    fun write(c:Context,value:Int){
        require(PersonalRating.isScore(value))
        c.applicationContext.getSharedPreferences(STORE,Context.MODE_PRIVATE).edit().putInt(KEY,value).apply()
    }
}
