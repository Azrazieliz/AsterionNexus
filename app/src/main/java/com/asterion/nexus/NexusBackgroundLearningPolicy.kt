package com.asterion.nexus

/** Foreground demand takes precedence over optional background learning.
 * Short Activity handoffs are not mistaken for another app becoming active. */
internal object NexusBackgroundLearningPolicy {
    enum class Yield{INTERACTIVE,PRODUCTION}
    fun reason(interactive:Boolean,nexusVisible:Boolean,awayMillis:Long,production:Int):Yield?=when{
        production>0->Yield.PRODUCTION
        interactive&&!nexusVisible&&awayMillis>=2_000L->Yield.INTERACTIVE
        else->null
    }
}
