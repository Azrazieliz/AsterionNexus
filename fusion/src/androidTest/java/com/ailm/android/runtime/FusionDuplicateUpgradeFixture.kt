package com.ailm.android.runtime

import android.content.Context
import androidx.core.database.sqlite.transaction
import org.json.JSONObject
import java.util.UUID

/** Reopen a disposable v19 database through the actual SQLiteOpenHelper.
 * No provider operations or app/owner files. */
object FusionDuplicateUpgradeFixture {
    fun verify(context:Context){
        val name="pair-upgrade-"+UUID.randomUUID()+".sqlite"
        val oldKey="a".repeat(64)
        val nextKey="b".repeat(64)
        fun payload(key:String,other:Int)=mapOf("duplicate_kind" to "exact",
            "duplicate_of_image_id" to other,"duplicate_of_uri" to "content://fixture/$other",
            "pair_revision" to key,"owner_approval_required" to true)
        try {
            LocalDatabase(context,name).use{fixture->
                fixture.writableDatabase.transaction {
                    for(id in 1..4)execSQL("""INSERT INTO images(image_id,uri,filename,folder_uri,size_bytes,
                        modified_at_ms,imported_order,scanned_at_ms) VALUES(?,?,?,'fixture',99,10,?,10)""",
                        arrayOf(id,"content://fixture/$id","image$id.jpg",id))
                    execSQL("DROP TABLE review_items")
                    execSQL("""CREATE TABLE review_items(
                        review_id INTEGER PRIMARY KEY AUTOINCREMENT,image_uri TEXT NOT NULL,image_id INTEGER,
                        status TEXT NOT NULL DEFAULT 'pending',review_type TEXT NOT NULL DEFAULT 'generic',
                        reason TEXT,payload_json TEXT NOT NULL DEFAULT '{}',correction_json TEXT NOT NULL DEFAULT '{}',
                        last_updated_ms INTEGER NOT NULL,UNIQUE(image_uri,review_type))""")
                    execSQL("CREATE INDEX idx_review_status ON review_items(status)")
                    execSQL("""INSERT INTO review_items VALUES(7,'content://fixture/3',3,'approved','duplicate_candidate',
                        'keep it',?,'{"duplicate_receipt":4,"user_note":"retained"}',81)""",
                        arrayOf(JSONObject(payload(oldKey,1)).toString()))
                    execSQL("""INSERT INTO review_items VALUES(8,'content://fixture/4',4,'pending','duplicate_candidate',
                        'older',?,'{"user_note":"pending note"}',82)""",
                        arrayOf(JSONObject(payload("",1)).toString()))
                    execSQL("""INSERT INTO fusion_duplicate_receipts(receipt_id,review_id,first_id,second_id,keeper,
                        pair_revision,sha256,source_bytes,original_tags,combined_tags,original_favorite,combined_favorite,
                        storage,created_ms) VALUES(4,7,3,1,1,?,?,99,'','',0,1,'RESTORING',80)""",
                        arrayOf(oldKey,"f".repeat(64)))
                    execSQL("INSERT INTO review_items(review_id,image_uri,last_updated_ms) VALUES(99,'old',90)")
                    execSQL("DELETE FROM review_items WHERE review_id=99")
                    version=19
                }
            }
            LocalDatabase(context,name).use{upgraded->
                val db=upgraded.writableDatabase
                check(db.version>=20)
                val store=FusionResolutionStore(upgraded)
                store.queueReview(3,"duplicate_candidate","prior",payload(oldKey,1))
                store.queueReview(3,"duplicate_candidate","new",payload(nextKey,2))
                store.queueReview(3,"duplicate_candidate","same",payload(nextKey,2))
                store.queueReview(4,"duplicate_candidate","legacy",payload("c".repeat(64),1))
                db.rawQuery("""SELECT review_id,status,correction_json,last_updated_ms,comparison_key
                    FROM review_items ORDER BY review_id""",null).use{rows->
                    check(rows.moveToFirst() && rows.getLong(0)==7L && rows.getString(1)=="approved")
                    check(rows.getString(4)==oldKey && rows.getLong(3)==81L)
                    check(JSONObject(rows.getString(2)).getLong("duplicate_receipt")==4L)
                    check(rows.moveToNext() && rows.getLong(0)==8L && rows.getString(4)=="c".repeat(64))
                    check(JSONObject(rows.getString(2)).getString("user_note")=="pending note")
                    check(rows.moveToNext() && rows.getLong(0)>99L && rows.getString(4)==nextKey)
                    check(rows.getString(1)=="pending" && !rows.moveToNext())
                }
                val receipt=FusionDuplicateStorage(db,null).history(Long.MAX_VALUE).single()
                check(receipt.reviewId==7L && receipt.state=="RESTORING" && receipt.revision==oldKey)
                store.upsertImageFingerprint(4,"f".repeat(64),"",10,10,99L,10L)
                check(store.findExactDuplicate(1,"f".repeat(64))?.imageId==4)
            }
        } finally { context.deleteDatabase(name) }
    }
}
