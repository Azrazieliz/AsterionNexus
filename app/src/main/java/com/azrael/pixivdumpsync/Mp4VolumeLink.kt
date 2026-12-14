package com.azrael.pixivdumpsync

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.asterion.nexus.NexusBookChoice
import com.asterion.nexus.NexusCloudOperations
import org.json.JSONObject

/** A relationship to one Library location, not another copy of the book.
 * No external JSON reader populates this table. */
internal data class Mp4VolumeLink(val record: String, val book: NexusBookChoice) {
    companion object {
        fun install(db: SQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS volume_match(
                work_id INTEGER NOT NULL, family TEXT NOT NULL, name TEXT NOT NULL,
                format TEXT NOT NULL, volume INTEGER NOT NULL,
                sha256 TEXT NOT NULL, selection TEXT NOT NULL, linked_at INTEGER NOT NULL,
                PRIMARY KEY(work_id,volume), UNIQUE(work_id,sha256))""")
        }

        fun encode(item: NexusBookChoice): String = JSONObject().apply {
            put("location", item.location); put("sha", item.sha); put("title", item.title)
            put("kind", item.kind); put("account", item.account); put("length", item.length); put("mime", item.mime)
            item.remote?.let { remote ->
                put("scoped", JSONObject().put("account", remote.account).put("id", remote.fsId)
                    .put("path", remote.path).put("md5", remote.md5).put("bytes", remote.bytes))
            }
        }.toString()

        fun decode(record: String): NexusBookChoice {
            val row = JSONObject(record)
            val remote = if (!row.has("scoped")) null else row.getJSONObject("scoped").let {
                NexusCloudOperations.Remote(it.getString("account"), it.getLong("id"), it.getString("path"),
                    it.getLong("bytes"), it.getString("md5"))
            }
            return NexusBookChoice(row.getLong("location"), row.getString("sha"), row.getString("title"),
                row.getString("mime"), row.getLong("length"), row.getString("kind"), row.getString("account"), remote)
                .also {
                    require(it.location > 0L && it.length > 0L && it.sha.matches(Regex("[a-f0-9]{64}")))
                    require(it.kind != "cloud-verified" || (remote != null && remote.account == it.account))
                    if (remote != null) require(remote.bytes == it.length && remote.md5.matches(Regex("[a-f0-9]{32}")))
                }
        }

        fun find(db: SQLiteDatabase, work: Mp4Follow, number: Int): Mp4VolumeLink? =
            db.rawQuery("""SELECT sha256,selection FROM volume_match
                WHERE work_id=? AND family=? AND name=? AND format=? AND volume=?""",
                arrayOf(work.id.toString(), work.family, work.name, work.type, number.toString())).use { cursor ->
                if (!cursor.moveToFirst()) null else {
                    val record = cursor.getString(1)
                    val book = decode(record)
                    check(book.sha == cursor.getString(0) && NexusBookChoice.accepts(work.type, book.mime))
                    Mp4VolumeLink(record, book)
                }
            }

        /** The caller serializes with dispatch for this work only. Validate
         * format against the actual bytes before linking, not a name or MIME. */
        fun change(ctx: Context, store: Mp4SeriesStore, work: Mp4Follow, number: Int,
                   expected: Mp4VolumeLink?, next: NexusBookChoice?) {
            require(number in 1..999 && (expected != null || next != null))
            if (next != null) {
                val selected = next.requireCurrent(ctx, work.type)
                val result = ctx.contentResolver.openInputStream(selected)?.use { input ->
                    ArchiveIntegrity.inspect(input, work.type)
                }
                check(result != null) { "Couldn’t open this volume" }
                check(next.requireCurrent(ctx, work.type) == selected) { "The book changed during review" }
            }
            val db = store.writableDatabase
            db.beginTransaction()
            try {
                check(store.list().singleOrNull { it.id == work.id } == work) { "Refresh the series before changing a link" }
                check(store.transferring(work)?.volume != number) { "A transfer already owns this volume" }
                check(find(db, work, number) == expected) { "The volume link changed" }
                if (expected != null) check(db.delete("volume_match", "work_id=? AND volume=? AND selection=?",
                    arrayOf(work.id.toString(), number.toString(), expected.record)) == 1)
                if (next != null) {
                    val row = ContentValues().apply {
                        put("work_id", work.id); put("family", work.family); put("name", work.name); put("format", work.type)
                        put("volume", number); put("sha256", next.sha); put("selection", encode(next))
                        put("linked_at", System.currentTimeMillis())
                    }
                    try { db.insertOrThrow("volume_match", null, row) }
                    catch (_: android.database.sqlite.SQLiteConstraintException) {
                        error("That edition already belongs to another volume of this work")
                    }
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }

        fun verified(ctx: Context, db: SQLiteDatabase, work: Mp4Follow, number: Int, link: Mp4VolumeLink): Boolean {
            return try {
                link.book.requireCurrent(ctx, work.type)
                find(db, work, number) == link
            } catch (_: Exception) { false }
        }
    }
}
