package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import java.io.IOException

/**
 * Metadata-only E07 Library selection seam. Page size limits a read, not
 * the number of eligible originals. Only private, registered, exact local
 * TXT candidates enter the prospective roster. No automatic labels or
 * content observations are generated here.
 */
internal object NexusWritingLibraryCatalogue {
    private val sha=Regex("[0-9a-f]{32}:[0-9]+")
    private val wire=NexusWholeLibraryWire

    data class View internal constructor(val frontier:String,val highWater:Long)

    data class Cursor(val afterLocation:Long=0,val eligibleSoFar:Long=0) {
        init { require(afterLocation>=0 && eligibleSoFar in 0..afterLocation) }
    }

    class Page internal constructor(val next:Cursor,val exhausted:Boolean,sources:List<NexusWholeLibraryWire.Source>,
                                    val missingLocalCopies:Long) {
        val sources:List<NexusWholeLibraryWire.Source> = java.util.Collections.unmodifiableList(sources.toList())
    }

    private fun frontier(db:SQLiteDatabase):String {
        val proof=NexusCorpusProofRevision.stamp(db)
        if(!sha.matches(proof))
            throw NexusLibraryLearningApproval.Unavailable("No local Library catalogue is ready to review.")
        val relations=NexusRelationRevision.stamp(db)
        require(relations.startsWith("epoch-v1:"))
        return wire.digest((proof+"\n"+relations).toByteArray(Charsets.UTF_8))
    }

    private fun intact(db:SQLiteDatabase,view:View) {
        if(frontier(db)!=view.frontier)throw NexusLibraryLearningApproval.Unavailable(
            "Library changed during this Writing review. Reopen the current exact selection.")
    }

    fun open(c:Context,signal:CancellationSignal):View {
        signal.throwIfCanceled()
        return NexusRegistry(c.applicationContext).corpusReadDatabase().use { db ->
            val stamped=frontier(db)
            val last=db.rawQuery("SELECT COALESCE(MAX(id),0) FROM locations",null,signal).use { rows ->
                require(rows.moveToFirst());rows.getLong(0)
            }
            View(stamped,last).also { intact(db,it) }
        }
    }

    fun page(c:Context,view:View,cursor:Cursor,limit:Int,signal:CancellationSignal):Page {
        require(limit in 1..wire.PAGE_SIZE && cursor.afterLocation<=view.highWater)
        signal.throwIfCanceled()
        if(cursor.afterLocation==view.highWater)return Page(cursor,true,emptyList(),0L)
        val registry=NexusRegistry(c.applicationContext)
        return registry.corpusReadDatabase().use { db ->
            intact(db,view)
            val found=ArrayList<NexusWholeLibraryWire.Source>(limit)
            var visited=0
            var omitted=0L
            var after=cursor.afterLocation
            var ordinal=cursor.eligibleSoFar
            val sql="""
                SELECT l.id,l.sha256,l.display_name,o.mime,l.source_kind,l.account_key,o.byte_length
                FROM locations l JOIN originals o ON o.sha256=l.sha256
                WHERE l.id>CAST(? AS INTEGER) AND l.id<=CAST(? AS INTEGER)
                  AND o.mime='text/plain' AND o.byte_length>=CAST(? AS INTEGER)
                  AND l.source_kind<>'cloud-verified' AND l.source_kind NOT LIKE 'nexus-%'
                  AND NOT EXISTS(SELECT 1 FROM publication_staging s WHERE s.sha256=l.sha256)
                  AND NOT EXISTS(SELECT 1 FROM local_evictions e WHERE e.sha256=l.sha256)
                  AND NOT EXISTS(SELECT 1 FROM content_relations x WHERE x.output_sha=l.sha256)
                  AND NOT EXISTS(SELECT 1 FROM locations prior WHERE prior.sha256=l.sha256 AND prior.id<l.id
                    AND prior.source_kind<>'cloud-verified' AND prior.source_kind NOT LIKE 'nexus-%')
                ORDER BY l.id LIMIT ?
            """.trimIndent()
            db.rawQuery(sql,arrayOf(cursor.afterLocation.toString(),view.highWater.toString(),
                NexusWritingLibraryAuthority.MIN_ORIGINAL_BYTES.toString(),limit.toString()),signal).use { rows ->
                while(rows.moveToNext()) {
                    signal.throwIfCanceled()
                    val original=NexusRegistry.Item(rows.getLong(0),rows.getString(1),rows.getString(2),
                        rows.getString(3),rows.getString(4),rows.getString(5),rows.getLong(6))
                    require(original.locationId>after)
                    after=original.locationId
                    visited++
                    try { registry.original(original) }
                    catch(_:IOException) {
                        omitted++
                        continue
                    }
                    val label=original.displayName.map { if(it.isISOControl()) ' ' else it }.joinToString("").trim()
                        .ifEmpty { "Library text original" }
                    ordinal=Math.addExact(ordinal,1L)
                    found.add(NexusWholeLibraryWire.Source(ordinal,NexusLibraryLearningApproval.Pin.capture(original),label))
                }
            }
            intact(db,view)
            val done=visited<limit || after==view.highWater
            Page(Cursor(if(done)view.highWater else after,ordinal),done,found,omitted)
        }
    }
}
