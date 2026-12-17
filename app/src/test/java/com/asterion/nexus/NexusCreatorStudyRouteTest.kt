package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCreatorStudyRouteTest {
    private val p = NexusCorpusProtocol
    private val issuer = "88f76e7b-b24f-43b3-82be-24f22eff6c7c"
    private val pin = NexusPrivateReviewSource.Binding("integrated", p.digest("sealed"), issuer,
        "E09", p.digest("revision"), p.digest("sealed"), 4096L)

    @Test fun creatorGoesToTheKnowledgeChooserNotAViewerOrWriting() {
        assertEquals(NexusKnowledgeCreationActivity::class.java, NexusFirstUse.directTarget("E09"))
        assertNull(NexusFirstUse.directTarget("K06"))
        NexusCreatorStudyRoute.validate(null, pin, null)
        val studies = NexusAstraExecutables.knowledge.keys - "K07"
        assertEquals(6, studies.map { NexusCreatorStudyRoute.inputs(it) }.distinct().size)
        for (type in studies) {
            NexusCreatorStudyRoute.validate(type, null, null)
            NexusCreatorStudyRoute.validate(type, pin, null)
        }
        assertTrue(NexusCreatorStudyRoute.inputs("K06").contains("digital"))
    }

    @Test fun onlyGeneralCreatorOffersUnboundStudyBrowsing() {
        assertTrue(NexusFirstUse.browseCreatorStudies("E09", inLearning = false, hasStudy = false, canOpen = false))
        assertFalse(NexusFirstUse.browseCreatorStudies("E09", inLearning = false, hasStudy = true, canOpen = false))
        assertFalse(NexusFirstUse.browseCreatorStudies("E09", inLearning = true, hasStudy = false, canOpen = false))
        assertFalse(NexusFirstUse.browseCreatorStudies("E09", inLearning = false, hasStudy = false, canOpen = true))
        assertFalse(NexusFirstUse.browseCreatorStudies("E01", inLearning = false, hasStudy = false, canOpen = false))
    }

    @Test fun noOtherProducerOrTaxonomyCanEnterAStudy() {
        for (other in listOf(pin.copy(profile="E07"), pin.copy(kind="candidate"),
            pin.copy(kind="knowledge", profile="K06"), pin.copy(key=p.digest("other")))) {
            assertTrue(runCatching { NexusCreatorStudyRoute.validate("K06", other, null) }.isFailure)
        }
        for (type in listOf("E09", "K07", "", "k03"))
            assertTrue(runCatching { NexusCreatorStudyRoute.validate(type, pin, null) }.isFailure)
    }

    @Test fun measuredRouteNeverDefaultsToAnotherUnmeasuredOutput() {
        val certificate = p.digest("limited")
        NexusCreatorStudyRoute.validate("K03", pin, certificate)
        for (other in listOf(null, "K01", "K02", "K04", "K05", "K06"))
            assertTrue(runCatching { NexusCreatorStudyRoute.validate(other, pin, certificate) }.isFailure)
        assertTrue(runCatching { NexusCreatorStudyRoute.validate("K03", null, certificate) }.isFailure)
        assertTrue(runCatching { NexusCreatorStudyRoute.validate("K03", pin, "") }.isFailure)
    }
}
