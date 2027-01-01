package com.asterion.nexus

/** Default neutral local learning is part of ordinary Nexus autonomy. An
 * actual explicit owner switch (even before first enrollment) or existing
 * journal always wins. This policy grants no Library access or permission
 * to use personal sources as training evidence. */
internal object NexusLocalLearningPolicy {
    const val initialContinuation=true
    fun initialEligible(hasRetainedCourse:Boolean,hasExplicitSchedule:Boolean)=!hasRetainedCourse&&!hasExplicitSchedule
}
