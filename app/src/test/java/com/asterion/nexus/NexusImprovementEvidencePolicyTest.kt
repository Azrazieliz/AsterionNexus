package com.asterion.nexus
import org.junit.Assert.*
import org.junit.Test
class NexusImprovementEvidencePolicyTest {
    private val p=NexusImprovementEvidencePolicy
    @Test fun missingStatisticalEvidenceIsNotARegression(){
        assertFalse(p.diagnostic("insufficient_independent_groups","coherence",""))
        assertFalse(p.diagnostic("uncertain_gain","coherence",""))
        assertTrue(p.diagnostic("measured_regression","coherence",""))
        assertTrue(p.diagnostic("failed_or_unverified","","exact-contract"))
        assertEquals("exact-criterion-unverified",p.route("diagnosis","","failed_or_unverified",""))
        assertEquals("no-meaningful-gain",p.route("diagnosis","","no_meaningful_gain",""))
    }
    @Test fun nativeConceptFailuresMustBelongToTheirActualE07Actor(){
        assertTrue(p.ideation("native-idea-incomplete"));assertTrue(p.ideation("native-idea-repetition"))
        assertFalse(p.ideation("writing-native-incomplete"))
        assertTrue(p.ideation("native-musical-arrangement-unresolved"))
        assertEquals("native-output",p.production("native-musical-arrangement-unresolved","nativeWritingSection"))
        assertFalse(p.ideation("native-musical-arrangement-unavailable"))
        assertEquals("operational",p.production("native-musical-arrangement-unavailable",""))
        assertTrue(p.attributedIdeation("E07","ideation","nativeWritingSection","E01","a".repeat(64)))
        assertFalse(p.attributedIdeation("E01","ideation","nativeWritingSection","E01","a".repeat(64)))
        assertFalse(p.attributedIdeation("E07","","nativeWritingSection","E01","a".repeat(64)))
        assertFalse(p.attributedIdeation("E07","ideation","nativeWritingSection","E01","unknown"))
        for(code in listOf("native-idea-repetition","geometry-required-original-not-consumed","artwork-required-composition-not-consumed","animation-required-original-not-consumed"))
            assertEquals("native-output",p.production(code,""))
    }
    @Test fun softwareEscalationRequiresActualOperationAndDoesNotConvertOutputFailure(){
        assertNull(p.production("native-software-operation-unavailable",""))
        assertEquals("software-capability",p.production("native-software-operation-unavailable","native-operation"))
        assertEquals("operational",p.production("native-worker-failure",""))
        assertEquals("native-output",p.production("voice-native-silent-phrase",""))
        assertEquals("native-output",p.production("animation-projection-gap-unresolved",""))
        assertEquals("native-output",p.production("geometry-native-local-defect-unresolved",""))
        assertEquals("operational",p.production("native-producer-replaced-before-dispatch",""))
        assertEquals("operational",p.production("geometry-native-correction-blocked",""))
        assertEquals("controlled-investigation-needed",p.route("production","native-output","",""))
        assertNull(p.production("unknown", ""))
        assertEquals("qualified-correction-previously-selected",p.route("diagnosis","","measured_regression","actual-selected-action"))
        assertEquals("software-capability-investigation",p.route("diagnosis","","measured_regression","",true))
    }
}
