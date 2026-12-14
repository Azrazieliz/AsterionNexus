package com.ailm.android.runtime

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

/** The native Fusion taxonomy editor. Models cannot create entries or allocate IDs. */
internal class FusionTaxonomyEngine(private val database: LocalDatabase) {
    private val canonicalId = Regex("^([A-Z]{2})([0-9]{2,})(?:-[0-9]+)*$")

    data class Candidate(
        val id: String,
        val name: String,
        val category: String,
        val aliases: List<String> = emptyList(),
        val parentId: String = "",
        val traitRequirement: String = "",
        val speciesRules: Map<String, String> = emptyMap(),
        val characterScope: String = "",
    ) {
        val family: String get() = id.take(2)
    }

    @Volatile private var cachedCandidates: List<Candidate>? = null
    private var cachedRevision = -1L
    private val cacheLock = Any()

    /**
     * Uses the preserved Fusion tag metadata when the character taxonomy
     * explicitly distinguishes required/optional/forbidden species traits.
     * Never guesses that an absent attribute is absent from the image.
     */
    private fun parseTraitRequirement(metadata: String): String {
        val obj = runCatching { JSONObject(metadata) }.getOrNull() ?: return ""
        val raw = sequenceOf("species_trait_requirement", "trait_requirement", "requirement")
            .map { obj.optString(it, "").trim().lowercase(Locale.ROOT) }
            .firstOrNull(String::isNotBlank).orEmpty()
        return raw.takeIf { it in setOf("required", "optional", "forbidden") }.orEmpty()
    }

    /**
     * An SA tag can declare different rules for any number of SP species.
     * Example metadata: {"species_rules":{"SP002":"required","SP019":"optional"}}.
     * Preserve source-authored constraints; reject unknown status spellings.
     */
    private fun parseSpeciesRules(metadata: String): Map<String, String> {
        val json = runCatching { JSONObject(metadata) }.getOrNull() ?: return emptyMap()
        val mapping = json.optJSONObject("species_rules")
            ?: json.optJSONObject("species_trait_requirements")
            ?: return emptyMap()
        val result = linkedMapOf<String, String>()
        val keys = mapping.keys()
        while (keys.hasNext()) {
            val rawKey = keys.next()
            val id = rawKey.trim().uppercase(Locale.ROOT)
            val rule = mapping.optString(rawKey, "").trim().lowercase(Locale.ROOT)
            if (Regex("^SP[0-9]{2,}(?:-[0-9]+)*$").matches(id) &&
                rule in setOf("required", "optional", "forbidden")) {
                result[id] = rule
            }
        }
        return result
    }

    private fun parseCharacterScope(metadata: String): String {
        val obj = runCatching { JSONObject(metadata) }.getOrNull() ?: return ""
        return sequenceOf("tag_scope", "scope", "applies_to")
            .map { obj.optString(it, "").trim().lowercase(Locale.ROOT) }
            .firstOrNull { it in setOf("character", "corporal", "subject", "illustration", "image", "both") }
            .orEmpty()
    }

    /** Cache the immutable per-release taxonomy, never per-image full scans. */
    fun invalidateCache() {
        cachedCandidates = null
        verified = null
    }

    /** Current canonical tag value; edit/import changes are read from SQLite,
     * not a snapshot owned by a different taxonomy editor instance. */
    fun tagById(rawId: String): Candidate? {
        val id = rawId.trim().uppercase(Locale.ROOT)
        if (!canonicalId.matches(id)) return null
        return database.readableDatabase.rawQuery(
            "SELECT tag_id,canonical_name,category,COALESCE(parent_tag_id,''),metadata_json " +
                "FROM fusion_tags WHERE tag_id=? LIMIT 1",
            arrayOf(id),
        ).use { rows ->
            if (!rows.moveToFirst()) return@use null
            val metadata = rows.getString(4).orEmpty()
            Candidate(
                id = rows.getString(0).orEmpty(),
                name = rows.getString(1).orEmpty(),
                category = rows.getString(2).orEmpty(),
                parentId = rows.getString(3).orEmpty(),
                traitRequirement = parseTraitRequirement(metadata),
                speciesRules = parseSpeciesRules(metadata),
                characterScope = parseCharacterScope(metadata),
            )
        }
    }
    fun allTags(db: SQLiteDatabase = database.readableDatabase, refresh: Boolean = false): List<Candidate> {
        if (db.inTransaction()) return readTags(db)
        return synchronized(cacheLock) {
            val revision = db.rawQuery("SELECT revision FROM fusion_taxonomy_revision WHERE id=1", null)
                .use { rows -> check(rows.moveToFirst()); rows.getLong(0) }
            val cached = cachedCandidates
            if (!refresh && cached != null && revision == cachedRevision) return@synchronized cached
            // Read definitions and aliases from one committed catalog generation.
            db.beginTransactionNonExclusive()
            try {
                val snapshot = readTags(db)
                cachedRevision = db.rawQuery("SELECT revision FROM fusion_taxonomy_revision WHERE id=1", null)
                    .use { rows -> check(rows.moveToFirst()); rows.getLong(0) }
                cachedCandidates = snapshot
                db.setTransactionSuccessful()
                snapshot
            } finally { db.endTransaction() }
        }
    }

    private fun readTags(db: SQLiteDatabase, ratingsOnly: Boolean = false): List<Candidate> {
        val found = linkedMapOf<String, Candidate>()
        val where = if (ratingsOnly) " WHERE tag_id GLOB 'RT*' " else ""
        db.rawQuery("SELECT tag_id, canonical_name, category, COALESCE(parent_tag_id,''), metadata_json FROM fusion_tags $where ORDER BY tag_id", emptyArray())
            .use { rows ->
                while (rows.moveToNext()) {
                    val id = rows.getString(0).orEmpty().uppercase(Locale.ROOT)
                    if (!canonicalId.matches(id)) continue
                    found[id] = Candidate(
                        id, rows.getString(1).orEmpty(), rows.getString(2).orEmpty(),
                        parentId = rows.getString(3).orEmpty(),
                        traitRequirement = parseTraitRequirement(rows.getString(4).orEmpty()),
                        speciesRules = parseSpeciesRules(rows.getString(4).orEmpty()),
                        characterScope = parseCharacterScope(rows.getString(4).orEmpty()),
                    )
                }
            }
        val aliases = mutableMapOf<String, MutableList<String>>()
        db.rawQuery("SELECT tag_id, alias_value FROM fusion_tag_aliases $where", emptyArray())
            .use { rows ->
                while (rows.moveToNext()) {
                    val id = rows.getString(0).orEmpty().uppercase(Locale.ROOT)
                    if (id in found) aliases.getOrPut(id) { mutableListOf() } += rows.getString(1).orEmpty()
                }
            }
        val snapshot = found.values.map { it.copy(aliases = aliases[it.id].orEmpty().distinct()) }
        return snapshot
    }

    private val lookup get() = FusionTaxonomyLookup
    @Volatile private var verified: Pair<FusionTagPreparation, Long>? = null

    /** Validate every mandatory owner ID on installation and revision
     * changes. Do not retain the potentially much larger live catalogue. */
    private fun <T> checkOwner(db: SQLiteDatabase, action: ((String) -> Boolean) -> T): T =
        db.compileStatement("SELECT EXISTS(SELECT 1 FROM nexus_tag_label WHERE tag_id=? AND kind=0)").use { stmt ->
            action { id ->
                stmt.bindString(1, id)
                stmt.simpleQueryForLong() == 1L
            }
        }

    fun prepare(required: Set<String>): FusionTagPreparation {
        val db = database.writableDatabase
        return lookup.current(db) { checkOwner(db) { FusionTagPreparation.verifiedBy(required, it) } }
    }

    fun republish(previous: FusionTagPreparation): FusionTagPreparation {
        val db = database.writableDatabase
        return lookup.current(db) { checkOwner(db) { previous.republishBy(it) } }
    }

    // Only called under StandaloneRuntime's registry monitor. Verification,
    // ranking, and a requested edit share the very same database snapshot.
    fun <T> withVerifiedIndex(state: FusionTagPreparation, action: (SQLiteDatabase) -> T): T {
        val db = database.writableDatabase
        val reusable = !db.inTransaction()
        return lookup.current(db) { revision ->
            val current = state to revision
            if (!reusable || verified != current) {
                checkOwner(db) { state.verifyEach(it) }
                if (reusable) verified = current
            }
            action(db)
        }
    }

    fun familyOptions(code: String): List<Map<String, String>> {
        val db = database.writableDatabase
        return lookup.current(db) {
            db.rawQuery("""SELECT t.tag_id,t.canonical_name,t.category FROM nexus_tag_label l
                JOIN fusion_tags t ON t.tag_id=l.tag_id WHERE l.code=? AND l.kind=0
                ORDER BY COALESCE(t.parent_tag_id,''),t.canonical_name,t.tag_id""", arrayOf(code)
            ).use { rows -> buildList {
                while (rows.moveToNext()) add(mapOf("id" to rows.getString(0),
                    "name" to rows.getString(1), "category" to rows.getString(2)))
            } }
        }
    }

    /** Exact or unique alias only. A contested label is not a request to
     * search progressively looser labels for a different canonical answer. */
    fun resolveByFamily(rawFamily: String, rawLabel: String): Candidate? {
        val family = rawFamily.trim().uppercase(Locale.ROOT)
        if (!Regex("^[A-Z]{2}$").matches(family)) return null
        val label = normalize(rawLabel)
        if (label.isBlank()) return null
        val suffixes = when (family) {
            "HC", "HL", "HS" -> listOf(" hair", " hairstyle", " hair style")
            "EC", "ET" -> listOf(" eye", " eyes", " eye color", " eye colour")
            "SC" -> listOf(" skin", " skin color", " skin colour")
            "BH" -> listOf(" height")
            "BS" -> listOf(" breasts", " breast size")
            else -> emptyList()
        }
        val db = database.writableDatabase
        return lookup.current(db) {
            val owners = lookup.owners(db, family, label, true).ifEmpty {
                suffixes.flatMap { suffix ->
                    val alternate = if (label.endsWith(suffix)) label.removeSuffix(suffix).trim() else label + suffix
                    lookup.owners(db, family, alternate, true)
                }.distinct()
            }
            val key = owners.singleOrNull() ?: return@current null
            val row = tagById(key) ?: return@current null
            val aliases = db.rawQuery("SELECT alias_value FROM fusion_tag_aliases WHERE tag_id=? ORDER BY alias_id",
                arrayOf(key)).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
            row.copy(aliases = aliases)
        }
    }

    /**
     * Reconcile legacy content-rating labels after the verified Fusion backup.
     * Keep every RT ID and its existing image references intact; old canonical
     * names remain aliases, so search and historical imports still resolve.
     * Unrelated RT categories are never removed or renamed.
     */
    fun ensureContentRatingLabels(): Map<String, Int> {
        val db = database.writableDatabase
        var renamed = 0
        var created = 0
        val legacy = listOf(
            "SFW" to listOf("General", "Safe for Work", "Safe"),
            "Ecchi" to listOf("Suggestive"),
            "NSFW" to listOf("Explicit"),
        )
        db.beginTransaction()
        try {
            val known = readTags(db, ratingsOnly = true).toMutableList()
            var nextId = (known.mapNotNull { it.id.drop(2).toIntOrNull() }.maxOrNull() ?: 0) + 1
            val now = System.currentTimeMillis()
            for ((target, historical) in legacy) {
                val normalizedTarget = normalize(target)
                if (known.any { normalize(it.name) == normalizedTarget }) continue
                val candidates = known.filter { entry ->
                    historical.any { old ->
                        normalize(entry.name) == normalize(old)
                    }
                }
                // Competing historical meanings require human reconciliation,
                // not arbitrary replacement or duplicate canonical identities.
                if (candidates.size > 1) continue
                val prior = candidates.singleOrNull()
                if (prior != null) {
                    val collidingAlias = known.any { other ->
                        other.id != prior.id &&
                            (listOf(other.name) + other.aliases).any { normalize(it) == normalizedTarget }
                    }
                    if (collidingAlias) continue
                    check(db.update("fusion_tags", ContentValues().apply {
                        put("canonical_name", target)
                        put("updated_at_ms", now)
                    }, "tag_id=?", arrayOf(prior.id)) == 1)
                    appendAlias(db, prior.id, prior.name, now)
                    audit(db, prior.id, "rating_relabel", prior.name, target, now)
                    known[known.indexOf(prior)] = prior.copy(name = target,
                        aliases = (prior.aliases + prior.name).distinct())
                    renamed++
                } else {
                    // Do not duplicate an existing alias that already owns the
                    // new label, even when a legacy canonical name is unknown.
                    if (known.any { (listOf(it.name) + it.aliases)
                            .any { label -> normalize(label) == normalizedTarget } }) continue
                    val id = "RT" + nextId++.toString().padStart(3, '0')
                    check(db.insertOrThrow("fusion_tags", null, ContentValues().apply {
                        put("tag_id", id)
                        put("canonical_name", target)
                        put("category", "Content rating")
                        putNull("parent_tag_id")
                        put("metadata_json", JSONObject(mapOf(
                            "source" to "native_rating_taxonomy",
                            "rating_scheme" to "sfw_ecchi_nsfw",
                        )).toString())
                        put("created_at_ms", now)
                        put("updated_at_ms", now)
                    }) != -1L)
                    known += Candidate(id, target, "Content rating")
                    created++
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
            invalidateCache()
        }
        return mapOf("renamed" to renamed, "created" to created)
    }

    fun createTag(input: String, rawFamily: String): Map<String, Any> {
        val name = input.trim().replace(Regex("\\s+"), " ")
        val family = rawFamily.trim().uppercase(Locale.ROOT)
        require(name.length in 2..100 && '\n' !in name && '\r' !in name) {
            "Tag name must be 2–100 characters."
        }
        require(Regex("^[A-Z]{2}$").matches(family)) { "Select a valid tag category." }
        val db = database.writableDatabase
        db.beginTransaction()
        try {
            val existing = lookup.current(db) {
                lookup.owners(db, family, normalize(name), false).firstOrNull()?.let { checkNotNull(tagById(it)) }
            }
            if (existing != null) {
                db.setTransactionSuccessful()
                return mapOf("ok" to false, "status" to "already_exists",
                    "id" to existing.id, "message" to ("Already exists: " + existing.name + " (" + existing.id + ")."))
            }
            var highest = java.math.BigInteger.ZERO
            val category = db.rawQuery("""SELECT t.tag_id,t.category FROM nexus_tag_label l
                JOIN fusion_tags t ON t.tag_id=l.tag_id WHERE l.code=? AND l.kind=0 ORDER BY l.tag_id""",
                arrayOf(family)).use { rows ->
                require(rows.moveToFirst()) { "The selected category is not available in Fusion." }
                val category = rows.getString(1).ifBlank { family }
                do {
                    val base = rows.getString(0).drop(2).substringBefore('-').toBigInteger()
                    highest = highest.max(base)
                } while (rows.moveToNext())
                category
            }
            val id = family + (highest + java.math.BigInteger.ONE).toString().padStart(3, '0')
            val now = System.currentTimeMillis()
            val values = ContentValues().apply {
                put("tag_id", id)
                put("canonical_name", name)
                put("category", category)
                putNull("parent_tag_id")
                put("metadata_json", JSONObject(mapOf("source" to "native_editor",
                    "user_approved" to true)).toString())
                put("created_at_ms", now)
                put("updated_at_ms", now)
            }
            check(db.insertOrThrow("fusion_tags", null, values) != -1L) { "Failed to create tag." }
            db.setTransactionSuccessful()
            invalidateCache()
            return mapOf("ok" to true, "status" to "created", "id" to id,
                "name" to name, "category" to category, "message" to ("Added " + name + "."))
        } finally {
            db.endTransaction()
        }
    }


    /**
     * Rename a canonical label without touching its ID, historical image tags,
     * dependent character features or existing human corrections. The old
     * display name is retained as a searchable alias for compatibility.
     */
    fun renameTag(rawId: String, newName: String): Map<String, Any> {
        val id = rawId.trim().uppercase(Locale.ROOT)
        val name = validateLabel(newName)
        require(canonicalId.matches(id)) { "Choose a valid existing tag." }
        val db = database.writableDatabase
        db.beginTransaction()
        try {
            val oldName = db.rawQuery(
                "SELECT canonical_name FROM fusion_tags WHERE tag_id=? LIMIT 1", arrayOf(id),
            ).use { if (it.moveToFirst()) it.getString(0).orEmpty() else "" }
            require(oldName.isNotBlank()) { "Tag no longer exists." }
            if (normalize(name) == normalize(oldName)) {
                db.setTransactionSuccessful()
                return mapOf("ok" to false, "status" to "unchanged", "message" to "Name is unchanged.")
            }
            require(!collides(db, id.take(2), name, id)) {
                "Another tag or alias in this category already uses that name."
            }
            val now = System.currentTimeMillis()
            val changed = db.update(
                "fusion_tags",
                ContentValues().apply { put("canonical_name", name); put("updated_at_ms", now) },
                "tag_id=?", arrayOf(id),
            )
            check(changed == 1) { "Unable to update the tag." }
            appendAlias(db, id, oldName, now)
            audit(db, id, "rename", oldName, name, now)
            db.setTransactionSuccessful()
            invalidateCache()
            return mapOf("ok" to true, "status" to "renamed", "id" to id,
                "message" to "Tag renamed. Previous name remains searchable.")
        } finally {
            db.endTransaction()
        }
    }

    /** Add an explicitly confirmed alias; never silently merge two IDs. */
    fun addAlias(rawId: String, rawAlias: String): Map<String, Any> {
        val id = rawId.trim().uppercase(Locale.ROOT)
        val alias = validateLabel(rawAlias)
        require(canonicalId.matches(id)) { "Choose a valid existing tag." }
        val db = database.writableDatabase
        db.beginTransaction()
        try {
            val name = db.rawQuery(
                "SELECT canonical_name FROM fusion_tags WHERE tag_id=? LIMIT 1", arrayOf(id),
            ).use { if (it.moveToFirst()) it.getString(0).orEmpty() else "" }
            require(name.isNotBlank()) { "Tag no longer exists." }
            val duplicate = lookup.current(db) {
                lookup.owners(db, id.take(2), normalize(alias), false).firstOrNull()
            }
            require(duplicate == null) {
                if (duplicate == id) "This name is already attached to the tag."
                else "This name belongs to another tag in the category."
            }
            val now = System.currentTimeMillis()
            appendAlias(db, id, alias, now)
            audit(db, id, "add_alias", "", alias, now)
            db.setTransactionSuccessful()
            invalidateCache()
            return mapOf("ok" to true, "status" to "alias_added", "id" to id,
                "message" to "Alias added. The canonical tag ID is unchanged.")
        } finally {
            db.endTransaction()
        }
    }

    private fun collides(db: SQLiteDatabase, family: String, label: String, exceptId: String): Boolean =
        lookup.current(db) {
            lookup.owners(db, family, normalize(label), false).any { it != exceptId }
        }

    private fun appendAlias(db: SQLiteDatabase, id: String, alias: String, now: Long) {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((id + ":" + normalize(alias)).toByteArray(Charsets.UTF_8))
            .take(10).joinToString("") { "%02x".format(it) }
        val values = ContentValues().apply {
            put("alias_id", "TA_" + id + "_" + digest)
            put("tag_id", id)
            put("alias_value", alias)
            put("locale", "")
            put("created_at_ms", now)
        }
        val inserted = db.insertWithOnConflict(
            "fusion_tag_aliases", null, values, SQLiteDatabase.CONFLICT_IGNORE,
        )
        if (inserted == -1L) {
            // Renaming A -> B -> A may legitimately reuse a previous alias.
            // A matching existing alias is safe; any ID collision is not.
            val sameAlias = db.rawQuery(
                "SELECT 1 FROM fusion_tag_aliases WHERE alias_id=? AND tag_id=? " +
                    "AND alias_value=? COLLATE NOCASE LIMIT 1",
                arrayOf("TA_" + id + "_" + digest, id, alias),
            ).use { it.moveToFirst() }
            check(sameAlias) { "The alias could not be saved safely." }
        }
    }

    private fun audit(
        db: SQLiteDatabase, id: String, operation: String,
        oldValue: String, newValue: String, now: Long,
    ) {
        db.insertOrThrow("fusion_tag_audit", null, ContentValues().apply {
            put("tag_id", id)
            put("operation", operation)
            put("old_value", oldValue)
            put("new_value", newValue)
            put("updated_at_ms", now)
        })
    }

    private fun validateLabel(input: String): String {
        val text = input.trim().replace(Regex("\\s+"), " ")
        require(text.length in 2..100 && '\n' !in text && '\r' !in text) {
            "Enter a name of 2–100 characters."
        }
        return text
    }

    private fun normalize(text: String): String = lookup.normalize(text)
}
