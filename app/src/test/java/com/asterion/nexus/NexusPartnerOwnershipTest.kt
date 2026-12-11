package com.asterion.nexus

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusPartnerOwnershipTest {
    @Test fun integratedPackagesAreNotIndependentSpecialists(){
        listOf("com.asterion.art","com.asterion.art.reconstruction","com.ailm.android",
            "com.azrael.pixivdumpsync","com.openlocal.office","com.asterion.rounder").forEach{
            assertFalse(NexusPartnerBridge.externalTarget(it))
        }
    }
    @Test fun independentAppsAreStillEligibleForCertificateReview(){
        listOf("com.asterion.kk","com.asterion.control","com.gamepilot","other.independent",
            "com.asterion.artwork").forEach{assertTrue(NexusPartnerBridge.externalTarget(it))}
    }
}
