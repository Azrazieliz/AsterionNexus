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
    fun refresh(db: SQLiteDatabase,signal:android.os.CancellationSignal?=null) {
        signal?.throwIfCanceled()
        val through = db.rawQuery("SELECT MAX(subject_id) FROM fusion_image_subjects",null)
            .use { if (it.moveToFirst()) it.getLong(0) else 0L }
        var after = 0L
        while (after < through) {
            signal?.throwIfCanceled()
            val before = after
            db.transaction(exclusive = false) {
                rawQuery("""SELECT s.subject_id,s.subject_index,s.observations_json,p.metadata_json
                    FROM fusion_image_subjects s JOIN images i ON i.image_id=s.image_id
                    LEFT JOIN fusion_image_profiles p ON p.image_id=s.image_id
                    WHERE s.subject_id>? AND s.subject_id<=? AND s.subject_index>=0
                    AND NOT EXISTS(SELECT 1 FROM fusion_subject_traits x WHERE x.subject_id=s.subject_id AND x.tag_id='')
                    AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}
                    ORDER BY s.subject_id LIMIT 64""", arrayOf(after.toString(),through.toString()),signal).use { rows ->
                    compileStatement("INSERT INTO fusion_subject_traits(subject_id,tag_id,manual) VALUES(?,?,?)").use { insert ->
                        while (rows.moveToNext()) {
                            signal?.throwIfCanceled()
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
        fun labelOf(value:String)=FusionSmartCollections.foldOption(value).trim()
        fun labelsOf(values:List<String>)=values.map(::labelOf).filter(String::isNotBlank).distinct()
        val labels=labelsOf(options.tags)
        val alternatives=labelsOf(options.anyTags)
        val excluded=labelsOf(options.excludedTags)
        val taxonomy = options.taxonomyFilters.filter { it.key.isNotBlank() && it.value.isNotBlank() }
        val anchored=labels.isNotEmpty() || taxonomy.isNotEmpty() || alternatives.isNotEmpty()
        if(!anchored && excluded.isEmpty())return null
        require(!options.sameSubject || anchored){"Choose a positive label to identify a subject before excluding observations."}
        val families = taxonomy.map { (key,value) -> labelOf(key) to labelOf(value) }
        require((labels+alternatives+excluded+families.flatMap { listOf(it.first,it.second) })
            .none{it.contains('\u0000') || it.contains('|')}){
            "Separate individual labels before searching."
        }
        val args = mutableListOf<String>()
        val terms = mutableListOf<String>()
        // A retained observation stores the original spelling, not a second
        // dictionary. Edits and aliases must take effect in all four operators
        // without changing a single image or re-running inference.
        fun names(word:String) = """(nexus_collection_fold(t.tag_id)=$word OR
            nexus_collection_fold(COALESCE((SELECT live.canonical_name FROM fusion_tags live
                WHERE live.tag_id=t.tag_id),t.tag_name))=$word OR EXISTS(
                SELECT 1 FROM fusion_tag_aliases alias WHERE alias.tag_id=t.tag_id
                AND nexus_collection_fold(alias.alias_value)=$word))"""
        // A structured observation can supersede an old flat spelling
        // without accepting that spelling as a current dictionary label.
        fun legacyShadow(name:String,word:String)="""($name OR nexus_collection_fold(t.tag_name)=$word)"""
        fun match(family: String?, label: String) {
            val name = names("?")
            val familyClause = if (family == null) "" else "AND nexus_collection_fold(substr(t.tag_id,1,2))=?"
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
                args += label
                val shadow=legacyShadow(name,"?")
                terms += """(EXISTS(SELECT 1 FROM fusion_image_canonical_tags t WHERE t.image_id=i.image_id
                    AND t.tag_scope!='character_reference' AND (t.source='manual' OR (t.confidence>=0.65 AND $current))
                    $familyClause AND $name)
                    OR (instr('|'||nexus_collection_fold($legacy)||'|',?)>0 AND NOT EXISTS(
                        SELECT 1 FROM fusion_image_canonical_tags t WHERE t.image_id=i.image_id $familyClause AND $shadow)))"""
            }
        }
        /** One bound value per member. Repeating the whole predicate for
         * a long alternative list would exceed SQLite's expression and
         * variable budgets. The CTE contains only the requested literals,
         * never an unfiltered pool of images or character references. */
        fun group(values:List<String>,all:Boolean=false,negative:Boolean=false){
            if(values.isEmpty())return
            val rows=values.joinToString(","){"(?)"}
            val same=names("wanted.word")
            val shadow=legacyShadow(same,"wanted.word")
            val observed=if(options.sameSubject){
                """EXISTS(SELECT 1 FROM fusion_subject_traits x JOIN fusion_image_canonical_tags t
                   ON t.image_id=s.image_id AND t.tag_id=x.tag_id AND t.tag_scope='character_observed'
                   WHERE x.subject_id=s.subject_id AND x.tag_id<>'' AND (x.manual=1 OR $current) AND $same)"""
            }else{
                """(EXISTS(SELECT 1 FROM fusion_image_canonical_tags t WHERE t.image_id=i.image_id
                   AND t.tag_scope!='character_reference' AND (t.source='manual' OR (t.confidence>=0.65 AND $current))
                   AND $same) OR (instr('|'||nexus_collection_fold(i.tags_text)||'|','|'||wanted.word||'|')>0
                   AND NOT EXISTS(SELECT 1 FROM fusion_image_canonical_tags t WHERE t.image_id=i.image_id AND $shadow)))"""
            }
            val outer=if(all || negative)"NOT " else ""
            val inner=if(all)"NOT " else ""
            terms+="""
                ${outer}EXISTS(WITH wanted(word) AS (VALUES $rows)
                    SELECT 1 FROM wanted WHERE ${inner}($observed))"""
            args.addAll(values)
        }
        if(labels.size<=4)labels.forEach { match(null,it) } else group(labels,all=true)
        families.forEach { (key,value) -> match(key,value) }
        group(alternatives)
        group(excluded,negative=true)
        require(args.size<=900){"Use fewer labels in one search to fit this phone's SQLite query budget."}
        val clauses = terms.joinToString(" AND ")
        return Filter(if (options.sameSubject) """EXISTS(SELECT 1 FROM fusion_image_subjects s
            WHERE s.image_id=i.image_id AND s.subject_index>=0 AND $clauses)""" else clauses,args)
    }
}
