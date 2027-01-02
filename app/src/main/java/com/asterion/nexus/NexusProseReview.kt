package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.Closeable

/**
 * Per-passage evidence for the existing offline translator. Corrections are
 * not global glossary edits: the exact source, language, part, occurrence and
 * original wording must all match before a revision may reuse one.
 */
internal object NexusProseReview {
    /** Nullable on historical passages and on non-body parts. In particular
     * sequence is never a substitute for a Word paragraph or page number. */
    fun installWordLocations(db:SQLiteDatabase){
        db.execSQL("ALTER TABLE prose_segments ADD COLUMN word_block INTEGER")
        db.execSQL("""ALTER TABLE prose_segments ADD COLUMN word_extent INTEGER CHECK(
            (word_extent IS NULL AND word_block IS NULL) OR
            (word_extent IS NOT NULL AND word_block IS NOT NULL AND member='word/document.xml'
             AND word_extent BETWEEN 1 AND 75000 AND word_block>=0 AND word_block<word_extent))""")
        db.execSQL("CREATE INDEX prose_word_page ON prose_segments(run,word_extent,word_block) WHERE word_block IS NOT NULL")
    }
    fun installEpubAttributes(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS prose_epub_attributes(run TEXT NOT NULL,part INTEGER NOT NULL,
            member TEXT NOT NULL,source_digest TEXT NOT NULL,target_digest TEXT NOT NULL,
            changed INTEGER NOT NULL CHECK(changed IN (0,1)),PRIMARY KEY(run,part))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS prose_epub_attributes_member ON prose_epub_attributes(run,member)")
    }
    fun install(db:SQLiteDatabase) {
        db.execSQL("""CREATE TABLE prose_segments(run TEXT NOT NULL,part INTEGER NOT NULL,
            sequence INTEGER NOT NULL,member TEXT NOT NULL,address TEXT NOT NULL,original TEXT NOT NULL,
            english TEXT NOT NULL,PRIMARY KEY(run,part,sequence),UNIQUE(run,address))""")
        db.execSQL("CREATE INDEX prose_member ON prose_segments(run,member,part,sequence)")
        db.execSQL("""CREATE TABLE prose_parts(run TEXT NOT NULL,part INTEGER NOT NULL,
            count INTEGER NOT NULL,PRIMARY KEY(run,part))""")
        db.execSQL("""CREATE TABLE prose_edits(id INTEGER PRIMARY KEY AUTOINCREMENT,source_sha TEXT NOT NULL,
            language TEXT NOT NULL,parent TEXT NOT NULL,revision TEXT NOT NULL,address TEXT NOT NULL,
            original TEXT NOT NULL,english TEXT NOT NULL,created INTEGER NOT NULL)""")
        db.execSQL("CREATE INDEX prose_wording ON prose_edits(source_sha,language,address,id)")
        db.execSQL("CREATE INDEX prose_epoch ON prose_edits(source_sha,language,id)")
        db.execSQL("""CREATE TABLE prose_decisions(id INTEGER PRIMARY KEY AUTOINCREMENT,run TEXT NOT NULL,
            draft TEXT NOT NULL,address TEXT NOT NULL,decision TEXT NOT NULL,created INTEGER NOT NULL)""")
        db.execSQL("CREATE INDEX prose_reviewed ON prose_decisions(run,draft,address,id)")
        db.execSQL("CREATE INDEX prose_event ON prose_decisions(run,draft,id)")
        db.execSQL("""CREATE TABLE prose_editions(run TEXT NOT NULL,draft TEXT NOT NULL,source_sha TEXT NOT NULL,
            revision TEXT NOT NULL,language TEXT NOT NULL,mime TEXT NOT NULL,policy TEXT NOT NULL,
            parts INTEGER NOT NULL,passages INTEGER NOT NULL,created INTEGER NOT NULL,PRIMARY KEY(run,draft))""")
        db.execSQL("CREATE INDEX prose_history ON prose_editions(source_sha,created)")
        db.execSQL("CREATE INDEX prose_history_draft ON prose_editions(draft,created)")
    }

    private fun digest(vararg fields:Any) = NexusLorePolicy.digest(fields.joinToString("") {
        val s=it.toString()
        s.length.toString()+":"+s
    })
    fun address(source:String,language:String,part:Int,member:String,sequence:Int,original:String)=
        digest("passage/1",source,language,part,member,sequence,original)
    fun revision(base:String,language:String,epoch:Long)="$base:passages-v1:$language:$epoch"
    fun run(source:String,revision:String)=digest("prose/1",source,revision)

    fun epoch(db:SQLiteDatabase,source:String,language:String):Long = db.rawQuery(
        "SELECT COALESCE(MAX(id),0) FROM prose_edits WHERE source_sha=? AND language=?",
        arrayOf(source,language)).use { check(it.moveToFirst());it.getLong(0) }

    /** A correction is addressed by the old segmentation. Do not silently
     * repartition that original on regeneration, even for later volumes
     * of the same series. Explicit withdrawal tombstones stop pinning it. */
    fun needsOldCuts(db:SQLiteDatabase,source:String,language:String):Boolean =
        db.rawQuery("""SELECT 1 FROM prose_edits x
            WHERE x.source_sha=? AND x.language=? AND x.english<>''
              AND instr(x.revision,?)=0 AND x.id=(SELECT MAX(id) FROM prose_edits v
                WHERE v.source_sha=x.source_sha AND v.language=x.language AND v.address=x.address)
            LIMIT 1""",arrayOf(source,language,NexusProseSpans.MARKER+":")).use{it.moveToFirst()}

    fun validCorrection(original:String,english:String,terms:Map<String,String>):String {
        require(english.isNotBlank() && english.length<=8192 &&
            english.none{it.isISOControl()} && Charsets.UTF_8.newEncoder().canEncode(english)) {
            "Enter one readable English passage, without line breaks."
        }
        return NexusLorePolicy.checked(original,english.trim(),terms)
    }

    /** A cancelled part may have a valid prefix but no completed file yet.
     * A changed prefix or a missing row in a sealed part is not a cache miss. */
    fun retained(db:SQLiteDatabase,run:String,part:Int,member:String,sequence:Int,
                 key:String,original:String):String? {
        val args=arrayOf(run,part.toString(),sequence.toString())
        db.rawQuery("""SELECT member,address,original,english FROM prose_segments
            WHERE run=? AND part=? AND sequence=?""",args).use { row ->
            if(row.moveToFirst()){
                check(row.getString(0)==member && row.getString(1)==key && row.getString(2)==original) {
                    "Passage identity changed while resuming. No mixed edition was created."
                }
                return row.getString(3)
            }
        }
        check(db.rawQuery("SELECT 1 FROM prose_parts WHERE run=? AND part=?",
            arrayOf(run,part.toString())).use{!it.moveToFirst()}) {
            "A sealed passage is missing. No partial draft was published."
        }
        return null
    }

    class Recorder(context:Context,private val source:String,private val language:String,
                   private val revision:String,private val token:String,
                   private val memory:NexusLoreStore.Snapshot):Closeable {
        private val helper=NexusTranslationQueue.DB(context)
        private val db=helper.writableDatabase
        private val run=NexusProseReview.run(source,revision)
        private var part=-1
        private var member=""
        private var sequence=0
        private var word:NexusDocxEdition.Block?=null

        private fun current() {
            check(db.rawQuery("SELECT 1 FROM jobs WHERE sha=? AND model=? AND state='running' AND run_token=?",
                arrayOf(source,revision,token)).use { it.moveToFirst() }) { "Translation lease changed." }
        }

        private fun write(block:()->Unit) {
            db.beginTransactionNonExclusive()
            try {
                current()
                block()
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }

        fun begin(index:Int,name:String) {
            require(index>=0 && name.isNotBlank())
            part=index
            member=name
            sequence=0
            word=null
        }
        fun wordBlock(location:NexusDocxEdition.Block?){
            check(part>=0&&member==NexusDocxEdition.BODY)
            word=location
        }

        val paired=revision.contains(NexusProseContext.MARKER+":")
        val wholeTerms=paired && revision.contains(NexusProseSpans.MARKER+":")
        val editionContext=paired && revision.contains(NexusProseContext.EDITION_MARKER+":")
        fun passage(original:String,following:NexusProseContext.Following?=null,stop:()->Boolean={false},
                    historyFits:((List<NexusProseContext.Prior>)->Boolean)?=null,
                    infer:(NexusProseContext.Window)->NexusProseContext.Pick):String {
            check(part>=0)
            val scripts=NexusTranslationQueue.scriptEvidence(original)
            require(!scripts.mixed && (scripts.language==null || scripts.language==language)) {
                "Check the language of part ${part+1} before translating."
            }
            val key=address(source,language,part,member,sequence,original)
            current()
            val saved=retained(db,run,part,member,sequence,key,original)
            val issue=if(paired)NexusProseWording.read(db,run,key) else null
            fun pause(problem:NexusProseWording.Issue):Nothing{
                check(saved==null && paired)
                write { NexusProseWording.hold(db,problem,source,language,revision,token) }
                throw NexusProseWording.Waiting()
            }
            fun request(proposal:String):Nothing {
                val safe=proposal.takeIf{it.length<=8192 && it.none(Char::isISOControl) &&
                    Charsets.UTF_8.newEncoder().canEncode(it)}.orEmpty()
                pause(NexusProseWording.Issue(run,key,part,member,sequence,original,safe))
            }
            val edit=if(issue!=null){
                NexusProseWording.checkOccurrence(issue,source,language,revision,part,member,sequence,original)
                validCorrection(original,issue.answer?:pause(issue),memory.terms)
            }else db.rawQuery("""SELECT original,english FROM prose_edits
                WHERE source_sha=? AND language=? AND address=? ORDER BY id DESC LIMIT 1""",
                arrayOf(source,language,key)).use { row ->
                if(!row.moveToFirst() || row.getString(1).isEmpty())null else {
                    check(row.getString(0)==original)
                    try { validCorrection(original,row.getString(1),memory.terms) }
                    catch(e:IllegalArgumentException){
                        if(!paired || saved!=null)throw e
                        request(row.getString(1))
                    }
                }
            }
            check(saved==null || edit==null || saved==edit) { "Saved passage conflicts with this correction." }
            // Never perform inference (or touch series memory) for a retained
            // passage. Never hold the queue writer while running the engine.
            val history=if(saved!=null||edit!=null||!paired)emptyList()
                else if(editionContext&&historyFits!=null)
                    NexusProseContext.priorHistory(db,run,source,language,revision,part,member,sequence,stop,historyFits)
                else listOfNotNull(NexusProseContext.prior(db,run,source,language,revision,part,member,sequence))
            val prior=history.lastOrNull()
            if(editionContext&&saved==null&&edit==null)write{NexusProseTermEvidence.backfill(db,run,language,stop)}
            val context=NexusProseContext.Window(prior,following.takeIf{editionContext},
                if(editionContext&&saved==null&&edit==null)NexusProseContext.learned(db,run,original,language,stop) else emptyList(),
                history.dropLast(1))
            var result:NexusProseContext.Pick?=null
            val english=saved ?: edit ?: try { infer(context).also { result=it }.english }
                catch(e:NexusProseWording.Missing){request(e.suggestion)}
            NexusLorePolicy.checked(original,english,memory.terms)
            if(saved==null) write {
                db.execSQL("""INSERT OR IGNORE INTO prose_segments(run,part,sequence,member,address,original,english,
                    word_block,word_extent) VALUES(?,?,?,?,?,?,?,?,?)""",
                    arrayOf(run,part,sequence,member,key,original,english,word?.index,word?.count))
                val chosen=result
                if(chosen!=null&&chosen.compared>0&&(!editionContext||chosen.contextMode in setOf("preceding","preceding-and-following","preceding-generated","preceding-and-following-generated",
                    "preceding-history","preceding-and-following-history","preceding-history-generated","preceding-and-following-history-generated"))){
                    check(prior!=null && chosen.compared in 2..4)
                    db.execSQL("""INSERT INTO prose_context(run,address,preceding,fingerprint,compared)
                        VALUES(?,?,?,?,?)""",arrayOf(run,key,prior.key,prior.fingerprint,chosen.compared))
                }
                if(editionContext){
                    chosen?.let{NexusProseContext.retainWindow(db,run,key,context,it)}
                    // Only a new exact source occurrence contributes.
                    // Retry reads of retained paragraphs do not count twice.
                    NexusProseContext.observe(db,run,original,english,language,
                        NexusProseTermEvidence.directOrigin(chosen?.contextMode,chosen?.learnedApplied?:0,
                            edit!=null,memory.terms.containsKey(original)),stop)
                }
                check(retained(db,run,part,member,sequence,key,original)==english) {
                    "Passage changed while saving. No mixed edition was created."
                }
            }
            sequence++
            return english
        }

        /** Exact readable attribute wording is separate from narrative
         * passages. A changed label cannot satisfy a body-text readback. */
        fun recordAttributes(receipt:NexusEpubReadableAttributes.Receipt)=write{
            check(part>=0)
            db.execSQL("INSERT OR IGNORE INTO prose_epub_attributes VALUES(?,?,?,?,?,?)",
                arrayOf(run,part,member,receipt.source,receipt.target,if(receipt.changed)1 else 0))
            check(epubAttributes(member,part)==receipt){"EPUB attribute wording changed while resuming"}
        }
        fun epubAttributes(name:String,onlyPart:Int?=null):NexusEpubReadableAttributes.Receipt?{
            current()
            return db.rawQuery("SELECT source_digest,target_digest,changed FROM prose_epub_attributes WHERE run=? AND member=?"+
                (if(onlyPart==null)"" else " AND part=?"),
                if(onlyPart==null)arrayOf(run,name)else arrayOf(run,name,onlyPart.toString())).use{row->
                if(!row.moveToFirst())null else NexusEpubReadableAttributes.Receipt(row.getString(0),row.getString(1),row.getInt(2)==1).also{
                    check(!row.moveToNext()){"Ambiguous exact EPUB attribute receipt"}
                }
            }
        }
        // Same exact literal slot receipt is also used for editable
        // Word accessibility metadata; the persisted table name is legacy.
        fun hasChangedReadableAttributes()=hasChangedEpubAttributes()
        fun hasChangedEpubAttributes():Boolean{
            current()
            return db.rawQuery("""SELECT 1 FROM prose_epub_attributes a JOIN prose_parts p ON p.run=a.run AND p.part=a.part
                WHERE a.run=? AND a.changed=1 AND a.source_digest<>a.target_digest LIMIT 1""",arrayOf(run)).use{it.moveToFirst()}
        }
        fun seal()=sealPart(null)
        fun sealText(span:NexusTextBlocks.Span)=sealPart(span)
        private fun sealPart(span:NexusTextBlocks.Span?)=write {
            check(part>=0)
            db.execSQL("INSERT OR IGNORE INTO prose_parts(run,part,count) VALUES(?,?,?)",arrayOf(run,part,sequence))
            check(db.rawQuery("""SELECT 1 FROM prose_parts p WHERE run=? AND part=? AND count=? AND
                count=(SELECT COUNT(*) FROM prose_segments s WHERE s.run=p.run AND s.part=p.part)""",
                arrayOf(run,part.toString(),sequence.toString())).use { it.moveToFirst() }) {
                "Passage inventory changed. No partial edition was accepted."
            }
            if(span!=null&&sequence>0){
                val offsets=listOf(span.origin.bytes,span.sourceEnd.bytes,span.origin.chars,span.sourceEnd.chars,
                    span.draft.bytes,span.draftEnd.bytes,span.draft.chars,span.draftEnd.chars)
                db.execSQL("""INSERT OR IGNORE INTO prose_text_offsets(run,part,source_first,source_after,
                    source_char,source_end,draft_first,draft_after,draft_char,draft_end) VALUES(?,?,?,?,?,?,?,?,?,?)""",
                    (listOf<Any>(run,part)+offsets).toTypedArray())
                db.rawQuery("""SELECT source_first,source_after,source_char,source_end,
                    draft_first,draft_after,draft_char,draft_end FROM prose_text_offsets WHERE run=? AND part=?""",
                    arrayOf(run,part.toString())).use{row->
                    check(row.moveToFirst() && offsets.indices.all { row.getLong(it)==offsets[it] }) {
                        "A retained text range moved. No mixed draft was created."
                    }
                }
            }
        }

        /** Keep PDF extraction provenance after scratch page files are
         * removed. A sealed page cannot silently switch content or method. */
        fun recordPdfPage(page:Int,proof:org.json.JSONObject)=write {
            val encoded=proof.toString()
            check(proof.getString("source")==source && proof.getString("revision")==revision &&
                proof.getInt("page")==page && proof.getString("format")=="pdf-reading-page/2" &&
                encoded.toByteArray(Charsets.UTF_8).size<=64*1024)
            db.execSQL("""INSERT OR IGNORE INTO prose_pdf_pages(run,part,source_sha,evidence,created)
                SELECT ?,?,?,?,? WHERE EXISTS(SELECT 1 FROM prose_parts WHERE run=? AND part=?)""",
                arrayOf(run,page,source,encoded,System.currentTimeMillis(),run,page))
            check(pdfProof(page).toString()==encoded){"The PDF source extraction changed. No mixed draft was made."}
        }

        fun pdfProof(page:Int):org.json.JSONObject=db.rawQuery("""SELECT evidence FROM prose_pdf_pages
            WHERE run=? AND part=? AND source_sha=?""",arrayOf(run,page.toString(),source)).use{
            check(it.moveToFirst()){"Missing PDF extraction evidence"}
            org.json.JSONObject(it.getString(0))
        }

        fun pdfStart():Long=db.rawQuery("SELECT MIN(created) FROM prose_pdf_pages WHERE run=?",
            arrayOf(run)).use{check(it.moveToFirst()&&!it.isNull(0));it.getLong(0)}

        /** Read-only ordered evidence for one reopened book member. No
         * inference, cache updates or all-book passage materialization. */
        fun <T> readWording(name:String,onlyPart:Int?=null,inspect:(()->String?)->T):T {
            current()
            return db.rawQuery("""SELECT s.english FROM prose_segments s
                JOIN prose_parts p ON p.run=s.run AND p.part=s.part
                WHERE s.run=? AND s.member=?""" + (if(onlyPart==null)"" else " AND s.part=?") +
                " ORDER BY s.part,s.sequence",if(onlyPart==null)arrayOf(run,name)else arrayOf(run,name,onlyPart.toString())).use { row->
                val evidence=inspect { if(row.moveToNext())row.getString(0) else null }
                check(!row.moveToNext()){"The chapter readback did not consume all captured wording."}
                evidence
            }
        }

        /** Consume one exact body occurrence at a time. Never compare a
         * repeated translation to a matching header, note or prior block. */
        fun readWordBody(inspect:(()->NexusDocxEdition.Wording?)->Unit) {
            current()
            db.rawQuery("""SELECT s.part,s.sequence,s.address,s.original,s.english,s.word_block,s.word_extent
                FROM prose_segments s JOIN prose_parts p ON p.run=s.run AND p.part=s.part
                WHERE s.run=? AND s.member=? ORDER BY s.part,s.sequence""",
                arrayOf(run,NexusDocxEdition.BODY)).use { row->
                inspect {
                    if(!row.moveToNext())null else {
                        check(row.getString(2)==address(source,language,row.getInt(0),NexusDocxEdition.BODY,
                            row.getInt(1),row.getString(3))){"Word passage evidence no longer matches."}
                        check(row.isNull(5)==row.isNull(6))
                        val position=if(row.isNull(5))null else NexusDocxEdition.Block(row.getInt(5),row.getInt(6))
                        NexusDocxEdition.Wording(row.getString(4),position)
                    }
                }
                check(!row.moveToNext()){"Word body readback is incomplete."}
            }
            current()
        }

        override fun close()=helper.close()
    }

    /** Called under the same writer transaction as the verified draft update.
     * Rows left behind by a cancelled part are not reviewable editions. */
    fun publish(db:SQLiteDatabase,source:String,draft:String?,revision:String,token:String) {
        val key=run(source,revision)
        val job=db.rawQuery("""SELECT language,mime,total FROM jobs WHERE sha=? AND model=? AND run_token=?
            AND state='running' AND next=total AND total>0""",arrayOf(source,revision,token)).use { row ->
            check(row.moveToFirst()) { "Incomplete translation checkpoint sequence." }
            Triple(row.getString(0),row.getString(1),row.getInt(2))
        }
        val language=job.first
        if(revision.contains(NexusProseContext.MARKER+":"))NexusProseWording.verifyPublication(db,key)
        val count=db.rawQuery("SELECT COUNT(*),MIN(part),MAX(part),SUM(count) FROM prose_parts WHERE run=?",
            arrayOf(key)).use { row ->
            check(row.moveToFirst() && row.getInt(0)==job.third && row.getInt(1)==0 && row.getInt(2)==job.third-1)
            row.getLong(3)
        }
        val changedAttributes=job.second in setOf("application/epub+zip",NexusDocxEdition.MIME)&&db.rawQuery("""SELECT 1 FROM prose_epub_attributes a
            JOIN prose_parts p ON p.run=a.run AND p.part=a.part
            WHERE a.run=? AND a.changed=1 AND a.source_digest<>a.target_digest LIMIT 1""",arrayOf(key)).use{it.moveToFirst()}
        check((count>0||changedAttributes) && source!=draft) { "No translated passages or readable attributes were recorded. Original retained." }
        check(db.rawQuery("""SELECT 1 FROM prose_parts p WHERE p.run=? AND (
            p.count<0 OR p.count<>(SELECT COUNT(*) FROM prose_segments s WHERE s.run=p.run AND s.part=p.part
              AND s.sequence>=0 AND s.sequence<p.count)) LIMIT 1""",arrayOf(key)).use{!it.moveToFirst()} &&
            db.rawQuery("SELECT COUNT(*) FROM prose_segments WHERE run=?",arrayOf(key)).use{
                it.moveToFirst() && it.getLong(0)==count
            }) { "Part inventory no longer matches the translated passages." }
        if(job.second=="application/pdf" && revision.contains(":pdf-reflow-v5:")){
            check(db.rawQuery("""SELECT count(*) FROM prose_pdf_pages t JOIN prose_parts p
                ON p.run=t.run AND p.part=t.part WHERE t.run=? AND t.source_sha=?""",arrayOf(key,source))
                .use{it.moveToFirst()&&it.getInt(0)==job.third}){"The PDF page evidence is incomplete."}
        }
        if(job.second=="text/plain" && revision.contains(":utf8-ranges-v5:")){
            check(db.rawQuery("""SELECT 1 FROM prose_segments s LEFT JOIN prose_text_offsets t
                ON t.run=s.run AND t.part=s.part WHERE s.run=? AND (t.part IS NULL OR
                t.source_after<=t.source_first OR t.source_end<=t.source_char OR
                t.draft_after<=t.draft_first OR t.draft_end<=t.draft_char) LIMIT 1""",
                arrayOf(key)).use{!it.moveToFirst()}){"Text offsets are incomplete."}
        }
        check(revision.endsWith(":passages-v1:$language:"+epoch(db,source,language)))
        // An answer to the exact rejected edit is authoritative only here.
        // Never waive an absent, moved or differently corrected occurrence.
        val supplied=if(revision.contains(NexusProseContext.MARKER+":"))
            NexusProseWording.ANSWER_FOR_EDIT else "0"
        check(db.rawQuery("""SELECT 1 FROM prose_edits x WHERE source_sha=? AND language=? AND x.english<>'' AND
            x.id=(SELECT MAX(id) FROM prose_edits v WHERE v.source_sha=x.source_sha AND v.language=x.language AND v.address=x.address)
            AND NOT EXISTS(SELECT 1 FROM prose_segments s WHERE s.run=? AND s.address=x.address
                AND s.original=x.original AND (s.english=x.english OR $supplied)) LIMIT 1""",
            arrayOf(source,language,key)).use{!it.moveToFirst()}) {
            "An approved passage no longer matches its text location. Review the source before retrying."
        }
        val policy=revision.substringAfter(":lore-v1:").substringBefore(':')
        check(policy.matches(Regex("[a-f0-9]{64}")))
        if(draft==null)return
        db.execSQL("""INSERT OR IGNORE INTO prose_editions(run,draft,source_sha,revision,language,mime,policy,parts,passages,created)
            VALUES(?,?,?,?,?,?,?,?,?,?)""",arrayOf(key,draft,source,revision,language,job.second,policy,job.third,count,System.currentTimeMillis()))
    }
}
