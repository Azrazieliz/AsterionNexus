package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject

/** Reuse only retained local classifications from a complete exact delta
 * baseline. No historical per-inventory verification is copied. The old
 * evidence/proof frontiers are preserved until the existing incremental
 * assessor applies all intervening changes. */
internal object NexusInventoryFactReuse {
    fun install(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE inventory_fact_reuse(inventory_id TEXT PRIMARY KEY REFERENCES inventory(id) ON DELETE CASCADE,baseline_id TEXT NOT NULL,copied INTEGER NOT NULL,queued INTEGER NOT NULL,evidence TEXT NOT NULL,proof TEXT NOT NULL)")
    }
    private fun forward(old:String,current:String,allowAbsent:Boolean):Boolean{
        if(old=="none")return allowAbsent
        if(!old.contains(':')||!current.contains(':'))return false
        val from=old.substringAfter(':').toLongOrNull()?:return false
        val to=current.substringAfter(':').toLongOrNull()?:return false
        return old.substringBefore(':')==current.substringBefore(':')&&from>=0&&to>=from
    }
    internal fun seed(db:SQLiteDatabase,id:String,count:Long,evidence:String,proof:String):Boolean{
        val baseline=db.rawQuery("""SELECT baseline_id FROM inventory_delta WHERE inventory_id=?
            UNION ALL SELECT baseline FROM device_layout WHERE inventory_id=? AND complete=1 AND baseline<>''""",arrayOf(id,id)).use{
            if(!it.moveToFirst())null else it.getString(0).also{_->check(!it.moveToNext())}
        }?:return false
        val frontier=db.rawQuery("""SELECT p.applied_evidence,p.applied_proof FROM fact_progress p
            JOIN inventory old ON old.id=p.inventory_id JOIN inventory n ON n.id=?
            WHERE old.id=? AND old.state='READY' AND old.pkg=n.pkg AND old.signer=n.signer
            AND old.collection_id=n.collection_id AND old.purpose=n.purpose
            AND p.next_ordinal=old.next_ordinal AND p.target_evidence='' AND p.target_proof=''
            AND NOT EXISTS(SELECT 1 FROM fact_dirty d WHERE d.inventory_id=old.id)
            AND (SELECT COUNT(*) FROM inventory_facts f WHERE f.inventory_id=old.id)=old.next_ordinal""",arrayOf(id,baseline)).use{
            if(it.moveToFirst())it.getString(0) to it.getString(1)else null
        }?:return false
        if(!forward(frontier.first,evidence,true)||!forward(frontier.second,proof,false)||
            !NexusCorpusProofRevision.tracked(frontier.second)||!NexusCorpusProofRevision.tracked(proof))return false
        // Match every captured field, not just a filename or digest. Do not
        // let a verified/failed/revalidation receipt in the old journal
        // become fresh evidence in another journal.
        val exact=NexusRegistryInventoryDelta.COLUMNS.split(",").filter{it!="asset_id"}.joinToString(" AND "){"n.$it=o.$it"}
        db.execSQL("""INSERT INTO inventory_facts(inventory_id,ordinal,sha,availability,integrity,provenance,eligibility,modality)
            SELECT n.inventory_id,n.ordinal,f.sha,f.availability,f.integrity,f.provenance,f.eligibility,f.modality
            FROM inventory_entries n JOIN inventory_entries o ON o.inventory_id=? AND o.asset_id=n.asset_id
            JOIN inventory_facts f ON f.inventory_id=o.inventory_id AND f.ordinal=o.ordinal
            WHERE n.inventory_id=? AND $exact
            AND NOT EXISTS(SELECT 1 FROM verification v WHERE v.inventory_id=o.inventory_id AND v.ordinal=o.ordinal)
            AND NOT EXISTS(SELECT 1 FROM verification v WHERE v.inventory_id=n.inventory_id AND v.ordinal=n.ordinal)""",arrayOf(baseline,id))
        val copied=db.rawQuery("SELECT COUNT(*) FROM inventory_facts WHERE inventory_id=?",arrayOf(id)).use{it.moveToFirst();it.getLong(0)}
        check(copied in 0..count)
        // Missing or changed rows enter the same existing bounded worker
        // queue. The original observation and all its receipts stay intact.
        db.execSQL("""INSERT OR IGNORE INTO fact_dirty SELECT n.inventory_id,n.ordinal FROM inventory_entries n
            WHERE n.inventory_id=? AND NOT EXISTS(SELECT 1 FROM inventory_facts f WHERE f.inventory_id=n.inventory_id AND f.ordinal=n.ordinal)""",arrayOf(id))
        db.execSQL("INSERT INTO fact_progress(inventory_id,next_ordinal,applied_evidence,applied_proof) VALUES(?,?,?,?)",
            arrayOf(id,count,frontier.first,frontier.second))
        db.execSQL("INSERT INTO inventory_fact_reuse VALUES(?,?,?,?,?,?)",
            arrayOf(id,baseline,copied,count-copied,frontier.first,frontier.second))
        return true
    }
    fun report(db:SQLiteDatabase,id:String):JSONObject?=
        db.rawQuery("SELECT baseline_id,copied,queued,evidence,proof FROM inventory_fact_reuse WHERE inventory_id=?",arrayOf(id)).use{
            if(!it.moveToFirst())null else JSONObject().put("baselineInventoryId",it.getString(0))
                .put("initialReusedFacts",it.getLong(1)).put("initialQueuedFacts",it.getLong(2))
                .put("reusedEvidenceFrontier",it.getString(3)).put("reusedProofFrontier",it.getString(4))
                .put("freshVerificationInherited",false)
        }
}
