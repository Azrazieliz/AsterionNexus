package com.ailm.android.runtime

import java.util.Collections

/**
 * A review is an immutable projection of the exact document the additive
 * importer will receive. No Android grant, database, or runtime is needed to
 * make one; edits in the source workbook can't follow the approval.
 */
class CharacterWorkbookReview private constructor(
    val name: String,
    internal val source: String,
    internal val document: String,
    val entries: List<Entry>,
    val skipped: Int,
) {
    class Entry internal constructor(private val row: KnowledgeCharacterEntry) {
        val id get() = row.characterId
        val name get() = row.canonicalName
        val series get() = row.primarySeriesCode
        val type get() = row.entryType
        val flagged = CharacterKnowledgeRelationships.requiresReview(row.metadata)

        fun details(): String = buildString {
            fun field(label: String, value: String) {
                if (value.isNotBlank()) appendLine("$label: $value")
            }
            field("Series code", series)
            field("Type", type)
            field("Aliases", row.aliases.joinToString())
            field("Attributes", row.attributeIds.joinToString())
            field("Weapon IDs", row.weaponIds.joinToString())
            field("Outfit IDs", row.outfitIds.joinToString())
            for (key in listOf("Series", "Form", "Sheet", "Sources", "Parent_ID", "Validation")) {
                field(if (key == "Parent_ID") "Parent reference" else key,
                    row.metadata["workbook_$key"]?.toString().orEmpty())
            }
        }.trimEnd()
    }

    val flagged = Collections.unmodifiableList(entries.filter { it.flagged })
    val transformations = entries.count { it.type == "transformation" }

    companion object {
        internal fun source(name: String) = name.removeSuffix(".xlsx").removeSuffix(".XLSX") + "-characters.json"

        fun inspect(name: String, rows: List<List<String>>): CharacterWorkbookReview {
            val source = source(name)
            val document = ReferenceKnowledgeParser.characterWorkbook(rows)
            val parsed = ReferenceKnowledgeParser.parseDocuments(mapOf(source to document))
            require(parsed.characters.isNotEmpty() && parsed.tags.isEmpty() && parsed.series.isEmpty())
            val entries = Collections.unmodifiableList(parsed.characters.map { Entry(it) })
            return CharacterWorkbookReview(name, source, document, entries, rows.size - 1 - entries.size)
        }
    }
}
