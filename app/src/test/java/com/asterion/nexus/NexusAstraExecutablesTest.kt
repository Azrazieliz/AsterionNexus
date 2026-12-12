package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAstraExecutablesTest {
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
        assertEquals("Executables", NexusNavigationFrame.visibleChoice("Astra:Executables"))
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
