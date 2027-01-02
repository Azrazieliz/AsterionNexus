package com.asterion.nexus

/** A missing independent test may defer one unstarted source, never redirect
 * an exact externally queued source or revive an exhausted experiment. */
internal object NexusCreatorHoldoutPolicy {
    fun continueOtherSources(exactQueuedSource:Boolean,exhaustedReplay:Boolean,remaining:Boolean,hasSource:Boolean):Boolean=
        !exactQueuedSource&&!exhaustedReplay&&remaining&&hasSource
}
