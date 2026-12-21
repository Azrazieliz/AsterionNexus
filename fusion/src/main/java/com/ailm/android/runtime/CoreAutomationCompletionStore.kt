package com.ailm.android.runtime

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException

/** One bounded, exact handoff between Fusion's completed or referred image and its
 * separate SharedPreferences checkpoint. The existing generation column
 * carries the durable pass owner, not the current cancellation generation.
 * It stores no URI or original bytes. */
internal object CoreAutomationCompletionStore {
    /** Bind the verified original (including its known SHA and account)
     * to the exact approved edition and approval revision. A resumed worker
     * has a different cancellation generation, which is not part of this key.
     * Legacy receipts without the binding must not inherit current approval. */
    fun bindRevision(sourceRevision: String, ticket: CoreArtworkFallbackPolicy.Ticket,
                     reviewed: Boolean = false): String {
        // Preserve the established completion binding; a Review receipt
        // cannot be reinterpreted as completion (or vice versa).
        val purpose = if (reviewed) "core-referral-v1" else "core-completion-v2"
        val fields = listOf(purpose, sourceRevision, ticket.pin.encode(), ticket.revision.toString())
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest(fields.joinToString(":").toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    /** Technical referral by an approved owner edition, not an analysed
     * result or fallback receipt. This stores a fingerprint-derived
     * revision, not the original's location or bytes. */
    fun bindUnsupportedOwnerOriginal(sourceRevision: String, ref: CoreOwnerArtworkAnalysis.Ref): String =
        "owner-unsupported-original-v1:" + sourceRevision + ":" + ref.encode()

    private const val DUPLICATE_PURPOSE = "core-exact-duplicate-referral-v1:"

    data class DuplicateLink(val processedId: Int, val peerId: Int, val noticeId: Long)

    fun duplicateProducer(ref: CoreOwnerArtworkAnalysis.Ref): String = "owner:" + ref.encode()

    // Cancellation generations change on Resume; approval epochs do not.
    fun duplicateProducer(ticket: CoreArtworkFallbackPolicy.Ticket): String =
        "wd:" + ticket.pin.encode() + ":" + ticket.revision

    fun bindDuplicateReferral(link: DuplicateLink, pairRevision: String, producer: String): String =
        DUPLICATE_PURPOSE + link.processedId + ":" + link.peerId + ":" + link.noticeId + ":" + pairRevision + ":" + producer

    fun duplicateLink(binding: String): DuplicateLink? {
        if (!binding.startsWith(DUPLICATE_PURPOSE) || binding.length > 420) return null
        val parts = binding.removePrefix(DUPLICATE_PURPOSE).split(':', limit = 4)
        if (parts.size != 4) return null
        val processed = parts[0].toIntOrNull()?.takeIf { it > 0 } ?: return null
        val peer = parts[1].toIntOrNull()?.takeIf { it > 0 && it != processed } ?: return null
        val notice = parts[2].toLongOrNull()?.takeIf { it > 0L } ?: return null
        return DuplicateLink(processed, peer, notice)
    }

    fun ensureSchema(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS fusion_core_completion_receipt (
                slot INTEGER PRIMARY KEY CHECK(slot = 1),
                generation INTEGER NOT NULL,
                image_id INTEGER NOT NULL REFERENCES images(image_id) ON DELETE CASCADE,
                revision TEXT NOT NULL,
                before_main_order INTEGER NOT NULL, before_main_id INTEGER NOT NULL,
                before_independent_order INTEGER NOT NULL, before_independent_id INTEGER NOT NULL,
                after_main_order INTEGER NOT NULL, after_main_id INTEGER NOT NULL,
                after_independent_order INTEGER NOT NULL, after_independent_id INTEGER NOT NULL
            )
        """.trimIndent())
    }

    fun save(db: SQLiteDatabase, passOwner: Long, step: AutomationSourcePolicy.CompletionStep, revision: String) {
        val values = ContentValues().apply {
            put("slot", 1)
            put("generation", passOwner)
            put("image_id", step.imageId)
            put("revision", revision)
            fun putCursor(prefix: String, cursor: AutomationSourcePolicy.Cursor) {
                put("${prefix}_main_order", cursor.main.order)
                put("${prefix}_main_id", cursor.main.id)
                put("${prefix}_independent_order", cursor.independent.order)
                put("${prefix}_independent_id", cursor.independent.id)
            }
            putCursor("before", step.before)
            putCursor("after", step.after)
        }
        if (db.insertWithOnConflict("fusion_core_completion_receipt", null, values,
                SQLiteDatabase.CONFLICT_REPLACE) == -1L)
            throw SQLiteException("Could not retain the completed Core image receipt.")
    }

    data class Receipt(val step: AutomationSourcePolicy.CompletionStep, val revision: String, val reviewed: Boolean)

    fun pending(db: SQLiteDatabase, passOwner: Long, before: AutomationSourcePolicy.Cursor): Receipt? =
        db.rawQuery("""
            SELECT r.image_id, r.revision, r.after_main_order, r.after_main_id,
                   r.after_independent_order, r.after_independent_id, s.state
            FROM fusion_core_completion_receipt r
            JOIN fusion_automation_state s ON s.image_id = r.image_id
            JOIN images i ON i.image_id = r.image_id
            WHERE i.active = 1 AND i.imported_order = CASE
                WHEN r.after_main_order != r.before_main_order OR r.after_main_id != r.before_main_id
                THEN r.after_main_order ELSE r.after_independent_order END
              AND r.slot = 1 AND r.generation = ?
              AND r.before_main_order = ? AND r.before_main_id = ?
              AND r.before_independent_order = ? AND r.before_independent_id = ?
              AND ((s.state = 'complete' AND s.pipeline_complete = 1 AND s.organization_complete = 1 AND s.needs_review = 0)
                   OR (s.state = 'review_pending' AND s.needs_review = 1))
        """.trimIndent(), arrayOf(passOwner.toString(), before.main.order.toString(), before.main.id.toString(),
            before.independent.order.toString(), before.independent.id.toString())).use { row ->
            if (!row.moveToFirst()) return@use null
            val step = try {
                AutomationSourcePolicy.CompletionStep(before, AutomationSourcePolicy.Cursor(
                    AutomationSourcePolicy.Key(row.getLong(2), row.getInt(3)),
                    AutomationSourcePolicy.Key(row.getLong(4), row.getInt(5)),
                ))
            } catch (_: IllegalArgumentException) {
                return@use null
            }
            if (step.imageId <= 0 || step.imageId != row.getInt(0)) return@use null
            Receipt(step, row.getString(1), row.getString(6) == "review_pending")
        }
}
