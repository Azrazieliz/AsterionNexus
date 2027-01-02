package com.asterion.nexus

/** Default neutral local learning is part of ordinary Nexus autonomy. An
 * actual explicit owner switch (even before first enrollment) or existing
 * journal always wins. This policy grants no Library access or permission
 * to use personal sources as training evidence. */
internal object NexusLocalLearningPolicy {
    const val initialContinuation=true
    fun initialEligible(hasRetainedCourse:Boolean,hasExplicitSchedule:Boolean)=!hasRetainedCourse&&!hasExplicitSchedule
    /** Initial source recovery may adopt only an empty identity. Indexed
     * sources are locators, not authority. If a candidate or journal exists,
     * its own recovery wins, including an incomplete acquisition. */
    fun retainedSourceRecoveryAllowed(edition:Boolean,trial:Boolean,retainedTrial:Boolean,
        acquisition:Boolean,learning:Boolean,activation:Boolean)=
        !edition&&!trial&&!retainedTrial&&!acquisition&&!learning&&!activation
    /** Native corpus specialists prepare their own exact source FFI and
     * learned private candidate; historical InitialAcquisition Genesis is
     * only required for the independent signed journal lowering route. */
    fun sourcePreparationAvailable(profile:String,genesis:Boolean)=genesis||profile in setOf("E01","E02","E03","E04","E05")
}
