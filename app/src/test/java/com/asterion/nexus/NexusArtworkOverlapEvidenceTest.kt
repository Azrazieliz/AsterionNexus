package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sqrt

class NexusArtworkOverlapEvidenceTest {
    private fun actual(r:Float,g:Float,b:Float):NexusArtworkOverlapEvidence{
        val evidence=NexusArtworkOverlapEvidence();evidence.window();evidence.window()
        evidence.observe(1f,1f,255,255f,1f,0f,0f,r,g,b)
        return evidence
    }
    @Test fun twoConflictingActualPredictionsCannotHideBehindTheirAverage(){
        val disagreement=actual(0f,0f,1f).receipt()
        val agreement=actual(1f,0f,0f).receipt()
        assertEquals(1L,disagreement.getLong("overlapContributions"))
        assertEquals(sqrt(2.0/3.0),disagreement.getDouble("linearRgbDisagreementRms"),1e-12)
        assertEquals(0.0,disagreement.getDouble("alphaDisagreementRms"),0.0)
        assertEquals(true,NexusArtworkOverlapEvidence.lessDisagreement(disagreement,agreement))
        assertEquals(false,NexusArtworkOverlapEvidence.lessDisagreement(agreement,disagreement))
    }
    @Test fun transparentHiddenColorsAreNotMeasuredAsVisibleDisagreement(){
        val evidence=NexusArtworkOverlapEvidence();evidence.window();evidence.window()
        evidence.observe(1f,1f,0,255f,1f,0f,0f,0f,1f,0f)
        val receipt=evidence.receipt()
        assertEquals(1L,receipt.getLong("overlapContributions"))
        assertEquals(0L,receipt.getLong("visibleOverlapContributions"))
        assertEquals(1.0,receipt.getDouble("alphaDisagreementRms"),0.0)
        assertTrue(receipt.isNull("linearRgbDisagreementRms"))
        assertNull(NexusArtworkOverlapEvidence.lessDisagreement(receipt,actual(1f,0f,0f).receipt().put("nativeWindows",3)))
    }
}
