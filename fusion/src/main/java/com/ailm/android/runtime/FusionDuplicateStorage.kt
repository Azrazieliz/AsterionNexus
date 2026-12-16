package com.ailm.android.runtime

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import org.json.JSONObject

/** Request to the existing Nexus retention owner, not a generic delete API. */
data class DuplicateCopies(
    val keeperId:Int,val keeper:StandaloneRuntime.NexusRatingSource,
    val donorId:Int,val donor:StandaloneRuntime.NexusRatingSource,
) {
    fun current():Boolean = StandaloneRuntime.nexusRatingSource(keeperId)==keeper &&
        StandaloneRuntime.nexusRatingSource(donorId)==donor
}

interface DuplicateRetention {
    /** Snapshot the host's power epoch at the owner action, not after
     * waiting on a worker or another storage change. No provider access. */
    fun powerGate():()->Boolean
    /** Local eligibility only. No account contact while browsing receipts. */
    fun eligible(copies:DuplicateCopies):Boolean
    /** Check actual local retention or the exact remote eviction journal. */
    fun isOffline(copies:DuplicateCopies,active:()->Boolean):Boolean
    fun release(copies:DuplicateCopies,active:()->Boolean)
    fun restore(copies:DuplicateCopies,active:()->Boolean)
}

internal class FusionDuplicateStorage(private val db:SQLiteDatabase,private val host:DuplicateRetention?) {
    data class Receipt(
        val id:Long,val reviewId:Long,val keeper:Int,val donor:Int,val bytes:Long,
        val state:String,val revision:String,val undone:Boolean,val created:Long,
    )

    fun history(before:Long):List<Receipt> = db.rawQuery("""SELECT receipt_id,review_id,keeper,
        CASE WHEN keeper=first_id THEN second_id ELSE first_id END,source_bytes,storage,pair_revision,undone_ms,created_ms
        FROM fusion_duplicate_receipts WHERE receipt_id<? ORDER BY receipt_id DESC LIMIT 20""",
        arrayOf(before.toString())).use { row ->
        buildList { while(row.moveToNext())add(Receipt(row.getLong(0),row.getLong(1),row.getInt(2),row.getInt(3),
            row.getLong(4),row.getString(5),row.getString(6),!row.isNull(7),row.getLong(8))) }
    }

    private fun copies(receipt:Receipt):DuplicateCopies {
        check(!receipt.undone)
        val a=checkNotNull(StandaloneRuntime.nexusRatingSource(receipt.keeper))
        val b=checkNotNull(StandaloneRuntime.nexusRatingSource(receipt.donor))
        check(a.sha256==b.sha256 && a.bytes==receipt.bytes && b.bytes==receipt.bytes && a.sha256!=null)
        db.rawQuery("""SELECT d.first_id,d.second_id,d.pair_revision,d.sha256,r.correction_json
            FROM fusion_duplicate_receipts d JOIN review_items r ON r.review_id=d.review_id
            WHERE d.receipt_id=? AND d.review_id=? AND d.keeper=? AND d.storage=? AND d.undone_ms IS NULL
            AND r.status='approved' AND r.review_type='duplicate_candidate'""",arrayOf(receipt.id.toString(),
            receipt.reviewId.toString(),receipt.keeper.toString(),receipt.state)).use { row ->
            check(row.moveToFirst() && row.getString(2)==receipt.revision && row.getString(3)==a.sha256)
            check(JSONObject(row.getString(4)).optLong("duplicate_receipt")==receipt.id)
            val first=row.getInt(0)
            val second=row.getInt(1)
            check(setOf(first,second)==setOf(receipt.keeper,receipt.donor))
            val current=if(first==receipt.keeper)FusionDuplicateConsolidation.revision(first,a,second,b)
                else FusionDuplicateConsolidation.revision(first,b,second,a)
            check(current==receipt.revision)
        }
        return DuplicateCopies(receipt.keeper,a,receipt.donor,b)
    }

    fun canRelease(receipt:Receipt):Boolean = receipt.state=="RETAINED" && !receipt.undone &&
        host?.eligible(copies(receipt))==true

    private fun transition(from:Receipt,to:String):Receipt {
        db.transaction(exclusive=false) {
            copies(from)
            check(update("fusion_duplicate_receipts",ContentValues().apply{put("storage",to)},
                "receipt_id=? AND storage=? AND undone_ms IS NULL",arrayOf(from.id.toString(),from.state))==1)
            FusionDuplicateConsolidation.event(this,from.id,to)
        }
        return from.copy(state=to)
    }

    /** Persist intent before crossing stores. A lost response never retries a
     * mutation: the only next action is observing the retention journal. */
    fun operate(receipt:Receipt,active:()->Boolean):Receipt {
        val retention=checkNotNull(host)
        check(active())
        val target=copies(receipt)
        check(active())
        val pending=when(receipt.state){
            "RETAINED" -> {
                check(retention.eligible(target) && active())
                val intent=transition(receipt,"RELEASING")
                check(active())
                retention.release(target,active)
                intent
            }
            "CLOUD_ONLY" -> {
                val intent=transition(receipt,"RESTORING")
                check(active())
                retention.restore(target,active)
                intent
            }
            "RELEASING","RESTORING" -> receipt
            else -> error("Unknown retention receipt")
        }
        // Preserve the pending state on interruption, even if unlink or
        // pinning may have crossed its final boundary. Checking a pending
        // receipt only observes the existing journal; it never replays it.
        check(active())
        val state=if(retention.isOffline(target,active))"RETAINED" else "CLOUD_ONLY"
        check(active())
        return transition(pending,state)
    }
}
