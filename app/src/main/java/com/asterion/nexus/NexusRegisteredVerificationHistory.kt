package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject

/** v11 did not record whether a READY registered verification streamed
 * bytes or only compared the evicted backing metadata. Preserve those
 * receipts verbatim as historical evidence, not fresh inventory proof.
 * Explicit verification of the same selection can then obtain a new
 * receipt without starting a library rescan. */
internal object NexusRegisteredVerificationHistory {
    fun install(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE registered_verification_history(verification_id TEXT PRIMARY KEY REFERENCES verification(id) ON DELETE CASCADE,sha TEXT,verified_at INTEGER NOT NULL)")
    }
    fun migrate(db:SQLiteDatabase){
        install(db)
        db.execSQL("""INSERT INTO registered_verification_history(verification_id,sha,verified_at)
            SELECT v.id,v.sha,v.updated FROM verification v JOIN inventory_entries e
            ON e.inventory_id=v.inventory_id AND e.ordinal=v.ordinal
            WHERE v.state='READY' AND e.asset_id LIKE 'registry-location:%'""")
        db.execSQL("""UPDATE verification SET state='REVALIDATION_REQUIRED',sha=NULL,error=''
            WHERE id IN (SELECT verification_id FROM registered_verification_history)""")
    }
    fun append(db:SQLiteDatabase,receipt:JSONObject){
        db.rawQuery("SELECT sha,verified_at FROM registered_verification_history WHERE verification_id=?",
            arrayOf(receipt.getString("verificationId"))).use{row->
            if(row.moveToFirst())receipt.put("historicalReceipt",JSONObject()
                .put("originalSha256",if(row.isNull(0))JSONObject.NULL else row.getString(0))
                .put("recordedAtEpochMs",row.getLong(1))
                .put("evidenceKind","legacy-registered-verification-unclassified"))
        }
    }
}
