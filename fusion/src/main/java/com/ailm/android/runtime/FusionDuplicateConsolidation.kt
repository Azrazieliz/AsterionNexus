package com.ailm.android.runtime

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import org.json.JSONObject
import java.io.InputStream
import java.security.MessageDigest

/** Only an exact pending comparison can enter this path. This transaction
 * never purges artwork, moves originals, edits Knowledge, overwrites ratings
 * or treats equal pixels/visual descriptors as proof of equal bytes. */
internal class FusionDuplicateConsolidation(private val db: SQLiteDatabase) {
    data class Member(val id:String,val name:String,val ordinal:Long,val added:Long)
    data class Item(
        val id:Int,val name:String,val source:StandaloneRuntime.NexusRatingSource,
        val personalTags:String,val favorite:Boolean,val rating:Int,val memberships:List<Member>,
    )
    data class PairReview(val reviewId:Long,val changed:Long,val first:Item,val second:Item) {
        fun selected(id:Int):Item = when(id) {
            first.id -> first
            second.id -> second
            else -> error("The selected artwork changed.")
        }
        fun other(id:Int):Item = if (selected(id)==first) second else first
        fun revision()=FusionDuplicateConsolidation.revision(first.id,first.source,second.id,second.source)
        fun newMemberships(id:Int):List<Member> {
            val current=selected(id).memberships.mapTo(hashSetOf()){it.id}
            return other(id).memberships.filter { it.id !in current }
        }
        fun newLabels(id:Int)=combine(selected(id).personalTags,other(id).personalTags)
    }

    companion object {
        fun install(db:SQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_duplicate_receipts(
                receipt_id INTEGER PRIMARY KEY AUTOINCREMENT,review_id INTEGER NOT NULL,
                first_id INTEGER NOT NULL,second_id INTEGER NOT NULL,keeper INTEGER NOT NULL,
                pair_revision TEXT NOT NULL,sha256 TEXT NOT NULL,source_bytes INTEGER NOT NULL,
                original_tags TEXT NOT NULL,combined_tags TEXT NOT NULL,
                original_favorite INTEGER NOT NULL,combined_favorite INTEGER NOT NULL,
                storage TEXT NOT NULL DEFAULT 'RETAINED',created_ms INTEGER NOT NULL,undone_ms INTEGER)""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_duplicate_memberships(
                receipt_id INTEGER NOT NULL,collection_id TEXT NOT NULL,ordinal INTEGER NOT NULL,added_ms INTEGER NOT NULL,
                PRIMARY KEY(receipt_id,collection_id)) WITHOUT ROWID""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS fusion_duplicate_events(
                event_id INTEGER PRIMARY KEY AUTOINCREMENT,receipt_id INTEGER NOT NULL,
                event TEXT NOT NULL,when_ms INTEGER NOT NULL)""")
        }

        fun combine(target:String,source:String):String {
            val known=target.split('|').mapTo(mutableSetOf()){it.trim()}
            // Preserve exact owner spelling. Never normalize one character or
            // creator name into another merely because a folded string matches.
            val additions=source.split('|').map{it.trim()}.filter{it.isNotBlank() && known.add(it)}
            return if(additions.isEmpty())target
                else (listOf(target).filter(String::isNotEmpty)+additions).joinToString("|")
        }

        fun revision(firstId:Int,a:StandaloneRuntime.NexusRatingSource,secondId:Int,b:StandaloneRuntime.NexusRatingSource):String {
            val hash=MessageDigest.getInstance("SHA-256")
            for((id,pin) in listOf(firstId to a,secondId to b)) {
                for(value in listOf(id,pin.uri,pin.bytes,pin.modified,pin.sha256,pin.account,pin.path,pin.remoteId,pin.checksum)) {
                    val text=value?.toString()
                    hash.update(("${text?.length ?: -1}:"+text.orEmpty()).toByteArray(Charsets.UTF_8))
                }
            }
            return hex(hash.digest())
        }

        fun verify(input:InputStream,bytes:Long,sha:String,active:()->Boolean) {
            require(bytes>0 && sha.matches(Regex("[a-f0-9]{64}")))
            val hash=MessageDigest.getInstance("SHA-256")
            val buffer=ByteArray(64*1024)
            var seen=0L
            while(true) {
                check(active() && !Thread.currentThread().isInterrupted) { "Comparison cancelled." }
                val n=input.read(buffer)
                if(n<0)break
                check(n>0 && n<=bytes-seen) { "Original size changed." }
                hash.update(buffer,0,n)
                seen+=n
            }
            check(seen==bytes && hex(hash.digest())==sha) { "Original bytes changed. Refresh both images." }
        }

        private fun hex(bytes:ByteArray)=bytes.joinToString("") { "%02x".format(it.toInt() and 255) }

        fun event(db:SQLiteDatabase,receipt:Long,name:String) {
            db.execSQL("INSERT INTO fusion_duplicate_events(receipt_id,event,when_ms) VALUES(?,?,?)",
                arrayOf(receipt,name,System.currentTimeMillis()))
        }
    }

    private fun current(id:Int):Item {
        val pin=checkNotNull(StandaloneRuntime.nexusRatingSource(id)) { "Original is outside the accessible artwork index." }
        val fields=db.rawQuery("SELECT filename,tags_text,favorite FROM images WHERE image_id=?",
            arrayOf(id.toString())).use { row ->
            check(row.moveToFirst())
            Triple(row.getString(0),row.getString(1),row.getInt(2)!=0)
        }
        val sets=db.rawQuery("""SELECT c.collection_id,c.collection_name,m.ordinal,m.added_at_ms
            FROM fusion_collection_images m JOIN fusion_collections c ON c.collection_id=m.collection_id
            WHERE m.image_id=? AND c.collection_kind='manual' AND c.collection_id NOT LIKE 'nexus-control-%'
            ORDER BY c.collection_id""",arrayOf(id.toString())).use { row ->
            buildList { while(row.moveToNext())add(Member(row.getString(0),row.getString(1),row.getLong(2),row.getLong(3))) }
        }
        return Item(id,fields.first,pin,fields.second,fields.third,StandaloneRuntime.manualArtworkRating(id),sets)
    }

    fun preview(reviewId:Long):PairReview {
        val row=db.rawQuery("""SELECT image_id,payload_json,last_updated_ms,image_uri FROM review_items
            WHERE review_id=? AND status='pending' AND review_type='duplicate_candidate'""",
            arrayOf(reviewId.toString())).use { r ->
            check(r.moveToFirst()) { "This comparison is no longer pending." }
            val payload=JSONObject(r.getString(1))
            require(payload.getString("duplicate_kind")=="exact")
            val first=current(r.getInt(0))
            val second=current(payload.getInt("duplicate_of_image_id"))
            check(first.id!=second.id && first.source.uri==r.getString(3) &&
                second.source.uri==payload.getString("duplicate_of_uri") && first.source.uri!=second.source.uri)
            check(first.source.account==null || first.source.account!=second.source.account ||
                first.source.remoteId!=second.source.remoteId) { "Both entries refer to one cloud object." }
            val result=PairReview(reviewId,r.getLong(2),first,second)
            check(payload.optString("pair_revision").let { it.isBlank() || it==result.revision() }) {
                "This duplicate notice belongs to an older revision."
            }
            result
        }
        val a=row.first.source
        val b=row.second.source
        check(a.sha256?.matches(Regex("[a-f0-9]{64}"))==true && a.sha256==b.sha256 &&
            (a.bytes ?: 0L)>0L && a.bytes==b.bytes) { "Both current fingerprints must match exactly." }
        return row
    }

    fun apply(plan:PairReview,keeper:Int,active:()->Boolean,open:(Item)->InputStream):Long {
        val kept=plan.selected(keeper)
        val donor=plan.other(keeper)
        check(preview(plan.reviewId)==plan)
        for(item in listOf(kept,donor)) {
            check(active() && StandaloneRuntime.nexusRatingSource(item.id)==item.source)
            open(item).use { verify(it,requireNotNull(item.source.bytes),requireNotNull(item.source.sha256),active) }
        }
        return db.transaction(exclusive=false) {
            check(active() && preview(plan.reviewId)==plan) { "The originals or their metadata changed. Review again." }
            val now=System.currentTimeMillis()
            val tags=plan.newLabels(keeper)
            val favorite=kept.favorite || donor.favorite
            val receipt=insertOrThrow("fusion_duplicate_receipts",null,ContentValues().apply {
                put("review_id",plan.reviewId);put("first_id",plan.first.id);put("second_id",plan.second.id)
                put("keeper",keeper);put("pair_revision",plan.revision());put("sha256",kept.source.sha256)
                put("source_bytes",kept.source.bytes);put("original_tags",kept.personalTags);put("combined_tags",tags)
                put("original_favorite",kept.favorite);put("combined_favorite",favorite);put("created_ms",now)
            })
            check(update("images",ContentValues().apply {
                put("tags_text",tags);put("favorite",favorite)
            },"image_id=?",arrayOf(keeper.toString()))==1)
            for(member in plan.newMemberships(keeper)) {
                execSQL("""INSERT INTO fusion_collection_images(collection_id,image_id,ordinal,added_at_ms)
                    SELECT ?,?,COALESCE(MAX(ordinal),-1)+1,? FROM fusion_collection_images WHERE collection_id=?""",
                    arrayOf(member.id,keeper,now,member.id))
                execSQL("""INSERT INTO fusion_duplicate_memberships(receipt_id,collection_id,ordinal,added_ms)
                    SELECT ?,collection_id,ordinal,added_at_ms FROM fusion_collection_images WHERE collection_id=? AND image_id=?""",
                    arrayOf(receipt,member.id,keeper))
            }
            val saved=current(keeper)
            check(saved.personalTags==tags && saved.favorite==favorite && saved.rating==kept.rating &&
                saved.memberships.map { it.id }.toSet()==(kept.memberships+donor.memberships).map { it.id }.toSet())
            val correction=rawQuery("SELECT correction_json FROM review_items WHERE review_id=?",
                arrayOf(plan.reviewId.toString())).use { row -> check(row.moveToFirst());JSONObject(row.getString(0)) }
            check(update("review_items",ContentValues().apply {
                put("status","approved");put("last_updated_ms",now)
                put("correction_json",correction.put("duplicate_receipt",receipt).put("keeper",keeper)
                    .put("pair_revision",plan.revision()).toString())
            },"review_id=? AND status='pending' AND last_updated_ms=?",arrayOf(plan.reviewId.toString(),plan.changed.toString()))==1)
            event(this,receipt,"METADATA_COMBINED")
            check(active())
            receipt
        }
    }

    /** Called under the same transaction that restores the review to pending.
     * A later edit is not equivalent to consent to overwrite that edit. */
    fun undo(review:Long,receipt:Long) {
        db.rawQuery("""SELECT keeper,first_id,second_id,pair_revision,original_tags,combined_tags,
            original_favorite,combined_favorite,storage FROM fusion_duplicate_receipts
            WHERE receipt_id=? AND review_id=? AND undone_ms IS NULL""",
            arrayOf(receipt.toString(),review.toString())).use { row ->
            check(row.moveToFirst()) { "A matching active consolidation receipt is required." }
            check(row.getString(8)=="RETAINED") { "Restore the offline copy in Duplicate decisions before undoing." }
            val keeper=row.getInt(0)
            val first=current(row.getInt(1))
            val second=current(row.getInt(2))
            check(revision(first.id,first.source,second.id,second.source)==row.getString(3)) { "Original revision changed." }
            val owner=if(first.id==keeper)first else second
            check(owner.personalTags==row.getString(5) && owner.favorite==(row.getInt(7)!=0)) {
                "The survivor has later label or favourite changes. Nothing overwritten."
            }
            db.rawQuery("SELECT collection_id,ordinal,added_ms FROM fusion_duplicate_memberships WHERE receipt_id=?",
                arrayOf(receipt.toString())).use { memberships ->
                while(memberships.moveToNext()){
                    val id=memberships.getString(0)
                    check(owner.memberships.any{it.id==id && it.ordinal==memberships.getLong(1) && it.added==memberships.getLong(2)}) {
                        "Collection membership changed. Nothing overwritten."
                    }
                    check(db.delete("fusion_collection_images","image_id=? AND collection_id=?",arrayOf(keeper.toString(),id))==1)
                }
            }
            check(db.update("images",ContentValues().apply {
                put("tags_text",row.getString(4));put("favorite",row.getInt(6))
            },"image_id=?",arrayOf(keeper.toString()))==1)
            db.execSQL("UPDATE fusion_duplicate_receipts SET undone_ms=? WHERE receipt_id=?",arrayOf(System.currentTimeMillis(),receipt))
            event(db,receipt,"METADATA_RESTORED")
        }
    }
}
