package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class CharacterWorkbookImportTest {
    private val headings = listOf("Character_ID", "Series_Code", "Name", "Aliases", "Type",
        "Parent_ID", "Validation", "Hair_IDs", "Eye_IDs", "Sheet", "Sources")

    @Test fun workbookKeepsIdentityLineageSeparateFromTransformationsAndReview() {
        val rows = listOf(headings,
            listOf("CH000001", "SE0001", "Original", "Alias", "identity", "—", "OK", "HC001", "EC001", "sheet-a", "owner"),
            listOf("CH000002", "SE0001", "Related identity", "", "identity", "CH000001", "REVIEW: reference", "HC001", "EC001", "sheet-b", "owner"),
            listOf("CH000002-1", "SE0001", "Transformation", "", "transformation", "CH000002", "OK", "HC002", "EC002", "sheet-c", "owner"))
        val converted = ReferenceKnowledgeParser.characterWorkbook(rows)
        val characters = ReferenceKnowledgeParser.parseDocuments(mapOf("owner-characters.json" to converted)).characters
        assertEquals(3, characters.size)
        val related = characters.single { it.characterId == "CH000002" }
        assertEquals("identity", related.entryType)
        assertEquals("", related.parentCharacterId)
        assertEquals("CH000002", related.identityGroupId)
        assertEquals("CH000001", related.metadata["workbook_relationship_target"])
        assertEquals("identity_parent", related.metadata["workbook_relationship_type"])
        assertEquals("sheet-b", related.metadata["workbook_Sheet"])
        assertTrue(CharacterKnowledgeRelationships.requiresReview(related.metadata))
        val transformation = characters.single { it.characterId == "CH000002-1" }
        assertEquals("CH000002", transformation.parentCharacterId)
        assertEquals("CH000002", transformation.identityGroupId)
        assertTrue(CharacterKnowledgeRelationships.validate(characters).isEmpty())
        // A workbook sheet label is preserved as provenance, not fabricated as
        // an installed, validated visual-reference asset.
        assertTrue(characters.all { it.sheetAssetId.isBlank() })
    }
}
