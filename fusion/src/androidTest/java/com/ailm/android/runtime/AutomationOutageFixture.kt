package com.ailm.android.runtime

import android.content.Context
import java.util.UUID

/** Exercise the real keyset and count against isolated SQLite rows.
 * Neither original bytes nor connected accounts are opened. */
object AutomationOutageFixture {
    fun verify(context: Context) {
        val name = "offline-automation-" + UUID.randomUUID() + ".sqlite"
        try {
            LocalDatabase(context, name).use { database ->
                val db = database.writableDatabase
                val store = FusionResolutionStore(database)
                for (id in 1..7) {
                    val uri = when (id) {
                        1, 3 -> "content://com.asterion.nexus.terabox.documents/document/$id"
                        5 -> "terabox://open?path=fixture"
                        else -> "content://fixture/item/$id"
                    }
                    db.execSQL("""INSERT INTO images(image_id,uri,filename,folder_uri,size_bytes,
                        modified_at_ms,imported_order,scanned_at_ms) VALUES(?,?,?,'fixture',99,10,7,10)""",
                        arrayOf(id, uri, "fixture-$id.jpg"))
                    if (id <= 5) store.markAutomationState(id, "retry_required", false, false, false)
                }
                db.execSQL("UPDATE images SET active=0 WHERE image_id=7")
                for ((force, failed) in listOf(false to false, true to false, false to true)) {
                    var pass = AutomationSourcePolicy.Cursor(AutomationSourcePolicy.Key(-1L, 0))
                    fun batch(others: Boolean) = store.automationImageBatch(force, pass.main.order,
                        pass.main.id, 16, failed, pass.independent, others).map { it.imageId }
                    check(batch(false).first() == 1)
                    check(batch(true) == if (failed) listOf(2, 4) else listOf(2, 4, 6))
                    for (id in listOf(2, 4))
                        pass = pass.advance(AutomationSourcePolicy.Key(7L, id), true, false)
                    val after = if (failed) listOf(1, 3, 5) else listOf(1, 3, 5, 6)
                    check(batch(false) == after)
                    check(store.countAutomationImages(force, failed, pass = pass) == after.size)
                    for (id in after) {
                        check(batch(false).first() == id)
                        pass = pass.advance(AutomationSourcePolicy.Key(7L, id), false, id % 2 == 1)
                    }
                    check(batch(false).isEmpty())
                    check(store.countAutomationImages(force, failed, pass = pass) == 0)
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
