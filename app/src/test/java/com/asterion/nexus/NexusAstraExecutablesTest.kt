package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAstraExecutablesTest {
    @Test fun ordinaryInputsMatchEachNativeTaskAndExcludeInternalTaxonomy() {
        val expected=listOf("1234","1234","1234","12346","5","1","1234","1","123456")
        expected.forEachIndexed { index, codes ->
            assertEquals(codes.map { "K0$it" }.toSet(),NexusFirstUse.inputProfiles("E0${index+1}"))
        }
        assertTrue(runCatching { NexusFirstUse.inputProfiles("K07") }.isFailure)
    }

    @Test fun firstUseCoversRealSpecialistsWithoutOfferingKnowledgeAsAnotherProducer() {
        val guides = NexusExecutableStream.roles.map(NexusFirstUse::guide)
        assertEquals(9, guides.map { it.inputs }.distinct().size)
        assertEquals(9, guides.map { it.output }.distinct().size)
        assertTrue(guides.all { it.inputs.isNotBlank() && it.output.isNotBlank() })
        assertTrue(runCatching { NexusFirstUse.guide("K07") }.isFailure)
    }

    @Test fun savedLearningAndIndependentReviewAreNotProductionAuthorization() {
        val fresh = NexusFirstUse.State(false, false, null, false, needsWriting = true)
        assertFalse(fresh.pending)
        val stopped = fresh.copy(learning = "interrupted")
        assertTrue(stopped.interrupted)
        assertFalse(stopped.pending)
        val sealed = fresh.copy(learning = "learned", checkpoint = true)
        assertTrue(sealed.pending)
        assertTrue(NexusFirstUse.offerWriting(sealed))
        assertTrue(sealed.summary.contains("older paired checkpoint"))
        assertTrue(sealed.summary.contains("Independent creation"))
        val independent = sealed.copy(needsWriting = false)
        assertTrue(independent.pending)
        assertFalse(NexusFirstUse.offerWriting(independent))
        assertTrue(independent.summary.contains("without repeating learning"))
        val improving = sealed.copy(edition = true, trial = true, needsWriting = false)
        assertFalse(improving.pending)
        assertTrue(improving.summary.contains("prior general edition"))
        assertFalse(improving.copy(trial = false, learning = null).pending)
    }

    @Test fun localSpecialistLearningIsNotARequestToTrainWriting(){
        val fresh=NexusFirstUse.State(false,false,null,false,needsWriting=true)
        val pending=fresh.copy(learning="learned",checkpoint=true)
        for(profile in listOf("E03","E04","E05","E06","E08")){
            assertTrue(NexusFirstUse.phoneIntake(profile))
            assertFalse(NexusFirstUse.offerWriting(fresh))
            assertFalse(NexusFirstUse.offerWriting(fresh.copy(learning="interrupted")))
            assertTrue(NexusFirstUse.offerWriting(pending))
            assertFalse(NexusFirstUse.offerWriting(pending.copy(needsWriting=false)))
        }
        assertEquals(NexusStereoActivity::class.java,NexusFirstUse.anotherTool("E03")?.activity)
        assertEquals(NexusRegionComparisonActivity::class.java,NexusFirstUse.anotherTool("E08")?.activity)
        assertEquals(NexusWritingSequenceActivity::class.java,NexusFirstUse.directTarget("E07"))
        assertNull(NexusFirstUse.anotherTool("E07"))
        assertNull(NexusFirstUse.anotherTool("E09"))
    }

    @Test fun executableWorkspacesMatchAllNineSignedPackRoles() {
        val modes = NexusAstraProfiles.modes("Executables")
        assertEquals(NexusExecutableStream.roles, modes.map { it.profile })
        assertEquals(9, modes.map { it.id }.distinct().size)
        for (mode in modes) {
            assertEquals(NexusInitialBaselines.profiles[mode.profile], mode.title)
            assertTrue(NexusAstraRecents.validProfile("Executables", mode.id, mode.profile))
            assertFalse(NexusAstraRecents.validProfile("Executables", mode.id, "K01"))
            for (other in modes.filterNot { it == mode })
                assertFalse(NexusAstraRecents.validProfile("Executables", mode.id, other.profile))
        }
    }

    @Test fun sevenKnowledgeTypesAreNotAcquiredFilesOrCreatorRevisions() {
        val knowledge = NexusAstraExecutables.knowledge
        assertEquals((1..7).map { "K0$it" }, knowledge.keys.toList())
        assertEquals(listOf("Character", "Methodology", "Theme", "Art Style", "Artist", "Motion",
            "Identification Taxonomy"), knowledge.values.toList())
        assertFalse("E09" in knowledge)
        for (role in knowledge.keys) assertFalse(NexusAstraRecents.validProfile("Executables", role, role))
    }

    @Test fun canonicalTaxonomyUsesIdentificationInsteadOfAnUnfinishableCreatorDraft() {
        val editable = NexusInitialBaselines.profiles.keys.filter(NexusCreatorEntry::draft)
        assertEquals(NexusInitialBaselines.profiles.keys - "K07", editable.toSet())
        for (role in editable) assertEquals(NexusCreatorActivity::class.java, NexusCreatorEntry.target(role))
        assertEquals(NexusNativeReferenceActivity::class.java, NexusCreatorEntry.target("K07"))
        assertFalse(NexusCreatorEntry.draft("K07"))
        for (invalid in listOf("", "K08", "E10", "K07 ", "k07")) {
            assertFalse(NexusCreatorEntry.draft(invalid))
            assertTrue(runCatching { NexusCreatorEntry.target(invalid) }.isFailure)
        }
    }

    @Test fun selectingExecutablesPreservesFourDestinationsAndLegacyProjects() {
        assertEquals("Astra", NexusNavigationFrame.destination("Astra:Executables"))
        assertNull(NexusNavigationFrame.visibleChoice("Astra:Executables"))
        assertEquals("E04",NexusNavigationFrame.visibleChoice("Astra:E04"))
        assertEquals("Activity",NexusNavigationFrame.activeSection("Astra:E08"))
        val key = NexusAstraRecents.workspaceKey("Executables", "E04", "project")
        assertTrue(NexusAstraRecents.sameWorkspace(key, "Executables", "E04", "project", "E04"))
        assertFalse(NexusAstraRecents.sameWorkspace(key, "Executables", "E04", "", "E04"))
        assertFalse(NexusAstraRecents.sameWorkspace(key, "Foundry", "animation", "project", "E04"))
        assertTrue(NexusAstraRecents.validProfile("Foundry", "animation", "E04"))
        assertTrue(NexusAstraRecents.validProfile("Art", "temporal", "E04"))
        assertTrue(NexusAstraRecents.validProfile("Sound", "voice", "E06"))
        assertTrue(NexusAstraRecents.validProfile("Writer", "writing", "E07"))
    }
}
