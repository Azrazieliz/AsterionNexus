package com.azrael.galleryflow

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import java.io.FilterReader
import java.io.InputStreamReader
import java.io.Reader

/** Review only registration metadata in an ephemeral, memory-budgeted table.
 * No provider requests, imported cookies, operating permissions or media rows.
 * Save reads the same staged selections, never a second version of the URI. */
internal class LegacySourceImporter(private val context: Context) {
    class Review internal constructor(private val stage: SQLiteDatabase, val seen: Int, val eligible: Int) : AutoCloseable {
        fun rows(): Cursor = stage.rawQuery("SELECT rowid AS _id, name, url FROM reviewed WHERE valid=1 ORDER BY rowid", null)

        fun save(context: Context, omitted: Set<Long>): Int {
            var added = 0
            GalleryDb(context).use { store ->
                val db = store.writableDatabase
                db.beginTransactionNonExclusive()
                try {
                    stage.rawQuery("SELECT rowid, source, key_id, name, url, kind FROM reviewed WHERE valid=1", null).use { rows ->
                        while (rows.moveToNext()) {
                            if (rows.getLong(0) in omitted) continue
                            val entity = SourceEntity(SourceId.fromWire(rows.getString(1)), rows.getString(2),
                                rows.getString(3), rows.getString(4), rows.getString(5))
                            if (store.insertPaused(db, entity)) added++
                        }
                    }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
            }
            return added
        }
        override fun close() = stage.close()
    }

    fun prepare(uri: Uri): Review {
        require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
        val runtime = Runtime.getRuntime()
        val room = (runtime.maxMemory() - runtime.totalMemory() + runtime.freeMemory()).coerceAtLeast(0)
        val stage = SQLiteDatabase.create(null)
        try {
            val budget = minOf(room / 4, runtime.maxMemory() / 12)
            require(budget > stage.pageSize * 4) { "Not enough room for a review" }
            stage.setMaximumSize(budget)
            stage.execSQL("""CREATE TABLE reviewed(source TEXT NOT NULL, key_id TEXT NOT NULL, name TEXT NOT NULL,
                url TEXT NOT NULL, kind TEXT NOT NULL, valid INTEGER NOT NULL DEFAULT 1, UNIQUE(source,key_id))""")
            var seen = 0
            val raw = context.contentResolver.openInputStream(uri) ?: error("No readable source list")
            raw.use { input ->
                JsonReader(TokenGuard(InputStreamReader(input, Charsets.UTF_8.newDecoder()))).use { reader ->
                    var found = false
                    reader.beginObject()
                    while (reader.hasNext()) {
                        if (reader.nextName() != "entities") { reader.skipValue(); continue }
                        require(!found)
                        found = true
                        reader.beginArray()
                        while (reader.hasNext()) {
                            seen = Math.addExact(seen, 1)
                            val entity = readEntity(reader) ?: continue
                            val values = ContentValues().apply {
                                put("source", entity.source.wireName); put("key_id", entity.stableId)
                                put("name", entity.displayName); put("url", entity.canonicalUrl); put("kind", entity.kind)
                            }
                            if (stage.insertWithOnConflict("reviewed", null, values, SQLiteDatabase.CONFLICT_IGNORE) == -1L) {
                                // A conflicting duplicate is not a licence to choose the first record.
                                stage.execSQL("""UPDATE reviewed SET valid=0 WHERE source=? AND key_id=? AND
                                    (name<>? OR url<>? OR kind<>?)""", arrayOf(entity.source.wireName, entity.stableId,
                                    entity.displayName, entity.canonicalUrl, entity.kind))
                            }
                        }
                        reader.endArray()
                    }
                    reader.endObject()
                    require(found && reader.peek() == JsonToken.END_DOCUMENT)
                }
            }
            val count = stage.rawQuery("SELECT COUNT(*) FROM reviewed WHERE valid=1", null).use {
                check(it.moveToFirst()); it.getInt(0)
            }
            return Review(stage, seen, count)
        } catch (failure: Throwable) { stage.close(); throw failure }
    }

    private fun readEntity(reader: JsonReader): SourceEntity? {
        val fields = HashMap<String, String>()
        var valid = true
        reader.beginObject()
        while (reader.hasNext()) {
            val key = reader.nextName()
            when (key) {
                "source", "entity_id", "display_name", "canonical_url", "kind", "archived" -> {
                    val value = when (reader.peek()) {
                        JsonToken.STRING, JsonToken.NUMBER -> reader.nextString()
                        JsonToken.BOOLEAN -> reader.nextBoolean().toString()
                        else -> { reader.skipValue(); valid = false; "" }
                    }
                    if (fields.put(key, value) != null) valid = false
                }
                // Never even read a grant from this file.
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        if (!valid || (fields["archived"] ?: "0") !in setOf("false", "0")) return null
        return LegacyRegistration.accepted(fields["source"].orEmpty(), fields["entity_id"].orEmpty(),
            fields["display_name"].orEmpty(), fields["canonical_url"].orEmpty(), fields["kind"] ?: "site")
    }

    /** JsonReader can allocate a single oversized string before a subsequent
     * field length check. Bound the token while still streaming the catalogue. */
    internal class TokenGuard(reader: Reader) : FilterReader(reader) {
        private var quoted = false
        private var escaped = false
        private var length = 0
        private var depth = 0
        private fun observe(c: Char) {
            if (quoted) {
                require(++length <= 131072)
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> { quoted = false; length = 0 }
                }
            } else when (c) {
                '"' -> { quoted = true; length = 0 }
                '{', '[' -> { require(++depth <= 64); length = 0 }
                '}', ']' -> { require(--depth >= 0); length = 0 }
                ',', ':', ' ', '\n', '\r', '\t' -> length = 0
                else -> require(++length <= 131072)
            }
        }
        override fun read(): Int = super.read().also { if (it >= 0) observe(it.toChar()) }
        override fun read(buffer: CharArray, offset: Int, count: Int): Int {
            val result = super.read(buffer, offset, count)
            for (i in 0 until result) observe(buffer[offset + i])
            return result
        }
    }
}
