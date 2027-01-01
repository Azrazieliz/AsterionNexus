package com.asterion.nexus

/** Default autonomous scheduling uses only previously signed source authority.
 * Either an explicit enabled or disabled setting owns its own continuation;
 * neither can be overwritten by initial edition preparation. */
internal object NexusSourceScheduleDefault {
    fun eligible(hasScheduleDecision:Boolean,hasStandingSourceConsent:()->Boolean)=!hasScheduleDecision&&hasStandingSourceConsent()
}
