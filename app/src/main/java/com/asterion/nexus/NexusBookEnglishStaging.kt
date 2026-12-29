package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.CancellationSignal
import android.os.SystemClock
import android.util.AtomicFile
import com.openlocal.office.core.BookArchive
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.io.*
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Download B04: a private acquired input is not a permanent Library edition.
 * This adapter uses the existing native local translator, page lettering,
 * terminology and exact readback. It never writes an owner approval event,
 * registers a foreign source, or retains an intermediate OCR/text archive
 * outside the caller's job-owned staging directory. Its certificate is
 * independent technical reading readiness, not proof of literary fidelity.
 */
internal object NexusBookEnglishStaging {
    const val SCHEMA="nexus.english-reading-edition/1"
    private const val POLICY="native-acquisition-english/1"
    class Incomplete(message:String,cause:Throwable?=null):IOException(message,cause)
    class Pending(message:String):InterruptedIOException(message)
    data class Certified(val file:File,val mime:String,val sha256:String,val bytes:Long,
                         val sourceSha256:String,val provenance:JSONObject,val changed:Boolean)
    private val p=NexusCorpusProtocol
    private val epub="application/epub+zip"
    private val zipMime="application/zip"
    private val supported=setOf("ja","ko")

    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("English edition preparation paused")}
    private fun ready(c:Context,stop:()->Boolean){
        active(stop)
        try{NexusPhoneBudget.ready(c,CancellationSignal())}
        catch(e:NexusPhoneBudget.NotReady){throw Pending(e.reason.explanation)}
        active(stop)
    }
    private fun hash(file:File,stop:()->Boolean)=file.inputStream().use{NexusTranslationCheckpoint.sha(it,stop)}
    private fun strictUtf8(raw:ByteArray)=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString()
    private fun save(file:File,value:JSONObject){
        val target=AtomicFile(file);val raw=target.startWrite()
        try{raw.write(p.utf8(p.canonical(value)));target.finishWrite(raw)}
        catch(e:Throwable){target.failWrite(raw);throw e}
    }
    private fun load(file:File):JSONObject?{
        val target=AtomicFile(file)
        if(!file.isFile&&!File(file.path+".bak").isFile)return null
        return try{
            val free=Runtime.getRuntime().let{it.maxMemory()-(it.totalMemory()-it.freeMemory())}
            target.openRead().use{input->
                require(input.channel.size() in 1..minOf(Int.MAX_VALUE.toLong(),free/8))
                JSONObject(strictUtf8(input.readBytes()))
            }
        }catch(e:Exception){if(Thread.currentThread().isInterrupted)throw InterruptedIOException();null}
    }
    internal fun language(raw:String):String?{
        val text=raw.trim().lowercase(Locale.ROOT).replace('_','-')
        return when(text.substringBefore('-')){
            "","und","unknown"->null
            "english","eng","en"->"en"
            "japanese","jpn","ja"->"ja"
            "korean","kor","ko"->"ko"
            "chinese","zho","chi","zh"->"zh"
            else->text.substringBefore('-')
        }
    }
    internal fun sourceLanguage(text:String,inline:String?,edition:String?):String{
        val inferred=NexusTranslationQueue.scriptEvidence(text)
        if(inferred.mixed)throw Incomplete("A readable source passage combines Japanese and Korean without separate language boundaries")
        val tag=language(inline.orEmpty())
        val declared=tag?:edition
        val observed=inferred.language
        if(observed!=null&&declared!=null&&declared!="en"&&declared!=observed)
            throw Incomplete("Observed source script conflicts with the declared passage language")
        val actual=observed?:if(declared=="en"&&edition in supported)edition else declared
        if(actual=="zh")throw Incomplete("Chinese translation remains deferred; seek a compatible English edition")
        if(actual !in supported)throw Incomplete("A readable original-language passage has no verified supported source language")
        return checkNotNull(actual)
    }
    private fun latin(text:String)=text.codePoints().anyMatch{Character.UnicodeScript.of(it)==Character.UnicodeScript.LATIN}
    private fun unreadable(text:String)=text.any{it=='\uFFFD'||it=='\u0000'}
    // Explicit source numbers are concrete facts, not an aesthetic score.
    // Normalize full-width digits before checking exact occurrences.
    private val numbers=Regex("[0-9]+")
    private fun digits(s:String)=numbers.findAll(java.text.Normalizer.normalize(s,java.text.Normalizer.Form.NFKC)).map{it.value}.toList()
    internal fun visibleTarget(source:String,target:String,terms:Map<String,String>):String{
        val checked=try{NexusLorePolicy.checked(source,target,terms)}catch(e:IllegalArgumentException){throw Incomplete("An approved term or complete English wording is missing",e)}
        if(unreadable(checked)||!latin(checked)||checked==source.trim())
            throw Incomplete("A readable original passage did not produce usable English text")
        val actual=digits(checked).groupingBy{it}.eachCount()
        if(digits(source).groupingBy{it}.eachCount().any{(number,n)->actual.getOrDefault(number,0)<n})
            throw Incomplete("A source numerical literal is missing from the completed English wording")
        return checked
    }
    private fun map(sourcePath:String,sourceSha:String,sourceBytes:Long,outputPath:String,outputSha:String,outputBytes:Long)=
        JSONObject().put("sourcePath",sourcePath).put("sourceSha256",sourceSha).put("sourceBytes",sourceBytes)
            .put("outputPath",outputPath).put("outputSha256",outputSha).put("outputBytes",outputBytes)
            .put("changed",sourceSha!=outputSha||sourcePath!=outputPath)

    /** Temporary source-local occurrence ledger; no original text is
     * inserted into the permanent Lore translation memory. The context is
     * rebuilt from the exact source occurrence and the retained English
     * result, not a cached guess about a different edition. */
    private class Passages(val c:Context,val work:File,val source:String,val terms:NexusLoreStore.Snapshot,val stop:()->Boolean):Closeable{
        private val db=SQLiteDatabase.openOrCreateDatabase(File(work,"passages.sqlite"),null).apply{
            execSQL("CREATE TABLE IF NOT EXISTS segments(key TEXT PRIMARY KEY, english TEXT NOT NULL, digest TEXT NOT NULL, compared INTEGER NOT NULL)")
        }
        private var engine:NexusMarianEngine?=null
        private var engineLanguage:String?=null
        private var prior:NexusProseContext.Prior?=null
        private var priorLanguage:String?=null
        private val deadline=SystemClock.elapsedRealtime()+180_000L
        var translations=0L;private set
        var comparisons=0L;private set
        val models=linkedSetOf<String>()
        val languages=linkedSetOf<String>()
        fun reset(){prior=null;priorLanguage=null}
        private fun engine(lang:String):NexusMarianEngine{
            if(engineLanguage==lang)return checkNotNull(engine)
            engine?.close();engine=null;engineLanguage=null
            ready(c,stop)
            val actual=try{NexusMarianEngine.open(c,lang,stop)}
            catch(e:InterruptedException){throw e}
            catch(e:InterruptedIOException){throw e}
            catch(e:NexusMarianEngine.StoragePressure){throw Pending("Waiting for local translation model storage")}
            catch(e:Exception){throw Incomplete("The verified offline "+lang+" translator is unavailable",e)}
            catch(e:LinkageError){throw Incomplete("The native translator tokenizer is unavailable",e)}
            engine=actual;engineLanguage=lang;models+=actual.identity;languages+=lang
            return actual
        }
        fun translate(text:String,lang:String,address:String):String{
            val native=engine(lang);var sequence=0
            return NexusProseSpans.translate(text,terms.terms,native::fitsContext,stop){part->
                active(stop)
                val adjacent=prior.takeIf{priorLanguage==lang}
                val key=p.digest(JSONObject().put("policy",POLICY).put("source",source).put("address",address)
                    .put("sequence",sequence++).put("language",lang).put("model",native.identity).put("terms",terms.policy)
                    .put("literal",p.digest(part)).put("preceding",adjacent?.fingerprint.orEmpty()))
                val retained=db.rawQuery("SELECT english,digest,compared FROM segments WHERE key=?",arrayOf(key)).use{r->
                    if(r.moveToFirst()&&p.digest(r.getString(0))==r.getString(1))NexusProseContext.Pick(r.getString(0),r.getInt(2))else null
                }
                val choice=retained?:run{
                    if(SystemClock.elapsedRealtime()>=deadline)throw Pending("Translation checkpoint saved; the remaining passages will resume")
                    ready(c,stop)
                    val approved=terms.terms[part]
                    val result=if(approved!=null)NexusProseContext.Pick(approved)else
                        native.translateCertifiedPassage(c,part,terms.terms,adjacent,stop){candidate->
                            try{visibleTarget(part,candidate,terms.terms);true}catch(_:Incomplete){false}
                        }
                    val valid=visibleTarget(part,result.english,terms.terms)
                    db.execSQL("INSERT OR REPLACE INTO segments VALUES(?,?,?,?)",arrayOf(key,valid,p.digest(valid),result.compared))
                    NexusProseContext.Pick(valid,result.compared)
                }
                val english=visibleTarget(part,choice.english,terms.terms)
                translations++;if(choice.compared>1)comparisons++
                prior=NexusProseContext.Prior(key,part,english);priorLanguage=lang
                english
            }
        }
        fun contextState()=JSONObject().put("language",priorLanguage?:JSONObject.NULL).apply{
            prior?.let{put("key",it.key).put("original",it.original).put("english",it.english).put("digest",it.fingerprint)}
        }
        fun restore(state:JSONObject,stats:JSONObject){
            reset()
            if(state.has("key")){
                val language=state.getString("language");require(language in supported)
                val value=NexusProseContext.Prior(state.getString("key"),state.getString("original"),state.getString("english"))
                require(value.fingerprint==state.getString("digest"));visibleTarget(value.original,value.english,terms.terms)
                prior=value;priorLanguage=language
            }
            translations=Math.addExact(translations,stats.getLong("translations"));comparisons=Math.addExact(comparisons,stats.getLong("comparisons"))
            for((name,set) in listOf("models" to models,"languages" to languages)){
                val rows=stats.getJSONArray(name);for(i in 0 until rows.length())set+=rows.getString(i)
            }
        }
        fun stats(before:Long,beforeComparison:Long)=JSONObject().put("translations",translations-before)
            .put("comparisons",comparisons-beforeComparison).put("models",JSONArray(models)).put("languages",JSONArray(languages))
        fun yieldIfNeeded(){active(stop);if(SystemClock.elapsedRealtime()>=deadline)throw Pending("English edition preparation will resume at the next unresolved unit")}
        override fun close(){try{engine?.close()}finally{db.close()}}
    }
    private fun excluded(node:org.jsoup.nodes.Node)=NexusEpubReadback.local(node) in setOf("script","style","code","rt","rp")
    private data class EpubMarkup(val text:String,val changed:Boolean,val translated:Int,val bodyLatin:Int)
    private fun markup(raw:String,path:String,edition:String?,passages:Passages?,stop:()->Boolean):EpubMarkup{
        if(raw.contains("<!ENTITY",true))throw Incomplete("External or custom entity declarations are not supported")
        val doc=Jsoup.parse(raw,"",Parser.xmlParser());doc.outputSettings().prettyPrint(false)
        val extension=path.substringAfterLast('.').lowercase(Locale.ROOT)
        val languageOwners=linkedSetOf<org.jsoup.nodes.Node>()
        var changed=false;var translated=0;var bodyLatin=0
        val all=NexusEpubReadback.inReadingOrder(doc)
        // Han-only occurrences inherit unambiguous actual member context,
        // not an arbitrary global Japanese/Chinese default.
        val contextualScripts=all.asSequence().filter{node->generateSequence(node.parent()){it.parent()}.none(::excluded)}
            .map{NexusTranslationQueue.scriptEvidence(it.getWholeText())}
            .filter{!it.mixed}.mapNotNull{it.language}.toSet()
        val memberLanguage=if(edition==null||edition=="en")contextualScripts.singleOrNull()?:edition else edition
        for((i,node) in all.withIndex()){
            active(stop)
            val parents=generateSequence(node.parent()){it.parent()}.toList()
            val local=parents.firstOrNull()?.let(NexusEpubReadback::local)
            val readable=when(extension){
                "opf"->local in setOf("title","description","subject")
                "ncx"->local=="text"&&parents.any{NexusEpubReadback.local(it) in setOf("navlabel","doctitle")}
                else->parents.none(::excluded)
            }
            if(!readable)continue
            val value=node.getWholeText();if(value.isBlank())continue
            if(unreadable(value))throw Incomplete("A readable EPUB passage contains invalid text encoding")
            val body=parents.any{NexusEpubReadback.local(it)=="body"}
            if(!NexusTranslationQueue.hasCjk(value)){
                if(body&&latin(value))bodyLatin++
                if(latin(value))passages?.reset()
                continue
            }
            val inline=parents.mapNotNull{it.attr("xml:lang").ifBlank{it.attr("lang")}.takeIf(String::isNotBlank)}.firstOrNull()
            val lang=sourceLanguage(value,inline,memberLanguage)
            val translator=passages?:throw Incomplete("Readable untranslated text remains in the proposed English edition")
            val result=translator.translate(value,lang,"epub:"+path+":"+i)
            if(NexusTranslationQueue.hasCjk(result)||unreadable(result)||!latin(result))throw Incomplete("A translated readable EPUB occurrence remains incomplete")
            node.text(result);translated++;changed=true
            if(body)bodyLatin++
            for(parent in parents)if(parent.hasAttr("lang")||parent.hasAttr("xml:lang"))languageOwners+=parent
        }
        if(changed)for(owner in languageOwners){
            if(owner.hasAttr("lang"))owner.attr("lang","en")
            if(owner.hasAttr("xml:lang"))owner.attr("xml:lang","en")
        }
        if(extension=="opf"&&passages!=null&&passages.translations>0){
            val declared=doc.getAllElements().filter{it.nodeName().equals("dc:language",true)||
                it.nodeName().equals("language",true)&&it.attr("xmlns")=="http://purl.org/dc/elements/1.1/"}
            // A complete output is only issued after every readable member
            // passes, so the resulting package language is legitimately English.
            if(declared.isEmpty())throw Incomplete("The EPUB package has no language declaration to update")
            for(node in declared)if(language(node.text())!="en"){node.text("en");changed=true}
        }
        val text=if(changed)doc.outerHtml()else raw
        if(changed&&NexusEpubReadback.inspect(raw,stop=stop,exclude=::excluded).shape!=NexusEpubReadback.inspect(text,stop=stop,exclude=::excluded).shape)
            throw Incomplete("The translated EPUB markup changed structural references or protected content")
        return EpubMarkup(text,changed,translated,bodyLatin)
    }
    private fun memberHash(zip:ZipFile,entry:NexusZipExtraction.Entry,stop:()->Boolean,write:(ByteArray,Int)->Unit={_,_->}):String{
        val raw=zip.getEntry(entry.originalPath)?:throw Incomplete("Missing exact EPUB or comic member")
        return zip.getInputStream(raw).use{NexusTranslationCheckpoint.member(raw,entry.originalPath,entry.length,entry.crc,it,stop,write)}
    }
    private fun markupBytes(zip:ZipFile,entry:NexusZipExtraction.Entry,stop:()->Boolean):ByteArray{
        val vm=Runtime.getRuntime();val free=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
        if(entry.length !in 0..minOf(Int.MAX_VALUE.toLong(),free/12))
            throw Pending("The current phone memory cannot admit this complete markup member")
        val data=ByteArray(entry.length.toInt());var at=0
        memberHash(zip,entry,stop){buffer,n->buffer.copyInto(data,at,0,n);at+=n}
        return data
    }
    /** Reopen an independently issued ordinary English EPUB, including its
     * actual Reader spine, navigation and every supported readable member.
     * This never invokes the translator or represents owner acceptance. */
    internal fun verifyEnglishEpub(c:Context,file:File,stop:()->Boolean):Int{
        val files=NexusZipExtraction.open(file){stop()}.use{it.plan.files}
        val byName=files.associateBy{it.originalPath}
        BookArchive(c,Uri.fromFile(file),true).use{reader->
            val chapters=List(reader.chapterCount()){checkNotNull(reader.chapterMember(it))}
            if(chapters.isEmpty())throw Incomplete("The English EPUB has no actual reading spine")
            var readable=0L
            ZipFile(file).use{zip->
                for(entry in files){
                    active(stop)
                    if(entry.path.substringAfterLast('.').lowercase(Locale.ROOT) !in setOf("html","htm","xhtml","opf","ncx"))continue
                    val text=strictUtf8(markupBytes(zip,entry,stop))
                    val result=markup(text,entry.originalPath,"en",null,stop)
                    if(entry.originalPath in chapters)readable+=result.bodyLatin
                }
            }
            if(readable<=0)throw Incomplete("No readable English body coverage was confirmed")
            for(i in chapters.indices){
                active(stop)
                if(chapters[i] !in byName||NexusTranslationQueue.hasCjk(reader.chapterTitle(i)))throw Incomplete("The actual English reading navigation is unresolved")
                markup(reader.chapter(i).getString("html"),chapters[i],"en",null,stop)
            }
            return chapters.size
        }
    }

    private data class Edition(val file:File,val units:Int,val maps:JSONArray,val models:Set<String>,val languages:Set<String>,val comparisons:Long,val translated:Long,val changed:Boolean)
    private fun written(c:Context,source:File,work:File,sourceSha:String,declared:String?,terms:NexusLoreStore.Snapshot,stop:()->Boolean):Edition{
        val files=NexusZipExtraction.open(source){stop()}.use{it.plan.files}
        if(files.any{it.path in setOf("META-INF/encryption.xml","META-INF/signatures.xml")})throw Incomplete("Protected EPUB cannot be translated")
        val roster=BookArchive(c,Uri.fromFile(source),true).use{reader->
            val tags=reader.metadata().getJSONArray("declaredLanguages")
            val actual=(0 until tags.length()).mapNotNull{language(tags.getString(it))}.toSet()
            val fromSource=actual.singleOrNull()
            if(actual.size>1&&declared==null)throw Incomplete("An exact mixed-language EPUB edition needs authoritative passage-language declarations")
            if(declared!=null&&fromSource!=null&&declared!=fromSource)throw Incomplete("Publisher and actual EPUB language declarations conflict")
            Triple(List(reader.chapterCount()){checkNotNull(reader.chapterMember(it))},fromSource?:declared,actual)
        }
        val chapters=roster.first
        if(chapters.isEmpty())throw Incomplete("The EPUB has no actual reading spine")
        val byName=files.associateBy{it.originalPath}
        val markupNames=files.filter{it.path.substringAfterLast('.').lowercase(Locale.ROOT) in setOf("html","htm","xhtml","opf","ncx")}.map{it.originalPath}
        if(chapters.any{it !in markupNames})throw Incomplete("An EPUB reading spine member is not supported markup")
        val order=(chapters+markupNames).distinct()
        val positions=order.withIndex().associate{it.value to it.index}
        val maps=JSONArray();val proof=linkedMapOf<String,JSONObject>();var changed=false;var body=0L
        val out=File(work,"english.epub")
        Passages(c,work,sourceSha,terms,stop).use{passages->
            ZipFile(source).use{zip->
                var onSpine=true
                for((index,name) in order.withIndex()){
                    active(stop)
                    if(onSpine&&name !in chapters){passages.reset();onSpine=false}
                    val entry=checkNotNull(byName[name]);val raw=markupBytes(zip,entry,stop);val original=strictUtf8(raw)
                    val result=markup(original,name,roster.second,passages,stop)
                    val encoded=p.utf8(result.text)
                    val part=NexusTranslationCheckpoint.Identity(sourceSha,POLICY+":"+terms.policy,index,name)
                    NexusTranslationCheckpoint.write(work,part,result.text)
                    proof[name]=map(name,p.digest(original),raw.size.toLong(),name,p.digest(result.text),encoded.size.toLong())
                    changed=changed||result.changed;if(name in chapters)body+=result.bodyLatin
                }
                if(body<=0)throw Incomplete("No usable English body text was independently observed in the EPUB reading spine")
                if(roster.second!="en"&&passages.translations==0L)throw Incomplete("An English reading edition is not established by its actual declared language and source text")
                val mime=zip.getEntry("mimetype")?:throw Incomplete("EPUB mimetype missing")
                val mimeText=zip.getInputStream(mime).use{strictUtf8(it.readBytes())}
                if(mimeText!=epub)throw Incomplete("The acquired file is not a genuine EPUB")
                // Even when all content is already English, independently
                // verify resource member bytes, spine and navigation.
                if(changed){
                    NexusDraftHandoff.archive(out,stop).use{dest->
                        val mimeRaw=p.utf8(epub)
                        dest.putNextEntry(NexusDraftHandoff.entry("mimetype").apply{
                            method=ZipEntry.STORED;size=mimeRaw.size.toLong();crc=CRC32().apply{update(mimeRaw)}.value
                        });dest.write(mimeRaw);dest.closeEntry()
                        for(entry in files){
                            active(stop);if(entry.originalPath=="mimetype")continue
                            dest.putNextEntry(NexusDraftHandoff.entry(entry.originalPath))
                            val index=positions[entry.originalPath]
                            if(index!=null)NexusTranslationCheckpoint.copy(work,NexusTranslationCheckpoint.Identity(sourceSha,POLICY+":"+terms.policy,index,entry.originalPath),dest,stop)
                            else{
                                val sha=memberHash(zip,entry,stop){buffer,n->dest.write(buffer,0,n)}
                                proof[entry.originalPath]=map(entry.originalPath,sha,entry.length,entry.originalPath,sha,entry.length)
                            }
                            dest.closeEntry()
                        }
                    }
                }
                for(entry in files)if(entry.originalPath !in positions){
                    val extension=entry.path.substringAfterLast('.').lowercase(Locale.ROOT)
                    if(extension in setOf("txt","md","xml","json","svg")&&!entry.path.startsWith("META-INF/")&&
                        !entry.path.endsWith("/META-INF/container.xml")){
                        val data=strictUtf8(markupBytes(zip,entry,stop))
                        if(NexusTranslationQueue.hasCjk(data))throw Incomplete("A text-bearing EPUB resource outside supported reading markup retains unresolved original-language text")
                    }
                }
                for(entry in files)if(entry.originalPath !in proof){
                    val sha=memberHash(zip,entry,stop);proof[entry.originalPath]=map(entry.originalPath,sha,entry.length,entry.originalPath,sha,entry.length)
                }
            }
            val result=if(changed)out else source
            val finalFiles=NexusZipExtraction.open(result){stop()}.use{it.plan.files}
            if(finalFiles.map{it.originalPath}.toSet()!=files.map{it.originalPath}.toSet())
                throw Incomplete("The English EPUB member inventory differs from the original")
            ZipFile(result).use{readback->
                for(entry in finalFiles){
                    active(stop);val row=proof.getValue(entry.originalPath)
                    if(row.getLong("outputBytes")!=entry.length||row.getString("outputSha256")!=memberHash(readback,entry,stop))
                        throw Incomplete("The reopened EPUB member differs from the independently prepared output")
                    maps.put(row)
                }
            }
            BookArchive(c,Uri.fromFile(result),true).use{reader->
                if(reader.chapterCount()!=chapters.size)throw Incomplete("English EPUB reading spine coverage changed")
                for(i in chapters.indices){
                    active(stop)
                    if(reader.chapterMember(i)!=chapters[i])throw Incomplete("English EPUB reading order changed")
                    val content=reader.chapter(i).getString("html")
                    val check=markup(content,chapters[i],"en",null,stop)
                    if(check.changed)throw Incomplete("Reopened EPUB reading text is incomplete")
                }
                // Validate actual English navigation labels independently.
                if((0 until reader.chapterCount()).any{NexusTranslationQueue.hasCjk(reader.chapterTitle(it))})
                    throw Incomplete("Untranslated English EPUB navigation remains")
            }
            return Edition(result,chapters.size,maps,passages.models,passages.languages,passages.comparisons,passages.translations,changed)
        }
    }
    private fun ocrCoverage(result:NexusBookOcr.Result,w:Int,h:Int){
        if(result.sourceWidth<=0||result.sourceHeight<=0||result.boxesDetected!=result.regions.size||
            result.linesRecognized!=result.regions.size||result.regions.any{it.confidence<0.85||unreadable(it.text)}||
            kotlin.math.abs(result.sourceWidth.toLong()*h-result.sourceHeight.toLong()*w)>maxOf(w,h,result.sourceWidth,result.sourceHeight))
            throw Incomplete("Actual page OCR coverage or native page geometry is unresolved")
    }
    internal fun letteringReadback(result:NexusBookOcr.Result,receipt:JSONObject,w:Int,h:Int){
        ocrCoverage(result,w,h)
        if(result.regions.any{NexusTranslationQueue.hasCjk(it.text)})throw Incomplete("Original-language lettering remains on the reopened page")
        fun letters(s:String)=java.text.Normalizer.normalize(s,java.text.Normalizer.Form.NFKC).lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
        val rows=receipt.getJSONArray("replaced")
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i);val rect=row.getJSONArray("rect")
            val l=rect.getInt(0);val t=rect.getInt(1);val r=rect.getInt(2);val b=rect.getInt(3)
            val actual=result.regions.filter{region->
                val centerX=(region.x+region.width/2)*w;val centerY=(region.y+region.height/2)*h
                centerX>=l&&centerX<r&&centerY>=t&&centerY<b
            }.sortedWith(compareBy<NexusBookOcr.Region>{it.y+it.height/2}.thenBy{it.x})
            val expected=letters(row.getString("english"))
            if(expected.isEmpty()||!letters(actual.joinToString(" "){it.text}).contains(expected))
                throw Incomplete("The actual rendered English lettering could not be verified in its own region")
        }
    }
    private fun comic(c:Context,source:File,work:File,sourceSha:String,declared:String?,terms:NexusLoreStore.Snapshot,stop:()->Boolean):Edition{
        val files=NexusZipExtraction.open(source){stop()}.use{it.plan.files};val indexed=files.associateBy{it.originalPath}
        val pages=BookArchive(c,Uri.fromFile(source),false).use{reader->List(reader.imageCount()){reader.imageName(it)}}
        if(pages.isEmpty()||pages.distinct().size!=pages.size||pages.any{it !in indexed})throw Incomplete("Illustrated book has no verified complete page order")
        NexusComicResources.readingDirectory(c,pages.size)
        val proofs=ArrayList<JSONObject>();var changed=false;var hasEnglish=false
        val out=File(work,"english.zip")
        val ocrModels=linkedSetOf<String>()
        Passages(c,work,sourceSha,terms,stop).use{passages->
            ZipFile(source).use{zip->
                for((i,path) in pages.withIndex()){
                    active(stop)
                    val entry=indexed.getValue(path);val sha=memberHash(zip,entry,stop)
                    val saved=File(work,"page-$i.receipt")
                    val rendered=File(work,"page-$i.png")
                    val retrieved=load(saved)?.takeIf{row->
                        row.optString("policy")==POLICY&&row.optString("source")==sourceSha&&row.optString("sourceSha256")==sha&&
                            row.optString("terms")==terms.policy&&row.optString("sourcePath")==path&&row.optLong("sourceBytes")==entry.length&&
                            row.optInt("page",-1)==i&&row.optBoolean("complete")&&
                            (!row.optBoolean("changed")||rendered.isFile&&rendered.length()==row.optLong("outputBytes")&&hash(rendered,stop)==row.optString("outputSha256"))
                    }
                    val row=if(retrieved!=null){
                        passages.restore(retrieved.getJSONObject("context"),retrieved.getJSONObject("stats"));retrieved
                    }else{
                        passages.yieldIfNeeded();ready(c,stop)
                        val raw=zip.getEntry(path)?:throw Incomplete("Missing exact comic page")
                        val bitmap=NexusRasterEdition.raster(c,true){zip.getInputStream(raw)}
                        try {
                            val ocr=zip.getInputStream(raw).use{NexusBookOcr.recognize(c,it,declared?.takeIf{l->l!="en"})}
                            ocrCoverage(ocr,bitmap.width,bitmap.height)
                            val foreign=ocr.regions.filter{NexusTranslationQueue.hasCjk(it.text)}
                            val before=passages.translations;val beforeComparison=passages.comparisons
                            var outputSha=sha;var outputBytes=entry.length
                            var lettering=0;var outputModel=""
                            if(foreign.isNotEmpty()){
                                val languages=foreign.map{sourceLanguage(it.text,null,declared)}.toSet()
                                if(languages.size!=1)throw Incomplete("One illustrated page contains incompatible source languages; its exact lettering remains unresolved")
                                val lang=languages.single();var occurrence=0
                                val (image,receipt)=NexusComicEdition.render(bitmap,ocr,lang,{literal->
                                    passages.translate(literal,lang,"comic:$i:"+(occurrence++))
                                },stop)
                                try{
                                    if(receipt.getJSONArray("unresolved").length()!=0||receipt.getJSONArray("replaced").length()==0)
                                        throw Incomplete("Comic page ${i+1} still has unresolved source lettering or artwork overlap")
                                    val regions=NexusComicReviewPolicy.entries(receipt)
                                    if(regions.any{!it.replaced||!NexusComicReviewPolicy.validWording(it.english)})
                                        throw Incomplete("Comic page ${i+1} retains incomplete lettering evidence")
                                    NexusComicEdition.png(image,rendered,minOf(NexusComicResources.PAGE_BYTES,NexusPhoneBudget.spendable(work)),stop)
                                    val planned=NexusComicOutputProof.planned(image,stop)
                                    image.recycle()
                                    val pixels=NexusComicOutputProof.verify(bitmap,rendered,receipt,planned,stop)
                                    if(pixels.getInt("outside_changes")!=0)throw Incomplete("Comic page artwork changed outside the admitted lettering areas")
                                    val readback=rendered.inputStream().use{NexusBookOcr.recognize(c,it,lang)}
                                    letteringReadback(readback,receipt,bitmap.width,bitmap.height)
                                    outputModel=readback.modelId+":"+readback.modelVersion;lettering=regions.size
                                    outputSha=hash(rendered,stop);outputBytes=rendered.length()
                                }finally{if(!image.isRecycled)image.recycle()}
                            }else if(ocr.regions.any{latin(it.text)})passages.reset()
                            JSONObject().put("policy",POLICY).put("source",sourceSha).put("terms",terms.policy)
                                .put("page",i).put("sourcePath",path).put("sourceSha256",sha).put("sourceBytes",entry.length)
                                .put("outputSha256",outputSha).put("outputBytes",outputBytes).put("changed",lettering>0)
                                .put("width",bitmap.width).put("height",bitmap.height).put("complete",true)
                                .put("letteringRegions",lettering).put("detected",ocr.boxesDetected).put("ocrModel",ocr.modelId+":"+ocr.modelVersion)
                                .put("outputOcrModel",outputModel).put("hasEnglish",lettering>0||ocr.regions.any{latin(it.text)})
                                .put("stats",passages.stats(before,beforeComparison)).put("context",passages.contextState()).also{save(saved,it)}
                        }finally{bitmap.recycle()}
                    }
                    proofs+=row
                    changed=changed||row.getBoolean("changed");hasEnglish=hasEnglish||row.getBoolean("hasEnglish")
                    ocrModels+=row.getString("ocrModel");row.getString("outputOcrModel").takeIf(String::isNotBlank)?.let(ocrModels::add)
                }
                if(!hasEnglish||declared!="en"&&passages.translations==0L)
                    throw Incomplete("No supported complete English lettering edition could be established from the observed pages")
                // Preserve original exact page paths when possible. A
                // rendered image has a genuine PNG extension. If a collision
                // or lexical reader order can change, use deterministic
                // ordered names for that edition, with explicit provenance.
                fun extension(i:Int)=if(proofs[i].getBoolean("changed"))"png"else pages[i].substringAfterLast('.').lowercase(Locale.ROOT)
                var names=pages.mapIndexed{i,path->if(proofs[i].getBoolean("changed"))path.substringBeforeLast('.')+".png"else path}
                if(names.distinct().size!=names.size)names=pages.indices.map{i->"page-"+(i+1).toString().padStart(12,'0')+"."+extension(i)}
                val needPackage=changed||files.size!=pages.size
                fun pack(selected:List<String>){
                    NexusDraftHandoff.archive(out,stop).use{dest->
                        for(i in pages.indices){
                            active(stop)
                            dest.putNextEntry(NexusDraftHandoff.entry(selected[i]));val row=proofs[i]
                            val actual=if(row.getBoolean("changed")){
                                val file=File(work,"page-$i.png")
                                val digest=hash(file,stop)
                                file.inputStream().use{input->val bytes=ByteArray(65536);while(true){active(stop);val n=input.read(bytes);if(n<0)break;dest.write(bytes,0,n)}}
                                digest
                            }else memberHash(zip,indexed.getValue(pages[i]),stop){buf,n->dest.write(buf,0,n)}
                            if(actual!=row.getString("outputSha256"))throw Incomplete("A certified page changed during assembly")
                            dest.closeEntry()
                        }
                    }
                }
                val result=if(needPackage){
                    pack(names)
                    val actual=BookArchive(c,Uri.fromFile(out),false).use{b->List(b.imageCount()){b.imageName(it)}}
                    if(actual!=names){
                        names=pages.indices.map{i->"page-"+(i+1).toString().padStart(12,'0')+"."+extension(i)}
                        pack(names)
                    }
                    out
                }else source
                val maps=JSONArray()
                val readback=NexusZipExtraction.open(result){stop()}.use{it.plan.files}.associateBy{it.originalPath}
                if(readback.size!=pages.size)throw Incomplete("The final illustrated reading ZIP contains nonpage payload")
                BookArchive(c,Uri.fromFile(result),false).use{reader->
                    if(reader.imageCount()!=pages.size||List(reader.imageCount()){reader.imageName(it)}!=names)
                        throw Incomplete("The English ZIP page sequence changed")
                    ZipFile(result).use{clean->
                        for(i in pages.indices){
                            active(stop);val row=proofs[i];val member=checkNotNull(readback[names[i]])
                            if(member.length!=row.getLong("outputBytes")||memberHash(clean,member,stop)!=row.getString("outputSha256"))
                                throw Incomplete("The clean English reading page failed byte verification")
                            maps.put(map(pages[i],row.getString("sourceSha256"),row.getLong("sourceBytes"),names[i],
                                row.getString("outputSha256"),member.length).put("width",row.getInt("width")).put("height",row.getInt("height"))
                                .put("letteringRegions",row.getInt("letteringRegions")).put("outsideArtworkChanges",0))
                        }
                    }
                }
                return Edition(result,pages.size,maps,passages.models+ocrModels,passages.languages,passages.comparisons,passages.translations,needPackage)
            }
        }
    }

    /** Only callers with an already verified job-owned staging original use
     * this path. Completed output stays in that workspace until the caller
     * verifies and reopens its final TeraBox publication. */
    fun prepare(c:Context,original:File,mime:String,declaredLanguage:String,stage:File,stop:()->Boolean):Certified{
        active(stop)
        val source=original.canonicalFile;val root=stage.canonicalFile
        require(source==original.absoluteFile&&source.isFile&&source.length()>0&&root==stage.absoluteFile&&(root.isDirectory||root.mkdirs()||root.isDirectory))
        require(source!=root&&mime in setOf(epub,zipMime,"application/vnd.comicbook+zip","application/x-cbz","application/x-zip-compressed"))
        val sourceLength=source.length();val sourceSha=hash(source,stop)
        val declared=language(declaredLanguage)
        val terms=NexusLoreStore(c).snapshot(sourceSha)
        val key=p.digest(JSONObject().put("policy",POLICY).put("source",sourceSha).put("mime",mime)
            .put("language",declared?:JSONObject.NULL).put("terms",terms.policy))
        val work=File(root,"english-$key").canonicalFile
        require(work.parentFile==root&&source!=work&&(work.isDirectory||work.mkdirs()||work.isDirectory))
        val receipt=File(work,"certified.json")
        fun retained():Certified?{
            val row=load(receipt)?:return null
            val certifiedMime=if(mime==epub)epub else zipMime
            if(row.optString("schema")!=SCHEMA||row.optString("policy")!=POLICY||row.optString("sourceSha256")!=sourceSha||
                row.optLong("sourceBytes")!=sourceLength||row.optString("terms")!=terms.policy||row.optString("mime")!=certifiedMime||
                !row.optBoolean("independentTechnicalReadiness")||!row.optBoolean("completeReadingCoverage")||row.optBoolean("ownerAccepted"))return null
            val changed=row.getBoolean("changed")
            val result=if(changed)File(work,if(certifiedMime==epub)"english.epub"else "english.zip")else source
            if(!result.isFile||result.length()!=row.getLong("outputBytes")||hash(result,stop)!=row.getString("outputSha256"))return null
            return Certified(result,certifiedMime,row.getString("outputSha256"),result.length(),sourceSha,row,changed)
        }
        retained()?.let{return it}
        return NexusTranslationQueue.nativeSlice(stop){
            retained()?.let{return@nativeSlice it}
            val edition=if(mime==epub)written(c,source,work,sourceSha,declared,terms,stop)else comic(c,source,work,sourceSha,declared,terms,stop)
            active(stop)
            if(source.length()!=sourceLength||hash(source,stop)!=sourceSha||NexusLoreStore(c).snapshot(sourceSha).policy!=terms.policy)
                throw Incomplete("The exact source or approved terminology changed during English edition construction")
            val certifiedMime=if(mime==epub)epub else zipMime
            val outputHash=hash(edition.file,stop)
            val outputLength=edition.file.length()
            val row=JSONObject().put("schema",SCHEMA).put("policy",POLICY).put("sourceSha256",sourceSha).put("sourceBytes",sourceLength)
                .put("terms",terms.policy).put("outputSha256",outputHash).put("outputBytes",outputLength).put("mime",certifiedMime)
                .put("readerUnits",edition.units).put("memberMap",edition.maps).put("language","en").put("changed",edition.changed)
                .put("actualSourceLanguages",JSONArray((edition.languages+listOfNotNull(declared)).sorted()))
                .put("models",JSONArray(edition.models.sorted())).put("contextualComparisons",edition.comparisons).put("translatedPassages",edition.translated)
                .put("ownerAccepted",false).put("completeReadingCoverage",true).put("independentTechnicalReadiness",true)
                .put("semanticFidelityIndependentlyProven",false)
            save(receipt,row)
            // Intermediate payload belongs to this job and is no longer
            // needed after the exact final local output is independently
            // reopened. The caller retains the verified original source
            // until the actual remote publication has succeeded.
            for(file in work.listFiles().orEmpty()){
                if(file==edition.file||file==receipt)continue
                if(file.name.startsWith("part-")||file.name.startsWith("page-")||file.name.startsWith("passages.sqlite"))
                    file.delete()
            }
            checkNotNull(retained()){ "The independently verified English readiness receipt could not be recovered" }
        }
    }
}
