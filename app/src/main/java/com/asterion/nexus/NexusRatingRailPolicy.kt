package com.asterion.nexus

import com.ailm.android.runtime.PersonalRating
import kotlin.math.roundToInt

/** Position and exact tapping share the signed owner scale. Null means
 * no current value: only the user's explicit position establishes one. */
internal object NexusRatingRailPolicy{
    fun drag(fraction:Float):Int=(PersonalRating.MIN+
        (PersonalRating.MAX-PersonalRating.MIN)*fraction.coerceIn(0f,1f)).roundToInt()
    fun tap(current:Int?,fraction:Float):Int{
        if(current==null)return drag(fraction)
        require(PersonalRating.isScore(current))
        val currentAt=(current-PersonalRating.MIN).toFloat()/(PersonalRating.MAX-PersonalRating.MIN)
        val delta=when{
            fraction>currentAt->1
            fraction<currentAt->-1
            else->0
        }
        return (current+delta).coerceIn(PersonalRating.MIN,PersonalRating.MAX)
    }
}
