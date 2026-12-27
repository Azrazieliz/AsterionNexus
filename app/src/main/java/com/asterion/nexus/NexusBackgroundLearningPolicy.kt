package com.asterion.nexus

/** Foreground demand takes precedence over optional background learning.
 * Short Activity handoffs are not mistaken for another app becoming active. */
internal object NexusBackgroundLearningPolicy {
    enum class Yield{INTERACTIVE,PRODUCTION}
    // Normal workers already commit at roughly six-minute boundaries.
    // On Android 15+ reserve the OS's shared data-sync foreground time
    // for an actual indivisible longer update, not each ordinary slice.
    // This is a promotion delay, never a learning-duration cap.
    fun promotionDelayMillis(sdk:Int):Long=if(sdk>=35)390_000L else 0L
    fun reason(interactive:Boolean,deliberateLearningVisible:Boolean,awayMillis:Long,production:Int):Yield?=when{
        production>0->Yield.PRODUCTION
        interactive&&!deliberateLearningVisible&&awayMillis>=2_000L->Yield.INTERACTIVE
        else->null
    }
}
