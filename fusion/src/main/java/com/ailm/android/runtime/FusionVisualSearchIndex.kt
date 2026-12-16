package com.ailm.android.runtime

import android.database.sqlite.SQLiteDatabase
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Compact visual descriptor derived exclusively from the existing WD encoder. */
internal object FusionVisualSimilarity {
    fun quantize(raw: FloatArray): ByteArray? {
        val normalized = FusionVisualLinearMath.normalise(raw) ?: return null
        val scale = normalized.maxOf { abs(it) }
        if (scale <= 0f) return null
        return ByteArray(normalized.size) {
            val value = normalized[it] / scale * 127f
            val magnitude = abs(value).roundToInt().coerceIn(0,127)
            (if(value < 0f) -magnitude else magnitude).toByte()
        }
    }

    fun normSquared(a: ByteArray): Int = a.sumOf { it.toInt() * it.toInt() }

    fun score(a: ByteArray, b: ByteArray, an: Int = normSquared(a)): Double? {
        if (a.size != FusionVisualLinearMath.FEATURE_WIDTH || b.size != a.size || an <= 0) return null
        var dot = 0
        var bn = 0
        for (i in a.indices) {
            val x = a[i].toInt()
            val y = b[i].toInt()
            dot += x * y
            bn += y * y
        }
        if (bn == 0) return null
        return (dot / sqrt(an.toDouble() * bn)).coerceIn(-1.0,1.0)
    }
}

/** Stable continuation is scoped to a comparison and its access snapshot.
 * For equal cosine, smaller image ID ranks first. No offset truncation. */
data class NexusVisualCursor(val stamp:String,val key:String,val id:Int,val score:Double?,
                             val reverse:Boolean,val start:Int)
data class NexusVisualItem(val id:Int,val name:String,val mime:String,
                           val source:StandaloneRuntime.NexusRatingSource,val score:Double?)
data class NexusVisualPage(val reference:NexusVisualItem?,val items:List<NexusVisualItem>,
                           val compared:Int?,val first:Int,val previous:NexusVisualCursor?,
                           val next:NexusVisualCursor?,val stamp:String)

internal class FusionVisualSearchIndex(private val db: SQLiteDatabase) {
    data class Match(val imageId: Int, val score: Double)
    data class Result(val indexed: Boolean, val compared: Int, val matches: List<Match>)
    /** Bounded heap, including backwards pages. A score alone is not a
     * valid cursor: identical vectors often share exactly the same cosine. */
    internal class Window(limit:Int,cursor:NexusVisualCursor?) {
        private val count=limit.coerceIn(1,100)
        private val ascending=compareBy<Match>{it.score}.thenByDescending{it.imageId}
        private val order=if(cursor?.reverse==true)ascending.reversed() else ascending
        private val boundary=cursor?.let{Match(it.id,requireNotNull(it.score))}
        private val best=PriorityQueue(count,order)
        fun offer(match:Match) {
            if(boundary!=null && order.compare(match,boundary)>=0)return
            if(best.size<count)best.add(match)
            else if(order.compare(match,best.peek())>0){best.poll();best.add(match)}
        }
        fun rows()=best.toList().sortedWith(ascending.reversed())
    }
    private val eligible="""FROM fusion_visual_search_index s
            JOIN fusion_image_fingerprints f ON f.image_id=s.image_id AND f.sha256=s.source_hash
            JOIN images i ON i.image_id=s.image_id
            WHERE i.active=1 AND i.filename NOT LIKE '.%' AND ${FusionArtworkOrder.currentFingerprint}
              AND length(s.feature)=${FusionVisualLinearMath.FEATURE_WIDTH} AND length(s.source_hash)=64
              AND length(s.encoder_hash)>0 AND ${NexusArtworkCatalogStore.VISUAL_BINDING}
              AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}""".trimIndent()
    fun store(imageId: Int, source: String, encoder: String, raw: FloatArray) {
        val feature = FusionVisualSimilarity.quantize(raw) ?: return
        // Fingerprint validation and insert occur in the same SQL statement.
        db.execSQL("""INSERT OR REPLACE INTO fusion_visual_search_index
            (image_id,source_hash,encoder_hash,feature,updated_ms)
            SELECT f.image_id,f.sha256,?,?,? FROM fusion_image_fingerprints f JOIN images i ON i.image_id=f.image_id
            WHERE f.image_id=? AND f.sha256=? AND i.active=1 AND ${FusionArtworkOrder.currentFingerprint}
              AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}""".trimIndent(),
            arrayOf(encoder, feature, System.currentTimeMillis(), imageId, source))
    }

    /** Recover still-valid whole-image vectors from the old training cache,
     * without requesting additional inference or changing its eviction policy. */
    fun recoverCached() {
        var after=0
        while(!Thread.currentThread().isInterrupted){
            val next=recoverCachedPage(after) ?: break
            if(next<=after)break
            after=next
        }
    }
    private fun recoverCachedPage(after:Int):Int? {
        val rows = mutableListOf<Triple<Int, Pair<String,String>, ByteArray>>()
        db.rawQuery("""SELECT c.image_id,c.source_hash,c.encoder_hash,c.feature
            FROM fusion_visual_feature_cache c
            JOIN fusion_image_fingerprints f ON f.image_id=c.image_id AND f.sha256=c.source_hash
            LEFT JOIN fusion_visual_search_index s ON s.image_id=c.image_id
            JOIN images i ON i.image_id=c.image_id
            WHERE i.active=1 AND i.filename NOT LIKE '.%' AND ${FusionArtworkOrder.currentFingerprint}
              AND ${NexusArtworkCatalogStore.VISUAL_BINDING} AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}
              AND c.subject_index=-1 AND s.image_id IS NULL AND c.image_id>?
            ORDER BY c.image_id LIMIT 2048""".trimIndent(),arrayOf(after.toString())).use { cur ->
            while(cur.moveToNext()) rows += Triple(cur.getInt(0),
                cur.getString(1) to cur.getString(2),cur.getBlob(3))
        }
        if(rows.isEmpty())return null
        db.beginTransactionNonExclusive()
        try {
            for ((id, hashes, bytes) in rows) {
                if(bytes.size != FusionVisualLinearMath.FEATURE_WIDTH*4)continue
                val buffer=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val raw=FloatArray(FusionVisualLinearMath.FEATURE_WIDTH){buffer.float}
                store(id, hashes.first, hashes.second, raw)
            }
            db.setTransactionSuccessful()
        } finally {db.endTransaction()}
        return rows.last().first
    }

    /** Stream only same-encoder, active, fingerprint-consistent records.
     * Memory is bounded by the requested result count; no fake fallback. */
    fun similar(imageId:Int, limit:Int, cursor:NexusVisualCursor?=null):Result {
        var encoder:String?=null
        var query:ByteArray?=null
        val join=eligible
        db.rawQuery("SELECT s.encoder_hash,s.feature "+join+" AND s.image_id=?",arrayOf(imageId.toString())).use {
            if(it.moveToFirst()){encoder=it.getString(0);query=it.getBlob(1)}
        }
        val model=encoder?:return Result(false,0,emptyList())
        val vector=query?:return Result(false,0,emptyList())
        val norm=FusionVisualSimilarity.normSquared(vector)
        if(vector.size!=FusionVisualLinearMath.FEATURE_WIDTH||norm==0)return Result(false,0,emptyList())
        val window=Window(limit,cursor)
        var compared=0
        db.rawQuery("SELECT s.image_id,s.feature "+join+" AND s.encoder_hash=? AND s.image_id<>?",
            arrayOf(model,imageId.toString())).use {cur->
            while(cur.moveToNext()){
                if(Thread.currentThread().isInterrupted)throw InterruptedException("Visual search interrupted")
                val score=FusionVisualSimilarity.score(vector,cur.getBlob(1),norm)?:continue
                compared++
                window.offer(Match(cur.getInt(0),score))
            }
        }
        return Result(true,compared,window.rows())
    }

    /** SQLite lower() is ASCII only. Scan bounded keyset chunks from the
     * selected edge, folding actual eligible filenames before the page cut.
     * No OFFSET, wildcard interpretation, or all-catalogue list. */
    internal fun filenameIds(filename:String,edge:Int,backwards:Boolean,count:Int):List<Int>{
        require(count in 1..101)
        val needle=FusionSmartCollections.foldOption(filename)
        val direction=if(backwards)"<" else ">"
        val sort=if(backwards)"DESC" else "ASC"
        val batch=if(needle.isEmpty())count else 256
        val result=ArrayList<Int>(count)
        var after=edge
        while(result.size<count){
            if(Thread.currentThread().isInterrupted)throw InterruptedException("Visual search interrupted")
            var seen=0
            db.rawQuery("SELECT s.image_id,i.filename "+eligible+
                " AND s.image_id $direction ? ORDER BY s.image_id $sort LIMIT ?",
                arrayOf(after.toString(),batch.toString())).use{row->
                while(result.size<count && row.moveToNext()){
                    after=row.getInt(0)
                    seen++
                    if(needle.isEmpty() || FusionSmartCollections.foldOption(row.getString(1)).contains(needle))
                        result.add(after)
                }
            }
            if(seen<batch)break
        }
        return result
    }

    fun page(imageId:Int?,filename:String,cursor:NexusVisualCursor?,
             expected:StandaloneRuntime.NexusRatingSource?):NexusVisualPage {
        require(filename.length<=180 && (imageId==null || filename.isEmpty()))
        val key=if(imageId==null)"filename:"+filename else "image:"+imageId
        if(cursor==null)recoverCached()
        if(Thread.currentThread().isInterrupted)throw InterruptedException()
        val stamp=FusionCollectionRevision.stamp(db)
        val changed="Artwork, analysis or access changed. Refresh this search."
        require(cursor==null || cursor.stamp==stamp && cursor.key==key) { changed }
        val limit=30
        val first=cursor?.start?:0
        fun item(id:Int,score:Double?):NexusVisualItem {
            val source=checkNotNull(StandaloneRuntime.nexusRatingSource(id)){changed}
            return db.rawQuery("SELECT i.filename,i.mime_type,s.source_hash "+eligible+
                " AND i.image_id=?",arrayOf(id.toString())).use { c ->
                check(c.moveToFirst() && source.sha256==c.getString(2)){changed}
                NexusVisualItem(id,c.getString(0),c.getString(1).orEmpty().ifBlank{"image/*"},source,score)
            }
        }
        val reference=imageId?.let { id ->
            val current=StandaloneRuntime.nexusRatingSource(id)
            check(current!=null && (expected==null || current==expected)){changed}
            check(db.rawQuery("SELECT 1 "+eligible+" AND i.image_id=?",arrayOf(id.toString())).use {
                it.moveToFirst()
            }){"Analyse this image first to create a compatible whole-image descriptor."}
            item(id,null)
        }
        var compared:Int?=null
        val items:List<NexusVisualItem>
        val more:Boolean
        if(imageId!=null){
            val result=similar(imageId,limit,cursor)
            check(result.indexed){"No usable whole-image descriptor. Analyse this image again."}
            compared=result.compared
            items=result.matches.map { item(it.imageId,it.score) }
            more=first+items.size<result.compared
        } else {
            val backwards=cursor?.reverse==true
            val ids=filenameIds(filename,cursor?.id?:0,backwards,limit+1)
            more=backwards||ids.size>limit
            items=ids.take(limit).let{if(backwards)it.reversed() else it}.map{item(it,null)}
        }
        check(stamp==FusionCollectionRevision.stamp(db)){changed}
        fun anchor(row:NexusVisualItem,reverse:Boolean)=NexusVisualCursor(stamp,key,row.id,row.score,reverse,
            if(reverse)(first-limit).coerceAtLeast(0) else Math.addExact(first,items.size))
        return NexusVisualPage(reference,items,compared,first,
            if(first>0 && items.isNotEmpty())anchor(items.first(),true) else null,
            if(more && items.isNotEmpty())anchor(items.last(),false) else null,stamp)
    }
}
