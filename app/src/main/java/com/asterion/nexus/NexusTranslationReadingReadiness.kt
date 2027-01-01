package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.io.*
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.zip.ZipFile
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

/**
 * Independent ordinary-translation reading readiness. A verified draft
 * links actual source and output; this second authority rechecks complete
 * reading text or every rendered page. Personal ratings/signatures/events
 * remain separate. Existing owner flags and corrections veto publication
 * of an affected edition even if an earlier technical check succeeded.
 */
internal object NexusTranslationReadingReadiness {
    const val SCHEMA="nexus.native-reading-readiness/1"
    private const val VERSION="native-reading-v1"
    private val p=NexusCorpusProtocol
    /** A standalone document may instead be an acquired book. Admit
     * only an exact verified physical book location, never all documents
     * of the MIME type. This identifies the retained source edition, not
     * an inferred publisher title or complete external series inventory. */
    @JvmStatic fun standaloneBook(c:Context,item:NexusRegistry.Item):Boolean{
        if(item.mime !in setOf("text/plain",NexusDocxEdition.MIME))return false
        val registry=NexusRegistry(c);val remote=registry.exactVerifiedCloudLocation(item)?:return false
        val parent=remote.path.substringBeforeLast('/',"")
        return NexusFolderPolicy.bookLocation(parent)&&NexusFolderPolicy.visible("Books",remote.path,item.mime,false)
    }
    /** CBZ is explicitly typed illustrated reading. An ordinary ZIP must
     * have the exact physical book shelf identity, not merely image files
     * inside an unrelated archive. Full page inventory is independently
     * checked later by the existing certified comic preparation. */
    internal fun mixedIllustratedBook(c:Context,item:NexusRegistry.Item):Boolean{
        if(!NexusTranslationQueue.mixedComicMime(item.mime))return false
        if(item.mime in setOf("application/vnd.comicbook+zip","application/x-cbz"))return true
        if(item.sourceKind in setOf("downloader/comics","downloader/comic-selection","nexus-comic","nexus-book-assembly"))return true
        // The same exact registered backing/physical book authority used
        // by NexusBookIndex; do not impose a new folder spelling or skip
        // already admitted local illustrated-book acquisitions.
        return NexusCloudRetention.registeredBookArchive(c,item)
    }
    /** The bounded existing-book seed pass revisits old standalone
     * drafts already marked ready before canonical publication existed.
     * Retain their proof and bytes; only a new canonical output is due. */
    @JvmStatic fun reconsiderStandaloneBook(c:Context,item:NexusRegistry.Item){
        if(!standaloneBook(c,item))return
        NexusTranslationQueue.DB(c).use{h->
            h.writableDatabase.execSQL("""UPDATE reading_readiness SET state='pending',updated=?,error=NULL
                WHERE source=? AND source_location=? AND state='ready' AND release_sha IS NULL AND revision NOT LIKE 'mixed-certified-v1:%'
                AND EXISTS(SELECT 1 FROM jobs j WHERE j.sha=reading_readiness.source AND j.source_location=reading_readiness.source_location
                    AND j.model=reading_readiness.revision AND j.output=reading_readiness.draft AND j.state='draft_verified')""",
                arrayOf(System.currentTimeMillis(),item.sha256,item.locationId))
        }
        NexusTranslationQueue(c).schedule()
    }
    fun install(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE IF NOT EXISTS reading_readiness(source TEXT NOT NULL,revision TEXT NOT NULL,draft TEXT NOT NULL,
            source_location INTEGER NOT NULL,draft_location INTEGER NOT NULL,state TEXT NOT NULL,next INTEGER NOT NULL DEFAULT 0,
            error TEXT,proof TEXT,release_sha TEXT,release_location INTEGER,updated INTEGER NOT NULL,
            PRIMARY KEY(source,revision,draft,source_location,draft_location))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS reading_readiness_pending ON reading_readiness(state,updated)")
        db.execSQL("CREATE INDEX IF NOT EXISTS reading_readiness_released ON reading_readiness(release_sha,release_location)")
        db.execSQL("""INSERT OR IGNORE INTO reading_readiness(source,revision,draft,source_location,draft_location,state,updated)
            SELECT t.source_sha,t.revision,t.draft,t.source_location,t.draft_location,'pending',j.updated
            FROM translation_locations t JOIN jobs j ON j.sha=t.source_sha AND j.output=t.draft AND j.model=t.revision
            AND j.source_location=t.source_location WHERE j.state='draft_verified' AND j.total>0 AND j.total=j.next""")
    }
    fun enqueue(db:SQLiteDatabase,source:String,revision:String,draft:String,locations:NexusTranslationQueue.Locations){
        require(db.inTransaction())
        db.execSQL("""INSERT OR IGNORE INTO reading_readiness(source,revision,draft,source_location,draft_location,state,updated)
            VALUES(?,?,?,?,?,'pending',?)""",arrayOf(source,revision,draft,locations.source,locations.draft,System.currentTimeMillis()))
    }
    /** The acquisition staging path has already independently reopened
     * the entire EPUB and certified its exact reading-member inventory.
     * This is not a private editable draft and does not invent an owner
     * acceptance or an old monolingual passage ledger. */
    fun enqueueCertifiedMixed(db:SQLiteDatabase,source:String,revision:String,output:String,
                            locations:NexusTranslationQueue.Locations,mime:String,parts:Int,certificate:JSONObject){
        require(db.inTransaction()&&revision.startsWith("mixed-certified-v1:")&&parts>0)
        require(certificate.getString("sourceSha256")==source&&certificate.getString("outputSha256")==output&&
            certificate.getInt("readerUnits")==parts&&certificate.getBoolean("completeRetainedSourceCoverage"))
        val epoch=NexusEpubOccurrenceCorrections.epoch(db,source)
        require(certificate.optLong("occurrenceEpoch",0L)==epoch&&
            (epoch==0L||revision.contains(":occurrences-v1:$epoch:")))
        if(NexusTranslationQueue.mixedComicMime(mime)){
            val authority=NexusMixedComicAuthority.snapshot(db,source)
            require(authority.certified(certificate)&&certificate.optString("readingMime")=="application/zip"&&
                certificate.optString("comicSourceAuthority")==authority.digest&&revision.contains(":comic-authority-v1:${authority.digest}:"))
        }else require(certificate.optString("readingMime","application/epub+zip")=="application/epub+zip")
        val w=Work(source,revision,output,locations.source,locations.draft,parts,"mul",mime,parts)
        val ready=proof(w,parts,certificate)
        db.execSQL("""INSERT OR REPLACE INTO reading_readiness(source,revision,draft,source_location,draft_location,state,next,proof,updated)
            VALUES(?,?,?,?,?,'ready',?,?,?)""",arrayOf(source,revision,output,locations.source,locations.draft,parts,p.canonical(ready),System.currentTimeMillis()))
    }
    fun pending(db:SQLiteDatabase)=db.rawQuery("SELECT 1 FROM reading_readiness WHERE state='pending' LIMIT 1",null).use{it.moveToFirst()}
    private data class Work(val source:String,val revision:String,val draft:String,val sourceLocation:Long,val draftLocation:Long,
                            val next:Int,val language:String,val mime:String,val total:Int){
        fun args()=arrayOf(source,revision,draft,sourceLocation.toString(),draftLocation.toString())
        fun identity(sequence:String)="comic-auto-release-v1:"+p.digest(JSONObject().put("source",source).put("draft",draft)
            .put("revision",revision).put("sourceLocation",sourceLocation).put("draftLocation",draftLocation).put("sequence",sequence).put("version",VERSION))
    }
    private const val CURRENT="""FROM reading_readiness r JOIN jobs j ON j.sha=r.source AND j.model=r.revision AND j.output=r.draft
            AND j.source_location=r.source_location JOIN translation_locations t ON t.source_sha=r.source AND t.revision=r.revision
            AND t.draft=r.draft AND t.source_location=r.source_location AND t.draft_location=r.draft_location
            WHERE j.state='draft_verified' AND j.run_token IS NULL AND j.total=j.next AND j.total>0"""
    private const val FIELDS="r.source,r.revision,r.draft,r.source_location,r.draft_location,r.next,j.language,j.mime,j.total"
    private fun work(row:android.database.Cursor)=Work(row.getString(0),row.getString(1),row.getString(2),row.getLong(3),
        row.getLong(4),row.getInt(5),row.getString(6),row.getString(7),row.getInt(8))
    private fun live(db:SQLiteDatabase,w:Work)=db.rawQuery("SELECT 1 $CURRENT AND r.source=? AND r.revision=? AND r.draft=? AND r.source_location=? AND r.draft_location=? LIMIT 1",w.args()).use{it.moveToFirst()}
    private fun directComic(w:Work)=w.language=="mul"&&NexusTranslationQueue.mixedComicMime(w.mime)&&
        w.revision.startsWith("mixed-certified-v1:")&&w.revision.contains(":comic-authority-v1:")
    private fun flagged(db:SQLiteDatabase,w:Work):Boolean{
        if(directComic(w)){
            val authority=NexusMixedComicAuthority.snapshot(db,w.source)
            return !authority.rebindable||!w.revision.contains(":comic-authority-v1:${authority.digest}:")||
                NexusEpubOccurrenceCorrections.epoch(db,w.source)>0L
        }
        if(NexusComicEdition.supports(w.mime)){
            val history=NexusMixedComicAuthority.snapshot(db,w.source)
            if(w.revision.contains(":history-rebind-v1:")){
                if(!history.rebindable||!w.revision.contains(":history-rebind-v1:${history.digest}"))return true
            }else if(history.wordings>0L||history.orders>0L){
                // A sealed predecessor remains accessible. New release of
                // an old unbound draft must first reprocess exact history.
                val retainedReady=db.rawQuery("""SELECT 1 FROM reading_readiness WHERE source=? AND revision=? AND draft=?
                    AND source_location=? AND draft_location=? AND (state='ready' OR release_sha IS NOT NULL)""",w.args()).use{it.moveToFirst()}
                if(!retainedReady)return true
            }
            val rejected=db.rawQuery("""SELECT 1 FROM comic_review_events e WHERE e.draft_sha=? AND e.revision=? AND e.source_sha=?
                AND e.id=(SELECT MAX(x.id) FROM comic_review_events x WHERE x.draft_sha=e.draft_sha AND x.page=e.page AND x.region_key=e.region_key)
                AND e.decision IN ('needs_revision','correct','abstain') LIMIT 1""",arrayOf(w.draft,w.revision,w.source)).use{it.moveToFirst()}
            val withdrawn=db.rawQuery("SELECT kind FROM comic_acceptance WHERE draft_sha=? AND page=-1 ORDER BY id DESC LIMIT 1",arrayOf(w.draft)).use{it.moveToFirst()&&it.getString(0)=="reopened"}
            val epoch=NexusComicDialogueHistory.epoch(db,w.source,w.language)
            val changed=if(epoch>0)!w.revision.endsWith(":owner-order-v1:$epoch")else w.revision.contains(":owner-order-v1:")
            return rejected||withdrawn||changed
        }
        if(w.revision.startsWith("mixed-certified-v1:")){
            if(w.language!="mul")return true
            val epoch=NexusEpubOccurrenceCorrections.epoch(db,w.source)
            if(epoch>0L&&!w.revision.contains(":occurrences-v1:$epoch:"))return true
        }
        val run=NexusProseReview.run(w.source,w.revision)
        return !w.revision.endsWith(":passages-v1:${w.language}:"+NexusProseReview.epoch(db,w.source,w.language))||
            db.rawQuery("""SELECT 1 FROM prose_decisions d WHERE d.run=? AND d.draft=?
                AND d.id=(SELECT MAX(x.id) FROM prose_decisions x WHERE x.run=d.run AND x.draft=d.draft AND x.address=d.address)
                AND d.decision IN ('needs_revision','corrected','reopened') LIMIT 1""",arrayOf(run,w.draft)).use{it.moveToFirst()}
    }
    private fun currentPolicy(c:Context,w:Work)=w.revision.contains(":lore-v1:"+NexusLoreStore(c).snapshot(w.source).policy+":")
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Native reading verification paused")}
    private fun currentDraft(c:Context,w:Work):Pair<NexusRegistry.Item,NexusRegistry.Item>{
        val registry=NexusRegistry(c);val original=registry.findLocation(w.sourceLocation,w.source)?:throw IOException("Original reading source unavailable")
        val draft=registry.findLocation(w.draftLocation,w.draft)?:throw IOException("Exact translated draft unavailable")
        val kind=if(directComic(w))NexusComicRelease.KIND else "nexus-translation"
        val identity=if(directComic(w))NexusRegistry.certifiedComicIdentity(w.source,w.revision)else w.source+":"+w.revision+":draft-v2"
        check(original.mime==w.mime&&draft.accountKey=="device"&&draft.sourceKind==kind&&
            (!directComic(w)||draft.mime=="application/zip"&&draft.displayName.endsWith(".zip"))&&
            registry.translationSourceMatches(w.draft,w.source,w.revision)&&
            registry.findSourceIdentity(kind,"device",identity)?.locationId==draft.locationId)
        if(!currentPolicy(c,w))throw NexusBookEnglishStaging.Incomplete("Approved terminology changed; regenerate the current edition")
        return original to draft
    }
    private fun update(c:Context,w:Work,next:Int,state:String,error:String?=null,proof:JSONObject?=null,release:NexusRegistry.Item?=null,retryAt:Long?=null){
        NexusTranslationQueue.DB(c).use{helper->val db=helper.writableDatabase;db.beginTransactionNonExclusive()
            try{
                if(!live(db,w)){db.execSQL("UPDATE reading_readiness SET state='retired',updated=? WHERE source=? AND revision=? AND draft=? AND source_location=? AND draft_location=?",
                    arrayOf<Any>(System.currentTimeMillis(),w.source,w.revision,w.draft,w.sourceLocation,w.draftLocation));db.setTransactionSuccessful();return}
                val row=android.content.ContentValues().apply{
                    put("next",next);put("state",state);put("updated",retryAt?:System.currentTimeMillis());put("error",error)
                    proof?.let{put("proof",p.canonical(it))}
                    release?.let{put("release_sha",it.sha256);put("release_location",it.locationId)}
                }
                check(db.update("reading_readiness",row,"source=? AND revision=? AND draft=? AND source_location=? AND draft_location=?",w.args())==1)
                db.setTransactionSuccessful()
            }finally{db.endTransaction()}
        }
    }
    private fun proof(w:Work,readerUnits:Int,extra:JSONObject=JSONObject())=JSONObject().put("schema",SCHEMA).put("version",VERSION)
        .put("source",w.source).put("revision",w.revision).put("draft",w.draft).put("sourceLocation",w.sourceLocation)
        .put("draftLocation",w.draftLocation).put("readerUnits",readerUnits).put("parts",w.total)
        .put("independentTechnicalReadiness",true).put("ownerAccepted",false).put("semanticFidelityIndependentlyProven",false)
        .put("evidence",extra)
    private fun verifyProse(c:Context,w:Work,draft:NexusRegistry.Item,stop:()->Boolean):JSONObject{
        val registry=NexusRegistry(c)
        val file=registry.original(draft)
        if(file.length()!=draft.length||file.inputStream().use{NexusTranslationCheckpoint.sha(it,stop)}!=draft.sha256)
            throw IOException("The exact translated draft changed")
        val terms=NexusLoreStore(c).snapshot(w.source)
        var passages=0L;var attributeParts=0L;var changedAttributeParts=0L
        val approved=terms.terms.values.map(String::trim).toSet()
        val observedWordMembers=hashSetOf<String>()
        NexusTranslationQueue.DB(c).use{helper->
            val db=helper.readableDatabase;val run=NexusProseReview.run(w.source,w.revision)
            val expected=db.rawQuery("""SELECT passages FROM prose_editions WHERE run=? AND draft=? AND source_sha=? AND revision=?
                    AND language=? AND mime=? AND policy=? AND parts=?""",
                arrayOf(run,w.draft,w.source,w.revision,w.language,w.mime,terms.policy,w.total.toString())).use{r->check(r.moveToFirst());r.getLong(0)}
            db.rawQuery("""SELECT a.member,a.source_digest,a.target_digest,a.changed FROM prose_epub_attributes a
                    JOIN prose_parts p ON p.run=a.run AND p.part=a.part WHERE a.run=? ORDER BY a.part""",arrayOf(run)).use{rows->
                fun visit(read:(String,String)->String?){
                    while(rows.moveToNext()){
                        active(stop);val name=rows.getString(0);val source=rows.getString(1);val target=rows.getString(2)
                        val changed=rows.getInt(3)==1
                        NexusEpubReadableAttributes.Receipt(source,target,changed)
                        check(read(name,target)==target){"Independently reopened readable attribute wording differs from its exact production receipt"}
                        attributeParts=Math.incrementExact(attributeParts)
                        if(changed)changedAttributeParts=Math.incrementExact(changedAttributeParts)
                    }
                }
                if(rows.count>0)when(draft.mime){
                    "application/epub+zip"->NexusZipExtraction.openPaged(c,file){stop()}.use{archive->
                        visit{name,target->
                            val member=archive.roster.find(name)?:throw NexusBookEnglishStaging.Incomplete("Missing exact reading attribute member")
                            NexusBookEnglishStaging.verifyOrdinaryAttributeDigest(archive,member,target,stop)
                        }
                    }
                    NexusDocxEdition.MIME->ZipFile(file).use{zip->
                        visit{name,_->
                            check(observedWordMembers.add(name)){"Duplicate Word reading attribute member"}
                            val member=zip.getEntry(name)?:throw NexusBookEnglishStaging.Incomplete("Missing exact Word reading attribute member")
                            zip.getInputStream(member).use{NexusWordReadableAttributes.verifyEnglish(it,stop,w.language,approved)}
                        }
                    }
                    else->error("Unrecognized readable attribute edition")
                }
            }
            check((expected>0||changedAttributeParts>0)&&db.rawQuery("SELECT COUNT(*),MIN(part),MAX(part),SUM(count) FROM prose_parts WHERE run=?",arrayOf(run)).use{r->
                r.moveToFirst()&&r.getInt(0)==w.total&&r.getInt(1)==0&&r.getInt(2)==w.total-1&&r.getLong(3)==expected})
            db.rawQuery("SELECT part,sequence,member,address,original,english FROM prose_segments WHERE run=? ORDER BY part,sequence",arrayOf(run)).use{r->
                while(r.moveToNext()){
                    active(stop)
                    check(r.getString(3)==NexusProseReview.address(w.source,w.language,r.getInt(0),r.getString(2),r.getInt(1),r.getString(4)))
                    NexusBookEnglishStaging.visibleTarget(r.getString(4),r.getString(5),terms.terms);passages++
                }
            }
            check(passages==expected)
        }
        val units=when(draft.mime){
            "application/epub+zip"->NexusBookEnglishStaging.verifyEnglishEpub(c,file,stop,approved)
            "text/plain"->{
                var body=false
                BufferedReader(InputStreamReader(file.inputStream(),Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT))).use{reader->
                    val buf=CharArray(8192);var carry=""
                    while(true){active(stop);val n=reader.read(buf);if(n<0)break
                        val combined=carry+String(buf,0,n)
                        val at=if(combined.lastOrNull()?.isHighSurrogate()==true)combined.length-1 else combined.length
                        carry=combined.substring(at);val text=combined.substring(0,at)
                        if(NexusTranslationQueue.hasCjk(text)||text.contains('\uFFFD'))throw NexusBookEnglishStaging.Incomplete("Untranslated or invalid text remains in the reading edition")
                        if(text.codePoints().anyMatch{Character.UnicodeScript.of(it)==Character.UnicodeScript.LATIN})body=true
                    }
                    check(carry.isEmpty())
                }
                if(!body)throw NexusBookEnglishStaging.Incomplete("No usable English body text was independently observed")
                w.total
            }
            NexusDocxEdition.MIME->{
                // Current attribute receipts already independently checked
                // their complete XML parts above. Historical editions still
                // get full streaming textual and literal accessibility
                // verification, never a document-sized DOM or truncation.
                ZipFile(file).use{zip->
                    val body=zip.getEntry("word/document.xml")?:throw NexusBookEnglishStaging.Incomplete("The English Word body is missing")
                    val members=zip.entries()
                    while(members.hasMoreElements()){
                        active(stop);val entry=members.nextElement()
                        if((entry.name==body.name||entry.name.matches(Regex("word/(header[0-9]+|footer[0-9]+|footnotes|endnotes|comments)[.]xml")))&&
                            entry.name !in observedWordMembers)
                            zip.getInputStream(entry).use{NexusWordReadableAttributes.verifyEnglish(it,stop,w.language,approved)}
                    }
                };w.total
            }
            else->throw NexusBookEnglishStaging.Incomplete("No independent English reading adapter exists for the issued format")
        }
        return proof(w,units,JSONObject().put("validatedPassages",passages).put("validatedAttributeParts",attributeParts)
            .put("changedAttributeParts",changedAttributeParts).put("outputBytes",draft.length).put("policy",terms.policy))
    }

    private fun canonicalRevision(w:Work)="canonical-english-epub-v1:"+p.digest(JSONObject()
        .put("source",w.source).put("location",w.sourceLocation).put("draft",w.draft).put("revision",w.revision).toString())
    private fun canonicalProofFile(c:Context,revision:String):File{
        val dir=File(c.filesDir,"canonical-existing-book-proofs").canonicalFile
        check(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
        return File(dir,NexusOriginalStore.sourceKey(revision)+".json")
    }
    private fun retainCanonicalProof(c:Context,revision:String,certificate:JSONObject,stop:()->Boolean):String{
        active(stop)
        val file=canonicalProofFile(c,revision)
        val atomic=android.util.AtomicFile(file)
        val raw=p.utf8(p.canonical(certificate))
        val out=atomic.startWrite()
        try{
            var at=0
            while(at<raw.size){active(stop);val n=minOf(65536,raw.size-at);out.write(raw,at,n);at+=n}
            atomic.finishWrite(out)
        }catch(e:Throwable){atomic.failWrite(out);throw e}
        return file.inputStream().use{NexusTranslationCheckpoint.sha(it,stop)}
    }
    internal fun retainMixedCertificate(c:Context,revision:String,certificate:JSONObject,stop:()->Boolean):JSONObject{
        val mime=certificate.getString("mime")
        val language=certificate.getJSONObject("englishLanguageAuthority")
        val neutral=mime=="application/zip"&&certificate.optBoolean("languageNeutralReading")&&
            NexusBookEnglishStaging.visualNeutralReading(language,certificate.optJSONArray("memberMap"),certificate.getInt("readerUnits"))
        require(revision.startsWith("mixed-certified-v1:")&&certificate.getString("schema")==NexusBookEnglishStaging.SCHEMA&&
            mime in setOf("application/epub+zip","application/zip")&&certificate.getBoolean("completeReadingCoverage")&&
            certificate.getBoolean("independentTechnicalReadiness")&&!certificate.getBoolean("ownerAccepted")&&
            (language.optBoolean("qualifiedSourceOrTargetAuthority")||neutral))
        val comicAuthority=if(mime=="application/zip")certificate.getString("comicSourceAuthority") else null
        require(comicAuthority==null||comicAuthority.matches(Regex("[0-9a-f]{64}"))&&revision.contains(":comic-authority-v1:$comicAuthority:"))
        val edits=certificate.optJSONObject("occurrenceCorrections")
        val epoch=edits?.getLong("epoch")?:0L
        require(epoch==0L||revision.contains(":occurrences-v1:$epoch:"))
        val digest=retainCanonicalProof(c,revision,certificate,stop)
        return JSONObject().put("occurrenceEpoch",epoch).put("readingMime",mime).apply{
            edits?.let{put("occurrenceCorrectionDigest",it.getString("digest"));put("occurrenceCorrectionCount",it.getInt("count"))}
            comicAuthority?.let{
                put("comicSourceAuthority",it)
                if(certificate.has("historicalWordings"))put("historicalWordings",certificate.getLong("historicalWordings"))
                if(certificate.has("historicalOrders"))put("historicalOrders",certificate.getLong("historicalOrders"))
            }
        }.put("mixedCertificateSha256",digest).put("sourceSha256",certificate.getString("sourceSha256"))
            .put("sourceBytes",certificate.getLong("sourceBytes")).put("outputSha256",certificate.getString("outputSha256"))
            .put("outputBytes",certificate.getLong("outputBytes")).put("readerUnits",certificate.getInt("readerUnits"))
            .put("completeRetainedSourceCoverage",true).put("externalPublisherCompletenessInferred",false)
    }
    private fun canonicalProse(c:Context,w:Work,original:NexusRegistry.Item,draft:NexusRegistry.Item,
                               checked:JSONObject,stop:()->Boolean):Pair<NexusRegistry.Item,JSONObject>{
        check(standaloneBook(c,original)&&draft.mime==original.mime)
        val registry=NexusRegistry(c)
        val source=registry.original(draft)
        val revision=canonicalRevision(w)
        val prepare=File(c.noBackupFilesDir.canonicalFile,"nexus-canonical-existing-books/"+NexusOriginalStore.sourceKey(revision))
        check(prepare.isDirectory||prepare.mkdirs()||prepare.isDirectory)
        val certified=if(draft.mime=="text/plain")NexusBookEnglishStaging.prepare(c,source,draft.mime,"en",prepare,stop)
            else NexusBookEnglishStaging.prepareStandaloneProse(c,source,draft.mime,"en",prepare,stop)
        if(certified.mime!="application/epub+zip"||certified.sourceSha256!=draft.sha256||
            !certified.provenance.optBoolean("completeReadingCoverage")||!certified.provenance.optBoolean("independentTechnicalReadiness")||
            certified.provenance.optBoolean("ownerAccepted")||certified.sha256==draft.sha256)
            throw NexusBookEnglishStaging.Incomplete("Complete canonical EPUB of the verified retained book is not established")
        val key=w.source+":"+revision+":draft-v2"
        val existing=registry.findSourceIdentity("nexus-translation","device",key)
        val result=if(existing!=null){
            check(existing.sha256==certified.sha256&&existing.length==certified.bytes&&existing.mime==certified.mime)
            existing
        }else{
            val target=File(File(File(c.noBackupFilesDir.canonicalFile,"nexus-translations"),w.source),NexusOriginalStore.sourceKey(revision))
            check(target.isDirectory||target.mkdirs()||target.isDirectory)
            val staged=File(target,"edition.epub")
            certified.file.inputStream().use{input->staged.outputStream().use{out->
                NexusTranslationCheckpoint.verifyAndCopy(0,input,out,certified.bytes,certified.sha256,stop)
            }}
            active(stop)
            NexusTranslationQueue.DB(c).use{h->check(live(h.readableDatabase,w)&&!flagged(h.readableDatabase,w))}
            check(currentPolicy(c,w)&&standaloneBook(c,original))
            val title=original.displayName.substringBeforeLast('.').replace('/','_').replace('\\','_').take(220).trim().ifEmpty{"Book"}+" — English.epub"
            registry.adoptTranslation(original,revision,title,certified.mime,certified.bytes,certified.sha256){stop()}
        }
        check(registry.translationSourceMatches(result.sha256,w.source,revision))
        val certificateDigest=retainCanonicalProof(c,revision,certified.provenance,stop)
        val evidence=checked.getJSONObject("evidence").put("canonicalCertificateSha256",certificateDigest)
            .put("canonicalReadingSha256",result.sha256)
            .put("canonicalReadingBytes",result.length).put("canonicalRevision",revision).put("canonicalSourceDraft",draft.sha256)
            .put("canonicalReaderUnits",certified.provenance.getInt("readerUnits"))
            .put("completeRetainedSourceCoverage",true).put("externalPublisherCompletenessInferred",false)
        // The acquired source and already verified private draft are both
        // retained; temporary re-projection bytes are no longer required.
        prepare.deleteRecursively()
        return result to checked.put("evidence",evidence)
    }

    /** A native page check uses the exact original page, the actual sealed
     * lettering bitmap, and a second OCR against the encoded result. An
     * unreviewed region is not an owner approval; it is independently
     * assessable evidence. Missing or uncertain regions remain unresolved. */
    private fun comicPage(c:Context,w:Work,original:NexusRegistry.Item,draft:NexusRegistry.Item,stop:()->Boolean):NexusComicPageIndex.Header{
        val registry=NexusRegistry(c);val raw=registry.original(draft)
        val header=NexusTranslationQueue.DB(c).use{h->NexusComicPageIndex.selected(h.readableDatabase,w.draft,w.next)}
            ?:run{
                if(raw.inputStream().use{NexusTranslationCheckpoint.sha(it,stop)}!=w.draft)throw IOException("The exact lettering draft changed")
                NexusComicPageIndex.remember(c,raw,w.draft,w.source,w.revision,w.total,stop)
                NexusTranslationQueue.DB(c).use{h->NexusComicPageIndex.selected(h.readableDatabase,w.draft,w.next)}
                    ?:throw NexusBookEnglishStaging.Incomplete("No exact page evidence is available for this lettering edition")
            }
        val book=header.report;val page=header.row
        if(book.source!=w.source||book.revision!=w.revision||book.count!=w.total||book.unresolved!=0||book.replaced<=0)
            throw NexusBookEnglishStaging.Incomplete("Unresolved original-language lettering remains in this volume")
        val stem=String.format(Locale.ROOT,"%05d",w.next+1)
        val temp=File.createTempFile("comic-ocr-",".png",c.cacheDir)
        try{
            ZipFile(raw).use{zip->
                val evidence=zip.getEntry("nexus-review/pages/$stem.json")?:throw IOException("Page evidence missing")
                val image=zip.getEntry("$stem.png")?:throw IOException("Lettered page missing")
                if(evidence.size !in 1..8L*1024*1024||image.size !in 1..NexusComicResources.PAGE_BYTES)throw IOException("Page proof extent changed")
                val bytes=zip.getInputStream(evidence).use{it.readBytes()}
                if(java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt()and 255)}!=page.receipt)
                    throw IOException("The exact page proof changed")
                val receipt=JSONObject(String(bytes,Charsets.UTF_8))
                check(receipt.getString("source")==w.source&&receipt.getString("revision")==w.revision&&receipt.getInt("page")==w.next&&
                    receipt.getString("sha256")==page.image&&receipt.getInt("width")==page.width&&receipt.getInt("height")==page.height)
                if(receipt.optString("lettering_policy")!=NexusComicEdition.LETTERING_POLICY)
                    throw NexusBookEnglishStaging.Incomplete("This unfinished lettering draft predates the required speech-only policy; regenerate it")
                if(!NexusComicDialogue.permitsAutomatic(receipt))
                    throw NexusBookEnglishStaging.Incomplete("Comic page ${w.next+1} has ambiguous source dialogue order; exact owner order or new source-layout evidence required")
                val entries=NexusComicReviewPolicy.entries(receipt)
                if(entries.any{!it.replaced||!it.editable||it.dialogueKey==null||(it.fontPx?:0)<=0||(it.changedPixels?:0L)<=0L||
                        !NexusComicReviewPolicy.validWording(it.english)})throw NexusBookEnglishStaging.Incomplete("Unverified English lettering remains on page ${w.next+1}")
                val checked=receipt.getJSONObject("pixel_readback")
                check(checked.getString("type")=="native-png-argb-stripes/1"&&checked.getLong("outside_changes")==0L)
                temp.outputStream().use{out->zip.getInputStream(image).use{input->
                    NexusTranslationCheckpoint.verifyAndCopy(w.next,input,out,image.size,page.image,stop)
                }}
                if(NexusTranslationSourceStage.retained(c,NexusRegistry(c),original)!=null)
                    NexusTranslationInput.verifyFinal(c,NexusRegistry(c),original,stop)
                NexusRasterEdition.open(c,original,true).use{pages->
                    check(pages.count==w.total)
                    val bitmap=pages.page(w.next)
                    try{NexusComicOutputProof.verify(bitmap,temp,receipt,checked.getString("pixels_sha256"),stop)}
                    finally{bitmap.recycle()}
                }
                val ocr=NexusBookOcr.stagedPage(c,temp,w.language)
                NexusBookEnglishStaging.letteringReadback(ocr,receipt,page.width,page.height)
                val reading=NexusCertifiedComicText.capture(ocr,receipt,page.width,page.height,w.language,page.image,image.size,stop)
                val name=(w.next+1).toString().padStart(maxOf(5,w.total.toString().length),'0')+".png"
                try{NexusCertifiedComicText.stage(c,w.identity(header.chain),w.next,name,reading)}
                catch(e:InterruptedIOException){throw e}
                catch(_:Exception){active(stop)} // reading evidence is separate from exact visual readiness
            }
        }finally{temp.delete()}
        return header
    }
    private fun releaseComic(c:Context,w:Work,original:NexusRegistry.Item,draft:NexusRegistry.Item,stop:()->Boolean):Pair<NexusRegistry.Item,JSONObject>{
        val registry=NexusRegistry(c)
        val stored=NexusTranslationQueue.DB(c).use{h->NexusComicPageIndex.selected(h.readableDatabase,w.draft,w.total-1)}
            ?:throw IOException("Complete exact lettering evidence unavailable")
        val book=stored.report
        check(book.count==w.total&&book.replaced>0&&book.unresolved==0&&book.source==w.source&&book.revision==w.revision)
        NexusTranslationInput.verifyFinal(c,registry,original,stop);NexusEditionReadback.verify(c,draft,stop)
        if(!w.revision.contains(":comic-page-dialogue-v9-enclosed-only:"))
            throw NexusBookEnglishStaging.Incomplete("This unfinished lettering draft predates the required speech-only policy; regenerate it")
        val identity=w.identity(stored.chain)
        val work=File(File(c.noBackupFilesDir.canonicalFile,"nexus-comic-releases"),NexusOriginalStore.sourceKey(identity))
        check(work.canonicalFile==work.absoluteFile&&(work.mkdirs()||work.isDirectory))
        val output=File(work,"edition.zip")
        val raw=registry.original(draft)
        val seal=ZipFile(raw).use{zip->
            val result=FileOutputStream(output).use{out->NexusComicRelease.project(zip,book,stored.chain,NexusDraftHandoff.limited(out,work,stop),stop)}
            check(output.length()==result.bytes)
            ZipFile(output).use{ready->NexusComicRelease.readback(zip,ready,book,stop)}
            result
        }
        active(stop)
        NexusTranslationQueue.DB(c).use{h->check(live(h.readableDatabase,w)&&!flagged(h.readableDatabase,w))}
        check(currentPolicy(c,w)&&seal.sha!=w.draft&&seal.sha!=w.source)
        val stem=draft.displayName.substringBeforeLast('.').removeSuffix(" — English lettering review draft")
            .replace('/','_').replace('\\','_').take(220).trim().ifEmpty{"Book"}
        val sameExisting=registry.retainedResultIndex().use{h->
            h.readableDatabase.rawQuery("""SELECT l.id,l.sha256 FROM locations l JOIN content_relations x ON x.output_sha=l.sha256
                WHERE l.sha256=? AND l.source_kind='nexus-comic-release' AND l.account_key='device' AND x.kind='translated_from'
                AND x.source_sha=? LIMIT 2""",arrayOf(seal.sha,w.draft)).use{r->
                if(!r.moveToFirst())null else{val candidate=registry.findLocation(r.getLong(0),r.getString(1))
                    if(r.moveToNext())null else candidate?.takeIf{it.length==seal.bytes&&runCatching{NexusComicRelease.requireCurrent(c,registry,it);true}.getOrDefault(false)}}
            }
        }
        val result=try{sameExisting?:registry.adoptComicRelease(draft,identity,stem+" — English.zip",seal.bytes,seal.sha){stop()}}
            finally{output.delete()}
        check(result.sha256==seal.sha&&result.length==seal.bytes&&
            (sameExisting!=null||registry.translationSourceMatches(result.sha256,w.draft,identity)))
        val indexed=runCatching{NexusCertifiedComicText.sealOrdinary(c,identity,w.source,w.revision,result,w.total)}.getOrDefault(false)
        return result to proof(w,w.total,JSONObject().put("independentlyCheckedPages",w.total).put("letteringRegions",book.replaced)
            .put("certifiedComicTextRetained",indexed)
            .put("pageSequence",stored.chain).put("releaseIdentity",identity).put("cleanReadingSha256",result.sha256).put("cleanReadingBytes",result.length))
    }
    /** One exact work unit. A stalled or corrected edition cannot starve
     * other translations; the caller alternates bounded worker slices. */
    fun advance(c:Context,stop:()->Boolean):Boolean {
        active(stop)
        val w=NexusTranslationQueue.DB(c).use{helper->
            val db=helper.writableDatabase
            db.execSQL("""UPDATE reading_readiness SET state='retired' WHERE state='pending' AND NOT EXISTS(
                SELECT 1 FROM jobs j WHERE j.sha=reading_readiness.source AND j.model=reading_readiness.revision
                AND j.output=reading_readiness.draft AND j.source_location=reading_readiness.source_location AND j.state='draft_verified'
                AND EXISTS(SELECT 1 FROM translation_locations t WHERE t.source_sha=reading_readiness.source AND t.revision=reading_readiness.revision
                    AND t.draft=reading_readiness.draft AND t.source_location=reading_readiness.source_location AND t.draft_location=reading_readiness.draft_location))""")
            db.rawQuery("SELECT $FIELDS $CURRENT AND r.state='pending' AND r.updated<=? ORDER BY r.updated LIMIT 1",arrayOf(System.currentTimeMillis().toString())).use{row->if(row.moveToFirst())work(row)else null}
        }?:return false
        try{
            NexusTranslationQueue.DB(c).use{h->if(flagged(h.readableDatabase,w))throw NexusBookEnglishStaging.Incomplete("Owner correction or review withdrawal affects this exact translation")}
            val (original,draft)=currentDraft(c,w)
            if(!NexusComicEdition.supports(w.mime)){
                val checked=verifyProse(c,w,draft,stop)
                NexusTranslationQueue.DB(c).use{h->if(flagged(h.readableDatabase,w))throw NexusBookEnglishStaging.Incomplete("Owner correction affects this exact translation")}
                val (ready,readiness)=if(standaloneBook(c,original))canonicalProse(c,w,original,draft,checked,stop) else draft to checked
                update(c,w,w.total,"ready",proof=readiness,release=ready.takeUnless{it.locationId==draft.locationId})
                runCatching{NexusTranslationSourceStage.release(c,original)}
                NexusBookIndex(c).enqueue(ready)
                // Publish only the canonical reading file for an exact
                // acquired standalone book, never its private Word/TXT draft.
                NexusCloudPublication.enqueueIfConnected(c,ready)
            }else if(w.next<w.total){
                comicPage(c,w,original,draft,stop)
                update(c,w,w.next+1,"pending")
            }else{
                val (released,checked)=releaseComic(c,w,original,draft,stop)
                update(c,w,w.total,"ready",proof=checked,release=released)
                runCatching{NexusTranslationSourceStage.release(c,original)}
                NexusBookIndex(c).enqueue(released)
                NexusCloudPublication.enqueueIfConnected(c,released)
            }
        }catch(e:NexusBookEnglishStaging.Pending){update(c,w,w.next,"pending",e.message,retryAt=System.currentTimeMillis()+30_000L)}
        catch(e:NexusBookEnglishStaging.Incomplete){update(c,w,w.next,"blocked",e.message)}
        catch(e:InterruptedException){throw e}
        catch(e:InterruptedIOException){throw e}
        catch(e:NexusCloudRetention.SourceUnavailable){
            update(c,w,w.next,"pending","Waiting for the exact verified original",retryAt=System.currentTimeMillis()+120_000L)
        }
        catch(e:com.openlocal.office.core.FgProviderRateGate.RateLimitedException){
            update(c,w,w.next,"pending","Original access temporarily rate limited",retryAt=maxOf(System.currentTimeMillis()+120_000L,e.retryAtMs))
        }
        catch(e:NexusPhoneBudget.NotReady){throw InterruptedIOException(e.reason.explanation)}
        catch(e:OutOfMemoryError){throw InterruptedIOException("Waiting for native reading verification memory")}
        catch(e:Exception){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException();update(c,w,w.next,"blocked",e.message?.take(240))}
        return true
    }
    private fun readyRow(c:Context,item:NexusRegistry.Item,released:Boolean):Pair<Work,JSONObject>?=NexusTranslationQueue.DB(c).use{h->
        val db=h.readableDatabase
        val match=if(released)"r.release_sha=? AND r.release_location=?" else "r.draft=? AND r.draft_location=?"
        db.rawQuery("SELECT $FIELDS,r.proof $CURRENT AND r.state='ready' AND $match LIMIT 2",arrayOf(item.sha256,item.locationId.toString())).use{row->
            if(!row.moveToFirst())return@use null
            val w=work(row);val proof=JSONObject(row.getString(9));if(row.moveToNext()||flagged(db,w)||!currentPolicy(c,w))return@use null
            if(proof.optString("schema")!=SCHEMA||proof.optString("version")!=VERSION||proof.optString("source")!=w.source||
                proof.optString("revision")!=w.revision||proof.optString("draft")!=w.draft||proof.optLong("sourceLocation")!=w.sourceLocation||
                proof.optLong("draftLocation")!=w.draftLocation||proof.optInt("parts")!=w.total||proof.optBoolean("ownerAccepted")||
                !proof.optBoolean("independentTechnicalReadiness"))return@use null
            w to proof
        }
    }
    fun readyProse(c:Context,item:NexusRegistry.Item):Boolean{
        if(item.sourceKind!="nexus-translation"||NexusComicEdition.supports(item.mime))return false
        val direct=readyRow(c,item,false)
        if(direct!=null){
            val (w,proof)=direct
            if(proof.getJSONObject("evidence").getLong("outputBytes")!=item.length)return false
            return runCatching{
                val (original,draft)=currentDraft(c,w)
                if(w.revision.startsWith("mixed-certified-v1:")){
                    val e=proof.getJSONObject("evidence")
                    draft.locationId==item.locationId&&(original.mime=="application/epub+zip"||standaloneBook(c,original))&&item.mime=="application/epub+zip"&&
                        e.optString("sourceSha256")==original.sha256&&e.optLong("sourceBytes")==original.length&&
                        e.optString("outputSha256")==item.sha256&&e.optLong("outputBytes")==item.length&&
                        e.optInt("readerUnits")==w.total&&e.optBoolean("completeRetainedSourceCoverage")&&
                        canonicalProofFile(c,w.revision).inputStream().use{NexusTranslationCheckpoint.sha(it){false}}==e.optString("mixedCertificateSha256")
                }else draft.locationId==item.locationId&&!standaloneBook(c,original)
            }.getOrDefault(false)
        }
        if(item.mime!="application/epub+zip")return false
        val (w,proof)=readyRow(c,item,true)?:return false
        val evidence=proof.getJSONObject("evidence")
        val revision=canonicalRevision(w)
        val registry=NexusRegistry(c)
        return runCatching{
            val (original,draft)=currentDraft(c,w)
            standaloneBook(c,original)&&evidence.optString("canonicalRevision")==revision&&
                evidence.optString("canonicalSourceDraft")==draft.sha256&&evidence.optString("canonicalReadingSha256")==item.sha256&&
                evidence.optLong("canonicalReadingBytes")==item.length&&evidence.optBoolean("completeRetainedSourceCoverage")&&
                canonicalProofFile(c,revision).inputStream().use{NexusTranslationCheckpoint.sha(it){false}}==evidence.optString("canonicalCertificateSha256")&&
                registry.findSourceIdentity("nexus-translation","device",w.source+":"+revision+":draft-v2")?.locationId==item.locationId&&
                registry.translationSourceMatches(item.sha256,w.source,revision)
        }.getOrDefault(false)
    }
    /** Returns the exact source review draft only for an independently
     * created and currently admissible clean comic reading release. */
    fun readyComic(c:Context,item:NexusRegistry.Item):NexusRegistry.Item?{
        if(item.sourceKind!=NexusComicRelease.KIND||item.mime!="application/zip"||!item.displayName.endsWith(".zip"))return null
        // A directly certified clean ZIP has no editable CBZ draft. The
        // same exact source relationship and certificate authorize reading
        // and publication; returning the selected clean item supplies its
        // original-source account lineage, not a fictional review archive.
        readyRow(c,item,false)?.let{(w,proof)->
            if(!directComic(w))return null
            return runCatching{
                val (source,draft)=currentDraft(c,w)
                val e=proof.getJSONObject("evidence")
                check(draft.locationId==item.locationId&&e.optString("readingMime")=="application/zip"&&
                    e.optString("sourceSha256")==source.sha256&&e.optLong("sourceBytes")==source.length&&
                    e.optString("outputSha256")==item.sha256&&e.optLong("outputBytes")==item.length&&
                    e.optInt("readerUnits")==w.total&&e.optBoolean("completeRetainedSourceCoverage")&&
                    w.revision.contains(":comic-authority-v1:"+e.getString("comicSourceAuthority")+":")&&
                    NexusTranslationQueue.DB(c).use{h->NexusMixedComicAuthority.snapshot(h.readableDatabase,w.source).certified(e)}&&
                    canonicalProofFile(c,w.revision).inputStream().use{NexusTranslationCheckpoint.sha(it){false}}==e.getString("mixedCertificateSha256"))
                draft
            }.getOrNull()
        }
        val (w,proof)=readyRow(c,item,true)?:return null
        val e=proof.getJSONObject("evidence");val identity=e.getString("releaseIdentity")
        val registry=NexusRegistry(c)
        if(e.getString("cleanReadingSha256")!=item.sha256||e.getLong("cleanReadingBytes")!=item.length||
            identity!=w.identity(e.getString("pageSequence"))||registry.findSourceIdentity(NexusComicRelease.KIND,"device",identity)?.locationId!=item.locationId||
            !registry.translationSourceMatches(item.sha256,w.draft,identity))return null
        return runCatching{currentDraft(c,w).second}.getOrNull()
    }
    /** New remote publication rechecks the actual staged source revision
     * once after offline local production. Existing read-only publication
     * recovery does not demand that a later-departed source still exists. */
    fun confirmPublicationSource(c:Context,item:NexusRegistry.Item){
        if(item.sourceKind !in setOf("nexus-translation","nexus-comic-release"))return
        val registry=NexusRegistry(c)
        val ready=readyRow(c,item,false)?:readyRow(c,item,true)
        val source=if(ready!=null)currentDraft(c,ready.first).first else{
            val draft=if(item.sourceKind=="nexus-comic-release")NexusComicRelease.requireCurrent(c,registry,item)else item
            NexusTranslationQueue.DB(c).use{h->h.readableDatabase.rawQuery("""SELECT t.source_sha,t.source_location FROM translation_locations t
                JOIN jobs j ON j.sha=t.source_sha AND j.model=t.revision AND j.output=t.draft
                WHERE t.draft=? AND t.draft_location=? AND j.state='draft_verified' LIMIT 2""",arrayOf(draft.sha256,draft.locationId.toString())).use{r->
                if(!r.moveToFirst())null else{
                    val original=registry.findLocation(r.getLong(1),r.getString(0))
                    if(r.moveToNext())null else original
                }
            }}
        }?:throw java.io.IOException("The exact translation source is unavailable")
        NexusTranslationSourceStage.confirmForPublication(c,registry,source)
    }

    /** Only the current independently verified reading edition is exposed
     * by ordinary status surfaces. Never return the private comic archive
     * (which contains source dialogue and technical review records). */
    fun existingReading(c:Context,source:String,location:Long):NexusRegistry.Item?{
        val candidate=NexusTranslationQueue.DB(c).use{h->
            h.readableDatabase.rawQuery("SELECT coalesce(r.release_sha,r.draft),coalesce(r.release_location,r.draft_location) $CURRENT AND r.state='ready' AND r.source=? AND r.source_location=? LIMIT 2",
                arrayOf(source,location.toString())).use{row->
                if(!row.moveToFirst())null else{
                    val item=NexusRegistry(c).findLocation(row.getLong(1),row.getString(0))
                    if(row.moveToNext())null else item
                }
            }
        }?:return null
        return candidate.takeIf{if(it.sourceKind==NexusComicRelease.KIND)readyComic(c,it)!=null else readyProse(c,it)}
    }
    fun existingComic(c:Context,draft:String):NexusRegistry.Item?{
        val candidate=NexusTranslationQueue.DB(c).use{h->
            h.readableDatabase.rawQuery("SELECT r.release_sha,r.release_location $CURRENT AND r.state='ready' AND r.draft=? LIMIT 2",arrayOf(draft)).use{r->
                if(!r.moveToFirst()||r.isNull(0)||r.isNull(1))null else{
                    val result=NexusRegistry(c).findLocation(r.getLong(1),r.getString(0))
                    if(r.moveToNext())null else result
                }
            }
        }?:return null
        return candidate.takeIf{readyComic(c,it)!=null}
    }
    fun status(c:Context,sha:String):String?=NexusTranslationQueue.DB(c).use{h->
        val db=h.readableDatabase
        db.rawQuery("SELECT $FIELDS,r.state,r.error $CURRENT AND r.source=? LIMIT 1",arrayOf(sha)).use{r->
            if(!r.moveToFirst())return@use null
            val w=work(r)
            when(r.getString(9)){
                "ready"->if(flagged(db,w)||!currentPolicy(c,w))"This edition has subsequent owner corrections or review withdrawal."
                    else "English reading edition independently checked."
                "blocked"->"English reading readiness unresolved: "+r.getString(10).orEmpty()
                "pending"->"Independent reading verification pending (${w.next}/${w.total})."
                else->null
            }
        }
    }
}
