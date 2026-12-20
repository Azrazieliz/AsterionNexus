package com.asterion.nexus

/** Reference Knowledge is not an executable shot plan. A Control or
 * measured-production claim must never redirect an ordinary launch. */
internal enum class NexusAnimationEntry {
    SIGNED_TASK, ADVANCED, REVIEWED;

    companion object {
        const val SIGNED_TASK_NOTICE =
            "No approved signed shot plan matches this Animation edition and project. Approve the exact Animation brief in Asterion Control first. " +
            "The brief must bind the scene, authored frames, and corresponding Knowledge and audio. A Motion file alone cannot start a render."

        fun from(ordinary:Boolean,reviewed:Boolean):NexusAnimationEntry=when{
            ordinary->SIGNED_TASK
            reviewed->REVIEWED
            else->ADVANCED
        }
    }
}
