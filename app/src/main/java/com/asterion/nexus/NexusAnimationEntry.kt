package com.asterion.nexus

/** Reference Knowledge is not an executable shot plan. A Control or
 * measured-production claim must never redirect an ordinary launch. */
internal enum class NexusAnimationEntry {
    SIGNED_TASK_UNAVAILABLE, ADVANCED, REVIEWED;

    companion object {
        const val SIGNED_TASK_NOTICE =
            "This build can’t start a Knowledge-only animation. It needs a compatible signed task that binds " +
            "the scene, shot directions, frame timing and exact Knowledge revisions. A Motion or reference file alone is not that task."

        fun from(ordinary:Boolean,reviewed:Boolean):NexusAnimationEntry=when{
            ordinary->SIGNED_TASK_UNAVAILABLE
            reviewed->REVIEWED
            else->ADVANCED
        }
    }
}
