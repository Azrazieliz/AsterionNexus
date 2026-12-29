package com.asterion.nexus

import android.database.sqlite.SQLiteDatabase
import android.os.CancellationSignal
import com.openlocal.office.core.FgFilenameSearch

/** The denominator is eligible Library content, not translation jobs or
 * existing index rows. One content-addressed book can have many aliases.
 * A missing bound copy is a visible gap, never a request to substitute one. */
internal object NexusBookCoverage {
    enum class Filter(val where:String){
        ALL("1"),
        GAPS("status NOT IN ('complete','queued','running','preparing')"),
        NOT_QUEUED("status='not_queued'"),
        ACTIVE("status IN ('queued','running','preparing')")
    }
    data class Source(val key:Long,val sha:String,val location:Long,val title:String,
        val mime:String,val kind:String,val account:String,val length:Long,
        val state:String,val done:Int,val total:Int){
        fun resolve(registry:NexusRegistry):NexusRegistry.Item {
            val item=checkNotNull(registry.findLocation(location,sha)){"The indexed copy is no longer available."}
            check(item.displayName==title && item.mime==mime && item.sourceKind==kind &&
                item.accountKey==account && item.length==length && NexusBookIndex.supported(mime)){
                "The book changed. Refresh the private index."
            }
            return item
        }
        fun label():String{
            val text=when(state){
                "complete"->"Native text indexed"
                "partial"->"Partial text or unvalidated OCR"
                "queued"->"Index queued"
                "running"->"Indexing"
                "preparing"->"Preparing phrase search"
                "not_queued"->"Not queued"
                "missing"->"Original location unavailable"
                "ambiguous"->"Choose an exact original in Library"
                "waiting_remote"->"Waiting for original"
                "blocked_ocr"->"OCR unavailable"
                "unsupported"->"Unsupported layout"
                else->"Index needs attention"
            }
            return text+when{
                state=="running"&&total>0->" · "+done+" / "+total+" processed"
                state=="complete"->" · "+total+" sections"
                else->""
            }
        }
    }
    data class Totals(val all:Long,val ready:Long,val partial:Long,val active:Long,val missing:Long){
        val other get()=all-ready-partial-active-missing
        fun label()="Eligible Library books · "+all+" distinct editions\n"+
            ready+" native text · "+partial+" partial or OCR · "+active+" in progress\n"+
            missing+" not queued · "+other+" need attention"
    }
    data class Page(val rows:List<Source>,val newer:Boolean,val older:Boolean,val totals:Totals?)

    // The FTS join checks actual searchable projections, not just ledger
    // counters. No chapter bodies, excerpts or private queries leave SQLite.
    private const val INVENTORY="""SELECT o.rowid AS ordinal,o.sha256 AS sha,l.id AS location,
        l.display_name AS title,o.mime AS mime,l.source_kind AS kind,l.account_key AS account,
        o.byte_length AS bytes,b.next_chapter AS done,b.chapter_count AS total,
        CASE WHEN l.id IS NULL AND b.source_location IS NOT NULL THEN 'missing'
             WHEN l.id IS NULL THEN 'ambiguous'
             WHEN b.sha IS NULL THEN 'not_queued'
             WHEN b.state<>'complete' THEN b.state
             WHEN b.chapter_count<=0 OR b.next_chapter<>b.chapter_count OR b.chapter_count<>(
                 SELECT COUNT(*) FROM chapters c JOIN book_text ON book_text.docid=c.rowid
                 WHERE c.sha=b.sha AND c.chapter>=0 AND c.chapter<b.chapter_count
                   AND ((c.coverage='native_text' AND c.characters>0) OR
                    (c.coverage='certified_rendered_text' AND c.source_method='certified_comic_ocr' AND c.characters>=0) OR
                    (c.source_method='native_projection_v1' AND c.coverage IN ('native_text','empty')))) THEN 'partial'
             WHEN EXISTS(SELECT 1 FROM chapters c WHERE c.sha=b.sha AND c.cjk_ready=0)
               OR EXISTS(SELECT 1 FROM chapters c JOIN book_plain_pending p ON p.right_id=c.rowid
                       WHERE c.sha=b.sha) THEN 'preparing'
             ELSE 'complete' END AS status
        FROM registry.originals o LEFT JOIN books b ON b.sha=o.sha256
        LEFT JOIN registry.locations l ON l.sha256=o.sha256 AND l.id=COALESCE(b.source_location,
            (SELECT CASE WHEN b.sha IS NULL OR COUNT(*)=1 THEN MIN(a.id)
               WHEN SUM(a.display_name=b.title)=1 THEN MIN(CASE WHEN a.display_name=b.title THEN a.id END) END
             FROM registry.locations a WHERE a.sha256=o.sha256))
        WHERE (lower(o.mime) IN ('application/pdf','text/plain','application/epub+zip',
              'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
              'application/vnd.comicbook+zip','application/x-cbz','application/vnd.comicbook-rar','application/x-cbr')
              OR (lower(o.mime) IN ('application/zip','application/x-zip-compressed') AND b.sha IS NOT NULL))
          AND EXISTS(SELECT 1 FROM registry.locations x WHERE x.sha256=o.sha256)"""

    private fun totals(db:SQLiteDatabase,signal:CancellationSignal):Totals{
        var all=0L;var ready=0L;var partial=0L;var active=0L;var missing=0L
        db.rawQuery("SELECT status,COUNT(*) FROM ("+INVENTORY+") GROUP BY status",null,signal).use{c->
            while(c.moveToNext()){
                val count=c.getLong(1)
                all+=count
                when(c.getString(0)){
                    "complete"->ready+=count
                    "partial"->partial+=count
                    "queued","running","preparing"->active+=count
                    "not_queued"->missing+=count
                }
            }
        }
        return Totals(all,ready,partial,active,missing)
    }

    fun page(db:SQLiteDatabase,filter:Filter,query:String,boundary:Long,newer:Boolean,
             limit:Int,signal:CancellationSignal):Page{
        require(limit in 1..64 && boundary>=0L && query.length<=256)
        val direction=if(newer)"ASC" else "DESC"
        val args=ArrayList<String>()
        val seek=if(boundary==0L)"" else{
            args.add(boundary.toString())
            if(newer)" AND o.rowid>?" else " AND o.rowid<?"
        }
        val title=if(query.isBlank())"" else " AND l.id IS NOT NULL AND "+FgFilenameSearch.Field.REGISTERED.match(query,args)
        val rows=ArrayList<Source>()
        val sql="SELECT * FROM ("+INVENTORY+seek+title+") WHERE "+filter.where+
            " ORDER BY ordinal "+direction+" LIMIT "+(limit+1)
        db.rawQuery(sql,args.toTypedArray(),signal).use{c->
            while(c.moveToNext())rows.add(Source(c.getLong(0),c.getString(1),c.getLong(2),
                c.getString(3)?:"Index source unavailable",c.getString(4),c.getString(5).orEmpty(),
                c.getString(6).orEmpty(),c.getLong(7),c.getString(10),c.getInt(8),c.getInt(9)))
        }
        val visible=rows.take(limit)
        return Page(if(newer)visible.asReversed() else visible,
            if(newer)rows.size>limit else boundary!=0L,if(newer)boundary!=0L else rows.size>limit,
            if(boundary==0L)totals(db,signal) else null)
    }
}
