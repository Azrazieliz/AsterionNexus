package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import java.security.MessageDigest

/** Reads one linked edition and one aligned passage at a time. A decision
 * never changes the original bytes, the previous draft, or the engine's
 * technical result. Acceptance covers the exact captured wording only. */
internal class NexusProseDecisions(context: Context, private val selected: Uri,
                                  private val pdfPage: Int = -1, private val chapter: String? = null,
                                  private val plainPage: TextPage? = null,
                                  private val wordPage: NexusDocxEdition.Block? = null) {
    data class TextPage(val number:Int,val count:Int,val direct:LongArray?,val indexLocation:Long)
    data class ReaderTarget(val item:NexusRegistry.Item,val chapter:String?=null,val pdfPage:Int=-1,
                            val textStart:Long=-1L,val word:NexusDocxEdition.Block?=null)
    private val app = context.applicationContext
    private val registry = NexusRegistry(app)
    private val lore = NexusLoreStore(app)
    private val sha = requireNotNull(selected.lastPathSegment)

    data class Edition(
        val row: Long, val run: String, val draft: String, val source: String, val revision: String,
        val language: String, val mime: String, val policy: String, val parts: Int,
        val total: Long, val created: Long, val approved:Boolean=false,val currentDraft:Boolean=false,
        val sourceLocation:Long=0L,val draftLocation:Long=0L
    )

    data class Pairing(val original: NexusRegistry.Item, val draft: NexusRegistry.Item)
    data class Passage(
        val part: Int, val sequence: Int, val member: String, val key: String,
        val original: String, val english: String, val pending: String?, val decision: String,
        val paragraph: NexusTextBlocks.Span? = null,val word:NexusDocxEdition.Block?=null
    )
    data class PdfSource(val part:Int,val method:String,val lines:Int,val confidence:Double?,
                         val noText:Boolean,val width:Int,val height:Int,val passages:Int)
    data class PdfBridge(val edition:Edition,val books:Pairing,val source:PdfSource)
    data class Page(
        val edition: Edition, val books: Pairing, val passage: Passage, val current: Boolean,
        val policyMatches: Boolean, val latestEvent: Long, val epoch: Long,
        val accepted: Boolean, val reviewed: Long, val pdf:PdfSource?=null,
        val comparison:NexusProseContext.Evidence?=null, val ownerProvided:Boolean=false
    ) {
        val hasChanges get() = !edition.revision.endsWith(":passages-v1:"+edition.language+":"+epoch)
        val canReview get() = current && !accepted && policyMatches
        val canAccept get() = canReview && !hasChanges && reviewed == edition.total && reviewed > 0
    }
    enum class Move { FIRST, PREVIOUS, NEXT, HERE, UNREVIEWED, READER }
    enum class Action { REVIEW, FLAG, CORRECT, REBUILD, ACCEPT, REOPEN }

    private fun <T> useDb(block: (SQLiteDatabase) -> T): T =
        NexusTranslationQueue.DB(app).use { helper -> block(helper.writableDatabase) }

    private fun <T> write(block: (SQLiteDatabase) -> T): T = useDb { db ->
        db.beginTransactionNonExclusive()
        try {
            block(db).also { db.setTransactionSuccessful() }
        } finally { db.endTransaction() }
    }

    fun history(before: Long = Long.MAX_VALUE): List<Edition> = useDb { db ->
        NexusTranslationCopies.selected(app, selected)
        db.rawQuery("""SELECT e.rowid,e.run,e.draft,e.source_sha,e.revision,e.language,e.mime,
            e.policy,e.parts,e.passages,e.created,
            (SELECT d.decision FROM prose_decisions d WHERE d.run=e.run AND d.draft=e.draft
             AND d.address='' ORDER BY d.id DESC LIMIT 1),
            EXISTS(SELECT 1 FROM jobs j WHERE j.sha=e.source_sha AND j.output=e.draft
             AND j.model=e.revision AND j.language=e.language AND j.state='draft_verified'
             AND j.next=j.total AND j.total=e.parts),
            l.source_location,l.draft_location
            FROM prose_editions e LEFT JOIN translation_locations l
            ON l.source_sha=e.source_sha AND l.revision=e.revision AND l.draft=e.draft WHERE (e.draft=? OR e.source_sha=?) AND e.rowid<?
            ORDER BY e.rowid DESC LIMIT 13""",
            arrayOf(sha, sha, before.toString())).use { c ->
            buildList { while (c.moveToNext()) add(Edition(c.getLong(0),c.getString(1),c.getString(2),
                c.getString(3),c.getString(4),c.getString(5),c.getString(6),c.getString(7),
                c.getInt(8),c.getLong(9),c.getLong(10),c.getString(11)=="accepted",c.getInt(12)==1,c.getLong(13),c.getLong(14))) }
        }
    }

    data class SourceActions(val language: String, val state: String, val updated: Long,
                             val epoch: Long, val hasWording: Boolean,val location:Long,
                             val request:NexusProseWording.Request?=null)

    private fun source(db: SQLiteDatabase): SourceActions? {
        val item = NexusTranslationCopies.selected(app,selected)
        if (NexusComicEdition.supports(item.mime) || registry.hasTranslationSource(sha)) return null
        return db.rawQuery("""SELECT language,state,updated,model FROM jobs WHERE sha=? AND
            language IN ('ja','ko') AND state NOT IN ('queued','running','paused','cancelled')
            AND (source_location IS NULL OR source_location=?)""",arrayOf(sha,item.locationId.toString())).use { c ->
            if (!c.moveToFirst()) null else {
                val language = c.getString(0)
                val epoch = NexusProseReview.epoch(db,sha,language)
                val wording = epoch>0 && db.rawQuery("""SELECT 1 FROM prose_edits t WHERE
                    t.source_sha=? AND t.language=? AND t.english<>'' AND t.id=(SELECT MAX(x.id)
                    FROM prose_edits x WHERE x.source_sha=t.source_sha AND x.language=t.language AND
                    x.address=t.address) LIMIT 1""",arrayOf(sha,language)).use { it.moveToFirst() }
                val request=if(c.getString(1)!="wording_review")null else {
                    val model=checkNotNull(c.getString(3))
                    val run=NexusProseReview.run(sha,model)
                    val issue=checkNotNull(NexusProseWording.read(db,run)){"Missing passage evidence."}
                    NexusProseWording.checkOccurrence(issue,sha,language,model,issue.part,issue.member,issue.sequence,issue.original)
                    val memory=lore.snapshot(sha)
                    if(!model.contains(":lore-v1:"+memory.policy+":") ||
                        !model.endsWith(":passages-v1:$language:$epoch"))null else {
                        val prior=NexusProseContext.prior(db,run,sha,language,model,issue.part,issue.member,issue.sequence)
                        NexusProseWording.Request(issue,model,item.locationId,memory.policy,
                            NexusLorePolicy.required(issue.original,memory.terms),prior)
                    }
                }
                SourceActions(language,c.getString(1),c.getLong(2),epoch,wording,item.locationId,request)
            }
        }
    }

    fun source(): SourceActions? = useDb { source(it) }

    fun answer(expected:SourceActions,english:String,stop:()->Boolean) {
        val request=checkNotNull(expected.request)
        val original=NexusTranslationCopies.selected(app,selected)
        check(original.locationId==request.location && original.sha256==sha)
        if(stop())throw InterruptedException()
        if(selected.getQueryParameter("localPin")=="1")check(registry.verifyOriginal(original))
        else NexusCloudRetention.requireProcessingSource(app,original)
        if(stop())throw InterruptedException()
        write { db ->
            check(source(db)==expected){"The passage, wording rules or selected original changed. Reopen it."}
            NexusProseWording.respond(db,request,sha,expected.language,expected.updated,english,lore.snapshot(sha))
            NexusTranslationCopies.retain(db,sha,expected.location)
            if(stop())throw InterruptedException()
        }
        NexusTranslationQueue(app).schedule()
    }

    /** Explicit recovery for legacy unaligned drafts or a glossary/engine
     * change that no longer admits a correction at its original address.
     * Withdrawal records a tombstone per live address, never deletes history. */
    fun regenerate(expected: SourceActions, withdraw: Boolean) {
        write { db ->
            check(source(db)==expected) { "Translation changed. Reopen the original." }
            val now = System.currentTimeMillis()
            if (withdraw) {
                check(expected.hasWording)
                db.execSQL("""INSERT INTO prose_edits(source_sha,language,parent,revision,address,original,english,created)
                    SELECT t.source_sha,t.language,t.parent,t.revision,t.address,t.original,'',?
                    FROM prose_edits t WHERE t.source_sha=? AND t.language=? AND t.english<>''
                    AND t.id=(SELECT MAX(x.id) FROM prose_edits x WHERE x.source_sha=t.source_sha
                    AND x.language=t.language AND x.address=t.address)""",arrayOf(now,sha,expected.language))
            }
            check(db.update("jobs",ContentValues().apply {
                put("state","queued");put("next",0);put("total",0);put("updated",now)
                putNull("error");putNull("output");putNull("model");putNull("run_token")
            },"sha=? AND state=? AND updated=?",arrayOf(sha,expected.state,expected.updated.toString()))==1)
            NexusTranslationCopies.retain(db,sha,expected.location)
        }
        NexusTranslationQueue(app).schedule()
    }

    /** Never use an equivalent location in place of the user's selected row. */
    private fun resolve(e: Edition, expected: Pairing? = null): Pairing {
        check(sha == e.source || sha == e.draft)
        check(e.run == NexusProseReview.run(e.source, e.revision) && e.source != e.draft &&
            registry.translationSourceMatches(e.draft,e.source,e.revision)) {
            "The source link no longer matches this edition."
        }
        fun item(id: String, old: NexusRegistry.Item?): NexusRegistry.Item {
            val bound=(if(id==e.source)e.sourceLocation else e.draftLocation).takeIf{it>0}
            val row = when {
                sha == id -> NexusTranslationCopies.selected(app,selected)
                old != null -> registry.findLocation(old.locationId,id)
                bound!=null -> registry.findLocation(bound,id)
                else -> NexusTranslationCopies.resolve(registry,id,0L)
            }
            check(row != null && row.sha256 == id && (old == null || old.locationId == row.locationId) &&
                (bound==null || bound==row.locationId)) {
                "Restore access to the selected Library copy before reviewing."
            }
            return row
        }
        return Pairing(item(e.source,expected?.original),item(e.draft,expected?.draft))
    }

    private fun latest(db: SQLiteDatabase, e: Edition): Long =
        db.rawQuery("SELECT COALESCE(MAX(id),0) FROM prose_decisions WHERE run=? AND draft=?",
            arrayOf(e.run,e.draft)).use { it.moveToFirst(); it.getLong(0) }

    private fun current(db: SQLiteDatabase, e: Edition): Boolean =
        db.rawQuery("""SELECT 1 FROM jobs WHERE sha=? AND output=? AND model=? AND language=?
            AND state='draft_verified' AND next=total AND total=? AND COALESCE(source_location,0)=CAST(? AS INTEGER)""",
            arrayOf(e.source,e.draft,e.revision,e.language,e.parts.toString(),e.sourceLocation.toString())).use { it.moveToFirst() }

    private fun accepted(db: SQLiteDatabase, e: Edition): Boolean =
        db.rawQuery("SELECT decision FROM prose_decisions WHERE run=? AND draft=? AND address='' ORDER BY id DESC LIMIT 1",
            arrayOf(e.run,e.draft)).use { it.moveToFirst() && it.getString(0)=="accepted" }

    private fun reviewed(db: SQLiteDatabase, e: Edition): Long =
        db.rawQuery("""SELECT COUNT(*),COALESCE(SUM(CASE WHEN d.decision='reviewed' THEN 1 ELSE 0 END),0)
            FROM prose_segments s LEFT JOIN prose_decisions d ON d.id=(SELECT MAX(p.id) FROM prose_decisions p
            WHERE p.run=s.run AND p.draft=? AND p.address=s.address) WHERE s.run=?""",
            arrayOf(e.draft,e.run)).use { c ->
            check(c.moveToFirst() && c.getLong(0)==e.total && e.total>0) { "Passage evidence is incomplete." }
            c.getLong(1)
        }

    private fun passage(db: SQLiteDatabase, e: Edition, old: Passage?, step: Move): Passage? {
        val args = mutableListOf(e.draft,e.source,e.language,e.run)
        val condition = when (step) {
            Move.HERE -> { args.add(requireNotNull(old).key); "AND s.address=?" }
            Move.UNREVIEWED -> "AND COALESCE(d.decision,'')<>'reviewed'"
            Move.PREVIOUS, Move.NEXT -> {
                val relation = if (step==Move.NEXT) ">" else "<"
                requireNotNull(old)
                args.add(old.part.toString()); args.add(old.sequence.toString())
                "AND (s.part,s.sequence) $relation (?,?)"
            }
            Move.READER -> when {
                e.mime=="text/plain" && plainPage!=null -> {
                    val bounds=plainPage.direct ?: NexusBookIndex(app).completedPlainBounds(sha,plainPage.indexLocation,plainPage.count,plainPage.number)
                    if(bounds.size!=2||bounds[1]<=bounds[0])return null
                    val side=if(sha==e.source)"source" else "draft"
                    args.add(bounds[1].toString())
                    args.add(bounds[0].toString())
                    "AND t."+side+"_char<? AND t."+side+"_end>?"
                }
                e.mime=="application/pdf" -> {
                    val page=readerPdfPart(e) ?: return null
                    args.add(page.toString()); "AND s.part=?"
                }
                e.mime=="application/epub+zip" && chapter!=null -> {
                    args.add(NexusEpubReadback.member(chapter)); "AND s.member=?"
                }
                e.mime==NexusDocxEdition.MIME&&wordPage!=null -> {
                    val size=com.openlocal.office.core.RichDocxPreview.BLOCKS_PER_PAGE
                    val first=wordPage.page*size
                    args.add(NexusDocxEdition.BODY)
                    args.add(wordPage.count.toString())
                    args.add(first.toString());args.add(minOf(first+size,wordPage.count).toString())
                    "AND s.member=? AND s.word_extent=? AND s.word_block>=? AND s.word_block<?"
                }
                else -> return null
            }
            Move.FIRST -> ""
        }
        val order = if (step==Move.PREVIOUS) "DESC" else "ASC"
        // A later saved correction must stay visible even when it happens
        // to repeat a rejected suggestion from this draft's earlier epoch.
        val editionEpoch=e.revision.substringAfterLast(':').toLongOrNull() ?: -1L
        val supplied=if(e.revision.contains(NexusProseContext.MARKER+":"))
            "x.id <= $editionEpoch AND "+NexusProseWording.ANSWER_FOR_EDIT else "0"
        return db.rawQuery("""SELECT s.part,s.sequence,s.member,s.address,s.original,s.english,
            CASE WHEN $supplied THEN NULL ELSE x.english END,d.decision,
            t.source_first,t.source_after,t.source_char,t.source_end,
            t.draft_first,t.draft_after,t.draft_char,t.draft_end,s.word_block,s.word_extent FROM prose_segments s
            LEFT JOIN prose_text_offsets t ON t.run=s.run AND t.part=s.part
            LEFT JOIN prose_decisions d ON d.id=(SELECT MAX(p.id) FROM prose_decisions p
              WHERE p.run=s.run AND p.draft=? AND p.address=s.address)
            LEFT JOIN prose_edits x ON x.id=(SELECT MAX(t.id) FROM prose_edits t
              WHERE t.source_sha=? AND t.language=? AND t.address=s.address)
            WHERE s.run=? $condition ORDER BY s.part $order,s.sequence $order LIMIT 1""",
            args.toTypedArray()).use { c ->
            if (!c.moveToFirst()) null else {
                val p = Passage(c.getInt(0),c.getInt(1),c.getString(2),c.getString(3),c.getString(4),
                    c.getString(5),c.getString(6)?.takeIf { it.isNotBlank() && it != c.getString(5) },
                    c.getString(7).orEmpty(),if(c.isNull(8))null else NexusTextBlocks.Span(
                        NexusTextBlocks.Position(c.getLong(8),c.getLong(10)),
                        NexusTextBlocks.Position(c.getLong(9),c.getLong(11)),
                        NexusTextBlocks.Position(c.getLong(12),c.getLong(14)),
                        NexusTextBlocks.Position(c.getLong(13),c.getLong(15))),
                    if(c.isNull(16)&&c.isNull(17))null else {
                        check(e.mime==NexusDocxEdition.MIME&&c.getString(2)==NexusDocxEdition.BODY&&
                            !c.isNull(16)&&!c.isNull(17))
                        NexusDocxEdition.Block(c.getInt(16),c.getInt(17))
                    })
                check(p.part in 0 until e.parts && p.sequence>=0 &&
                    p.key==NexusProseReview.address(e.source,e.language,p.part,p.member,p.sequence,p.original))
                p
            }
        }
    }

    private fun readerPdfPart(e:Edition):Int? {
        if(e.mime!="application/pdf")return null
        val part=when(sha){
            e.source -> pdfPage
            e.draft -> {
                val member=chapter ?: return null
                val number=Regex("EPUB/page-(0|[1-9][0-9]*)[.]xhtml").matchEntire(member)
                    ?.groupValues?.get(1)?.toIntOrNull() ?: return null
                number
            }
            else -> return null
        }
        return part.takeIf { it in 0 until e.parts }
    }

    /** Even an image-only source page has an exact matching reflow chapter.
     * An absent passage on that page must not move the reader to another
     * page's translation. Earlier editions without evidence cannot opt in. */
    private fun extraction(db:SQLiteDatabase,e:Edition,part:Int):PdfSource? {
        if(e.mime!="application/pdf"||!e.revision.contains(":pdf-reflow-v5:"))return null
        check(part in 0 until e.parts)
        return db.rawQuery("""SELECT t.evidence,p.count FROM prose_editions d
            JOIN prose_pdf_pages t ON t.run=d.run AND t.source_sha=d.source_sha
            JOIN prose_parts p ON p.run=t.run AND p.part=t.part
            WHERE d.rowid=? AND d.run=? AND d.draft=? AND d.source_sha=? AND d.revision=?
              AND d.language=? AND d.mime=? AND d.parts=? AND t.part=?""",
            arrayOf(e.row.toString(),e.run,e.draft,e.source,e.revision,e.language,e.mime,
                e.parts.toString(),part.toString())).use { row->
            check(row.moveToFirst()){"No matching page evidence. Reopen the linked edition."}
            val proof=org.json.JSONObject(row.getString(0))
            val source=PdfSource(part,proof.getString("method"),proof.getInt("ocr_lines"),
                if(proof.isNull("ocr_min"))null else proof.getDouble("ocr_min"),
                proof.getBoolean("empty"),proof.getInt("width"),proof.getInt("height"),row.getInt(1))
            check(proof.getString("format")=="pdf-reading-page/2" &&
                proof.getString("source")==e.source && proof.getString("revision")==e.revision &&
                proof.getInt("page")==part && source.width>0 && source.height>0 &&
                source.passages>=0 && (!source.noText || source.passages==0) &&
                when(source.method){
                    "ocr" -> source.lines>=0 && if(source.lines==0)source.noText && source.confidence==null
                        else source.confidence!=null && source.confidence in 0.85..1.0
                    "pdf_text" -> source.lines==0 && source.confidence==null
                    else -> false
                }){"Extraction evidence changed. Reopen the linked edition."}
            source
        }
    }

    fun pdfBridge(e:Edition):PdfBridge? {
        val part=readerPdfPart(e) ?: return null
        val books=resolve(e)
        val source=useDb{extraction(it,e,part)} ?: return null
        check(source.passages==0){"Page passages changed. Reopen this edition."}
        return PdfBridge(e,books,source)
    }

    fun target(bridge:PdfBridge,original:Boolean):ReaderTarget {
        val e=bridge.edition
        val books=resolve(e,bridge.books)
        val part=bridge.source.part
        check(readerPdfPart(e)==part && useDb{extraction(it,e,part)}==bridge.source) {
            "Page evidence changed. Reopen this edition."
        }
        return if(original)ReaderTarget(books.original,pdfPage=part)
            else ReaderTarget(books.draft,chapter="EPUB/page-"+part+".xhtml")
    }

    /** An alignment is a navigation hint for a currently linked copy,
     * not a grant. Rejoin the edition and occurrence at the point of use. */
    fun target(page:Page,original:Boolean):ReaderTarget {
        val e=page.edition
        val pairing=resolve(e,page.books)
        val item=if(original)pairing.original else pairing.draft
        val p=useDb{db->
            check(extraction(db,e,page.passage.part)==page.pdf)
            checkNotNull(passage(db,e,page.passage,Move.HERE))
        }
        check(p.key==page.passage.key&&p.original==page.passage.original&&p.english==page.passage.english&&
            p.word==page.passage.word)
        return when(e.mime){
            "text/plain" -> {
                val span=p.paragraph
                ReaderTarget(item,textStart=if(span==null)-1L else if(original)span.origin.chars else span.draft.chars)
            }
            "application/pdf" -> if(original)ReaderTarget(item,pdfPage=p.part)
                else ReaderTarget(item,chapter="EPUB/page-"+p.part+".xhtml")
            "application/epub+zip" -> ReaderTarget(item,chapter=p.member)
            NexusDocxEdition.MIME -> ReaderTarget(item,word=p.word)
            else -> ReaderTarget(item)
        }
    }

    private fun load(db: SQLiteDatabase, e: Edition, books: Pairing, policy: String, move: Move,
                     old: Page?): Page? {
        val p = passage(db,e,old?.passage,move) ?: return null
        val last = latest(db,e)
        val count = old?.takeIf { it.edition==e && it.latestEvent==last }?.reviewed ?: reviewed(db,e)
        val prior=NexusProseContext.prior(db,e.run,e.source,e.language,e.revision,p.part,p.member,p.sequence)
        val evidence=NexusProseContext.evidence(db,e.run,p.key,prior)
        val supplied=NexusProseWording.read(db,e.run,p.key)
        if(supplied!=null){
            NexusProseWording.checkOccurrence(supplied,e.source,e.language,e.revision,p.part,p.member,p.sequence,p.original)
            check(supplied.answer==p.english && evidence==null)
        }
        return Page(e,books,p,current(db,e),policy==e.policy,last,
            NexusProseReview.epoch(db,e.source,e.language),accepted(db,e),count,extraction(db,e,p.part),evidence,supplied!=null)
    }

    fun page(e: Edition, move: Move = Move.FIRST, old: Page? = null): Page? {
        val books = resolve(e,old?.books)
        val policy = lore.snapshot(e.source).policy
        // Read the event watermark and passage under the same snapshot.
        return write { db -> load(db,e,books,policy,move,old) }
    }

    data class Usage(val evidence:NexusPassageUsage.Evidence,val label:String,val policy:String)

    /** Read one immutable edition without holding the translation writer or
     * returning a book-sized cursor. Recheck both chosen locations during
     * traversal and before handing anything to the editor. */
    private fun scan(page:Page,from:Passage?,reverse:Boolean,stop:()->Boolean,
                     visit:(String,String,String)->Boolean):Long=useDb { db->
        val e=page.edition
        val order=if(reverse)"DESC" else "ASC"
        val after=if(reverse)"<" else ">"
        var part=from?.part ?: -1
        var ordinal=from?.sequence ?: -1
        var count=0L
        fun active(){
            if(stop() || Thread.currentThread().isInterrupted)throw InterruptedException()
        }
        active()
        resolve(e,page.books)
        check(db.rawQuery("""SELECT 1 FROM prose_editions WHERE rowid=? AND run=? AND draft=?
            AND source_sha=? AND revision=? AND language=? AND passages=?""",
            arrayOf(e.row.toString(),e.run,e.draft,e.source,e.revision,e.language,e.total.toString()))
            .use{it.moveToFirst()}){"This alignment changed. Reopen the linked edition."}
        var more=true
        while(more){
            active()
            if(count>0 && count%1024L==0L)resolve(e,page.books)
            var seen=0
            db.rawQuery("""SELECT part,sequence,address,original,english FROM prose_segments
                WHERE run=? AND (part,sequence) $after (?,?)
                ORDER BY part $order,sequence $order LIMIT 128""",
                arrayOf(e.run,part.toString(),ordinal.toString())).use{c->
                while(c.moveToNext()){
                    active()
                    part=c.getInt(0);ordinal=c.getInt(1)
                    count++
                    check(part in 0 until e.parts && ordinal>=0 && count<=e.total)
                    seen++
                    if(visit(c.getString(2),c.getString(3),c.getString(4))){
                        more=false
                        break
                    }
                }
            }
            if(seen<128)more=false
        }
        active()
        resolve(e,page.books)
        count
    }

    fun usage(page:Page,spelling:String,wording:String,stop:()->Boolean):Usage{
        val memory=lore.snapshot(page.edition.source)
        val counter=NexusPassageUsage.Counter(spelling,wording,page.passage.english,memory.terms[spelling])
        val total=scan(page,null,false,stop){_,source,draft->
            counter.offer(source,draft)
            false
        }
        check(total==page.edition.total){"Not every aligned passage could be read."}
        return Usage(counter.evidence(),memory.label,memory.policy)
    }

    fun occurrence(page:Page,usage:Usage,first:Boolean,reverse:Boolean,differences:Boolean,
                   stop:()->Boolean):Page?{
        require(!first || !reverse)
        val clue=usage.evidence
        val pattern=if(differences)NexusLorePolicy.targetPattern(clue.english) else null
        var key:String?=null
        scan(page,if(first)null else page.passage,reverse,stop){id,source,draft->
            val keep=clue.source in source && pattern?.containsMatchIn(draft)!=true
            if(keep)key=id
            keep
        }
        val address=key ?: return null
        val selected=checkNotNull(this.page(page.edition,Move.HERE,page.copy(passage=page.passage.copy(key=address))))
        check(clue.source in selected.passage.original && pattern?.containsMatchIn(selected.passage.english)!=true)
        return selected
    }

    /** Explicit single-spelling approval only; no auto-learning from
     * co-occurrence and no queue, re-release or acceptance side effect. */
    fun approveTerm(page:Page,usage:Usage,stop:()->Boolean) {
        val clue=usage.evidence
        val e=page.edition
        require(clue.passages>0 && clue.english.isNotBlank() && clue.english!=clue.previous)
        val entry=clue.source+" => "+clue.english
        require(NexusLorePolicy.parse(entry)==mapOf(clue.source to clue.english))
        write { db->
            val memory=lore.snapshot(e.source)
            val books=resolve(e,page.books)
            val exact=checkNotNull(load(db,e,books,memory.policy,Move.HERE,page))
            check(exact.canReview && exact.latestEvent==page.latestEvent && exact.epoch==page.epoch &&
                exact.passage==page.passage && memory.policy==usage.policy && memory.label==usage.label &&
                memory.terms[clue.source]==clue.previous){"Draft or glossary changed. Review this spelling again."}
            check(db.rawQuery("SELECT 1 FROM prose_segments WHERE run=? AND instr(original,?)>0 LIMIT 1",
                arrayOf(e.run,clue.source)).use{it.moveToFirst()})
            if(stop() || Thread.currentThread().isInterrupted)throw InterruptedException()
            lore.save(e.source,memory.label,entry,memory)
        }
    }

    fun decide(page: Page, action: Action, text: String, stop: () -> Boolean): Page {
        val e = page.edition
        if (action==Action.ACCEPT) {
            check(page.canAccept)
            val books = resolve(e,page.books)
            NexusEditionReadback.verify(app,books.original,stop)
            NexusEditionReadback.verify(app,books.draft,stop)
        }
        val result = write { db ->
            val memory = lore.snapshot(e.source)
            val books = resolve(e,page.books)
            val exact = requireNotNull(load(db,e,books,memory.policy,Move.HERE,page))
            check(exact.current && exact.latestEvent==page.latestEvent && exact.epoch==page.epoch &&
                exact.passage==page.passage && exact.pdf==page.pdf && exact.comparison==page.comparison &&
                exact.ownerProvided==page.ownerProvided) { "Review changed. Reopen this edition before continuing." }
            val p = exact.passage
            check(if (action==Action.REOPEN) exact.accepted else exact.canReview) {
                "The review authority or terminology changed. Reopen the original."
            }
            if (stop()) throw InterruptedException()
            val now = System.currentTimeMillis()
            val decision = when (action) {
                Action.ACCEPT -> {
                    check(exact.canAccept && reviewed(db,e)==e.total)
                    "accepted"
                }
                Action.REOPEN -> "reopened"
                Action.REVIEW -> {
                    check(p.pending==null && text==p.english) { "Save edited wording before review." }
                    "reviewed"
                }
                Action.FLAG -> "needs_revision"
                Action.CORRECT -> {
                    val checked = NexusProseReview.validCorrection(p.original,text,memory.terms)
                    require(checked!=(p.pending ?: p.english)) { "Enter different wording first." }
                    db.execSQL("""INSERT INTO prose_edits(source_sha,language,parent,revision,address,original,english,created)
                        VALUES(?,?,?,?,?,?,?,?)""",arrayOf(e.source,e.language,e.draft,e.revision,p.key,p.original,checked,now))
                    "corrected"
                }
                Action.REBUILD -> {
                    check(exact.hasChanges)
                    check(db.update("jobs",ContentValues().apply {
                        put("state","queued");put("next",0);put("total",0);put("updated",now)
                        putNull("error");putNull("output");putNull("model");putNull("run_token")
                    },"sha=? AND output=? AND model=? AND state='draft_verified'",
                        arrayOf(e.source,e.draft,e.revision))==1)
                    NexusTranslationCopies.retain(db,e.source,books.original.locationId)
                    return@write exact.copy(current=false)
                }
            }
            val overall = action==Action.ACCEPT || action==Action.REOPEN
            val id = db.insertOrThrow("prose_decisions",null,ContentValues().apply {
                put("run",e.run);put("draft",e.draft);put("address",if (overall) "" else p.key)
                put("decision",decision);put("created",now)
            })
            val reviewed = when {
                overall -> exact.reviewed
                decision=="reviewed" && p.decision!="reviewed" -> exact.reviewed+1
                decision!="reviewed" && p.decision=="reviewed" -> exact.reviewed-1
                else -> exact.reviewed
            }
            if (stop()) throw InterruptedException()
            val next = exact.copy(latestEvent=id,reviewed=reviewed)
            val move = if (action==Action.REVIEW) Move.NEXT else Move.HERE
            requireNotNull(load(db,e,books,memory.policy,move,next)
                ?: load(db,e,books,memory.policy,Move.HERE,next))
        }
        if (action==Action.REBUILD) NexusTranslationQueue(app).schedule()
        // Outside the review transaction. A paused or unavailable provider
        // must never undo a committed acceptance or grant a new destination.
        if (action==Action.ACCEPT && result.accepted && result.current) runCatching {
            val edition=result.books.draft
            if (NexusCloudPublication.canPublish(app) &&
                NexusMediaEditionUpload.allowedForPublication(app,edition)) {
                NexusCloudPublication.enqueueIfConnected(app,edition)
            }
        }
        return result
    }
}

internal object NexusEditionReadback {
    /** No materialized duplicate of a cloud book is needed for acceptance. */
    fun verify(app:Context,item: NexusRegistry.Item, stop: () -> Boolean) {
        val uri = NexusLibraryProvider.uriForItem(app,item)
        val input = app.contentResolver.openInputStream(uri) ?: error("Restore access to the selected edition.")
        input.use{requireBytes(it,item,stop)}
    }

    fun requireBytes(input:java.io.InputStream,item:NexusRegistry.Item,stop:()->Boolean){
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        val buffer = ByteArray(128*1024)
        while (true) {
            if (stop() || Thread.currentThread().isInterrupted) throw InterruptedException()
            val n = input.read(buffer)
            if (n<0) break
            check(n>0 && n<=item.length-bytes) { "Edition size changed." }
            digest.update(buffer,0,n)
            bytes+=n
        }
        check(bytes>0 && bytes==item.length &&
            digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }==item.sha256) {
            "Edition verification failed. Check the selected original."
        }
    }
}
