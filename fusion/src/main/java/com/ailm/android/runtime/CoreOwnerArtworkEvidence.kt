package com.ailm.android.runtime

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import org.json.JSONArray
import org.json.JSONObject

/** Owner Analysis observations are not manual decisions, canonical identity
 * or permission to move a file. Keep their exact evidence and review receipt
 * separate from all previously saved scores, tags, and fallback outputs. */
internal object CoreOwnerArtworkEvidence {
    const val NOTICE_TYPE = "owner_analysis_observation"
    // The existing unique index permits a nonempty comparison_key only for
    // true duplicate comparisons. Keep a single *informational* row per
    // original; its exact result is independently pinned in the payload.
    internal const val NOTICE_SQL = """
        INSERT INTO review_items(image_id,image_uri,review_type,comparison_key,
              reason,status,payload_json,last_updated_ms)
        SELECT i.image_id,i.uri,'owner_analysis_observation','',
              'Saved owner Analysis result. No filing or rating decision is requested.',
              'pending',?,? FROM images i WHERE i.image_id=? AND i.active=1
        ON CONFLICT(image_uri,review_type,comparison_key) DO UPDATE SET
          image_id=excluded.image_id, status='pending', payload_json=excluded.payload_json,
          correction_json='{}', reason=excluded.reason,
          last_updated_ms=MAX(excluded.last_updated_ms,review_items.last_updated_ms+1)
        WHERE review_items.image_id IS NOT excluded.image_id OR review_items.payload_json<>excluded.payload_json
    """
    fun noticePayload(revision:String,ref:CoreOwnerArtworkAnalysis.Ref,proof:String):String =
        JSONObject().put("revision",revision).put("edition",ref.edition)
            .put("authority",ref.authority).put("proof",proof).toString()

    fun publishNotice(db:SQLiteDatabase,id:Int,revision:String,ref:CoreOwnerArtworkAnalysis.Ref,proof:String) {
        check(db.inTransaction())
        db.execSQL(NOTICE_SQL,arrayOf(noticePayload(revision,ref,proof),System.currentTimeMillis(),id))
    }

    data class Notice(val id:Int,val uri:String,val payload:String)
    fun notice(db:SQLiteDatabase,id:Long,updated:Long):Notice? = db.rawQuery(
        """SELECT image_id,image_uri,payload_json FROM review_items
          WHERE review_id=? AND review_type='owner_analysis_observation' AND status='pending' AND last_updated_ms=?""",
        arrayOf(id.toString(),updated.toString())).use { row ->
            if(row.moveToFirst()) Notice(row.getInt(0),row.getString(1),row.getString(2)) else null
        }
    data class Saved(val score: Double?, val suggestions: List<String>, val receipt: String, val abstained: Boolean)

    fun ensureSchema(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS fusion_owner_analysis_evidence (
                image_id INTEGER NOT NULL REFERENCES images(image_id) ON DELETE CASCADE,
                source_revision TEXT NOT NULL, edition TEXT NOT NULL, authority INTEGER NOT NULL,
                proof TEXT NOT NULL, score REAL, suggestions TEXT NOT NULL, abstained INTEGER NOT NULL,
                PRIMARY KEY(image_id, source_revision, edition, authority)
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS fusion_owner_analysis_review_receipt (
                slot INTEGER PRIMARY KEY CHECK(slot=1),
                pass_owner INTEGER NOT NULL,
                image_id INTEGER NOT NULL REFERENCES images(image_id) ON DELETE CASCADE,
                source_revision TEXT NOT NULL, edition TEXT NOT NULL, authority INTEGER NOT NULL,
                before_main_order INTEGER NOT NULL, before_main_id INTEGER NOT NULL,
                before_independent_order INTEGER NOT NULL, before_independent_id INTEGER NOT NULL,
                after_main_order INTEGER NOT NULL, after_main_id INTEGER NOT NULL,
                after_independent_order INTEGER NOT NULL, after_independent_id INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_owner_analysis_review_recovery ON fusion_owner_analysis_evidence(edition,authority,image_id)")
    }

    private fun upsert(db: SQLiteDatabase, table: String, values: ContentValues) {
        if (db.insertWithOnConflict(table,null,values,SQLiteDatabase.CONFLICT_REPLACE) == -1L)
            throw SQLiteException("Could not save an exact Core Analysis observation.")
    }

    fun save(db: SQLiteDatabase, imageId: Int, sourceRevision: String, ref: CoreOwnerArtworkAnalysis.Ref,
             result: CoreOwnerArtworkAnalysis.Result, suggestions: List<String>,
             passOwner: Long?, step: AutomationSourcePolicy.CompletionStep?) {
        check(db.inTransaction())
        require(result.edition == ref.edition && sourceRevision.matches(Regex("[a-f0-9]{64}")) &&
            result.receiptSha.matches(Regex("[a-f0-9]{64}")) && (result.aesthetic == null || result.aesthetic in 0.0..100.0))
        upsert(db, "fusion_owner_analysis_evidence", ContentValues().apply {
            put("image_id", imageId); put("source_revision", sourceRevision)
            put("edition", ref.edition); put("authority", ref.authority)
            put("proof", result.receiptSha); put("score", result.aesthetic)
            put("suggestions", JSONArray(suggestions).toString()); put("abstained", if (result.abstained) 1 else 0)
        })
        // Same transaction as the native result and crash-recovery receipt.
        publishNotice(db,imageId,sourceRevision,ref,result.receiptSha)
        if (passOwner == null || step == null) return
        require(step.imageId == imageId)
        upsert(db, "fusion_owner_analysis_review_receipt", ContentValues().apply {
            put("slot", 1); put("pass_owner", passOwner)
            put("image_id", imageId); put("source_revision", sourceRevision)
            put("edition", ref.edition); put("authority", ref.authority)
            fun cursor(prefix: String, value: AutomationSourcePolicy.Cursor) {
                put(prefix + "_main_order", value.main.order); put(prefix + "_main_id", value.main.id)
                put(prefix + "_independent_order", value.independent.order); put(prefix + "_independent_id", value.independent.id)
            }
            cursor("before",step.before); cursor("after",step.after)
        })
    }

    fun read(db: SQLiteDatabase, imageId: Int, revision: String, ref: CoreOwnerArtworkAnalysis.Ref): Saved? =
        db.rawQuery("""
            SELECT score,suggestions,proof,abstained FROM fusion_owner_analysis_evidence
            WHERE image_id=? AND source_revision=? AND edition=? AND authority=?
        """.trimIndent(), arrayOf(imageId.toString(),revision,ref.edition,ref.authority.toString())).use { row ->
            if (!row.moveToFirst()) return@use null
            val labels = JSONArray(row.getString(1))
            Saved(if (row.isNull(0)) null else row.getDouble(0),List(labels.length(),labels::getString),row.getString(2),row.getInt(3)==1)
        }

    data class Receipt(val step: AutomationSourcePolicy.CompletionStep, val sourceRevision: String)

    fun pending(db: SQLiteDatabase, owner: Long, before: AutomationSourcePolicy.Cursor,
                ref: CoreOwnerArtworkAnalysis.Ref): Receipt? = db.rawQuery("""
        SELECT r.image_id,r.source_revision,r.after_main_order,r.after_main_id,
               r.after_independent_order,r.after_independent_id
          FROM fusion_owner_analysis_review_receipt r
          JOIN images i ON i.image_id=r.image_id
          JOIN fusion_owner_analysis_evidence e ON e.image_id=r.image_id AND e.source_revision=r.source_revision
               AND e.edition=r.edition AND e.authority=r.authority
         WHERE r.slot=1 AND r.pass_owner=? AND r.edition=? AND r.authority=?
           AND r.before_main_order=? AND r.before_main_id=?
           AND r.before_independent_order=? AND r.before_independent_id=?
           AND i.active=1 AND i.imported_order=CASE
             WHEN r.after_main_order<>r.before_main_order OR r.after_main_id<>r.before_main_id
             THEN r.after_main_order ELSE r.after_independent_order END
    """.trimIndent(), arrayOf(owner.toString(),ref.edition,ref.authority.toString(),
        before.main.order.toString(),before.main.id.toString(),
        before.independent.order.toString(),before.independent.id.toString())).use { row ->
        if (!row.moveToFirst()) return@use null
        val after = AutomationSourcePolicy.Cursor(
            AutomationSourcePolicy.Key(row.getLong(2),row.getInt(3)),
            AutomationSourcePolicy.Key(row.getLong(4),row.getInt(5)))
        val step = try { AutomationSourcePolicy.CompletionStep(before,after) }
        catch (_: IllegalArgumentException) { return@use null }
        if (step.imageId != row.getInt(0)) return@use null
        Receipt(step,row.getString(1))
    }
}
