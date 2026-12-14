package com.ailm.android.runtime

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import java.util.Locale
import java.util.TreeSet

/**
 * Disposable navigation index over the live Fusion tables, never an authority.
 * The same transaction that changes a definition or alias dirties its owner;
 * derived rows can lag during a bulk import but never answer a partial query.
 * Unicode folding stays in Kotlin (SQLite NOCASE only folds ASCII). Individual
 * grams narrow candidates; their presence alone never establishes a match.
 */
internal object FusionTaxonomyLookup {
    private const val PAGE = 128
    private val canonical = Regex("^[A-Z]{2}[0-9]{2,}(?:-[0-9]+)*$")
    private val punctuation = Regex("[^\\p{L}\\p{N}]+")
    fun normalize(text: String): String = text.lowercase(Locale.ROOT).replace(punctuation, " ").trim()

    // Take whole Unicode scalars, including scripts outside the BMP.
    private fun anchor(s: String, start: Int): String {
        var end = start
        repeat(3) { if (end < s.length) end += Character.charCount(s.codePointAt(end)) }
        return s.substring(start, end)
    }

    internal inline fun grams(s: String, emit: (String) -> Unit) {
        var start = 0
        while (start < s.length) {
            var end = start
            repeat(3) {
                if (end < s.length) {
                    end += Character.charCount(s.codePointAt(end))
                    emit(s.substring(start, end))
                }
            }
            start += Character.charCount(s.codePointAt(start))
        }
    }

    /** Called under onOpen's transaction, including same-version DB repairs. */
    fun install(db: SQLiteDatabase) {
        val tables = listOf("nexus_tag_dirty", "nexus_tag_label", "nexus_tag_gram", "nexus_tag_summary")
        val sources = listOf("fusion_tags", "fusion_tag_aliases")
        val events = listOf("INSERT", "UPDATE", "DELETE")
        val triggers = sources.flatMap { table -> events.map { "nx_lookup_${table}_$it" } }
        fun exists(type: String, name: String) = db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type=? AND name=?", arrayOf(type, name)
        ).use { it.moveToFirst() }
        val rebuild = tables.any { !exists("table", it) } || triggers.any { !exists("trigger", it) }
        db.execSQL("CREATE TABLE IF NOT EXISTS nexus_tag_dirty(tag_id TEXT PRIMARY KEY NOT NULL) WITHOUT ROWID")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_tag_label(
            entry INTEGER PRIMARY KEY, code TEXT NOT NULL, tag_id TEXT NOT NULL,
            kind INTEGER NOT NULL, term TEXT NOT NULL, UNIQUE(tag_id,kind,term))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_tag_exact ON nexus_tag_label(code,term,tag_id,kind)")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_tag_family ON nexus_tag_label(code,kind,tag_id)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_tag_gram(
            gram TEXT NOT NULL, entry INTEGER NOT NULL REFERENCES nexus_tag_label(entry) ON DELETE CASCADE,
            PRIMARY KEY(gram,entry)) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX IF NOT EXISTS nx_tag_by_entry ON nexus_tag_gram(entry)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS nexus_tag_summary(
            code TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL, members INTEGER NOT NULL,
            examples TEXT NOT NULL) WITHOUT ROWID""")
        // A caller's outer ON CONFLICT can override a trigger's INSERT OR IGNORE.
        // Suppress repeats explicitly, including both sides of alias reparenting.
        for (table in sources) for (event in events) {
            val owners = buildList {
                if (event != "INSERT") add("SELECT OLD.tag_id AS owner")
                if (event != "DELETE") add("SELECT NEW.tag_id AS owner")
                // REPLACE may delete an old alias without firing a delete trigger.
                if (event == "INSERT" && table == "fusion_tag_aliases")
                    add("SELECT tag_id AS owner FROM fusion_tag_aliases WHERE alias_id=NEW.alias_id")
            }.joinToString(" UNION ")
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS nx_lookup_${table}_$event BEFORE $event ON $table
                BEGIN INSERT INTO nexus_tag_dirty(tag_id)
                SELECT owner FROM ($owners) WHERE owner IS NOT NULL AND NOT EXISTS
                  (SELECT 1 FROM nexus_tag_dirty WHERE tag_id=owner); END""")
        }
        if (rebuild) {
            db.execSQL("DELETE FROM nexus_tag_gram")
            db.execSQL("DELETE FROM nexus_tag_label")
            db.execSQL("DELETE FROM nexus_tag_summary")
            db.execSQL("INSERT OR IGNORE INTO nexus_tag_dirty SELECT tag_id FROM fusion_tags WHERE tag_id IS NOT NULL")
        }
    }

    // One bounded, restartable backfill transaction at a time. Row membership,
    // aliases, family summaries and queue removal commit or roll back together.
    private fun refresh(db: SQLiteDatabase): Boolean {
        val ids = db.rawQuery("SELECT tag_id FROM nexus_tag_dirty ORDER BY tag_id LIMIT $PAGE", null).use {
            buildList { while (it.moveToNext()) add(it.getString(0)) }
        }
        if (ids.isEmpty()) return true
        db.compileStatement("INSERT OR IGNORE INTO nexus_tag_label(code,tag_id,kind,term) VALUES(?,?,?,?)").use { label ->
            db.compileStatement("INSERT OR IGNORE INTO nexus_tag_gram(gram,entry) VALUES(?,?)").use { posting ->
                for (id in ids) {
                    db.delete("nexus_tag_label", "tag_id=?", arrayOf(id))
                    val family = id.take(2).uppercase(Locale.ROOT)
                    fun index(kind: Int, raw: String) {
                        val folded = normalize(raw)
                        label.bindString(1, family)
                        label.bindString(2, id)
                        label.bindLong(3, kind.toLong())
                        label.bindString(4, folded)
                        val key = label.executeInsert()
                        if (key == -1L || kind == 3) return
                        posting.bindLong(2, key)
                        grams(folded) { gram ->
                            posting.bindString(1, gram)
                            posting.execute()
                        }
                    }
                    if (canonical.matches(id.uppercase(Locale.ROOT))) {
                        db.rawQuery("SELECT canonical_name,category FROM fusion_tags WHERE tag_id=?", arrayOf(id)).use { row ->
                            if (row.moveToFirst()) {
                                index(0, row.getString(0))
                                index(2, row.getString(1))
                                index(3, id)
                                db.rawQuery("SELECT alias_value FROM fusion_tag_aliases WHERE tag_id=?", arrayOf(id)).use { aliases ->
                                    while (aliases.moveToNext()) index(1, aliases.getString(0))
                                }
                            }
                        }
                    }
                    check(db.delete("nexus_tag_dirty", "tag_id=?", arrayOf(id)) == 1)
                }
            }
        }
        for (code in ids.map { it.take(2).uppercase(Locale.ROOT) }.distinct()) {
            db.delete("nexus_tag_summary", "code=?", arrayOf(code))
            val from = """ FROM nexus_tag_label l JOIN fusion_tags t ON t.tag_id=l.tag_id
                WHERE l.code=? AND l.kind=0 """
            val examples = JSONArray()
            db.rawQuery("SELECT t.canonical_name $from ORDER BY l.tag_id LIMIT 4", arrayOf(code)).use { rows ->
                while (rows.moveToNext()) examples.put(rows.getString(0))
            }
            if (examples.length() == 0) continue
            val title = db.rawQuery("SELECT t.category $from AND trim(t.category)<>'' GROUP BY t.category " +
                "ORDER BY count(*) DESC,min(l.tag_id) LIMIT 1", arrayOf(code)).use {
                if (it.moveToFirst()) it.getString(0) else code
            }
            db.execSQL("""INSERT INTO nexus_tag_summary SELECT ?,?,count(*),? FROM nexus_tag_label
                WHERE code=? AND kind=0""", arrayOf(code, title, examples.toString(), code))
        }
        return ids.size < PAGE
    }

    fun <T> current(db: SQLiteDatabase, read: (Long) -> T): T {
        while (true) {
            db.beginTransactionNonExclusive()
            try {
                if (refresh(db)) {
                    val revision = db.rawQuery("SELECT revision FROM fusion_taxonomy_revision WHERE id=1", null)
                        .use { check(it.moveToFirst()); it.getLong(0) }
                    val result = read(revision)
                    db.setTransactionSuccessful()
                    return result
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }

    /** Always applied inside current(). Two distinct hits mean ambiguity. */
    fun owners(db: SQLiteDatabase, code: String, folded: String, allowId: Boolean): List<String> {
        val kinds = if (allowId) "0,1,3" else "0,1"
        return db.rawQuery("""SELECT DISTINCT tag_id FROM nexus_tag_label
            WHERE code=? AND term=? AND kind IN ($kinds) ORDER BY tag_id LIMIT 2""", arrayOf(code, folded)
        ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
    }

    private data class Hit(val id: String, val name: String, val category: String, val score: Int)

    /** Preserve original family/token ranking, including alias and category
     * matches. Retain at most one hit per ID in a bounded top set. */
    fun suggestions(db: SQLiteDatabase, input: String, limit: Int = 10): Map<String, Any> {
        val query = normalize(input)
        val tokens = query.split(' ').filter { it.length >= 2 }
        val anchors = (tokens + query).filter { it.isNotEmpty() }.map { anchor(it, 0) }.distinct()
        val scores = mutableMapOf<String, Int>()
        val ranked = TreeSet(compareByDescending<Hit> { it.score }.thenBy { it.name }.thenBy { it.id })
        val selected = mutableMapOf<String, Hit>()
        for (gram in anchors) {
            var cursor = 0L
            do {
                var visited = 0
                db.rawQuery("""SELECT p.entry,l.term,l.kind,l.code,t.tag_id,t.canonical_name,t.category
                    FROM nexus_tag_gram p CROSS JOIN nexus_tag_label l CROSS JOIN fusion_tags t
                    WHERE p.gram=? AND p.entry>? AND l.entry=p.entry AND t.tag_id=l.tag_id
                    ORDER BY p.entry LIMIT $PAGE""", arrayOf(gram, cursor.toString())).use { rows ->
                    while (rows.moveToNext()) {
                        visited++
                        cursor = rows.getLong(0)
                        val value = rows.getString(1)
                        val code = rows.getString(3)
                        val score = when {
                            query == value -> 3
                            value.startsWith(query) -> 2
                            query in value -> 1
                            else -> 0
                        }
                        val familyScore = when (score) {
                            3 -> 16
                            2 -> 12
                            1 -> 9
                            else -> if (tokens.isNotEmpty() && tokens.all { it in value }) 7
                                else tokens.count { it in value }
                        }
                        scores[code] = maxOf(scores[code] ?: 0, familyScore)
                        if (score == 0 || rows.getInt(2) == 2) continue
                        val id = rows.getString(4).uppercase(Locale.ROOT)
                        val prior = selected[id]
                        if (prior != null) {
                            if (prior.score >= score) continue
                            ranked.remove(prior)
                        }
                        val hit = Hit(id, rows.getString(5), rows.getString(6), score)
                        ranked.add(hit)
                        selected[id] = hit
                        if (ranked.size > limit.coerceIn(1, 100)) selected.remove(ranked.pollLast()!!.id)
                    }
                }
            } while (visited == PAGE)
        }
        // Canonical two-letter families bound this list to 26 * 26 rows.
        val families = db.rawQuery("SELECT code,title,members,examples FROM nexus_tag_summary", null).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val code = rows.getString(0)
                    val examples = JSONArray(rows.getString(3))
                    add(mapOf<String, Any>("code" to code, "name" to rows.getString(1), "count" to rows.getInt(2),
                        "examples" to List(examples.length()) { examples.getString(it) }, "score" to (scores[code] ?: 0)))
                }
            }
        }.sortedWith(compareByDescending<Map<String, Any>> { it["score"] as Int }
            .thenByDescending { it["count"] as Int }.thenBy { it["code"].toString() })
        return mapOf("families" to families, "matches" to ranked.map {
            mapOf("id" to it.id, "name" to it.name, "family" to it.id.take(2),
                "category" to it.category, "score" to it.score)
        })
    }
}
