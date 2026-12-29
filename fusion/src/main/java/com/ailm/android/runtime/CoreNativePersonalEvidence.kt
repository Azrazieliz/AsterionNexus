package com.ailm.android.runtime

import android.database.sqlite.SQLiteDatabase

/**
 * Projection of the existing exact E08 receipt ledger. No image inference,
 * download, owner approval or numerical rating is manufactured here. Both
 * historical rows and newly recovered observations use the same durable path.
 */
object CoreNativePersonalEvidence {
    data class Source(val sha:String,val edition:String,val authority:Long,val proof:String,
                      val evidence:String,val recovered:String?,val observedAt:Long,val generation:Long)
    internal fun install(db:SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_personal_native_pending(
            id INTEGER PRIMARY KEY AUTOINCREMENT,image_id INTEGER NOT NULL,source_revision TEXT NOT NULL,
            edition TEXT NOT NULL,authority INTEGER NOT NULL,observed INTEGER NOT NULL,due INTEGER NOT NULL DEFAULT 0,
            UNIQUE(image_id,source_revision,edition,authority))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_personal_native_frontier(
            slot INTEGER PRIMARY KEY CHECK(slot=1),last_row INTEGER NOT NULL)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS fusion_personal_native_due ON fusion_personal_native_pending(due,id)")
        for(table in listOf("fusion_native_recognition_evidence","fusion_e08_feature_recovery")){
            for(op in listOf("INSERT","UPDATE")){
                db.execSQL("""CREATE TRIGGER IF NOT EXISTS personal_native_${table}_${op.lowercase()} AFTER $op ON $table
                    BEGIN
                    INSERT OR REPLACE INTO fusion_personal_native_pending(image_id,source_revision,edition,authority,observed)
                    VALUES(NEW.image_id,NEW.source_revision,NEW.edition,NEW.authority,
                      CAST((julianday('now')-2440587.5)*86400000 AS INTEGER));
                    END""")
            }
        }
    }

    /** At most one bounded historical metadata page and one small receipt
     * batch per turn. Persist the outbox entry until the authority confirms. */
    internal fun advance(db:SQLiteDatabase,stop:()->Boolean,consume:(Source)->Boolean):Boolean {
        install(db)
        var progress=false
        val frontier=db.rawQuery("SELECT last_row FROM fusion_personal_native_frontier WHERE slot=1",null).use{
            if(it.moveToFirst())it.getLong(0)else 0L
        }
        if(frontier>=0&&!stop()){
            val rows=db.rawQuery("""SELECT rowid,image_id,source_revision,edition,authority
                FROM fusion_native_recognition_evidence WHERE rowid>? ORDER BY rowid LIMIT 128""",arrayOf(frontier.toString())).use{r->
                buildList{while(r.moveToNext())add(arrayOf(r.getLong(0),r.getInt(1),r.getString(2),r.getString(3),r.getLong(4)))}
            }
            db.beginTransactionNonExclusive()
            try {
                for(row in rows)db.execSQL("""INSERT OR IGNORE INTO fusion_personal_native_pending
                    (image_id,source_revision,edition,authority,observed) VALUES(?,?,?,?,?)""",
                    arrayOf(row[1],row[2],row[3],row[4],System.currentTimeMillis()))
                db.execSQL("INSERT OR REPLACE INTO fusion_personal_native_frontier(slot,last_row) VALUES(1,?)",
                    arrayOf<Any>(rows.lastOrNull()?.get(0)?:-1L))
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
            progress=true
        }
        if(stop())return progress
        val ids=db.rawQuery("SELECT id FROM fusion_personal_native_pending WHERE due<=? ORDER BY due,id LIMIT 16",
            arrayOf(System.currentTimeMillis().toString())).use{r->buildList{while(r.moveToNext())add(r.getLong(0))}}
        for(id in ids){
            if(stop())break
            // A historical receipt can describe a different original formerly
            // at this path. Match the currently fingerprinted owned byte source
            // again and let admission verify the actual immutable proof.
            val source=db.rawQuery("""SELECT f.sha256,n.edition,n.authority,n.proof,n.evidence,
                CASE WHEN x.source_sha=f.sha256 AND x.prior_proof=n.proof THEN x.features ELSE NULL END,p.observed
                FROM fusion_personal_native_pending p
                JOIN fusion_native_recognition_evidence n ON n.image_id=p.image_id AND n.source_revision=p.source_revision
                 AND n.edition=p.edition AND n.authority=p.authority
                JOIN images i ON i.image_id=n.image_id AND i.active=1
                JOIN fusion_image_fingerprints f ON f.image_id=i.image_id
                LEFT JOIN fusion_e08_feature_recovery x ON x.image_id=n.image_id
                 AND x.source_revision=n.source_revision AND x.edition=n.edition AND x.authority=n.authority
                WHERE p.id=?""",arrayOf(id.toString())).use{r->
                if(r.moveToFirst())Source(r.getString(0),r.getString(1),r.getLong(2),r.getString(3),
                    r.getString(4),if(r.isNull(5))null else r.getString(5),r.getLong(6),id)else null
            }
            val finished=if(source==null)true else try{consume(source)}catch(e:Exception){false}
            if(finished){db.delete("fusion_personal_native_pending","id=?",arrayOf(id.toString()));progress=true}
            else if(!stop())db.execSQL("UPDATE fusion_personal_native_pending SET due=? WHERE id=?",
                arrayOf(System.currentTimeMillis()+3600_000L,id))
        }
        return progress
    }
}
