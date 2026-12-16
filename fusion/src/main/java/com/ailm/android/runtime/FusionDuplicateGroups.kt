package com.ailm.android.runtime

import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal

/** Read the existing fingerprint index, not just the current Review queue.
 * The owner can compare out-of-order imports, later copies and already
 * analysed groups. No file mutation or additional analysis while browsing. */
internal class FusionDuplicateGroups(private val db:SQLiteDatabase) {
    data class Group(val sha:String,val bytes:Long,val count:Long,val name:String)
    data class Copy(val id:Int,val name:String,val source:StandaloneRuntime.NexusRatingSource)
    data class Selection(val reference:Copy,val group:Group?)
    data class Page<T>(val rows:List<T>,val previous:Boolean,val next:Boolean)

    private val eligible="""FROM fusion_image_fingerprints f JOIN images i ON i.image_id=f.image_id
        LEFT JOIN nexus_artwork_catalog_bindings b ON b.image_id=i.image_id
        WHERE i.active=1 AND i.uri LIKE 'content://%' AND i.filename NOT LIKE '.%'
          AND f.sha256 NOT GLOB '*[^0-9a-f]*' AND ${FusionArtworkOrder.currentFingerprint}
          AND ${NexusArtworkCatalogStore.VISUAL_BINDING} AND ${NexusArtworkCatalogStore.ELIGIBLE_SCOPE}"""

    private fun <T> page(rows:List<T>,anchored:Boolean,back:Boolean):Page<T>{
        val result=rows.take(20)
        val extra=rows.size>20
        return if(back)Page(result.asReversed(),extra,anchored)
               else Page(result,anchored,extra)
    }

    /** Match a name on any copy, but count the entire authorised group.
     * A same-hash group with contradictory byte counts is not advertised. */
    fun groups(query:String,edge:String?,back:Boolean,signal:CancellationSignal):Page<Group>{
        require(query.length<=160 && (!back || edge!=null))
        require(edge==null || edge.matches(Regex("[a-f0-9]{64}")))
        val stamp=FusionCollectionRevision.stamp(db)
        val args=mutableListOf<String>()
        val anchor=if(edge==null)"" else {
            args.add(edge)
            if(back)" AND f.sha256<?" else " AND f.sha256>?"
        }
        val name=if(query.isBlank())"" else {
            args.add(FusionSmartCollections.foldOption(query.trim()))
            " AND max(instr(nexus_collection_fold(i.filename),?))>0"
        }
        val order=if(back)"DESC" else "ASC"
        val rows=db.rawQuery("""SELECT f.sha256,min(f.source_size_bytes),count(*),min(i.filename)
            $eligible $anchor GROUP BY f.sha256 HAVING count(*)>1
            AND min(f.source_size_bytes)=max(f.source_size_bytes) $name
            ORDER BY f.sha256 $order LIMIT 21""",args.toTypedArray(),signal).use{r->buildList{
            while(r.moveToNext())add(Group(r.getString(0),r.getLong(1),r.getLong(2),r.getString(3)))
        }}
        check(stamp==FusionCollectionRevision.stamp(db))
        return page(rows,edge!=null,back)
    }

    private val copies="""SELECT i.image_id,i.filename,i.uri,i.size_bytes,
        COALESCE(i.modified_at_ms,i.last_modified_ms),f.sha256,b.account,b.path,b.remote_id,b.checksum
        $eligible"""
    private fun copy(r:android.database.Cursor):Copy {
        fun number(column:Int)=if(r.isNull(column))null else r.getLong(column)
        return Copy(r.getInt(0),r.getString(1),StandaloneRuntime.NexusRatingSource(
            r.getString(2),number(3),number(4),r.getString(5),r.getString(6),
            r.getString(7),number(8),r.getString(9)))
    }

    /** Direct entry from the selected artwork. A hash match elsewhere
     * never substitutes a different copy when this location became stale. */
    fun selection(id:Int,expected:StandaloneRuntime.NexusRatingSource,signal:CancellationSignal):Selection{
        val stamp=FusionCollectionRevision.stamp(db)
        val sha=checkNotNull(expected.sha256)
        val bytes=checkNotNull(expected.bytes)
        require(id>0 && bytes>0 && sha.matches(Regex("[0-9a-f]{64}")))
        val chosen=db.rawQuery("$copies AND i.image_id=?",
            arrayOf(id.toString()),signal).use{r->
                check(r.moveToFirst())
                copy(r).also{check(it.source==expected&&!r.moveToNext())}
            }
        val count=db.rawQuery("""SELECT count(*),min(f.source_size_bytes),max(f.source_size_bytes)
            $eligible AND f.sha256=?""",arrayOf(sha),signal).use{r->
            check(r.moveToFirst()&&r.getLong(1)==bytes&&r.getLong(2)==bytes)
            r.getLong(0)
        }
        check(stamp==FusionCollectionRevision.stamp(db))
        return Selection(chosen,if(count>1L)Group(sha,bytes,count,chosen.name) else null)
    }

    fun members(group:Group,edge:Int?,back:Boolean,signal:CancellationSignal,reference:Copy?=null):Page<Copy>{
        require(!back || edge!=null)
        val stamp=FusionCollectionRevision.stamp(db)
        val args=mutableListOf(group.sha,group.bytes.toString())
        val except=if(reference!=null){
            require(reference.source.sha256==group.sha&&reference.source.bytes==group.bytes)
            args.add(reference.id.toString())
            " AND i.image_id<>?"
        }else ""
        val anchor=if(edge==null)"" else {
            args.add(edge.toString())
            if(back)" AND i.image_id<?" else " AND i.image_id>?"
        }
        val order=if(back)"DESC" else "ASC"
        val rows=db.rawQuery("""$copies AND f.sha256=? AND f.source_size_bytes=? $except $anchor
            ORDER BY i.image_id $order LIMIT 21""",args.toTypedArray(),signal).use{r->buildList{
            while(r.moveToNext())add(copy(r))
        }}
        check(stamp==FusionCollectionRevision.stamp(db))
        return page(rows,edge!=null,back)
    }
}
