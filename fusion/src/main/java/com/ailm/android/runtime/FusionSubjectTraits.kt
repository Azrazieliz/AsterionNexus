package com.ailm.android.runtime

import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import org.json.JSONObject

/**
 * The canonical tag table is the UNION of subjects. Materialize only search keys from
 * the actual observations and per-person corrections. Android 11 SQLite needn't expose
 * JSON1. No crop, name or copy of a profile is retained in this projection.
 */
internal object FusionSubjectTraits {
    fun install(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_subject_traits(
            subject_id INTEGER NOT NULL REFERENCES fusion_image_subjects(subject_id) ON DELETE CASCADE,
            tag_id TEXT NOT NULL, manual INTEGER NOT NULL, PRIMARY KEY(subject_id,tag_id)
        ) WITHOUT ROWID""")
        // Invalidate in the writer's transaction. No stale decision can survive subject
        // replacement, manual edit, re-analysis, or removal of only the profile.
        for (verb in listOf("INSERT", "UPDATE", "DELETE")) {
            val refs = when (verb) {
                "UPDATE" -> listOf("OLD","NEW")
                "DELETE" -> listOf("OLD")
                else -> listOf("NEW")
            }
            val ids = refs.joinToString(",") { "$it.subject_id" }
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS fusion_subject_traits_$verb
                AFTER $verb ON fusion_image_subjects BEGIN
                DELETE FROM fusion_subject_traits WHERE subject_id IN ($ids); END""")
            val images = refs.joinToString(",") { "$it.image_id" }
            val event = if (verb == "UPDATE") "UPDATE OF metadata_json,image_id" else verb
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS fusion_subject_profile_$verb
                AFTER $event ON fusion_image_profiles BEGIN
                DELETE FROM fusion_subject_traits WHERE subject_id IN (
                    SELECT subject_id FROM fusion_image_subjects WHERE image_id IN ($images)); END""")
        }
    }

    /** Lazy, bounded backfill on the search worker. The empty key marks a visited
     * subject even when every observation was rejected. Resume after an interruption
     * by finding the first missing key; there is no full-library startup migration. */
    fun refresh(db: SQLiteDatabase) {
        val through = db.rawQuery("SELECT MAX(subject_id) FROM fusion_image_subjects",null)
            .use { if (it.moveToFirst()) it.getLong(0) else 0L }
        var after = 0L
        while (after < through) {
            val before = after
            db.transaction(exclusive = false) {
                rawQuery("""SELECT s.subject_id,s.subject_index,s.observations_json,p.metadata_json
                    FROM fusion_image_subjects s JOIN images i ON i.image_id=s.image_id
                    LEFT JOIN fusion_image_profiles p ON p.image_id=s.image_id
                    WHERE s.subject_id>? AND s.subject_id<=? AND s.subject_index>=0
                    AND NOT EXISTS(SELECT 1 FROM fusion_subject_traits x WHERE x.subject_id=s.subject_id AND x.tag_id='')
                    AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}
                    ORDER BY s.subject_id LIMIT 64""", arrayOf(after.toString(),through.toString())).use { rows ->
                    compileStatement("INSERT INTO fusion_subject_traits(subject_id,tag_id,manual) VALUES(?,?,?)").use { insert ->
                        while (rows.moveToNext()) {
                            after = rows.getLong(0)
                            insert.bindLong(1,after)
                            val values = rows.getString(2)?.let { runCatching { JSONObject(it) }.getOrNull() }
                            val profile = rows.getString(3)?.let { runCatching { JSONObject(it) }.getOrNull() }
                            val decisions = profile?.optJSONObject("manual_subject_tag_decisions")
                                ?.optJSONObject(rows.getInt(1).toString())
                            if (values != null) for (id in values.keys()) {
                                if (id.isBlank()) continue
                                val manual = decisions?.opt(id) as? Boolean
                                if (!admitted(values.opt(id), manual)) continue
                                insert.bindString(2,id)
                                insert.bindLong(3, if (manual == true) 1L else 0L)
                                insert.executeInsert()
                            }
                            insert.bindString(2,"")
                            insert.bindLong(3,0L)
                            insert.executeInsert()
                        }
                    }
                }
            }
            if (after == before) return
        }
    }

    fun admitted(observation: Any?, manual: Boolean?): Boolean {
        val value = (observation as? Number)?.toDouble() ?: return false
        return manual != false && value in 0.65..1.0
    }

    data class Filter(val sql: String, val args: List<String>)

    fun filter(options: LibraryQueryOptions, current: String): Filter? {
        val labels = options.tags.map { it.trim().lowercase() }.filter { it.isNotBlank() }.distinct()
        val taxonomy = options.taxonomyFilters.filter { it.key.isNotBlank() && it.value.isNotBlank() }
        if (labels.isEmpty() && taxonomy.isEmpty()) return null
        val args = mutableListOf<String>()
        val terms = mutableListOf<String>()
        fun match(family: String?, label: String) {
            val name = """(lower(t.tag_id)=? OR lower(t.tag_name)=? OR EXISTS(
                SELECT 1 FROM fusion_tag_aliases alias WHERE alias.tag_id=t.tag_id AND lower(alias.alias_value)=?))"""
            val familyClause = if (family == null) "" else "AND lower(substr(t.tag_id,1,2))=?"
            fun bindName() {
                if (family != null) args += family
                repeat(3) { args += label }
            }
            bindName()
            if (options.sameSubject) {
                // Both identity and confidence are per subject. A manual observation of
                // the same trait on somebody else must not bypass freshness for this one.
                terms += """EXISTS(SELECT 1 FROM fusion_subject_traits x JOIN fusion_image_canonical_tags t
                    ON t.image_id=s.image_id AND t.tag_id=x.tag_id AND t.tag_scope='character_observed'
                    WHERE x.subject_id=s.subject_id AND x.tag_id<>'' AND (x.manual=1 OR $current)
                    $familyClause AND $name)"""
            } else {
                val legacy = if (family == null) "i.tags_text" else "i.taxonomy_text"
                args += if (family == null) "|$label|" else "|$family=$label|"
                bindName()
                terms += """(EXISTS(SELECT 1 FROM fusion_image_canonical_tags t WHERE t.image_id=i.image_id
                    AND t.tag_scope!='character_reference' AND (t.source='manual' OR (t.confidence>=0.65 AND $current))
                    $familyClause AND $name)
                    OR (instr('|'||lower(COALESCE($legacy,''))||'|',?)>0 AND NOT EXISTS(
                        SELECT 1 FROM fusion_image_canonical_tags t WHERE t.image_id=i.image_id $familyClause AND $name)))"""
            }
        }
        labels.forEach { match(null,it) }
        taxonomy.forEach { (key,value) -> match(key.trim().lowercase(), value.trim().lowercase()) }
        val clauses = terms.joinToString(" AND ")
        return Filter(if (options.sameSubject) """EXISTS(SELECT 1 FROM fusion_image_subjects s
            WHERE s.image_id=i.image_id AND s.subject_index>=0 AND $clauses)""" else clauses,args)
    }
}
