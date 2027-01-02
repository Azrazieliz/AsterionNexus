package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.*
import java.nio.charset.CodingErrorAction
import java.util.zip.*
import java.util.concurrent.atomic.AtomicBoolean

/** Durable offline translation queue. Output is always an independent verified draft.
 * Never sends owner source text off-device; never labels a partial job complete.
 * PDF/comic layout reconstruction is deliberately gated on OCR region evidence. */
class NexusTranslationQueue(context:Context){
    private val app=context.applicationContext
    private val registry=NexusRegistry(app)
    private val lore=NexusLoreStore(app)
    internal class DB(c:Context):SQLiteOpenHelper(c,"nexus_translation_v1.db",null,24){
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE jobs(sha TEXT PRIMARY KEY,mime TEXT NOT NULL,language TEXT NOT NULL,state TEXT NOT NULL,error TEXT,next INTEGER NOT NULL DEFAULT 0,total INTEGER NOT NULL DEFAULT 0,model TEXT,output TEXT,updated INTEGER NOT NULL,run_token TEXT,language_authority TEXT NOT NULL DEFAULT 'detected',declared_languages TEXT NOT NULL DEFAULT '[]')")
            db.execSQL("CREATE INDEX translation_pending ON jobs(state,updated)")
            addReview(db)
            NexusProseReview.install(db)
            NexusProseReview.installEpubAttributes(db)
            NexusEpubSourceSlices.install(db)
            NexusTextBlocks.install(db)
            NexusPdfReflow.install(db)
            NexusComicDialogueHistory.install(db)
            NexusComicAcceptance.install(db)
            NexusComicPageIndex.install(db)
            NexusProseContext.install(db)
            NexusProseContext.installEdition(db)
            NexusProseWording.install(db)
            addSource(db)
            NexusProseReview.installWordLocations(db)
            addPauseGeneration(db)
            NexusTranslationReadingReadiness.install(db)
            NexusMixedComicAuthority.install(db)
        }
        private fun addPauseGeneration(db:SQLiteDatabase){
            // Leases rotate per part. Advance this separate owner-control
            // generation only on admission into a different active request.
            // Worker progress and the first binding of a legacy record keep it.
            db.execSQL("ALTER TABLE jobs ADD COLUMN pause_generation INTEGER NOT NULL DEFAULT 0")
            db.execSQL("""CREATE TRIGGER translation_pause_generation
                AFTER UPDATE OF state,language,mime,source_location ON jobs
                WHEN NEW.state IN ('queued','running') AND
                    (OLD.state NOT IN ('queued','running') OR NEW.language IS NOT OLD.language
                     OR NEW.mime IS NOT OLD.mime OR
                     (OLD.source_location IS NOT NULL AND NEW.source_location IS NOT OLD.source_location))
                BEGIN UPDATE jobs SET pause_generation=OLD.pause_generation+1 WHERE sha=NEW.sha; END""")
        }
        private fun addSource(db:SQLiteDatabase){
            // Historical work has no location receipt. Keep NULL until
            // there is an actual selected location, not an arbitrary alias.
            db.execSQL("ALTER TABLE jobs ADD COLUMN source_location INTEGER CHECK(source_location>0)")
            db.execSQL("""CREATE TABLE translation_locations(
                source_sha TEXT NOT NULL,revision TEXT NOT NULL,draft TEXT NOT NULL,
                source_location INTEGER NOT NULL CHECK(source_location>0),
                draft_location INTEGER NOT NULL CHECK(draft_location>0),
                PRIMARY KEY(source_sha,revision,draft))""")
        }
        private fun addReview(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE comic_review_events(id INTEGER PRIMARY KEY AUTOINCREMENT,source_sha TEXT NOT NULL,draft_sha TEXT NOT NULL,revision TEXT NOT NULL,page INTEGER NOT NULL,region_key TEXT NOT NULL,source_text TEXT NOT NULL,decision TEXT NOT NULL,english TEXT NOT NULL,reviewed INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX comic_review_page ON comic_review_events(draft_sha,page,id)")
            db.execSQL("CREATE TABLE comic_wording(source_sha TEXT NOT NULL,page INTEGER NOT NULL,region_key TEXT NOT NULL,source_text TEXT NOT NULL,english TEXT NOT NULL,event_id INTEGER NOT NULL REFERENCES comic_review_events(id),PRIMARY KEY(source_sha,page,region_key))")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){
            require(new in 16..24 && old in 1 until new){"Unsupported translation schema migration"}
            if(old<2)db.execSQL("ALTER TABLE jobs ADD COLUMN run_token TEXT")
            if(old<3){
                db.execSQL("ALTER TABLE jobs ADD COLUMN language_authority TEXT NOT NULL DEFAULT 'detected'")
                db.execSQL("UPDATE jobs SET language='und',state='language_review',error='Han script alone does not distinguish Japanese and Chinese' WHERE language='zh' AND state='deferred_language'")
            }
            if(old<4)db.execSQL("ALTER TABLE jobs ADD COLUMN declared_languages TEXT NOT NULL DEFAULT '[]'")
            if(old<5)addReview(db)
            if(old<6)NexusProseReview.install(db)
            if(old<7)NexusEpubSourceSlices.install(db)
            if(old<8)NexusTextBlocks.install(db)
            if(old<9)NexusPdfReflow.install(db)
            if(old<10)NexusComicDialogueHistory.install(db)
            if(old<11)NexusComicAcceptance.install(db)
            if(old<12)NexusComicPageIndex.install(db)
            if(old<13)NexusProseContext.install(db)
            if(old<14)NexusProseWording.install(db)
            if(old<15)addSource(db)
            if(old<16)NexusProseReview.installWordLocations(db)
            if(old<17&&new>=17)addPauseGeneration(db)
            if(old<18&&new>=18)NexusTranslationReadingReadiness.install(db)
            if(old<19&&new>=19)NexusProseContext.installEdition(db)
            if(old<20&&new>=20)NexusProseTermEvidence.install(db)
            if(old<21&&new>=21)NexusProseContext.installHistory(db)
            if(old<22&&new>=22)NexusProseReview.installEpubAttributes(db)
            if(old<23&&new>=23)NexusMixedComicAuthority.install(db)
            if(old<24&&new>=24)NexusProseTermEvidence.migrateIndependentEvidence(db)
        }
    }
    internal data class Locations(val source:Long,val draft:Long)
    internal fun issued(source:String,revision:String,draft:String)=DB(app).use{h->
        locations(h.readableDatabase,source,revision,draft)
    }
    private data class Work(val sha:String,val mime:String,val language:String,val next:Int,val model:String?,val token:String,val location:Long)
    companion object{
        const val JOB_ID=28173
        private const val WINDOW_MS=180_000L
        internal const val RESUME_CURSOR="""sha=? AND mime=? AND language=? AND next=? AND model=?
            AND source_location=? AND state='queued' AND run_token IS NULL
            AND language IN ('ja','ko','zh') AND next>0 AND next<=total"""
        /** The technical draft receipt never implies a positive judgment.
         * Use the last volume event (withdrawals included), not a past
         * acceptance, another revision, or one reviewed region. Alias j is
         * the currently displayed job in all three queue surfaces. */
        internal const val REVIEW_DECISION="""CASE
            WHEN j.state<>'draft_verified' THEN ''
            WHEN j.output IS NULL OR j.model IS NULL OR j.next<>j.total OR j.total<=0 THEN 'review'
            WHEN NOT EXISTS(SELECT 1 FROM translation_locations i
                WHERE i.source_sha=j.sha AND i.revision=j.model AND i.draft=j.output
                AND i.source_location=j.source_location) THEN 'review'
            WHEN j.model LIKE 'mixed-certified-v1:%' AND EXISTS(SELECT 1 FROM reading_readiness r
                WHERE r.source=j.sha AND r.revision=j.model AND r.draft=j.output AND r.source_location=j.source_location
                AND r.state='ready' AND r.next=j.total) THEN 'technical'
            WHEN (SELECT c.kind='accepted' AND c.source_sha=j.sha AND c.revision=j.model
                    AND c.source_location=j.source_location AND c.draft_location=(
                        SELECT i.draft_location FROM translation_locations i
                        WHERE i.source_sha=j.sha AND i.revision=j.model AND i.draft=j.output)
                FROM comic_acceptance c WHERE c.draft_sha=j.output AND c.page=-1
                ORDER BY c.id DESC LIMIT 1) THEN 'lettering'
            WHEN (SELECT d.decision FROM prose_editions e
                JOIN prose_decisions d ON d.run=e.run AND d.draft=e.draft AND d.address=''
                WHERE e.source_sha=j.sha AND e.draft=j.output AND e.revision=j.model
                    AND e.language=j.language AND e.parts=j.total
                ORDER BY d.id DESC LIMIT 1)='accepted' THEN 'wording'
            ELSE 'review' END"""
        internal fun reviewLabel(decision:String)=when(decision){
            "wording"->"You accepted the wording"
            "lettering"->"You accepted the lettering"
            "technical"->"Reading evidence retained"
            else->"Draft ready for review"
        }
        internal fun locations(db:SQLiteDatabase,source:String,revision:String,draft:String):Locations?=
            db.rawQuery("""SELECT source_location,draft_location FROM translation_locations
                WHERE source_sha=? AND revision=? AND draft=?""",arrayOf(source,revision,draft)).use{
                if(it.moveToFirst())Locations(it.getLong(0),it.getLong(1)) else null
            }
        internal fun retainLocations(db:SQLiteDatabase,source:String,revision:String,draft:String,pair:Locations){
            check(db.inTransaction() && pair.source>0 && pair.draft>0 && pair.source!=pair.draft)
            db.execSQL("""INSERT OR IGNORE INTO translation_locations(
                source_sha,revision,draft,source_location,draft_location) VALUES(?,?,?,?,?)""",
                arrayOf(source,revision,draft,pair.source,pair.draft))
            check(locations(db,source,revision,draft)==pair){"The edition was issued for a different Library copy."}
        }
        internal fun cursorState(db:SQLiteDatabase,sha:String):CursorState?=
            db.rawQuery("""SELECT state,language,next,total,model,output,run_token,source_location,pause_generation
                FROM jobs WHERE sha=?""",arrayOf(sha)).use{r->
                if(!r.moveToFirst())null else CursorState(r.getString(0),r.getString(1),r.getInt(2),r.getInt(3),
                    r.getString(4),r.getString(5),r.getString(6),r.getLong(7),r.getLong(8))
            }

        /** One exact Pause can cross part boundaries, never an intervening
         * resume, a new wording run, a finished draft or another copy. Clearing
         * the live lease causes all later writes from that worker to fail. */
        internal fun pauseCurrent(db:SQLiteDatabase,sha:String,location:Long,expected:CursorState):Boolean{
            require(location>0 && (expected.location==0L || expected.location==location))
            require(expected.state=="queued" || expected.state=="running")
            val row=ContentValues().apply{
                put("source_location",location);put("state","paused");putNull("run_token")
                putNull("error");put("updated",System.currentTimeMillis())
            }
            return db.update("jobs",row,"sha=? AND state IN ('queued','running') AND language=? "+
                "AND pause_generation=? AND (source_location=? OR (CAST(? AS INTEGER)=0 AND source_location IS NULL))",
                arrayOf(sha,expected.language,expected.generation.toString(),location.toString(),
                    expected.location.toString()))==1
        }
        internal fun canCancel(job:CursorState):Boolean=job.language in setOf("ja","ko","zh") &&
            job.state in setOf("queued","running","paused","waiting_remote","blocked_engine","failed","wording_review","blocked_layout")

        /** The owner ends this request, not the book, technical checkpoints
         * or any earlier edition. Part leases may rotate while confirming;
         * a new generation, model, output or decision must never be stopped. */
        internal fun cancelCurrent(db:SQLiteDatabase,sha:String,location:Long,mime:String,
                                   expected:CursorState):Boolean{
            if(location<=0 || !canCancel(expected) ||
                (expected.location!=0L && expected.location!=location))return false
            db.beginTransactionNonExclusive()
            try{
                val live=cursorState(db,sha)?:return false
                val active=expected.state in setOf("queued","running") &&
                    live.state in setOf("queued","running")
                val same=if(active)expected.copy(state=live.state,lease=live.lease,
                    next=live.next,total=live.total,location=live.location) else expected
                if(same!=live || (live.location!=location &&
                    !(expected.location==0L && live.location==0L)))return false
                val row=ContentValues().apply{
                    put("state","cancelled");put("source_location",location)
                    putNull("run_token");putNull("error");put("updated",System.currentTimeMillis())
                }
                val changed=db.update("jobs",row,"sha=? AND mime=? AND state=? AND pause_generation=?",
                    arrayOf(sha,mime,live.state,live.generation.toString()))==1
                if(changed)db.setTransactionSuccessful()
                return changed
            }finally{db.endTransaction()}
        }
        internal fun canRetry(job:CursorState):Boolean=job.lease==null && job.language in setOf("ja","ko","zh") &&
            job.state in setOf("blocked_engine","failed","paused","waiting_remote","blocked_layout")

        /** Retry the job the owner reviewed, not a newer pause or failure.
         * The exact cursor comparison and queue admission share one writer. */
        internal fun retryCurrent(db:SQLiteDatabase,sha:String,location:Long,mime:String,expected:CursorState):Boolean{
            if(location<=0 || !canRetry(expected) ||
                (expected.location!=0L && expected.location!=location))return false
            db.beginTransactionNonExclusive()
            try{
                if(cursorState(db,sha)!=expected)return false
                val row=ContentValues().apply{
                    put("source_location",location);put("state","queued");putNull("error")
                    putNull("run_token");put("updated",System.currentTimeMillis())
                }
                val changed=db.update("jobs",row,"sha=? AND mime=? AND state=? AND pause_generation=?",
                    arrayOf(sha,mime,expected.state,expected.generation.toString()))==1
                if(changed)db.setTransactionSuccessful()
                return changed
            }finally{db.endTransaction()}
        }

        // The JobService may be recreated while its previous native inference
        // is unwinding. One process-local writer owns checkpoint files at a time.
        private val runLock=java.util.concurrent.locks.ReentrantLock(true)
        /** Share only the actual native translation residency. Download,
         * verification, unrelated module lanes and publication never take
         * this lock. The private acquisition adapter yields at checkpoints. */
        internal fun <T> nativeSlice(stop:()->Boolean,block:()->T):T{
            if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Translation paused")
            if(!runLock.tryLock())throw InterruptedIOException("Waiting for the local translation engine")
            try{return block()}finally{runLock.unlock()}
        }
        internal data class ScriptEvidence(val language:String?,val mixed:Boolean)
        internal fun scriptEvidence(text:String):ScriptEvidence{
            var kana=false;var hangul=false
            text.codePoints().forEach{c->
                when(Character.UnicodeScript.of(c)){
                    Character.UnicodeScript.HIRAGANA,Character.UnicodeScript.KATAKANA->kana=true
                    Character.UnicodeScript.HANGUL->hangul=true
                    else->Unit
                }
            }
            return when{
                kana&&hangul->ScriptEvidence(null,true)
                kana->ScriptEvidence("ja",false)
                hangul->ScriptEvidence("ko",false)
                else->ScriptEvidence(null,false)
            }
        }
        internal fun language(text:String):String?=scriptEvidence(text).language
        private fun derived(item:NexusRegistry.Item)=
            item.sourceKind=="nexus-translation" || item.sourceKind=="nexus-comic-release"
        internal fun supportsEdition(mime:String):Boolean=
            mime in setOf("text/plain","application/epub+zip",NexusDocxEdition.MIME)||
                NexusComicEdition.supports(mime)||NexusRasterEdition.supports(mime)

        internal fun independentMixedEpub(mime:String,authority:String)=independentMixedBook(mime,authority,false)
        internal fun mixedComicMime(mime:String)=mime in setOf("application/vnd.comicbook+zip","application/x-cbz","application/zip","application/x-zip-compressed")
        internal fun independentMixedBook(mime:String,authority:String,verifiedBook:Boolean)=
            authority=="conflicting-source-evidence"&&(mime=="application/epub+zip"||
                verifiedBook&&(mime in setOf("text/plain",NexusDocxEdition.MIME)||mixedComicMime(mime)))

        internal fun hasCjk(text:String):Boolean=text.codePoints().anyMatch{
            Character.UnicodeScript.of(it) in setOf(Character.UnicodeScript.HAN,Character.UnicodeScript.HIRAGANA,
                Character.UnicodeScript.KATAKANA,Character.UnicodeScript.HANGUL)
        }
    }
    fun enqueue(sha:String,mime:String,sample:String)=enqueue(sha,mime,sample,"[]")
    fun enqueue(sha:String,mime:String,sample:String,declaredLanguages:String){
        val item=NexusTranslationCopies.resolve(registry,sha,0L)?:return
        enqueue(sha,mime,sample,declaredLanguages,item.locationId)
    }
    fun enqueue(sha:String,mime:String,sample:String,declaredLanguages:String,location:Long){
        if(!hasCjk(sample))return
        val source=registry.findLocation(location,sha)?:return
        if(derived(source) || source.mime!=mime || registry.hasTranslationSource(sha))return
        val sole=registry.retainedResultIndex().use{
            NexusTranslationCopies.soleId(it.readableDatabase,sha)==location
        }
        val matches=if(sole)"(source_location IS NULL OR source_location=?)" else "source_location=?"
        val raw=org.json.JSONArray(declaredLanguages)
        val scripts=scriptEvidence(sample)
        val evidence=NexusEpubLanguage.choose(raw,scripts.language,scripts.mixed)
        // Mixed EPUBs are not assigned a guessed global translator. Their
        // actual scoped markup goes through the existing independently
        // certified per-block English acquisition path.
        val mixed=independentMixedBook(mime,evidence.authority,
            evidence.authority=="conflicting-source-evidence"&&(NexusTranslationReadingReadiness.standaloneBook(app,source)||
                NexusTranslationReadingReadiness.mixedIllustratedBook(app,source)))
        val language=if(mixed)"mul" else evidence.language
        val authority=if(mixed)"mixed-scoped" else evidence.authority
        val state=when{
            language=="zh"&&!NexusMarianEngine.chineseModelAvailable(app)->"deferred_language"
            language==null->"language_review"
            !supportsEdition(mime)->"blocked_layout"
            else->"queued"
        }
        val helper=DB(app)
        val wake:Boolean
        try{
            val row=ContentValues().apply{
                put("sha",sha);put("mime",mime);put("language",language?:"und");put("source_location",location)
                put("declared_languages",raw.toString());put("language_authority",authority)
                put("state",state);put("updated",System.currentTimeMillis());putNull("error")
                if(state=="blocked_layout")put("error","A layout-preserving native edition adapter is not yet validated")
                if(state=="deferred_language")put("error","Required offline Chinese translator unavailable; repair the installed translation resources. Private indexing is separate.")
                if(state=="language_review")put("error",if(evidence.authority=="conflicting-source-evidence")
                    "Declared source language and script evidence are conflicting; confirm the original language"
                    else "Source language ambiguous; confirm Japanese, Korean or Chinese")
            }
            val db=helper.writableDatabase
            db.beginTransactionNonExclusive()
            try{
                db.insertWithOnConflict("jobs",null,row,SQLiteDatabase.CONFLICT_IGNORE)
                // A later actual text-index pass can resolve ambiguity,
                // but must never override an explicit owner language.
                db.update("jobs",ContentValues().apply{put("declared_languages",raw.toString())},
                    "sha=? AND language_authority<>'owner' AND "+matches,
                    arrayOf(sha,location.toString()))
                if(language!=null||evidence.authority=="conflicting-source-evidence"){
                    val revised=ContentValues(row).apply{remove("sha");remove("mime")}
                    // Never overwrite an owner choice, an active invocation
                    // or a verified edition. Only unresolved source states.
                    db.update("jobs",revised,"sha=? AND language_authority<>'owner' AND state IN ('language_review','deferred_language','blocked_layout') "+
                        "AND "+matches,arrayOf(sha,location.toString()))
                }
                wake=state=="queued" && cursorState(db,sha)?.state in setOf("queued","running")
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }finally{helper.close()}
        if(wake)schedule()
    }
    fun schedule(){NexusBookWake.TRANSLATION.request(app)}
    /** Recover only already admitted work after app/OS process restart.
     * User-paused, cancelled, and review-held jobs remain held. */
    fun resumePersisted(){
        reconcileChineseModelAvailability()
        rearmPriorComicDrafts()
        rearmMixedEpubs()
        rearmMixedIllustrated()
        rearmLocalSources()
        if(hasPending())schedule()
    }
    /** Prior drafts may include environmental lettering. Resume them
     * under the speech-only policy, including v7 rows predating readiness.
     * A retained clean publication stays readable, and all prior corrections,
     * acceptance decisions and original bytes remain intact. */
    private fun rearmPriorComicDrafts(){
        DB(app).use{h->
            val db=h.writableDatabase
            var after=""
            while(true){
                val rows=db.rawQuery("""SELECT sha,model,output,source_location FROM jobs
                    WHERE sha>? AND state='draft_verified' AND source_location IS NOT NULL AND output IS NOT NULL
                    AND (model LIKE '%:comic-page-dialogue-v7:%' OR model LIKE '%:comic-page-dialogue-v8:%' OR
                        (model LIKE '%:comic-page-dialogue-v9-enclosed-only:%' AND model NOT LIKE '%:history-rebind-v1:%'
                          AND (EXISTS(SELECT 1 FROM comic_wording w WHERE w.source_sha=jobs.sha)
                            OR EXISTS(SELECT 1 FROM comic_dialogue_events e WHERE e.source_sha=jobs.sha
                              AND e.ordered_keys IS NOT NULL AND e.id=(SELECT MAX(x.id) FROM comic_dialogue_events x
                                WHERE x.source_sha=e.source_sha AND x.language=e.language AND x.page=e.page)))))
                    AND NOT EXISTS(SELECT 1 FROM reading_readiness r WHERE r.source=jobs.sha AND r.revision=jobs.model
                        AND r.draft=jobs.output AND (r.state='ready' OR r.release_sha IS NOT NULL))
                    ORDER BY sha LIMIT 128""",arrayOf(after)).use{r->
                    buildList{while(r.moveToNext())add(arrayOf(r.getString(0),r.getString(1),r.getString(2),r.getLong(3).toString()))}
                }
                if(rows.isEmpty())break
                for(row in rows){
                    after=row[0]
                    // v7 had a separate acceptance/release ledger. An
                    // acceptance alone is not a reading file. Preserve an
                    // existing usable release, including a verified remote
                    // survivor; reprocess only a missing publication.
                    val retained=registry.retainedResultIndex().use{index->
                        index.readableDatabase.rawQuery("""SELECT l.id,l.sha256 FROM locations l
                            JOIN content_relations x ON x.output_sha=l.sha256
                            WHERE l.source_kind='nexus-comic-release' AND l.account_key='device'
                            AND x.kind='translated_from' AND x.source_sha=?""",arrayOf(row[2])).use{r->
                            var found=false
                            while(!found&&r.moveToNext()){
                                val item=registry.findLocation(r.getLong(0),r.getString(1))
                                found=item!=null&&(registry.localPresent(item)||registry.recordedEvictionReadSurvivor(item)!=null)
                            }
                            found
                        }
                    }
                    if(retained)continue
                    db.execSQL("""UPDATE jobs SET state='queued',next=0,error=NULL,updated=?,run_token=NULL
                        WHERE sha=? AND model=? AND output=? AND source_location=? AND state='draft_verified'
                        AND NOT EXISTS(SELECT 1 FROM reading_readiness r WHERE r.source=jobs.sha AND r.revision=jobs.model
                            AND r.draft=jobs.output AND (r.state='ready' OR r.release_sha IS NOT NULL))""",
                        arrayOf(System.currentTimeMillis(),row[0],row[1],row[2],row[3]))
                }
            }
        }
    }
    private fun supportedQueueLanguages()=if(NexusMarianEngine.chineseModelAvailable(app))"('ja','ko','zh','mul')" else "('ja','ko','mul')"
    /** Keep old working editions and explicit owner selections untouched.
     * EPUB occurrence corrections may enter the exact whole-node projection
     * path. A legacy standalone document keeps its original cut contract. */
    private fun rearmMixedEpubs(){
        DB(app).use{h->
            val db=h.writableDatabase
            db.execSQL("""UPDATE jobs SET language='mul',language_authority='mixed-scoped',state='queued',next=0,total=0,
                error=NULL,run_token=NULL,updated=?
                WHERE mime='application/epub+zip' AND language_authority<>'owner' AND source_location IS NOT NULL
                  AND output IS NULL
                  AND ((state='language_review' AND (language_authority='conflicting-source-evidence' OR error LIKE 'Existing passage-specific corrections need%'))
                    OR (state='failed' AND (error LIKE 'Multilingual readable block%' OR error LIKE 'Conflicting readable source language%' OR error LIKE 'Mixed readable attribute%' OR error LIKE 'Conflicting readable attribute%')))""",
                arrayOf(System.currentTimeMillis()))
            // Standalone TXT/Word are books only with exact retained
            // physical Book destination evidence. Never convert an
            // arbitrary document just because its scripts are mixed.
            var after=""
            while(true){
                val page=db.rawQuery("""SELECT sha,mime,source_location FROM jobs WHERE sha>? AND mime IN ('text/plain',?)
                    AND language_authority<>'owner' AND source_location IS NOT NULL AND output IS NULL
                    AND NOT EXISTS(SELECT 1 FROM prose_edits e WHERE e.source_sha=jobs.sha)
                    AND ((state='language_review' AND language_authority='conflicting-source-evidence')
                    OR (state='failed' AND (error LIKE 'Multilingual readable block%' OR error LIKE 'Conflicting readable source language%' OR error LIKE 'Mixed readable attribute%' OR error LIKE 'Conflicting readable attribute%')))
                    ORDER BY sha LIMIT 128""",arrayOf(after,NexusDocxEdition.MIME)).use{r->
                    buildList{while(r.moveToNext())add(Triple(r.getString(0),r.getString(1),r.getLong(2)))}
                }
                if(page.isEmpty())break
                for((sha,mime,location) in page){
                    after=sha
                    val original=registry.findLocation(location,sha)?:continue
                    if(original.mime!=mime||!NexusTranslationReadingReadiness.standaloneBook(app,original))continue
                    db.execSQL("""UPDATE jobs SET language='mul',language_authority='mixed-scoped',state='queued',next=0,total=0,error=NULL,
                        run_token=NULL,updated=? WHERE sha=? AND source_location=? AND language_authority<>'owner'
                        AND ((state='language_review' AND language_authority='conflicting-source-evidence')
                        OR (state='failed' AND (error LIKE 'Multilingual readable block%' OR error LIKE 'Conflicting readable source language%' OR error LIKE 'Mixed readable attribute%' OR error LIKE 'Conflicting readable attribute%')))
                        AND output IS NULL AND NOT EXISTS(SELECT 1 FROM prose_edits e WHERE e.source_sha=jobs.sha)""",
                        arrayOf(System.currentTimeMillis(),sha,location))
                }
            }
            if(NexusMarianEngine.chineseModelAvailable(app))
                db.execSQL("""UPDATE jobs SET state='queued',error=NULL,run_token=NULL,updated=?
                    WHERE language='mul' AND language_authority='mixed-scoped' AND state='deferred_language'""",
                    arrayOf(System.currentTimeMillis()))
        }
    }
    /** Recover previously held mixed-language illustrated archives only
     * when they are admitted books. A generic ZIP in Assets/Games never
     * becomes a comic just because some members contain Asian lettering. */
    private fun rearmMixedIllustrated(){
        DB(app).use{h->
            val db=h.writableDatabase;var after=""
            while(true){
                val rows=db.rawQuery("""SELECT sha,mime,source_location FROM jobs WHERE sha>? AND
                    mime IN ('application/vnd.comicbook+zip','application/x-cbz','application/zip','application/x-zip-compressed')
                    AND source_location IS NOT NULL AND output IS NULL AND language_authority<>'owner'
                    AND state='language_review' AND (language_authority='conflicting-source-evidence' OR error LIKE 'Existing illustrated wording, order or withdrawal must retain%') ORDER BY sha LIMIT 128""",arrayOf(after)).use{r->
                    buildList{while(r.moveToNext())add(Triple(r.getString(0),r.getString(1),r.getLong(2)))}}
                if(rows.isEmpty())break
                for((sha,mime,location) in rows){
                    after=sha
                    val original=registry.findLocation(location,sha)?:continue
                    if(original.mime!=mime||!NexusTranslationReadingReadiness.mixedIllustratedBook(app,original)||!NexusMixedComicAuthority.snapshot(db,sha).rebindable)continue
                    db.execSQL("""UPDATE jobs SET language='mul',language_authority='mixed-scoped',state='queued',next=0,total=0,error=NULL,
                        run_token=NULL,updated=? WHERE sha=? AND source_location=? AND output IS NULL AND state='language_review'
                        AND (language_authority='conflicting-source-evidence' OR error LIKE 'Existing illustrated wording, order or withdrawal must retain%')""",arrayOf(System.currentTimeMillis(),sha,location))
                }
            }
        }
    }
    /** Positive selected source authority only. Never resurrect the historical
     * Han-only inference, owner pauses/cancellations, or prior verified work.
     * Missing required artifacts retain exact cursors and a deferred state. */
    private fun reconcileChineseModelAvailability(){
        DB(app).use{helper->
            val db=helper.writableDatabase
            if(!NexusMarianEngine.chineseModelAvailable(app)){
                db.execSQL("UPDATE jobs SET state='deferred_language',error='Required offline Chinese translator unavailable; repair the installed translation resources',run_token=NULL "+
                    "WHERE language='zh' AND state IN ('queued','running')")
                return
            }
            var after=""
            while(true){
                val rows=db.rawQuery("""SELECT sha,mime,language_authority,declared_languages,source_location FROM jobs
                    WHERE language='zh' AND state='deferred_language' AND sha>? ORDER BY sha LIMIT 256""",arrayOf(after)).use{r->
                    buildList{while(r.moveToNext())add(arrayOf(r.getString(0),r.getString(1),r.getString(2),r.getString(3),r.getLong(4).toString()))}
                }
                if(rows.isEmpty())break
                for(row in rows){
                    after=row[0]
                    val authority=row[2]
                    val proved=authority=="owner"||authority=="source-metadata"&&runCatching{
                        NexusEpubLanguage.choose(org.json.JSONArray(row[3]),null).language=="zh"
                    }.getOrDefault(false)
                    if(!proved)continue
                    val location=row[4].toLongOrNull()?:continue
                    if(location<=0||registry.findLocation(location,row[0])?.mime!=row[1])continue
                    val supported=supportsEdition(row[1])
                    db.update("jobs",ContentValues().apply{
                        put("state",if(supported)"queued"else "blocked_layout")
                        if(supported)putNull("error")else put("error","Native edition adapter unavailable")
                        putNull("run_token")
                    },"sha=? AND language='zh' AND state='deferred_language' AND source_location=? AND language_authority=?",
                        arrayOf(row[0],location.toString(),authority))
                }
            }
        }
    }

    /** Called after an explicitly selected original becomes locally
     * available. No network or media read is performed here; the worker
     * reauthenticates bytes and exact selection before actual translation. */
    internal fun sourceAvailableLocally(sha:String){
        if(rearmLocalSources(sha)>0)schedule()
    }

    private fun rearmLocalSources(onlySha:String?=null):Int{
        var changed=0;var after=""
        DB(app).use{helper->
            val db=helper.writableDatabase
            while(true){
                val filter=if(onlySha==null)"sha>?" else "sha=? AND sha>?"
                val arguments=if(onlySha==null)arrayOf(after)else arrayOf(onlySha,after)
                val page=db.rawQuery("SELECT sha,source_location,mime FROM jobs WHERE state='waiting_remote' "+
                    "AND language IN "+supportedQueueLanguages()+" AND $filter ORDER BY sha LIMIT 256",arguments).use{rows->
                    buildList{while(rows.moveToNext())add(Triple(rows.getString(0),rows.getLong(1),rows.getString(2)))}
                }
                if(page.isEmpty())break
                for((sha,location,mime)in page){
                    after=sha
                    val item=registry.findLocation(location,sha)?:continue
                    if(item.mime!=mime||!NexusTranslationInput.locallyAvailable(app,registry,item))continue
                    changed=Math.addExact(changed,db.update("jobs",ContentValues().apply{
                        put("state","queued");putNull("error");putNull("run_token")
                    },"sha=? AND source_location=? AND mime=? AND state='waiting_remote'",
                        arrayOf(sha,location.toString(),mime)))
                }
                if(onlySha!=null)break
            }
        }
        return changed
    }
    data class ActivityEntry(val sha:String,val name:String,val language:String,val state:String,
        val next:Int,val total:Int,val detail:String,val location:Long=0L,val review:String="")
    /** A bounded view of the existing durable translation queue. */
    fun activityPage(limit:Int=16):List<ActivityEntry>{
        require(limit in 1..100)
        val helper=DB(app)
        val rows=try{
            helper.readableDatabase.rawQuery("SELECT sha,language,state,next,total,error,source_location,$REVIEW_DECISION FROM jobs j "+
                "WHERE state NOT IN ('deferred_language','cancelled') ORDER BY CASE WHEN state IN ('running','queued') THEN 0 "+
                "WHEN state IN ('wording_review','failed','waiting_remote','blocked_engine','language_review','blocked_layout','paused') THEN 1 ELSE 2 END,updated DESC LIMIT ?",
                arrayOf(limit.toString())).use{c->
                buildList{while(c.moveToNext())add(ActivityEntry(c.getString(0),"",c.getString(1),c.getString(2),
                    c.getInt(3),c.getInt(4),c.getString(5).orEmpty(),c.getLong(6),c.getString(7)))}
            }
        }finally{helper.close()}
        return rows.map{row->
            val item=if(row.location>0L)registry.findLocation(row.location,row.sha) else null
            val missing=if(row.location>0)"Unavailable original" else "Choose original · "+row.sha.take(8)
            row.copy(name=item?.displayName?:missing,location=item?.locationId?:0L)
        }
    }
    /** Han alone isn't language evidence. Only a confirmed language on
     * this exact original may suppress automatic OCR language selection. */
    fun ownerOcrLanguage(sha:String):String?=DB(app).use { helper->
        helper.readableDatabase.rawQuery("""SELECT language FROM jobs WHERE sha=?
            AND language_authority='owner' AND language IN ('ja','ko','zh')""",arrayOf(sha)).use {
            if(it.moveToFirst())it.getString(0) else null
        }
    }
    internal data class CursorState(val state:String,val language:String,val next:Int,val total:Int,
                                   val model:String?,val output:String?,val lease:String?,val location:Long=0L,
                                   val generation:Long=0L)
    internal fun cursorState(sha:String):CursorState?=DB(app).use{cursorState(it.readableDatabase,sha)}

    fun status(sha:String):String{
        val helper=DB(app)
        try{helper.readableDatabase.rawQuery("SELECT state,next,total,error,output,language,$REVIEW_DECISION FROM jobs j WHERE sha=?",arrayOf(sha)).use{c->
            if(!c.moveToFirst())return "Awaiting private text index / CJK language evidence"
                if(c.getString(0)=="cancelled")return "Translation cancelled. Your original and earlier editions are unchanged."
            if(c.getString(0)=="wording_review")return "Translation wording has not passed verification. The original and completed translations are preserved."
            if(c.getString(5) in setOf("zh","mul")&&c.getString(0)=="deferred_language")return "Required offline Chinese translator unavailable; repair the installed translation resources.\n"+
                runCatching{NexusBookIndex(app).status(sha)}.getOrDefault("Private index status unavailable.")
            if(c.getString(0)=="draft_verified" && !c.isNull(4)){
                val decision=c.getString(6)
                return if(decision=="wording" || decision=="lettering")
                    reviewLabel(decision)+" of this independent edition."
                else NexusTranslationReadingReadiness.status(app,sha)?:
                    ("English processing retained; verified reading output pending. The original is unchanged."+(c.getString(3)?.let{"\n"+it}?:""))
            }
            val label=when(c.getString(0)){
                "queued"->"Waiting to translate"
                "running"->"Translating on this phone"
                "paused"->"Translation paused"
                "blocked_engine"->"Translator unavailable"
                "blocked_layout"->"Unsupported book layout"
                "waiting_remote"->"Waiting for the original"
                "language_review"->"Source language not yet established"
                "failed"->"Translation interrupted"
                "source_english"->"Existing verified English edition retained"
                else->"Translation status unavailable"
            }
            return label+(if(c.getInt(2)>0)" · "+c.getInt(1)+" / "+c.getInt(2)+" parts" else "")+
                (c.getString(3)?.let{"\n"+it}?:"")
        }}finally{helper.close()}
    }
    /** Explicit language evidence applies to this exact verified original.
     * Changing the choice cannot overwrite an accepted prior draft or an
     * active job. Chinese waits for verified model availability. */
    fun confirmLanguage(sha:String,language:String,location:Long){
        val current=cursorState(sha)
        check(current?.state!="cancelled"){"Choose a new run from the cancelled translation."}
        confirmLanguage(sha,language,location,current)
    }
    internal fun confirmLanguage(sha:String,language:String,location:Long,expected:CursorState?){
        require(language in setOf("ja","ko","zh")){"Unsupported source language"}
        val item=registry.findLocation(location,sha)?:throw IOException("Verified original unavailable")
        require(!derived(item)&&NexusBookIndex.supported(item.mime)&&!registry.hasTranslationSource(sha)){"Choose an original book"}
        val helper=DB(app)
        try{
            val db=helper.writableDatabase
            db.beginTransactionNonExclusive()
            try{
                val existing=cursorState(db,sha)
                check(existing==expected){"Translation changed. Check its status before starting a new run."}
                check(existing==null || existing.location==0L || existing.location==location){
                    "Reopen the original selected for this translation."
                }
                require(existing?.state !in setOf("running","queued")){"Pause the active translation before changing language"}
                val state=when{
                    language=="zh"&&!NexusMarianEngine.chineseModelAvailable(app)->"deferred_language"
                    !supportsEdition(item.mime)->"blocked_layout"
                    else->"queued"
                }
                val row=ContentValues().apply{
                    put("sha",sha);put("mime",item.mime);put("language",language);put("source_location",location)
                    put("language_authority","owner");put("state",state)
                    put("updated",System.currentTimeMillis());putNull("run_token")
                    put("error",when(state){
                        "deferred_language"->"Required offline Chinese translator unavailable; repair the installed translation resources. Private indexing is separate."
                        "blocked_layout"->"Native edition adapter unavailable"
                        else->null
                    })
                    if(existing==null || existing.language!=language || existing.state=="cancelled"){
                        put("next",0);put("total",0);putNull("model");putNull("output")
                    }
                }
                if(existing==null)db.insertOrThrow("jobs",null,row)
                else if(existing.state=="draft_verified" && existing.language==language)
                    db.execSQL("UPDATE jobs SET language_authority='owner' WHERE sha=?",arrayOf(sha))
                else check(db.update("jobs",row,"sha=?",arrayOf(sha))==1)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }finally{helper.close()}
        if(language!="zh"||NexusMarianEngine.chineseModelAvailable(app))schedule()
    }
    internal fun retry(sha:String,location:Long,expected:CursorState){
        check(expected.language!="zh"||NexusMarianEngine.chineseModelAvailable(app)){"Required verified Chinese translator unavailable"}
        val item=checkNotNull(registry.findLocation(location,sha)){"Restore the selected original first."}
        check(!derived(item) && supportsEdition(item.mime) && !registry.hasTranslationSource(sha)){"Choose a supported original book."}
        DB(app).use{h->
            check(retryCurrent(h.writableDatabase,sha,location,item.mime,expected)){
                "The translation changed. Review it before retrying or resuming."
            }
        }
        schedule()
    }

    internal fun retryUnavailableCloudSources(){
        val helper=DB(app)
        val changed=try{
            helper.writableDatabase.update("jobs",ContentValues().apply{put("state","queued");putNull("error")},
                "state='waiting_remote' AND updated<=?",arrayOf((System.currentTimeMillis()-120_000L).toString()))
        }finally{helper.close()}
        if(changed>0)schedule()
    }
    internal fun comicCorrections(sha:String):NexusComicReviewPolicy.Corrections{
        val h=DB(app)
        try{
            val rows=mutableListOf<NexusComicReviewPolicy.Correction>()
            h.readableDatabase.rawQuery("SELECT page,region_key,source_text,english FROM comic_wording WHERE source_sha=? ORDER BY page,region_key",arrayOf(sha)).use{c->
                while(c.moveToNext())rows.add(NexusComicReviewPolicy.Correction(c.getInt(0),c.getString(1),c.getString(2),c.getString(3)))
            }
            return NexusComicReviewPolicy.Corrections(rows)
        }finally{h.close()}
    }
    internal fun recordDialogueOrder(source:String,draft:String,revision:String,page:Int,language:String,
            original:List<String>,chosen:List<String>?,sourceLocation:Long,draftLocation:Long,stop:()->Boolean){
        checkStop(stop)
        val item=registry.findLocation(sourceLocation,source)?:error("Restore the reviewed original")
        val output=registry.findLocation(draftLocation,draft)?:error("Restore the reviewed draft")
        require(NexusComicEdition.supports(item.mime) && NexusComicEdition.supports(output.mime))
        NexusCloudRetention.requireProcessingSource(app,item)
        checkStop(stop)
        NexusCloudRetention.requireProcessingSource(app,output)
        checkStop(stop)
        require(registry.translationSourceMatches(draft,source,revision)){"Draft provenance changed"}
        DB(app).use{helper->
            val db=helper.writableDatabase
            db.beginTransactionNonExclusive()
            try{
                locations(db,source,revision,draft)?.let{check(it==Locations(sourceLocation,draftLocation)){
                    "Open the exact Library copies used for this edition."
                }}
                NexusComicAcceptance.invalidate(db,draft,page)
                NexusComicDialogueHistory.record(db,source,draft,revision,sourceLocation,draftLocation,
                    page,language,original,chosen)
                NexusTranslationCopies.retain(db,source,sourceLocation)
                checkStop(stop)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
        schedule()
    }
    internal fun comicDecisions(draft:String,page:Int):Map<String,String>{
        val h=DB(app)
        try{
            val result=linkedMapOf<String,String>()
            h.readableDatabase.rawQuery("SELECT region_key,decision FROM comic_review_events WHERE draft_sha=? AND page=? ORDER BY id",arrayOf(draft,page.toString())).use{c->
                while(c.moveToNext())result[c.getString(0)]=c.getString(1)
            }
            return result
        }finally{h.close()}
    }
    /** Owner review of an immutable draft. A wording correction is scoped to
     * an exact source page and OCR geometry; it is not a series glossary or
     * permission to erase unknown artwork. The prior edition remains registered. */
    internal fun recordComicReview(source:String,draft:String,revision:String,page:Int,
            entry:NexusComicReviewPolicy.Entry,decision:String,english:String,
            sourceLocation:Long,draftLocation:Long,expected:String?,files:NexusComicReviewFiles?=null,stop:()->Boolean){
        checkStop(stop)
        val original=registry.findLocation(sourceLocation,source)?:error("Restore the reviewed original")
        val output=registry.findLocation(draftLocation,draft)?:error("Restore the reviewed draft")
        require(decision in setOf("reviewed","needs_revision","abstain","correct"))
        val session=files?.takeUnless{decision=="correct"}
        if(session!=null)session.verifyPair(app,registry,original,output,true,stop)
        else{
            NexusEditionReadback.verify(app,original,stop)
            checkStop(stop)
            NexusEditionReadback.verify(app,output,stop)
        }
        checkStop(stop)
        require(page>=0&&registry.translationSourceMatches(draft,source,revision)){"Draft provenance changed"}
        if(decision=="correct"){
            require(entry.editable&&NexusComicReviewPolicy.validWording(english)){"No safe wording correction for this region"}
            NexusLorePolicy.checked(entry.source,english,lore.snapshot(source).terms)
        }
        val h=DB(app)
        try{
            val db=h.writableDatabase;db.beginTransactionNonExclusive()
            try{
                checkStop(stop)
                val prior=db.rawQuery("""SELECT decision FROM comic_review_events
                    WHERE source_sha=? AND draft_sha=? AND revision=? AND page=? AND region_key=?
                    ORDER BY id DESC LIMIT 1""",arrayOf(source,draft,revision,page.toString(),entry.key)).use{
                    if(it.moveToFirst())it.getString(0)else null
                }
                require(prior==expected){"This region was reviewed elsewhere. Reopen it before saving."}
                if(decision=="correct"){
                    require(db.rawQuery("SELECT 1 FROM jobs WHERE sha=? AND output=? AND model=? AND state='draft_verified'",arrayOf(source,draft,revision)).use{it.moveToFirst()}){"A newer translation is active or available; review that draft"}
                }
                locations(db,source,revision,draft)?.let{check(it==Locations(sourceLocation,draftLocation)){
                    "Open the exact Library copies used for this edition."
                }}
                NexusComicAcceptance.invalidate(db,draft,page)
                val event=db.insertOrThrow("comic_review_events",null,ContentValues().apply{
                    put("source_sha",source);put("draft_sha",draft);put("revision",revision);put("page",page)
                    put("region_key",entry.key);put("source_text",entry.source);put("decision",decision)
                    put("english",english);put("reviewed",System.currentTimeMillis())
                })
                if(decision=="correct"){
                    check(db.insertWithOnConflict("comic_wording",null,ContentValues().apply{
                        put("source_sha",source);put("page",page);put("region_key",entry.key);put("source_text",entry.source)
                        put("english",english);put("event_id",event)
                    },SQLiteDatabase.CONFLICT_REPLACE)>=0)
                    check(db.update("jobs",ContentValues().apply{
                        put("state","queued");put("next",0);put("total",0);putNull("model");putNull("run_token");putNull("error")
                        put("updated",System.currentTimeMillis())
                    },"sha=? AND output=? AND state='draft_verified'",arrayOf(source,draft))==1)
                    NexusTranslationCopies.retain(db,source,sourceLocation)
                }
                session?.recheck(registry,original,output)
                checkStop(stop)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }finally{h.close()}
        if(decision=="correct")schedule()
    }
    fun regenerate(sha:String,location:Long){
        val changed=DB(app).use{helper->
            helper.writableDatabase.update("jobs",ContentValues().apply{
                put("state","queued");put("next",0);put("total",0);putNull("model");putNull("output")
                putNull("error");putNull("run_token");put("updated",System.currentTimeMillis())
                put("source_location",location)
            },"sha=? AND language IN "+supportedQueueLanguages()+" AND state NOT IN ('running','queued','paused','cancelled') "+
                "AND (source_location IS NULL OR source_location=?)",arrayOf(sha,location.toString()))==1
        }
        if(changed)schedule()
    }
    internal fun pause(sha:String,location:Long,expected:CursorState):Boolean=
        DB(app).use{pauseCurrent(it.writableDatabase,sha,location,expected)}
    internal fun cancel(sha:String,location:Long,mime:String,expected:CursorState):Boolean=
        DB(app).use{cancelCurrent(it.writableDatabase,sha,location,mime,expected)}.also{if(it)schedule()}
    private fun hasPending():Boolean{
        val helper=DB(app)
        try{val db=helper.readableDatabase;return db.rawQuery("SELECT 1 FROM jobs WHERE language IN "+supportedQueueLanguages()+" AND state IN ('queued','running') LIMIT 1",null).use{it.moveToFirst()}||
            NexusTranslationReadingReadiness.pending(db)}
        finally{helper.close()}
    }
    private fun claim(preferred:Work?):Work?{
        val helper=DB(app)
        try{
            val db=helper.writableDatabase
            db.beginTransaction()
            try{
                val token=java.util.UUID.randomUUID().toString()
                fun select(where:String,args:Array<String>?):Work?=db.rawQuery(
                    "SELECT sha,mime,language,next,model,source_location FROM jobs WHERE $where",args).use{c->
                    if(c.moveToFirst())Work(c.getString(0),c.getString(1),c.getString(2),c.getInt(3),
                        c.getString(4),token,c.getLong(5))else null
                }
                // A short, exclusive preference for the exact following
                // part avoids repeatedly reopening the model while several
                // books are queued. A pause, new revision or changed cursor
                // loses that preference immediately, under the same lock.
                val job=preferred?.let{w->
                    val model=w.model?:return@let null
                    if(w.location<=0||w.language=="zh"&&!NexusMarianEngine.chineseModelAvailable(app))return@let null
                    select(RESUME_CURSOR,arrayOf(w.sha,w.mime,w.language,w.next.toString(),model,w.location.toString()))
                }?:select("language IN "+supportedQueueLanguages()+" AND state IN ('queued','running') ORDER BY updated ASC,rowid ASC LIMIT 1",null)
                if(job!=null){
                    check(db.update("jobs",ContentValues().apply{put("state","running");put("run_token",token);put("updated",System.currentTimeMillis())},
                        "sha=? AND state IN ('queued','running')",arrayOf(job.sha))==1){"Translation claim changed"}
                }
                db.setTransactionSuccessful()
                return job
            }finally{db.endTransaction()}
        }finally{helper.close()}
    }
    private fun owns(db:SQLiteDatabase,job:Work)=db.rawQuery(
        "SELECT 1 FROM jobs WHERE sha=? AND state='running' AND run_token=?",arrayOf(job.sha,job.token)
    ).use{it.moveToFirst()}

    private fun update(job:Work,state:String,error:String?=null,next:Int?=null,total:Int?=null,
                       model:String?=null,output:String?=null,pair:Locations?=null,certificate:JSONObject?=null):Boolean{
        val helper=DB(app)
        try{val row=ContentValues().apply{
            put("state",state);put("error",error);put("updated",System.currentTimeMillis())
            next?.let{put("next",it)};total?.let{put("total",it)};model?.let{put("model",it)};output?.let{put("output",it)}
            if(state!="running")putNull("run_token")
        }
        val db=helper.writableDatabase
        if(state!="draft_verified")
            return db.update("jobs",row,"sha=? AND state='running' AND run_token=?",arrayOf(job.sha,job.token))==1
        db.beginTransactionNonExclusive()
        try {
            val issued=checkNotNull(pair)
            check(job.location==0L || issued.source==job.location)
            val draft=checkNotNull(output)
            val revision=checkNotNull(model)
            if(!NexusComicEdition.supports(job.mime)&&certificate==null)NexusProseReview.publish(db,job.sha,draft,revision,job.token)
            row.put("source_location",issued.source)
            val ok=db.update("jobs",row,"sha=? AND state='running' AND run_token=? "+
                "AND (source_location IS NULL OR source_location=?)",arrayOf(job.sha,job.token,issued.source.toString()))==1
            if(ok){
                retainLocations(db,job.sha,revision,draft,issued)
                if(certificate==null)NexusTranslationReadingReadiness.enqueue(db,job.sha,revision,draft,issued)
                else NexusTranslationReadingReadiness.enqueueCertifiedMixed(db,job.sha,revision,draft,issued,job.mime,checkNotNull(total),certificate)
                if(job.mime=="application/epub+zip")db.delete("epub_source_parts","source_sha=?",arrayOf(job.sha))
                if(job.mime=="text/plain")NexusTextBlocks.clear(db,NexusProseReview.run(job.sha,revision))
                db.setTransactionSuccessful()
            }
            return ok
        }finally{db.endTransaction()}
        }
        finally{helper.close()}
    }
    private fun utf8(bytes:ByteArray):String=Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    /** Actual native candidate comparison from the admitted source dialogue
     * neighbors. No contextual inference crosses an ambiguous page order or
     * an unresolved lettering group. Explicit correction remains outermost. */
    private fun comicContext(text:String,engine:NexusMarianEngine,memory:NexusLoreStore.Snapshot,
            previous:NexusProseContext.Prior?,next:String?,stop:()->Boolean):String{
        var prior=previous;var cursor=0
        val container=NexusLorePolicy.digest(text)
        return NexusProseSpans.translate(text,memory.terms,engine::fitsEditionSpan,stop){span->
            val at=text.indexOf(span,cursor)
            check(at>=cursor){"Comic source occurrence changed"}
            cursor=at+span.length
            val following=NexusProseContext.following(text,cursor,container,engine::fitsLookahead,stop)
                ?:next?.let{NexusProseContext.following(it,0,NexusLorePolicy.digest(it),engine::fitsLookahead,stop)}
            val wording=memory.terms[span]?.let{NexusLorePolicy.checked(span,it,memory.terms)}
                ?:engine.translateWindow(app,span,memory.terms,NexusProseContext.Window(prior,following),stop).english
            prior=NexusProseContext.Prior(NexusLorePolicy.digest(container+":"+at+":"+span),span,wording)
            wording
        }
    }
    private fun translated(text:String,engine:NexusMarianEngine,memory:NexusLoreStore.Snapshot,stop:()->Boolean,
            review:NexusProseReview.Recorder?=null,nextSource:String?=null):String{
        val terms=if(review?.wholeTerms==true)memory.terms else emptyMap()
        val contextual=review?.editionContext==true
        val sourceContainer=if(contextual)NexusLorePolicy.digest(text) else ""
        var cursor=0
        val fits:(String)->Boolean=if(contextual)engine::fitsEditionSpan else engine::fitsContext
        return NexusProseSpans.translate(text,terms,fits,stop) { passage ->
            checkStop(stop)
            fun infer()=lore.translate(memory,engine.identity+":paragraph-v2",passage){engine.translate(passage,stop)}
            val following=if(contextual){
                val at=text.indexOf(passage,cursor)
                // No guessed occurrence can provide source context.
                check(at>=cursor){"Unable to bind exact following source occurrence"}
                cursor=at+passage.length
                NexusProseContext.following(text,cursor,sourceContainer,engine::fitsLookahead,stop)
                    ?:nextSource?.let{NexusProseContext.following(it,0,NexusLorePolicy.digest(it),engine::fitsLookahead,stop)}
            }else null
            val historyFits:((List<NexusProseContext.Prior>)->Boolean)?=
                if(contextual)({history->engine.fitsHistory(history,passage)}) else null
            if(review==null)infer() else review.passage(passage,following,stop,historyFits){window->
                val prior=window.prior
                if(!review.paired)NexusProseContext.Pick(infer())
                else if(review.editionContext){
                    // The actual edition-conditioned model receives the
                    // exact prior, following source and recurrent aligned
                    // phrases. This evidence never enters shared series
                    // sentence memory or an owner glossary.
                    if(memory.terms.containsKey(passage))NexusProseContext.Pick(NexusLorePolicy.checked(passage,memory.terms.getValue(passage),memory.terms))
                    else engine.translateWindow(app,passage,memory.terms,window,stop)
                }else{
                    // Context-free terms remain owner-controlled. Keep a
                    // contextual answer out of unrelated sentence caches.
                    val memoryKey=engine.identity+NexusProseContext.MARKER+":"+(prior?.fingerprint?:"standalone")
                    var compared=0
                    val english=lore.translate(memory,memoryKey,passage){
                        val pick=engine.translatePassage(app,passage,memory.terms,prior,stop)
                        compared=pick.compared
                        pick.english
                    }
                    NexusProseContext.Pick(english,compared)
                }
            }
        }
    }
    private fun partIdentity(p:Work,index:Int,member:String)=
        NexusTranslationCheckpoint.Identity(p.sha,checkNotNull(p.model),index,member)

    private fun rewindPart(p:Work,index:Int,total:Int){
        if(!update(p,"running",next=index,total=total,model=p.model))throw InterruptedException()
    }
    private fun checkStop(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()}
    private fun txt(item:NexusRegistry.Item,work:File,p:Work,engine:NexusMarianEngine,
            memory:NexusLoreStore.Snapshot,stop:()->Boolean,review:NexusProseReview.Recorder):File? {
        val selected=NexusTranslationInput.selectedUri(app,NexusRegistry(app),item)
        fun open()=app.contentResolver.openInputStream(selected)?:throw IOException("Text original unavailable")
        val run=NexusProseReview.run(p.sha,checkNotNull(p.model))
        DB(app).use { helper->
            val index=NexusTextBlocks.Index(helper.writableDatabase,run)
            val total=index.prepare(item,::open,stop,if(review.wholeTerms)memory.terms else emptyMap())
            check(p.next in 0..total)
            if(p.next<total){
                val block=index.block(p.next)
                check(block.after<=total)
                val part=partIdentity(p,block.first,block.key)
                val before=checkNotNull(index.outputAt(block.first)){"A previous text checkpoint is missing."}
                checkStop(stop)
                if(index.outputAt(block.after)==null || !NexusTranslationCheckpoint.retained(work,part,stop)){
                    val text=open().use{ NexusTextBlocks.read(it,block,stop) }
                    var source=NexusTextBlocks.Position(block.start,block.startChar)
                    var draft=before
                    val length=NexusTranslationCheckpoint.writeBlock(work,part){out->
                        var line=block.first
                        val paragraphs=NexusTextBlocks.lines(text).toList()
                        for((paragraphIndex,paragraph) in paragraphs.withIndex()){
                            checkStop(stop)
                            val name=if(block.split)"Text paragraph at byte "+source.bytes else "Text paragraph"
                            review.begin(line,name)
                            val changed=translated(paragraph,engine,memory,stop,review,
                                if(review.editionContext)paragraphs.getOrNull(paragraphIndex+1) else null)
                            check(Charsets.UTF_8.newEncoder().canEncode(changed) &&
                                changed.filter{it=='\n'||it=='\r'}==paragraph.filter{it=='\n'||it=='\r'}) {
                                "Translation changed a text delimiter or returned malformed text."
                            }
                            val sourceEnd=source.after(paragraph)
                            val draftEnd=draft.after(changed)
                            review.sealText(NexusTextBlocks.Span(source,sourceEnd,draft,draftEnd))
                            out.write(changed.toByteArray(Charsets.UTF_8))
                            source=sourceEnd;draft=draftEnd;line++
                        }
                        check(line==block.after&&source.bytes==block.end&&source.chars==block.endChar)
                        checkStop(stop)
                    }
                    check(length==draft.bytes-before.bytes)
                    index.seal(block,draft)
                }
                if(!update(p,"running",next=block.after,total=total,model=p.model))throw InterruptedException()
                if(block.after<total)return null
            }
            val out=File(work,"edition.txt")
            val digest=java.security.MessageDigest.getInstance("SHA-256")
            try {
                FileOutputStream(out).use{stream->
                    val writing=java.security.DigestOutputStream(NexusDraftHandoff.limited(stream,work,stop),digest)
                    var first=0
                    var offset=0L
                    var chars=0L
                    while(first<total){
                        checkStop(stop)
                        val block=index.block(first)
                        check(block.after<=total && offset==block.start && chars==block.startChar)
                        val id=partIdentity(p,first,block.key)
                        NexusTranslationCheckpoint.copy(work,id,writing,stop)
                        check(stream.channel.position()==checkNotNull(index.outputAt(block.after)).bytes)
                        offset=block.end;chars=block.endChar;first=block.after
                    }
                    check(offset==item.length)
                    stream.fd.sync()
                }
            }catch(e:NexusTranslationCheckpoint.Invalid){
                rewindPart(p,e.index,total)
                return null
            }
            val expected=digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
            check(out.inputStream().use{ NexusTranslationCheckpoint.sha(it,stop) }==expected){"Reopened text draft changed."}
            // Final source readback is shared by new and recovered handoffs.
            return out
        }
    }

    private fun translatedAttribute(value:String,declared:String?,p:Work,engine:NexusMarianEngine,
                                    memory:NexusLoreStore.Snapshot,stop:()->Boolean):String{
        NexusBookEnglishStaging.approvedReadableLiteral(value,memory.terms)?.let{return it}
        if(!hasCjk(value))return value
        require(declared==null||!NexusEpubLanguage.mixedDeclaration(declared)){"Mixed readable attribute source language"}
        if(declared!=null&&!NexusEpubLanguage.unspecified(declared)&&!NexusEpubLanguage.matches(declared,p.language))return value
        val detected=scriptEvidence(value)
        require(!detected.mixed&&(detected.language==null||detected.language==p.language)){"Conflicting readable attribute source language"}
        val output=NexusProseSpans.translate(value,memory.terms,engine::fitsContext,stop){part->
            lore.translate(memory,engine.identity+":attribute-v1",part){engine.translate(part,stop)}
        }
        return NexusBookEnglishStaging.visibleTarget(value,output,memory.terms)
    }
    private fun translatedMarkup(path:String,sourceMarkup:String,i:Int,p:Work,engine:NexusMarianEngine,
                                 memory:NexusLoreStore.Snapshot,stop:()->Boolean,review:NexusProseReview.Recorder):String{
        require(!sourceMarkup.contains("<!ENTITY",true)){"External/entity declarations unsupported"}
        val doc=Jsoup.parse(sourceMarkup,"",Parser.xmlParser())
        doc.outputSettings().prettyPrint(false)
        // Preserve all elements, attributes, links, images and style.
        // Only actual readable text nodes change; structural ruby annotations remain.
        val extension=path.substringAfterLast('.').lowercase(java.util.Locale.ROOT)
        val nodes=NexusEpubReadback.inReadingOrder(doc).filter{node->
            val parent=node.parent()
            val local=parent?.nodeName()?.substringAfter(':')?.lowercase(java.util.Locale.ROOT)
            when(extension){
                "opf"->local in setOf("title","description","subject")
                "ncx"->local=="text"&&generateSequence(parent){it.parent()}.any{it.nodeName().substringAfter(':').lowercase() in setOf("navlabel","doctitle")}
                else->generateSequence(parent){it.parent()}.none{ancestor->
                    NexusEpubReadback.excluded(ancestor)
                }
            }
        }
        review.begin(i,path)
        val sourceAttributes=NexusEpubReadableAttributes.dom(doc,NexusEpubReadback::excluded,stop)
        var changedReadable=false;var changedAttribute=false
        val languageOwners=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<org.jsoup.nodes.Node,Boolean>())
        for(owner in doc.getAllElements()){
            checkStop(stop)
            val parents=generateSequence(owner as org.jsoup.nodes.Node){it.parent()}.toList()
            if(parents.any(NexusEpubReadback::excluded))continue
            val declared=parents.mapNotNull{it.attr("xml:lang").ifBlank{it.attr("lang")}.takeIf(String::isNotBlank)}.firstOrNull()
            for(attr in owner.attributes().asList()){
                if(!NexusEpubReadableAttributes.readable(owner,attr.key))continue
                val value=translatedAttribute(attr.value,declared,p,engine,memory,stop)
                if(value!=attr.value){
                    owner.attr(attr.key,value);changedReadable=true;changedAttribute=true
                    parents.filterTo(languageOwners){it.hasAttr("lang")||it.hasAttr("xml:lang")}
                }
            }
        }
        for((nodeIndex,node) in nodes.withIndex()){
            checkStop(stop)
            val value=node.getWholeText()
            if(!hasCjk(value))continue
            val declared=generateSequence(node.parent()){it.parent()}.mapNotNull{ancestor->
                ancestor.attr("xml:lang").ifBlank{ancestor.attr("lang")}.takeIf{it.isNotBlank()}
            }.firstOrNull()
            // Preserve explicit other-language quotations, rather
            // than running the wrong language model on them.
            require(declared==null||!NexusEpubLanguage.mixedDeclaration(declared)){"Multilingual readable block in "+path+"; review the original language"}
            if(declared!=null&&!NexusEpubLanguage.unspecified(declared)&&!NexusEpubLanguage.matches(declared,p.language))continue
            val detected=scriptEvidence(value)
            require(!detected.mixed&&(detected.language==null||detected.language==p.language)){"Conflicting readable source language in "+path+"; review the original language"}
            val nextSource=if(review.editionContext)nodes.getOrNull(nodeIndex+1)?.getWholeText() else null
            node.text(translated(value,engine,memory,stop,review,nextSource))
            // Update after the pass. Changing an inherited declaration now
            // would cause a later sibling to be mistaken for an English quote.
            generateSequence(node.parent()){it.parent()}.filterTo(languageOwners) {
                it.hasAttr("lang") || it.hasAttr("xml:lang")
            }
            changedReadable=true
        }
        if(extension=="opf"){
            // Rewrite only the source-language declaration; do not
            // claim that explicitly retained other languages are English.
            val languages=doc.getAllElements().filter{it.nodeName().equals("dc:language",true)||
                it.nodeName().equals("language",true)&&it.attr("xmlns")=="http://purl.org/dc/elements/1.1/"}
            languages.filter{NexusEpubLanguage.matches(it.text(),p.language)}.forEach{it.text("en")}
            if(languages.none{it.text().equals("en",true)}){
                doc.getAllElements().firstOrNull{it.nodeName().substringAfter(':').equals("metadata",true)}
                    ?.appendElement("dc:language")?.attr("xmlns:dc","http://purl.org/dc/elements/1.1/")?.text("en")
            }
        }else if(changedReadable&&extension in setOf("xhtml","html","htm","opf","ncx")){
            // A declared translation block becomes English. Other
            // explicitly labelled quotations keep their source tag.
            languageOwners.forEach { owner->
                for(key in listOf("lang","xml:lang"))if(owner.hasAttr(key)){
                    val value=owner.attr(key)
                    if(NexusEpubLanguage.unspecified(value)||NexusEpubLanguage.matches(value,p.language))owner.attr(key,"en")
                }
            }
            doc.getAllElements().filter{it.nodeName().equals("html",true)}.forEach{root->
                if(root.attr("lang").isBlank()||NexusEpubLanguage.matches(root.attr("lang"),p.language))root.attr("lang","en")
                if(root.hasAttr("xml:lang")&&NexusEpubLanguage.matches(root.attr("xml:lang"),p.language))root.attr("xml:lang","en")
            }
        }
        val plannedAttributes=NexusEpubReadableAttributes.dom(doc,NexusEpubReadback::excluded,stop)
        val output=doc.outerHtml()
        val reopened=NexusEpubReadback.inspect(output,stop=stop,readingAttributes=true)
        require(reopened.attributeDigest==plannedAttributes){"The actual reopened EPUB attribute wording changed"}
        review.recordAttributes(NexusEpubReadableAttributes.Receipt(sourceAttributes,plannedAttributes,changedAttribute))
        review.seal()
        return output
    }

    /** A restart may reuse only a scoped digest derived from the exact full
     * original. Never assemble or publish a draft via this member-only path. */
    private fun epub(item:NexusRegistry.Item,work:File,p:Work,engine:NexusMarianEngine,
                     memory:NexusLoreStore.Snapshot,stop:()->Boolean,review:NexusProseReview.Recorder,
                     input:NexusTranslationInput.Session):File? {
        val scope=if(input.temporarySource())null else NexusEpubSourceSlices.scope(registry,item)
        val run=NexusProseReview.run(p.sha,checkNotNull(p.model))
        val selected=scope?.let { binding->
            DB(app).use{helper->NexusEpubSourceSlices.selected(helper.readableDatabase,p.sha,run,binding.key,p.next)}
        }
        if(scope!=null&&selected!=null&&selected.index+1<selected.count){
            val part=partIdentity(p,p.next,selected.path)
            val large=selected.length>NexusEpubSourceSlices.DOM_MARKUP&&selected.path.substringAfterLast('.').lowercase(java.util.Locale.ROOT) in setOf("xhtml","html","htm","opf","ncx")
            val eligible=selected.length<=NexusEpubSourceSlices.DOM_MARKUP||large
            if(eligible){
                val retained=NexusTranslationCheckpoint.retained(work,part,stop)
                val advanced=if(retained)true else try{
                    if(large){
                        NexusEpubSourceSlices.withStagedMember(app,item,scope,selected,work,stop){open->
                            translateLargeEpub(work,part,selected.path,p.next,p,engine,memory,stop,review,open)
                        }
                    }else{
                        val bytes=NexusEpubSourceSlices.read(app,item,scope,selected,stop)
                        val changed=translatedMarkup(selected.path,utf8(bytes),p.next,p,engine,memory,stop,review)
                        NexusTranslationCheckpoint.write(work,part,changed)
                    }
                    true
                }catch(e:NexusEpubSourceSlices.MemberStagingPressure){
                    // A compressed full-source processing lease may fit
                    // where an expanded standalone chapter does not.
                    checkStop(stop);false
                }catch(e:InterruptedIOException){throw e}
                catch(e:NexusCloudRetention.SourceUnavailable){throw e}
                catch(unseekable:IOException){
                    // Only genuine pipe-only access can use the full
                    // independently verified original fallback.
                    if((unseekable.cause as? android.system.ErrnoException)?.errno!=android.system.OsConstants.ESPIPE)
                        throw unseekable
                    checkStop(stop);false
                }
                if(advanced){
                    checkStop(stop)
                    if(!update(p,"running",next=p.next+1,total=selected.count,model=p.model))throw InterruptedException()
                    return null
                }
            }
        }
        return input.file(app,registry,item,stop){file->
            completeSourceEpub(file,work,p,engine,memory,stop,review,scope,selected==null)
        }
    }

    private fun translateLargeEpub(work:File,part:NexusTranslationCheckpoint.Identity,name:String,index:Int,p:Work,
                                   engine:NexusMarianEngine,memory:NexusLoreStore.Snapshot,stop:()->Boolean,
                                   review:NexusProseReview.Recorder,open:()->InputStream){
        review.begin(index,name)
        NexusTranslationCheckpoint.writeBlock(work,part){out->
            val attributes=NexusBookEnglishStaging.ordinaryStreamTranslate(work,open,{
                object:java.io.FilterOutputStream(out){
                    var remaining=NexusPhoneBudget.spendable(work)
                    override fun write(bytes:ByteArray,offset:Int,count:Int){
                        checkStop(stop);if(count>remaining)throw InterruptedIOException("Waiting for EPUB translation workspace")
                        this.out.write(bytes,offset,count);remaining-=count
                    }
                    override fun write(value:Int){write(byteArrayOf(value.toByte()),0,1)}
                }
            },name,p.language,{value,next->translated(value,engine,memory,stop,review,next)},stop,
                {value,declared->translatedAttribute(value,declared,p,engine,memory,stop)})
            review.recordAttributes(attributes)
            review.seal()
        }
    }

    private fun completeSourceEpub(source:File,work:File,p:Work,engine:NexusMarianEngine,
            memory:NexusLoreStore.Snapshot,stop:()->Boolean,review:NexusProseReview.Recorder,
            scope:NexusEpubSourceSlices.Scope?,needsProofs:Boolean):File? {
        NexusZipExtraction.openPaged(app,source){stop()}.use{archive->
            val roster=archive.roster
            // Protected/signed originals are not editable reading drafts.
            require(roster.find("META-INF/encryption.xml")==null&&roster.find("META-INF/signatures.xml")==null){"Protected EPUB cannot be translated"}
            val contextual=checkNotNull(p.model).contains(NexusProseContext.EDITION_MARKER+":")
            NexusEpubPagePlan.open(app,source,roster,contextual,stop).use{plan->
                val run=NexusProseReview.run(p.sha,checkNotNull(p.model))
                if(contextual)DB(app).use{h->
                    NexusProseContext.bindSpine(h.writableDatabase,run,plan.spineCount){i->plan.part(i).path()}
                }
                check(p.next in 0..plan.count){"Translation cursor differs from the exact EPUB inventory"}
                val limit=minOf(Math.addExact(p.next.toLong(),1L),plan.count.toLong()).toInt()
                if(scope!=null&&needsProofs&&limit<plan.count-1){
                    DB(app).use{helper->
                        NexusEpubSourceSlices.retainPaged(helper.writableDatabase,p.sha,checkNotNull(p.model),p.token,scope,plan,archive,stop)
                    }
                }
                for(i in p.next until limit){
                    checkStop(stop)
                    val entry=plan.part(i)
                    val part=partIdentity(p,i,entry.path())
                    if(NexusTranslationCheckpoint.retained(work,part,stop)){
                        if(!update(p,"running",next=i+1,total=plan.count,model=p.model))throw InterruptedException()
                        continue
                    }
                    val retained=scope?.let{binding->
                        DB(app).use{h->NexusEpubSourceSlices.selected(h.readableDatabase,p.sha,run,binding.key,i)}
                    }
                    if(retained!=null)check(retained.count==plan.count&&retained.exactName==entry.originalPath()&&
                        retained.length==entry.length()&&retained.crc==entry.crc()){"The exact source member inventory changed"}
                    val expected=retained?.sha?:archive.proveOne(entry){stop()}
                    // XML readers may end on the last parsed token rather
                    // than explicitly request the final EOF. Close drains
                    // the selected checked member to complete its SHA/CRC
                    // proof, except cancellation where nothing is sealed.
                    fun open():InputStream=object:java.io.FilterInputStream(archive.openProven(entry,expected){stop()}){
                        override fun close(){
                            try{if(!stop()&&!Thread.currentThread().isInterrupted){
                                val buffer=ByteArray(65536)
                                while(true){checkStop(stop);val n=read(buffer);if(n<0)break;if(n==0)throw IOException("Source member made no progress")}
                            }}finally{super.close()}
                        }
                    }
                    if(entry.length()>NexusEpubSourceSlices.DOM_MARKUP&&entry.path().substringAfterLast('.').lowercase(java.util.Locale.ROOT) in setOf("xhtml","html","htm","opf","ncx")){
                        translateLargeEpub(work,part,entry.path(),i,p,engine,memory,stop,review,::open)
                    }else{
                        require(entry.length() in 0..NexusEpubSourceSlices.DOM_MARKUP){"EPUB metadata markup exceeds the supported DOM route"}
                        val bytes=ByteArray(entry.length().toInt())
                        open().use{stream->
                            var at=0
                            while(at<bytes.size){
                                checkStop(stop);val n=stream.read(bytes,at,bytes.size-at)
                                if(n<=0)throw IOException("Incomplete verified EPUB markup")
                                at+=n
                            }
                            check(stream.read()==-1){"Verified EPUB markup extent changed"}
                        }
                        val changed=translatedMarkup(entry.path(),utf8(bytes),i,p,engine,memory,stop,review)
                        NexusTranslationCheckpoint.write(work,part,changed)
                    }
                    if(!update(p,"running",next=i+1,total=plan.count,model=p.model))throw InterruptedException()
                }
                if(limit<plan.count)return null
                val marker=roster.find("mimetype")?:throw IOException("EPUB mimetype missing")
                val mime="application/epub+zip"
                val mimeSha=NexusLorePolicy.digest(mime)
                check(marker.length()==mime.toByteArray(Charsets.US_ASCII).size.toLong()&&archive.proveOne(marker){stop()}==mimeSha){"Invalid EPUB mimetype"}
                NexusEpubZipWriter(work,p.sha,checkNotNull(p.model),roster.fileCount(),plan.count,stop).use{writer->
                    try{
                        if(!writer.hasFirst)writer.first()
                        while(writer.cursor<roster.fileCount()){
                            checkStop(stop)
                            val entry=roster.file(writer.cursor)
                            if(entry.originalPath()=="mimetype"){writer.skipMimetype(entry);continue}
                            val translated=plan.partForArchive(entry.ordinal())
                            if(translated!=null){
                                val id=partIdentity(p,translated,entry.path())
                                writer.translated(entry,NexusTranslationCheckpoint.extent(work,id)){out->
                                    NexusTranslationCheckpoint.copy(work,id,out,stop)
                                }
                            }else{
                                val sha=archive.proveOne(entry){stop()}
                                writer.source(entry,sha){out->archive.copyPackedForReadback(entry,out){stop()}}
                            }
                        }
                        writer.finish()
                    }catch(e:NexusTranslationCheckpoint.Invalid){
                        writer.discard();rewindPart(p,e.index,plan.count);return null
                    }
                    try{
                        // A prior assembly journal is not a completion
                        // certificate. Reopen the complete output through a
                        // fresh validated disk roster, compare every decoded
                        // member and exact source proof, then actual reader.
                        NexusZipExtraction.openPaged(app,writer.file){stop()}.use{output->
                            check(output.roster.fileCount()==roster.fileCount()){"EPUB output member count changed"}
                            val first=output.roster.file(0)
                            check(first.originalPath()=="mimetype"&&first.method()==ZipEntry.STORED&&
                                first.length()==marker.length()&&output.proveOne(first){stop()}==mimeSha){"Invalid EPUB output mimetype"}
                            writer.proofs().use{proofs->
                                for(ordinal in 0 until roster.fileCount()){
                                    checkStop(stop)
                                    val original=roster.file(ordinal)
                                    if(original.originalPath()=="mimetype")continue
                                    val emitted=output.roster.find(original.originalPath())?:throw IOException("Reopened EPUB member missing")
                                    val sha=output.proveOne(emitted){stop()}
                                    val translated=plan.partForArchive(original.ordinal())
                                    if(translated!=null){
                                        NexusTranslationCheckpoint.verifyDecodedProof(work,partIdentity(p,translated,original.path()),emitted.length(),sha)
                                        review.epubAttributes(original.path(),translated)?.let{attributes->
                                            // Full exact emitted bytes are already proven; independently
                                            // reopen every member with changed readable attribute wording,
                                            // including metadata/navigation outside the body spine.
                                            if(attributes.source!=attributes.target){
                                                val actual=output.openProven(emitted,sha){stop()}.use{input->
                                                    if(original.length()>NexusEpubSourceSlices.DOM_MARKUP)
                                                        NexusBookEnglishStaging.ordinaryStreamInspect(input,original.path(),null,stop,true).attributeDigest
                                                    else{
                                                        val vm=Runtime.getRuntime();val room=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
                                                        require(emitted.length()<=room/12&&emitted.length()<=Int.MAX_VALUE){"Waiting for exact attribute readback memory"}
                                                        NexusEpubReadback.inspect(utf8(input.readBytes()),stop=stop,readingAttributes=true).attributeDigest
                                                    }
                                                }
                                                require(actual==attributes.target){"The actual reopened readable attribute digest changed"}
                                            }
                                        }
                                    }else{
                                        check(original.length()==emitted.length()&&original.crc()==emitted.crc()&&
                                            original.packed()==emitted.packed()&&original.method()==emitted.method()&&proofs.sha(original)==sha){
                                            "Independent EPUB resource readback changed"
                                        }
                                    }
                                }
                                proofs.finish()
                            }
                        }
                        NexusEpubReadback.verify(app,source,writer.file,review,stop)
                    }catch(e:NexusTranslationCheckpoint.Invalid){
                        writer.discard();rewindPart(p,e.index,plan.count);return null
                    }catch(e:InterruptedException){throw e}
                    catch(e:InterruptedIOException){throw e}
                    catch(e:Exception){writer.discard();throw e}
                    return writer.promote(File(work,"edition.epub"))
                }
            }
        }
    }
    /** One service invocation may keep the already admitted immutable
     * translator and one verified private input for consecutive blocks.
     * Every part claims a new lease and rejoins current custody, cursor
     * and rules. No remote sessions, owner decisions or output cache. */
    private class Slice:Closeable{
        val input=NexusTranslationInput.Session()
        private var engine:NexusMarianEngine?=null
        private var expected:Work?=null
        private var location=0L
        private var until=0L
        // Rotate to the oldest waiting book after one quarter of the
        // scheduling window. No deadline interrupts a running part.
        fun preferred():Work?=expected?.takeIf{android.os.SystemClock.elapsedRealtime()<until}
        val advanced get()=expected!=null
        fun select(job:Work,id:Long){
            val resume=expected
            expected=null
            if(resume!=null && resume.copy(token=job.token)==job && id==location && engine!=null)return
            close()
            location=id
            until=android.os.SystemClock.elapsedRealtime()+WINDOW_MS/4L
        }
        fun acquire(app:Context,job:Work,stop:()->Boolean):NexusMarianEngine=
            engine?:NexusMarianEngine.open(app,job.language,stop).also{engine=it}
        fun retain(job:Work,row:CursorState?){
            if(row!=null && row.state=="queued" && row.lease==null && row.language==job.language &&
                row.location==job.location && row.model==job.model && row.next>job.next && row.next<=row.total)
                expected=job.copy(next=row.next)
        }
        override fun close(){
            expected=null
            val old=engine
            engine=null
            try{input.close()}finally{old?.close()}
        }
    }

    private fun underPressure():Boolean {
        if(android.os.Build.VERSION.SDK_INT>=29){
            val power=app.getSystemService(android.os.PowerManager::class.java)
            if(power!=null && power.currentThermalStatus>=android.os.PowerManager.THERMAL_STATUS_SEVERE)return true
        }
        val info=android.app.ActivityManager.MemoryInfo()
        app.getSystemService(android.app.ActivityManager::class.java)?.getMemoryInfo(info)
        return info.lowMemory
    }

    fun next(stop:AtomicBoolean):Boolean{
        if(stop.get())return false
        if(!runLock.tryLock())return true
        try{
            NexusTranslationSourceStage.cleanup(app)
            reconcileChineseModelAvailability()
            rearmLocalSources()
            // Same cooperative scheduling window as private book indexing.
            // Never interrupt a publication just because this deadline passed.
            val until=android.os.SystemClock.elapsedRealtime()+WINDOW_MS
            return DB(app).use{helper->
                // Independent technical reading checks have their own bounded
                // phase. They do not consume the entire translation queue
                // or hold another model resident during native OCR.
                val readingUntil=android.os.SystemClock.elapsedRealtime()+WINDOW_MS/3
                if(NexusTranslationReadingReadiness.pending(helper.readableDatabase)){
                    do{
                        if(stop.get()||Thread.currentThread().isInterrupted)return false
                        if(underPressure())throw InterruptedIOException("Waiting for phone resources")
                        val advanced=NexusTranslationReadingReadiness.advance(app){stop.get()}
                        if(!advanced)break
                    }while(android.os.SystemClock.elapsedRealtime()<readingUntil)
                }
                Slice().use{slice->
                    var more:Boolean
                    do{
                        if(stop.get() || Thread.currentThread().isInterrupted)return false
                        // Let Android back off instead of repeatedly opening a
                        // large model or treating thermal pressure as bad text.
                        if(underPressure())throw InterruptedIOException("Waiting for phone resources")
                        more=processNext(stop,helper.writableDatabase,slice)
                    }while(more && slice.advanced && android.os.SystemClock.elapsedRealtime()<until)
                    more||hasPending()
                }
            }
        }finally{runLock.unlock()}
    }
    private fun completedParts(job:Work,revision:String):Int=DB(app).use { helper->
        helper.readableDatabase.rawQuery("""SELECT total FROM jobs WHERE sha=? AND run_token=?
            AND state='running' AND model=? AND language=? AND mime=? AND next=total AND total>0""",
            arrayOf(job.sha,job.token,revision,job.language,job.mime)).use { row->
            if(row.moveToFirst())row.getInt(0) else 0
        }
    }
    private fun processMixedReading(job:Work,item:NexusRegistry.Item,db:SQLiteDatabase,slice:Slice,cancelled:()->Boolean):Boolean{
        val shouldStop={val stopped=cancelled();if(!stopped)slice.input.guard();stopped}
        val comic=NexusTranslationReadingReadiness.mixedIllustratedBook(app,item)
        val comicAuthority=if(comic)NexusMixedComicAuthority.snapshot(db,job.sha)else null
        val initialOccurrenceEpoch=NexusEpubOccurrenceCorrections.epoch(db,job.sha)
        fun currentOccurrences()=NexusEpubOccurrenceCorrections.epoch(db,job.sha)==initialOccurrenceEpoch&&
            (comicAuthority==null||NexusMixedComicAuthority.snapshot(db,job.sha)==comicAuthority)
        fun verifyOccurrences(){if(!currentOccurrences())throw InterruptedIOException("Occurrence corrections changed; retry with the approved wording")}
        try{
            check(job.mime=="application/epub+zip"||NexusTranslationReadingReadiness.standaloneBook(app,item)||comic){"Certified mixed-language admission requires an exact retained book"}
            if(comicAuthority!=null&&!comicAuthority.rebindable)throw NexusBookEnglishStaging.Incomplete(
                "Existing illustrated wording, order or withdrawal must retain its exact prior contract; no replacement was produced")
            if(initialOccurrenceEpoch>0&&job.mime!="application/epub+zip"){
                update(job,"language_review","Existing passage-specific corrections need their exact prior wording contract; no replacement was produced.")
                return hasPending()
            }
            val memory=lore.snapshot(job.sha)
            val occurrences=if(initialOccurrenceEpoch>0)NexusEpubOccurrenceCorrections.load(db,job.sha,memory.terms,shouldStop)else null
            verifyOccurrences()
            if(occurrences!=null&&occurrences.epoch!=initialOccurrenceEpoch)throw InterruptedIOException("Occurrence corrections changed")
            if(!update(job,"running","Preparing independently verified mixed-language passages",next=0,total=0))return hasPending()
            val root=File(File(app.noBackupFilesDir.canonicalFile,"nexus-translations/"+job.sha),"mixed-certified-preparation-v1")
            check(root.canonicalFile==root.absoluteFile&&(root.isDirectory||root.mkdirs()||root.isDirectory))
            val certified=slice.input.file(app,registry,item,shouldStop){file->
                if(occurrences!=null)NexusBookEnglishStaging.prepareCorrectedMixedEpub(app,file,root,occurrences,shouldStop)
                else if(comicAuthority!=null&&!comicAuthority.clear)NexusBookEnglishStaging.prepareCorrectedMixedComic(app,file,job.mime,root,comicAuthority,shouldStop)
                else if(job.mime==NexusDocxEdition.MIME)NexusBookEnglishStaging.prepareStandaloneProse(app,file,job.mime,"mul",root,shouldStop)
                else NexusBookEnglishStaging.prepare(app,file,job.mime,"mul",root,shouldStop)
            }
            checkStop(shouldStop)
            val certificate=JSONObject(certified.provenance.toString()).apply{comicAuthority?.let{put("comicSourceAuthority",it.digest)}}
            val expectedMime=if(comic)"application/zip" else "application/epub+zip"
            check(certified.sourceSha256==job.sha&&certified.mime==expectedMime)
            check(certificate.getString("sourceSha256")==job.sha&&certificate.getLong("sourceBytes")==item.length&&
                certificate.getString("outputSha256")==certified.sha256&&certificate.getLong("outputBytes")==certified.bytes&&
                certificate.getString("terms")==memory.policy&&certificate.getBoolean("completeReadingCoverage")&&
                certificate.getBoolean("independentTechnicalReadiness")&&!certificate.getBoolean("ownerAccepted"))
            verifyOccurrences()
            check(comicAuthority==null||comicAuthority.certified(certificate))
            check(occurrences==null||NexusCorpusProtocol.same(certificate.getJSONObject("occurrenceCorrections"),occurrences.proof()))
            val count=certificate.getInt("readerUnits");check(count>0)
            if(!certified.changed){
                check(certified.sha256==job.sha&&certified.bytes==item.length&&(occurrences==null||occurrences.edits.isEmpty()))
                NexusTranslationInput.verifyFinal(app,registry,item,shouldStop);verifyOccurrences()
                val retainedStatus=if(certificate.optBoolean("languageNeutralReading"))"Existing illustrated source has no observed translatable dialogue"
                    else "Existing retained source is independently verified as readable English"
                if(update(job,"source_english",retainedStatus,next=count,total=count)){
                    runCatching{NexusTranslationSourceStage.release(app,item)};root.deleteRecursively()
                }
                return hasPending()
            }
            check(certified.sha256!=job.sha)
            val occurrenceMarker=if(occurrences==null)"" else ":occurrences-v1:"+initialOccurrenceEpoch
            val comicMarker=comicAuthority?.let{":comic-authority-v1:"+it.digest}.orEmpty()
            val revision=NexusProseReview.revision("mixed-certified-v1:"+NexusCorpusProtocol.digest(certificate)+":lore-v1:"+memory.policy+":scoped-native"+occurrenceMarker+comicMarker,
                "mul",NexusProseReview.epoch(db,job.sha,"mul"))
            val key=if(comic)NexusRegistry.certifiedComicIdentity(job.sha,revision)else job.sha+":"+revision+":draft-v2"
            val kind=if(comic)NexusComicRelease.KIND else "nexus-translation"
            val existing=registry.findSourceIdentity(kind,"device",key)
            val edition=if(existing!=null){
                check(existing.sha256==certified.sha256&&existing.length==certified.bytes&&existing.mime==certified.mime)
                existing
            }else{
                val target=if(comic)File(File(app.noBackupFilesDir.canonicalFile,"nexus-comic-releases"),NexusOriginalStore.sourceKey(key))
                    else File(File(File(app.noBackupFilesDir.canonicalFile,"nexus-translations"),job.sha),NexusOriginalStore.sourceKey(revision))
                check(target.canonicalFile==target.absoluteFile&&(target.isDirectory||target.mkdirs()||target.isDirectory))
                val staged=File(target,if(comic)"edition.zip" else "edition.epub")
                java.io.FileOutputStream(staged).use{out->certified.file.inputStream().use{input->
                    NexusTranslationCheckpoint.verifyAndCopy(0,input,out,certified.bytes,certified.sha256,shouldStop)
                    out.fd.sync()
                }}
                checkStop(shouldStop);slice.input.recheck(registry,item)
                NexusTranslationInput.verifyFinal(app,registry,item,shouldStop)
                verifyOccurrences();check(lore.snapshot(job.sha).policy==memory.policy)
                if(comic)registry.adoptCertifiedComic(item,revision,item.displayName.substringBeforeLast('.').replace('/','_').replace('\\','_').take(220).trim().ifEmpty{"Book"}+" — English.zip",
                    certified.bytes,certified.sha256){shouldStop()}
                else registry.adoptTranslation(item,revision,item.displayName.substringBeforeLast('.')+" — English.epub",
                    certified.mime,certified.bytes,certified.sha256){shouldStop()}
            }
            checkStop(shouldStop);slice.input.recheck(registry,item)
            NexusTranslationInput.verifyFinal(app,registry,item,shouldStop)
            verifyOccurrences();check(lore.snapshot(job.sha).policy==memory.policy&&registry.translationSourceMatches(edition.sha256,job.sha,revision))
            val proof=NexusTranslationReadingReadiness.retainMixedCertificate(app,revision,certificate,shouldStop)
            if(update(job,"draft_verified","Complete independently verified English reading edition",next=count,total=count,
                    model=revision,output=edition.sha256,pair=Locations(item.locationId,edition.locationId),certificate=proof)){
                runCatching{NexusTranslationSourceStage.release(app,item)}
                NexusBookIndex(app).enqueue(edition)
                NexusCloudPublication.enqueueIfConnected(app,edition)
                root.deleteRecursively()
            }
        }catch(e:NexusBookEnglishStaging.Pending){update(job,"queued",e.message)}
        catch(e:InterruptedException){update(job,"queued","Interrupted safely; will resume")}
        catch(e:InterruptedIOException){
            if(!cancelled()&&("cloud-verified"==item.sourceKind||!registry.localPresent(item))&&
                (e is com.openlocal.office.core.FgProviderRateGate.RateLimitedException||com.openlocal.office.core.FgCloudTransportFault.interrupted(e)))
                update(job,"waiting_remote","Waiting for the verified TeraBox original")
            else update(job,"queued","Interrupted safely; will resume")
        }
        catch(e:NexusCloudRetention.SourceUnavailable){update(job,"waiting_remote","Waiting for the verified TeraBox original")}
        catch(e:NexusBookEnglishStaging.Incomplete){
            if(e.message.orEmpty().contains("Chinese translator unavailable"))update(job,"deferred_language",e.message)
            else update(job,"language_review",e.message)
        }catch(e:NexusPhoneBudget.NotReady){update(job,"queued",e.reason.explanation);throw e}
        catch(e:OutOfMemoryError){update(job,"failed","Insufficient working memory; complete certified checkpoints retained")}
        catch(e:Exception){if(cancelled()||!currentOccurrences())update(job,"queued","Interrupted safely; will resume")else update(job,"failed",e.message?.take(240))}
        return hasPending()
    }
    private fun processNext(stop:AtomicBoolean,db:SQLiteDatabase,slice:Slice):Boolean{
        if(stop.get()||Thread.currentThread().isInterrupted)return false
        val job=claim(slice.preferred())?:return false
        if(job.location<=0L){
            update(job,"paused","Choose the original in All translation jobs before resuming.")
            return hasPending()
        }
        val item=registry.findLocation(job.location,job.sha)
        if(item==null || item.mime!=job.mime || derived(item) || registry.hasTranslationSource(job.sha)){
            update(job,"failed","Restore the original Library copy selected for this translation.")
            return hasPending()
        }
        // Open the database once for ownership reads, not once per beam,
        // output buffer or OCR tile. No transaction spans model execution.
        val cancelled={stop.get()||Thread.currentThread().isInterrupted||!owns(db,job)}
        fun cloudInterrupted(error:Throwable)=("cloud-verified"==item.sourceKind||!registry.localPresent(item))&&
            (error is com.openlocal.office.core.FgProviderRateGate.RateLimitedException||
                com.openlocal.office.core.FgCloudTransportFault.interrupted(error))
        try{
            checkStop(cancelled)
            // Confirm the exact original first. A disconnected source should
            // not initialize the model or be mislabeled as an engine failure.
            slice.select(job,item.locationId)
            slice.input.prepare(app,registry,item,cancelled)
        }
        catch(e:InterruptedException){update(job,"queued","Interrupted safely; will resume");return hasPending()}
        catch(e:InterruptedIOException){
            if(!cancelled()&&cloudInterrupted(e))update(job,"waiting_remote","Waiting for the verified TeraBox original")
            else update(job,"queued","Interrupted safely; will resume")
            return hasPending()
        }
        catch(e:NexusCloudRetention.SourceUnavailable){
            update(job,"waiting_remote","Waiting for the verified TeraBox original");return hasPending()
        }
        catch(e:OutOfMemoryError){
            update(job,"failed","Insufficient working memory to verify the original");return hasPending()
        }
        catch(e:Exception){
            if(cancelled())update(job,"queued","Interrupted safely; will resume")
            else if(cloudInterrupted(e))
                update(job,"waiting_remote","Waiting for the verified TeraBox original")
            else update(job,"failed",e.message?.take(160)?:"The selected original could not be verified.")
            return hasPending()
        }
        if(job.language=="mul")return processMixedReading(job,item,db,slice,cancelled)
        val engine=try{
            checkStop(cancelled)
            slice.acquire(app,job,cancelled)
        }
        catch(e:InterruptedException){update(job,"queued","Interrupted safely; will resume");return hasPending()}
        catch(e:InterruptedIOException){update(job,"queued","Interrupted safely; will resume");return hasPending()}
        catch(e:NexusMarianEngine.StoragePressure){update(job,"failed","Free device space and retry. The saved translation checkpoint is intact.");return hasPending()}
        catch(e:OutOfMemoryError){update(job,"failed","Not enough memory to open the translator. Close other apps and retry.");return hasPending()}
        catch(e:Exception){update(job,"blocked_engine","The selected model is unavailable or failed initialization");return hasPending()}
        catch(e:LinkageError){update(job,"blocked_engine","Native tokenizer unavailable");return hasPending()}
        try{
            val shouldStop={
                val interrupted=cancelled()
                if(!interrupted)slice.input.guard()
                interrupted
            }
            checkStop(shouldStop)
            val memory=lore.snapshot(job.sha)
            val comic=if(NexusComicEdition.supports(job.mime))comicCorrections(job.sha) else null
            val comicHistory=if(comic!=null)NexusMixedComicAuthority.snapshot(db,job.sha).takeIf{it.wordings>0L||it.orders>0L}else null
            val baseRevision=engine.identity+":lore-v1:"+memory.policy+(if(comic!=null)":comic-page-dialogue-v9-enclosed-only:review:"+comic.fingerprint+
                (comicHistory?.let{":history-rebind-v1:"+it.digest}.orEmpty()) else if(job.mime=="application/epub+zip")":epub-reading-order-v7-readable-attributes" else if(job.mime=="text/plain")":utf8-ranges-v5" else if(job.mime=="application/pdf")":pdf-reflow-v5:hybrid-v1" else if(job.mime==NexusDocxEdition.MIME)":prose-paragraph-v5-word-attributes" else ":prose-paragraph-v4")
            fun dialogueEpoch()=DB(app).use{h->
                NexusComicDialogueHistory.epoch(h.readableDatabase,job.sha,job.language)
            }
            val epoch=if(comic!=null)dialogueEpoch() else 0L
            val revision=if(comic!=null){
                if(epoch==0L)baseRevision else "$baseRevision:owner-order-v1:$epoch"
            }else DB(app).use{h->
                val wordingEpoch=NexusProseReview.epoch(h.readableDatabase,job.sha,job.language)
                val legacy=NexusProseReview.revision(baseRevision,job.language,wordingEpoch)
                // Preserve both previous segmentation contracts in flight.
                // New jobs with approved terms pin their actual cut policy.
                val priorContext=job.model?.contains(NexusProseContext.EDITION_MARKER+":")==true
                val historical=h.readableDatabase.rawQuery("SELECT 1 FROM prose_edits WHERE source_sha=? AND language=? UNION ALL SELECT 1 FROM prose_editions WHERE source_sha=? AND language=? LIMIT 1",
                    arrayOf(job.sha,job.language,job.sha,job.language)).use{it.moveToFirst()}
                val contextual=priorContext||job.model==null&&!historical
                val paired=baseRevision+NexusProseContext.MARKER+(if(contextual)NexusProseContext.EDITION_MARKER else "")
                val previous=NexusProseReview.revision(paired,job.language,wordingEpoch)
                when {
                    job.model==legacy -> legacy
                    job.model==previous || memory.terms.isEmpty() ||
                        NexusProseReview.needsOldCuts(h.readableDatabase,job.sha,job.language) -> previous
                    else -> NexusProseReview.revision(paired+NexusProseSpans.MARKER,job.language,wordingEpoch)
                }
            }
            // Revision-specific checkpoints prevent mixing old terminology or old layouts.
            val current=if(job.model==revision)job else job.copy(next=0,model=revision)
            val work=File(app.noBackupFilesDir.canonicalFile,"nexus-translations/"+job.sha+"/"+NexusLorePolicy.digest(revision)).apply{
                check(canonicalFile==absoluteFile && (isDirectory||mkdirs()||isDirectory))
            }
            checkStop(shouldStop)
            if(!update(job,"running",next=current.next,model=revision))return hasPending()
            val retained=NexusDraftHandoff.retained(work,job.sha,revision,job.mime,job.language,completedParts(job,revision))
            val output=if(retained!=null)null else if(comic!=null){
                val order=if(epoch==0L)null else DB(app).use{h->
                    NexusComicDialogueHistory.read(h.readableDatabase,job.sha,job.language,current.next,epoch)
                }
                NexusComicEdition.step(app,item,work,current.next,job.language,revision,shouldStop,
                    {translated(it,engine,memory,shouldStop)},{next,total->
                        slice.input.recheck(registry,item)
                        if(!update(job,"running",next=next,total=total,model=revision))throw InterruptedException()
                    },order,{source,prior,following,_->comicContext(source,engine,memory,prior,following,shouldStop)},historical=comicHistory){page,key,source->
                    comic.wording(page,key,source)?.let{NexusLorePolicy.checked(source,it,memory.terms)}
                }
            }else NexusProseReview.Recorder(app,job.sha,job.language,revision,job.token,memory).use{review->
                fun checkpoint(next:Int,total:Int){
                    slice.input.recheck(registry,item)
                    if(!update(job,"running",next=next,total=total,model=revision))throw InterruptedException()
                }
                fun passage(text:String)=translated(text,engine,memory,shouldStop,review)
                when(job.mime){
                    "application/epub+zip"->epub(item,work,current,engine,memory,shouldStop,review,slice.input)
                    "text/plain"->txt(item,work,current,engine,memory,shouldStop,review)
                    NexusDocxEdition.MIME->slice.input.file(app,registry,item,shouldStop){file->
                        NexusDocxEdition.step(file,work,current.next,job.sha,revision,shouldStop,
                            ::passage,::checkpoint,review::begin,review::seal,review::wordBlock,
                            {value,declared->translatedAttribute(value,declared,current,engine,memory,shouldStop)},review::recordAttributes,
                            {value->hasCjk(value)||NexusBookEnglishStaging.approvedReadableLiteral(value,memory.terms)!=null})?.also{
                            NexusDocxEdition.verifyBody(it,review,shouldStop)
                        }
                    }
                    "application/pdf"->NexusPdfTextEdition.step(app,item,work,current.next,job.language,revision,
                        shouldStop,::passage,::checkpoint,review)
                    else->error("Unsupported layout adapter")
                }
            }
            slice.input.recheck(registry,item)
            if(output!=null || retained!=null){
                checkStop(shouldStop)
                val location=retained?.location?:item.locationId
                check(location==job.location){"The saved draft belongs to a different Library copy."}
                val source=checkNotNull(registry.findLocation(location,job.sha)){
                    "Restore access to the original used for this draft."
                }
                check(source.mime==job.mime && source.sha256==job.sha && source.length==item.length &&
                    source.sourceKind==item.sourceKind && source.accountKey==item.accountKey)
                val parts=completedParts(job,revision)
                check(parts>0){"Not every part of this edition is complete."}
                if(comic==null)DB(app).use{h-> NexusProseReview.publish(h.readableDatabase,job.sha,null,revision,job.token) }
                val seal=retained ?: NexusDraftHandoff.seal(work,checkNotNull(output),source,revision,job.language,parts,shouldStop)
                // Rejoining a previous handoff skips generation, not the
                // original authority, terminology, corrections or byte checks.
                NexusTranslationInput.verifyFinal(app,registry,source,shouldStop)
                require(lore.snapshot(job.sha).policy==memory.policy){"Lore changed during translation; retry using the updated glossary"}
                require(comic==null || dialogueEpoch()==epoch){"Dialogue order changed. Retry using the reviewed page sequence."}
                require(comic==null||comicCorrections(job.sha).fingerprint==comic.fingerprint){"Owner wording changed during translation; retry with the approved correction"}
                require(comicHistory==null||NexusMixedComicAuthority.snapshot(db,job.sha)==comicHistory){"Historic lettering decisions changed; retry with their current source evidence"}
                val ext=when(job.mime){"text/plain"->".txt";NexusDocxEdition.MIME->".docx";else->if(comic!=null)".cbz" else ".epub"}
                val title=source.displayName.substringBeforeLast('.')+(if(comic!=null)" — English lettering review draft" else if(job.mime=="application/pdf")" — English reading draft" else " — English draft")+ext
                val outputMime=when(job.mime){"text/plain"->"text/plain";NexusDocxEdition.MIME->NexusDocxEdition.MIME;else->if(comic!=null)"application/vnd.comicbook+zip" else "application/epub+zip"}
                checkStop(shouldStop)
                if(comic!=null && output!=null){
                    NexusComicPageIndex.remember(app,output,seal.digest,job.sha,revision,parts,shouldStop)
                    checkStop(shouldStop)
                }
                slice.input.recheck(registry,source)
                val edition=registry.adoptTranslation(source,revision,title,outputMime,seal.length,seal.digest){shouldStop()}
                check(edition.length==seal.length && edition.sha256==seal.digest && edition.mime==outputMime &&
                    registry.translationSourceMatches(edition.sha256,job.sha,revision)){"The verified translation link was not retained."}
                // After the Registry commits, finish the queue transaction
                // even if Android stops delivery. A newer owner token wins.
                if(!update(job,"draft_verified",seal.review(comic!=null),model=revision,output=edition.sha256,
                    pair=Locations(source.locationId,edition.locationId)))return hasPending()
                // A verified draft is for local review. Accepted prose may
                // use the existing automatic grant; lettering review files
                // also contain private evidence and never leave this path.
                work.deleteRecursively()
            }else if(update(job,"queued"))slice.retain(current,cursorState(job.sha))
        }catch(e:NexusProseWording.Waiting){
            // The hold and lease release were one transaction. Never reset
            // a concurrently supplied answer or another worker's new token.
        }catch(e:InterruptedException){update(job,"queued","Interrupted safely; will resume")}
        catch(e:InterruptedIOException){
            if(!cancelled()&&cloudInterrupted(e))update(job,"waiting_remote","Waiting for the verified TeraBox original")
            else update(job,"queued","Interrupted safely; will resume")
        }
        catch(e:NexusCloudRetention.SourceUnavailable){update(job,"waiting_remote","Waiting for the verified TeraBox original")}
        catch(e:NexusPhoneBudget.NotReady){
            val reason=when(e.reason){
                NexusPhoneBudget.Readiness.MEMORY->"Waiting for available page memory"
                NexusPhoneBudget.Readiness.HEAT->"Waiting for phone to cool"
                NexusPhoneBudget.Readiness.POWER->"Waiting for battery charge"
            }
            update(job,"queued",reason+"; completed pages retained")
            // JobService applies its existing backoff rather than spinning
            // on an allocation or downsampling the owner's original page.
            throw e
        }
        catch(e:OutOfMemoryError){
            // Preserve the last completed page/checkpoint instead of losing
            // the entire worker. Do not retry the same allocation in a loop.
            update(job,"failed","Insufficient working memory for this page; original and completed checkpoints retained")
            return hasPending()
        }
        catch(e:Exception){
            if(cancelled())update(job,"queued","Interrupted safely; will resume")
            else if(cloudInterrupted(e))
                update(job,"waiting_remote","Waiting for the verified TeraBox original")
            else update(job,"failed",e.message?.take(160)?:e.javaClass.simpleName)
        }
        return hasPending()
    }
}
