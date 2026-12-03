package com.ailm.android.runtime

/** Workbook identity lineage is evidence, not a transformation or an identity alias.
 * Validate its references without collapsing characters or rewriting canonical data.
 */
internal object CharacterKnowledgeRelationships {
    private val idPattern = Regex("CH\\d{6}(?:-\\d+)?")

    fun requiresReview(metadata: Map<String, Any>): Boolean =
        metadata["workbook_review_required"]?.toString()?.equals("true", ignoreCase = true) == true ||
            metadata["workbook_Validation"]?.toString()?.trim()?.startsWith("REVIEW", ignoreCase = true) == true

    fun validate(
        entries: List<KnowledgeCharacterEntry>,
        existing: (String) -> KnowledgeCharacterEntry? = { null },
    ): List<String> {
        val issues = linkedSetOf<String>()
        val available = entries.associateBy { it.characterId }.toMutableMap()
        val missing = hashSetOf<String>()
        fun lookup(id: String): KnowledgeCharacterEntry? {
            available[id]?.let { return it }
            if (id in missing) return null
            val prior = existing(id)
            if (prior == null) missing += id else available[id] = prior
            return prior
        }
        fun parent(entry: KnowledgeCharacterEntry): String {
            val target = entry.metadata["workbook_relationship_target"]?.toString()?.trim().orEmpty()
            val kind = entry.metadata["workbook_relationship_type"]?.toString()?.trim().orEmpty()
            if (target.isBlank() && kind.isBlank()) return entry.parentCharacterId
            val expected = if (entry.entryType == "transformation") "transformation_parent" else "identity_parent"
            if (!idPattern.matches(target) || kind != expected ||
                (entry.entryType == "transformation" && target != entry.parentCharacterId) ||
                (entry.entryType == "identity" && entry.parentCharacterId.isNotBlank())) {
                issues += "${entry.characterId}: inconsistent workbook relationship."
                return ""
            }
            return target
        }
        // Iterative traversal also checks a lineage that crosses an additive
        // import boundary. It cannot exhaust the call stack on a large corpus.
        val completed = hashSetOf<String>()
        entries.forEach { start ->
            val visiting = linkedSetOf<String>()
            var current: KnowledgeCharacterEntry? = start
            while (current != null && current.characterId !in completed) {
                val entry = current
                if (!visiting.add(entry.characterId)) {
                    issues += "${start.characterId}: cyclic character relationship at '${entry.characterId}'."
                    break
                }
                val target = parent(entry)
                if (target.isBlank()) break
                if (target == entry.characterId) {
                    issues += "${entry.characterId}: character relationship cannot reference itself."
                    break
                }
                current = lookup(target)
                if (current == null) {
                    issues += "${entry.characterId}: missing character relationship target '$target'."
                }
            }
            completed += visiting
        }
        return issues.toList()
    }
}
