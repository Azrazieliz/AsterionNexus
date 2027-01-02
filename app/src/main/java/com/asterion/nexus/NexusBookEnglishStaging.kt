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
    private val supported=setOf("ja","ko","zh")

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
        // The acquiring roster may explicitly report mixed/conflicting
        // source attestations. Never convert that into a guessed language;
        // actual scoped markup or uniquely observed supported script may
        // still establish a legitimate native translation.
        val declared=(tag?:edition)?.takeUnless{it=="mul"}
        val observed=inferred.language
        if(observed!=null&&declared!=null&&declared!="en"&&declared!=observed)
            throw Incomplete("Observed source script conflicts with the declared passage language")
        val actual=observed?:if(declared=="en"&&edition in supported)edition else declared
        if(actual !in supported)throw Incomplete("A readable original-language passage has no verified supported source language")
        return checkNotNull(actual)
    }
    private fun latin(text:String)=text.codePoints().anyMatch{Character.UnicodeScript.of(it)==Character.UnicodeScript.LATIN}
    /** A readable run of another writing system is not established
     * English merely because the same passage also contains Latin words.
     * Permit isolated mathematical/script symbols; never claim generic
     * language identification from Latin letters alone. */
    private fun foreignLetterRun(text:String):Boolean{
        var last:Character.UnicodeScript?=null;var count=0
        val points=text.codePoints().iterator()
        while(points.hasNext()){
            val cp=points.nextInt();val script=Character.UnicodeScript.of(cp)
            if(!Character.isLetter(cp)||script in setOf(Character.UnicodeScript.LATIN,Character.UnicodeScript.COMMON,Character.UnicodeScript.INHERITED)){
                last=null;count=0
            }else{
                count=if(script==last)count+1 else 1;last=script
                if(count>=2)return true
            }
        }
        return false
    }
    private fun contradictsEnglish(tag:String?,text:String,label:Boolean=false)=language(tag.orEmpty()).let{
        it!=null&&it!="en"&&!NexusEnglishAuthority.label(text,label)&&text.any(Char::isLetter)
    }
    private fun unreadable(text:String)=text.any{it=='\uFFFD'||it=='\u0000'}
    // Explicit source numbers are concrete facts, not an aesthetic score.
    // Normalize full-width digits before checking exact occurrences.
    private val numbers=Regex("[0-9]+")
    private fun digits(s:String)=numbers.findAll(java.text.Normalizer.normalize(s,java.text.Normalizer.Form.NFKC)).map{it.value}.toList()
    internal fun visibleTarget(source:String,target:String,terms:Map<String,String>):String{
        val checked=try{NexusLorePolicy.checked(source,target,terms)}catch(e:IllegalArgumentException){throw Incomplete("An approved term or complete English wording is missing",e)}
        if(unreadable(checked)||foreignLetterRun(checked)||!latin(checked)||checked==source.trim())
            throw Incomplete("A readable original passage did not produce usable English text")
        val actual=digits(checked).groupingBy{it}.eachCount()
        if(digits(source).groupingBy{it}.eachCount().any{(number,n)->actual.getOrDefault(number,0)<n})
            throw Incomplete("A source numerical literal is missing from the completed English wording")
        return checked
    }
    /** Exact owner-approved full literal is usable in every script without
     * loading or pretending to possess an unsupported source-language model.
     * Never extrapolate a phrase from partial glossary matches.
     */
    internal fun approvedReadableLiteral(source:String,terms:Map<String,String>):String?{
        val literal=source.trim()
        val approved=terms[literal]?:return null
        if(literal.isEmpty()||literal==approved)return null
        val target=visibleTarget(literal,approved,terms)
        val start=source.indexOf(literal);check(start>=0)
        return source.substring(0,start)+target+source.substring(start+literal.length)
    }
    internal fun requireEnglishReadableLiteral(value:String,inline:String?=null,approved:Set<String> = emptySet())=
        checkReadingAttribute(value,if(value.trim() in approved)null else inline,"en",null)
    private fun map(sourcePath:String,sourceSha:String,sourceBytes:Long,outputPath:String,outputSha:String,outputBytes:Long)=
        JSONObject().put("sourcePath",sourcePath).put("sourceSha256",sourceSha).put("sourceBytes",sourceBytes)
            .put("outputPath",outputPath).put("outputSha256",outputSha).put("outputBytes",outputBytes)
            .put("changed",sourceSha!=outputSha||sourcePath!=outputPath)

    /** Temporary source-local occurrence ledger; no original text is
     * inserted into the permanent Lore translation memory. The context is
     * rebuilt from the exact source occurrence and the retained English
     * result, not a cached guess about a different edition. */
    private class Passages(val c:Context,val work:File,val source:String,val terms:NexusLoreStore.Snapshot,val stop:()->Boolean,
                           val occurrences:NexusEpubOccurrenceCorrections.Projection?=null):Closeable{
        private var occurrenceMember=emptyList<NexusEpubOccurrenceCorrections.Edit>()
        private val consumedOccurrences=mutableSetOf<Long>()
        fun beginMember(path:String){occurrenceMember=occurrences?.member(path).orEmpty();consumedOccurrences.clear()}
        fun finishMember(){if(occurrenceMember.any{it.id !in consumedOccurrences})
            throw Incomplete("The current reading member did not apply every exact prior occurrence correction")}
        private fun occurrenceReading(text:String):String?{
            val edit=occurrenceMember.singleOrNull{it.original.trim()==text.trim()}?:return null
            if(!consumedOccurrences.add(edit.id))throw Incomplete("A prior occurrence correction matched multiple new reading nodes")
            val start=text.indexOf(edit.original.trim());check(start>=0)
            val actual=text.substring(0,start)+edit.english+text.substring(start+edit.original.trim().length)
            active(stop)
            translations=Math.incrementExact(translations);approvedTranslations=Math.incrementExact(approvedTranslations)
            authority.observe(actual,null,"en",isolatedAtom=true)
            return actual
        }
        private val db=SQLiteDatabase.openOrCreateDatabase(File(work,"passages.sqlite"),null).apply{
            execSQL("CREATE TABLE IF NOT EXISTS segments(key TEXT PRIMARY KEY, english TEXT NOT NULL, digest TEXT NOT NULL, compared INTEGER NOT NULL)")
            NexusProseContext.installEdition(this)
        }
        private var engine:NexusMarianEngine?=null
        private var engineLanguage:String?=null
        private var prior:NexusProseContext.Prior?=null
        private var earlier=emptyList<NexusProseContext.Prior>()
        private var priorLanguage:String?=null
        private var deadline=SystemClock.elapsedRealtime()+180_000L
        var translations=0L;private set
        var comparisons=0L;private set
        var nativeTargets=0L;private set
        var approvedTranslations=0L;private set
        val authority=NexusEnglishAuthority.Ledger(terms.terms.values.map(String::trim).toSet(),NexusLatinLanguageLearning.verifier(c))
        fun preserve(text:String,inline:String?,edition:String?,label:Boolean=false,isolatedAtom:Boolean=false,independentScope:Boolean=false)=authority.observe(text,inline,edition,label,isolatedAtom,independentScope)
        fun preserveStream(edition:String?,visit:((Int)->Unit)->Unit)=authority.observeStream(visit,null,edition)
        fun languageReceipt()=authority.receipt(nativeTargets,approvedTranslations)
        val models=linkedSetOf<String>()
        val languages=linkedSetOf<String>()
        fun reset(){prior=null;earlier=emptyList();priorLanguage=null}
        private fun engine(lang:String):NexusMarianEngine{
            if(lang=="zh"&&!NexusMarianEngine.chineseModelAvailable(c))
                throw Incomplete("Required offline Chinese translator unavailable; repair the installed translation resources; seek an existing English edition")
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
        /** A complete exact owner-approved source occurrence is already a
         * useful translation, even if no compatible model is installed.
         * Retain one genuine same-language source/target neighbor for the
         * next native window, never feed an incompatible source language
         * into a selected monolingual tokenizer or invent narrative context. */
        fun approvedReading(text:String,lang:()->String?,address:String,contextual:Boolean=true,actualNode:Boolean=true):String?{
            val actual=(if(actualNode)occurrenceReading(text)else null)?:approvedAttribute(text)?:return null
            if(contextual){
                val resolved=try{lang()}catch(_:Incomplete){null}
                if(resolved in supported){
                    val language=checkNotNull(resolved)
                    val key=p.digest(JSONObject().put("policy",POLICY).put("source",source).put("address",address)
                        .put("literal",p.digest(text)).put("terms",terms.policy).put("language",language)
                        .put("authority","exact-owner-approved-whole-reading"))
                    prior=NexusProseContext.Prior(key,text,actual);priorLanguage=language
                    // The next actual native model admits this verified
                    // immediate neighbor using its own tokenizer budget.
                    earlier=emptyList()
                }else reset()
            }
            return actual
        }
        /** Keep exact occurrence addresses and model-specific context for
         * independently bounded multilingual sentences in one source node.
         * Complete every span or do not issue an edition. A whole approved
         * reading has precedence over all automatic segmentation. */
        fun languagePlan(text:String,inline:String?,edition:String?,sourceAttestation:String?,originalContext:List<String> = emptyList())=
            NexusMixedReadablePassages.planReading(text,inline,edition,terms.terms,originalContext){literal->
                authority.independentLatin(literal,inline,sourceAttestation)
            }
        fun translateReading(text:String,inline:String?,edition:String?,address:String,nextSource:String?=null,
                             sourceAttestation:String?=null,label:Boolean=false,legacyStreamContext:Boolean=false):String{
            approvedReading(text,{sourceLanguage(text,inline,edition)},address,contextual=!label,actualNode=false)?.let{return it}
            // The existing edition-bound translation window contains exact
            // original occurrences that remain available after resume. These
            // are independent script witnesses; previous English renderings
            // never participate in assigning source-language boundaries.
            // Labels are not narrative neighbours and receive no context.
            val boundaryContext=if(label)emptyList()else earlier.map{it.original}+listOfNotNull(prior?.original,nextSource)
            val spans=languagePlan(text,inline,edition,sourceAttestation,boundaryContext)
            if(spans==null){
                if(NexusTranslationQueue.scriptEvidence(text).mixed)throw Incomplete("A readable source passage combines scripts without independently resolved language-transition boundaries")
                val lang=sourceLanguage(text,inline,edition)
                return translate(text,lang,address,nextSource,sourceAttestation,inline,label,legacyStreamContext)
            }
            val result=buildString {
                for((i,span) in spans.withIndex()){
                    active(stop)
                    val literal=text.substring(span.start,span.end)
                    val lang=span.language
                    if(lang==null){
                        preserve(literal,inline,sourceAttestation,label,isolatedAtom=!span.independentlyEnglish,independentScope=span.independentlyEnglish)
                        append(literal)
                        if(latin(literal))reset()
                    }else{
                        val next=spans.getOrNull(i+1)?.takeIf{it.language==lang}?.let{text.substring(it.start,it.end)}
                            ?:nextSource?.takeIf{ i==spans.lastIndex&&runCatching{sourceLanguage(it,null,edition)==lang}.getOrDefault(false) }
                        val english=translate(literal,lang,address+":mixed:"+span.start+":"+span.end,next,
                            sourceAttestation,inline,label,legacyStreamContext)
                        // A source sentence boundary need not contain Latin
                        // whitespace. Add it only between complete targets.
                        if(isNotEmpty()&&!last().isWhitespace()&&english.isNotEmpty()&&!english.first().isWhitespace()&&
                            english.first().isLetterOrDigit())append(' ')
                        append(english)
                    }
                }
            }
            if(NexusTranslationQueue.hasCjk(result)||unreadable(result)||foreignLetterRun(result)||!latin(result))
                throw Incomplete("A multilingual readable occurrence remains incomplete")
            return result
        }
        fun translateReadingAttribute(text:String,inline:String?,edition:String?,attestedEdition:String?,address:String):String{
            val oldPrior=prior;val oldEarlier=earlier;val oldLanguage=priorLanguage
            reset()
            return try{translateReading(text,inline,edition,address,sourceAttestation=attestedEdition,label=true)}
                finally{prior=oldPrior;earlier=oldEarlier;priorLanguage=oldLanguage}
        }
        fun translate(text:String,lang:String,address:String,nextSource:String?=null,
                      sourceAttestation:String?=null,inlineLanguage:String?=null,label:Boolean=false,
                      legacyStreamContext:Boolean=false):String{
            approvedReading(text,{lang},address,contextual=!label,actualNode=false)?.let{return it}
            val native=engine(lang);var sequence=0;var cursor=0
            val container=p.digest(text)
            fun preservedGap(end:Int){
                val gap=text.substring(cursor,end)
                if(NexusTranslationQueue.hasCjk(gap)||foreignLetterRun(gap))
                    throw Incomplete("Source text omitted by native passage segmentation retains unresolved original wording")
                // The shared paragraph splitter preserves literal Latin-only
                // pieces rather than invoking the native decoder. They are
                // not implicitly English merely because nearby text was
                // actually translated.
                preserve(gap,inlineLanguage,sourceAttestation,label,isolatedAtom=true)
            }
            val result=NexusProseSpans.translate(text,terms.terms,native::fitsEditionSpan,stop){part->
                active(stop)
                val adjacent=prior.takeIf{priorLanguage==lang}
                val history=if(adjacent==null)emptyList()else
                    NexusProseContext.admittedSuffix(earlier+adjacent){native.fitsHistory(it,part)}
                val before=history.dropLast(1)
                val at=text.indexOf(part,cursor)
                check(at>=cursor){"Exact source occurrence could not be rebound for context"}
                preservedGap(at)
                cursor=at+part.length
                val internalFollowing=NexusProseContext.following(text,cursor,container,native::fitsLookahead,stop)
                val following=internalFollowing
                    ?:nextSource?.let{NexusProseContext.following(it,0,p.digest(it),native::fitsLookahead,stop)}
                val ordinal=sequence++
                fun keyFor(context:NexusProseContext.Following?,withHistory:Boolean=true)=p.digest(JSONObject().put("policy",POLICY).put("source",source).put("address",address)
                    .put("sequence",ordinal).put("language",lang).put("model",native.identity).put("terms",terms.policy)
                    .put("literal",p.digest(part)).put("preceding",adjacent?.fingerprint.orEmpty())
                    .put("context","edition-v2").put("following",context?.fingerprint.orEmpty()).apply{
                        authority.verifier?.let{put("latinVerifierRevision",it.revision)}
                        if(withHistory&&before.isNotEmpty())put("history",NexusProseContext.historyFingerprint(history))
                    })
                fun saved(key:String)=db.rawQuery("SELECT english,digest,compared FROM segments WHERE key=?",arrayOf(key)).use{r->
                    if(r.moveToFirst()&&p.digest(r.getString(0))==r.getString(1))NexusProseContext.Pick(r.getString(0),r.getInt(2))else null
                }
                // Reuse exact pre-lookahead streaming evidence on an interrupted
                // older edition instead of recording the same source occurrence
                // twice. Newly missing passages get the actual following source.
                var key=keyFor(following)
                var retained=saved(key)
                // Previous complete aligned occurrences keep their
                // exact accepted wording when upgrading the context policy.
                // Only truly new work can choose a longer-context candidate.
                if(retained==null&&before.isNotEmpty()){
                    val old=keyFor(following,false)
                    saved(old)?.let{key=old;retained=it}
                }
                if(retained==null && legacyStreamContext && internalFollowing==null && following!=null){
                    val alternatives=if(before.isNotEmpty())listOf(keyFor(null),keyFor(null,false))else listOf(keyFor(null))
                    for(old in alternatives){val priorSaved=saved(old)?:continue;key=old;retained=priorSaved;break}
                }
                val choice=retained?:run{
                    if(SystemClock.elapsedRealtime()>=deadline)throw Pending("Translation checkpoint saved; the remaining passages will resume")
                    ready(c,stop)
                    val approved=terms.terms[part]
                    val window=NexusProseContext.Window(adjacent,following,NexusProseContext.learned(db,source,part,lang,stop),before)
                    val result=if(approved!=null)NexusProseContext.Pick(approved)else
                        native.translateWindow(c,part,terms.terms,window,stop){candidate->
                            try{val wording=visibleTarget(part,candidate,terms.terms);authority.nativeTarget(wording,false);true}
                            catch(_:Incomplete){false}
                        }
                    val valid=visibleTarget(part,result.english,terms.terms)
                    db.beginTransactionNonExclusive()
                    try{
                        db.execSQL("INSERT OR REPLACE INTO segments VALUES(?,?,?,?)",arrayOf(key,valid,p.digest(valid),result.compared))
                        NexusProseContext.retainWindow(db,source,key,window,result)
                        NexusProseContext.observe(db,source,part,valid,lang,if(approved!=null)"approved-exact-term" else "native-complete",stop)
                        db.setTransactionSuccessful()
                    }finally{db.endTransaction()}
                    NexusProseContext.Pick(valid,result.compared)
                }
                val english=visibleTarget(part,choice.english,terms.terms)
                if(terms.terms[part]==null)authority.nativeTarget(english,true)
                translations++;if(choice.compared>1)comparisons++
                if(terms.terms[part]!=null)approvedTranslations++ else nativeTargets++
                val accepted=NexusProseContext.Prior(key,part,english)
                val retainedHistory=if(adjacent==null)listOf(accepted)else earlier+adjacent+accepted
                val bounded=NexusProseContext.admittedSuffix(retainedHistory){native.fitsHistory(it)}
                earlier=bounded.dropLast(1)
                prior=accepted;priorLanguage=lang
                english
            }
            preservedGap(text.length)
            return result
        }
        /** Accessibility/metadata labels are not narrative neighbors.
         * Translate their exact source wording with the same terminology
         * and English admission, without contaminating retained body context. */
        fun approvedAttribute(text:String):String?{
            val actual=approvedReadableLiteral(text,terms.terms)?:return null
            active(stop)
            translations=Math.incrementExact(translations);approvedTranslations=Math.incrementExact(approvedTranslations)
            authority.observe(actual,null,"en",isolatedAtom=true)
            return actual
        }
        fun approvedHistory(text:String,english:String,address:String,lang:String?):String{
            val exact=visibleTarget(text,english,terms.terms)
            active(stop)
            translations=Math.incrementExact(translations);approvedTranslations=Math.incrementExact(approvedTranslations)
            authority.observe(exact,null,"en",isolatedAtom=true)
            if(lang in supported){
                val key=p.digest(JSONObject().put("policy",POLICY).put("source",source).put("address",address)
                    .put("literal",p.digest(text)).put("terms",terms.policy).put("language",lang)
                    .put("authority","exact-historical-comic-wording"))
                prior=NexusProseContext.Prior(key,text,exact);priorLanguage=lang;earlier=emptyList()
            }else reset()
            return exact
        }
        fun translateAttribute(text:String,lang:String,address:String,sourceAttestation:String?,inlineLanguage:String?):String{
            val oldPrior=prior;val oldEarlier=earlier;val oldLanguage=priorLanguage
            reset()
            return try{translate(text,lang,address,sourceAttestation=sourceAttestation,inlineLanguage=inlineLanguage,label=true)}
                finally{prior=oldPrior;earlier=oldEarlier;priorLanguage=oldLanguage}
        }
        fun legacyContextState()=JSONObject().put("language",priorLanguage?:JSONObject.NULL).apply{
            prior?.let{put("key",it.key).put("original",it.original).put("english",it.english).put("digest",it.fingerprint)}
        }
        fun historyBefore():String?=prior?.let{last->
            if(earlier.isEmpty())null else NexusProseContext.historyFingerprint(earlier+last)
        }
        fun contextState()=legacyContextState().apply{
            if(earlier.isNotEmpty()){
                put("earlier",JSONArray(earlier.map{p->JSONObject().put("key",p.key).put("original",p.original)
                    .put("english",p.english).put("digest",p.fingerprint)}))
                put("historyDigest",checkNotNull(historyBefore()))
            }
        }
        fun restore(state:JSONObject,stats:JSONObject){
            reset()
            if(state.has("key")){
                val language=state.getString("language");require(language in supported)
                val value=NexusProseContext.Prior(state.getString("key"),state.getString("original"),state.getString("english"))
                require(value.fingerprint==state.getString("digest"));visibleTarget(value.original,value.english,terms.terms)
                prior=value;priorLanguage=language
                require(state.has("earlier")==state.has("historyDigest"))
                if(state.has("earlier"))state.getJSONArray("earlier").let{rows->
                    earlier=(0 until rows.length()).map{i->
                        val row=rows.getJSONObject(i)
                        val p=NexusProseContext.Prior(row.getString("key"),row.getString("original"),row.getString("english"))
                        require(p.fingerprint==row.getString("digest")&&p.key!=value.key)
                        visibleTarget(p.original,p.english,terms.terms);p
                    }
                    require(earlier.isNotEmpty()&&earlier.distinctBy{it.key}.size==earlier.size&&
                        historyBefore()==state.getString("historyDigest"))
                }
            }else require(!state.has("earlier")&&!state.has("historyDigest"))
            translations=Math.addExact(translations,stats.getLong("translations"));comparisons=Math.addExact(comparisons,stats.getLong("comparisons"))
            nativeTargets=Math.addExact(nativeTargets,stats.getLong("nativeTargets"))
            approvedTranslations=Math.addExact(approvedTranslations,stats.getLong("approvedTranslations"))
            authority.merge(NexusEnglishAuthority.Counts.read(stats.getJSONObject("languageAuthority")))
            for((name,set) in listOf("models" to models,"languages" to languages)){
                val rows=stats.getJSONArray(name);for(i in 0 until rows.length())set+=rows.getString(i)
            }
        }
        fun stats(before:Long,beforeComparison:Long,beforeNative:Long,beforeApproved:Long,beforeAuthority:NexusEnglishAuthority.Counts)=
            JSONObject().put("translations",translations-before)
                .put("comparisons",comparisons-beforeComparison).put("models",JSONArray(models)).put("languages",JSONArray(languages))
                .put("nativeTargets",nativeTargets-beforeNative).put("approvedTranslations",approvedTranslations-beforeApproved)
                .put("languageAuthority",(authority.counts-beforeAuthority).json())
        fun renewAfterRetainedPrefix(){active(stop);deadline=SystemClock.elapsedRealtime()+180_000L}
        fun yieldIfNeeded(){active(stop);if(SystemClock.elapsedRealtime()>=deadline)throw Pending("English edition preparation will resume at the next unresolved unit")}
        override fun close(){try{engine?.close()}finally{db.close()}}
    }
    private fun excluded(node:org.jsoup.nodes.Node)=NexusEpubReadback.local(node) in setOf("script","style","code","rt","rp")
    private fun checkReadingAttribute(value:String,inline:String?,edition:String?,authority:NexusEnglishAuthority.Ledger?){
        if(value.isBlank())return
        if(unreadable(value)||NexusTranslationQueue.hasCjk(value)||foreignLetterRun(value))
            throw Incomplete("A readable accessibility attribute retains unresolved original-language wording")
        if(authority!=null)authority.observe(value,inline,edition,isolatedAtom=true)
        else if(contradictsEnglish(inline,value))throw Incomplete("A readable accessibility attribute contradicts the English edition")
    }
    private fun englishAttribute(value:String,inline:String?,edition:String?,attestedEdition:String?,
                                 passages:Passages?,address:String):String{
        if(value.isBlank())return value
        if(unreadable(value))throw Incomplete("A readable attribute contains invalid source wording")
        passages?.approvedAttribute(value)?.let{return it}
        if(!NexusTranslationQueue.hasCjk(value)){
            checkReadingAttribute(value,inline,attestedEdition,passages?.authority)
            return value
        }
        val translator=passages?:throw Incomplete("A readable untranslated attribute remains")
        val result=translator.translateReadingAttribute(value,inline,edition,attestedEdition,address)
        checkReadingAttribute(result,null,"en",null)
        return result
    }
    private data class EpubMarkup(val text:String,val changed:Boolean,val translated:Int,val bodyLatin:Int)
    private fun markup(raw:String,path:String,edition:String?,passages:Passages?,stop:()->Boolean):EpubMarkup{
        if(raw.contains("<!ENTITY",true))throw Incomplete("External or custom entity declarations are not supported")
        val doc=Jsoup.parse(raw,"",Parser.xmlParser());doc.outputSettings().prettyPrint(false)
        val extension=path.substringAfterLast('.').lowercase(Locale.ROOT)
        val sourceShape=if(passages!=null)NexusEpubReadback.inspect(raw,stop=stop,exclude=::excluded,readingAttributes=true)else null
        if(sourceShape!=null&&sourceShape.attributeDigest!=NexusEpubReadableAttributes.dom(doc,::excluded,stop))
            throw Incomplete("The exact source attribute roster changed")
        val languageOwners=linkedSetOf<org.jsoup.nodes.Node>()
        var changed=false;var translated=0;var bodyLatin=0
        val all=NexusEpubReadback.inReadingOrder(doc)
        val blockNames=setOf("p","li","dd","dt","td","th","blockquote","div","section","article","body",
            "h1","h2","h3","h4","h5","h6","title","text")
        fun block(node:org.jsoup.nodes.Node)=generateSequence(node.parent()){it.parent()}
            .firstOrNull{NexusEpubReadback.local(it) in blockNames}
        val blockCounts=java.util.IdentityHashMap<org.jsoup.nodes.Node,Int>()
        for(node in all)if(node.getWholeText().isNotBlank()&&generateSequence(node.parent()){it.parent()}.none(::excluded)){
            block(node)?.let{blockCounts[it]=(blockCounts[it]?:0)+1}
        }
        // Han-only occurrences inherit unambiguous actual member context,
        // not an arbitrary global Japanese/Chinese default.
        val contextualScripts=(all.asSequence().filter{node->generateSequence(node.parent()){it.parent()}.none(::excluded)}
            .map{it.getWholeText()}+doc.getAllElements().asSequence().filter{node->generateSequence(node as org.jsoup.nodes.Node){it.parent()}.none(::excluded)}
            .flatMap{node->node.attributes().asList().asSequence().filter{NexusEpubReadableAttributes.readable(node,it.key)}.map{it.value}})
            .map{NexusTranslationQueue.scriptEvidence(it)}.filter{!it.mixed}.mapNotNull{it.language}.toSet()
        val memberLanguage=if(edition==null||edition=="en")contextualScripts.singleOrNull()?:edition else edition
        for((ordinal,node) in doc.getAllElements().withIndex()){
            active(stop)
            val parents=generateSequence(node as org.jsoup.nodes.Node){it.parent()}.toList()
            if(parents.any(::excluded))continue
            val inline=parents.mapNotNull{it.attr("xml:lang").ifBlank{it.attr("lang")}.takeIf(String::isNotBlank)}.firstOrNull()
            for(attr in node.attributes().asList()){
                if(!NexusEpubReadableAttributes.readable(node,attr.key))continue
                val value=attr.value
                val result=englishAttribute(value,inline,memberLanguage,edition,passages,"epub-attribute:"+path+":"+ordinal+":"+attr.key)
                if(value!=result){
                    node.attr(attr.key,result);changed=true;translated++
                    parents.filterTo(languageOwners){it.hasAttr("lang")||it.hasAttr("xml:lang")}
                }
            }
        }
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
            val inline=parents.mapNotNull{it.attr("xml:lang").ifBlank{it.attr("lang")}.takeIf(String::isNotBlank)}.firstOrNull()
            val label=local in setOf("title","subject","h1","h2","h3","h4","h5","h6")||
                parents.any{NexusEpubReadback.local(it) in setOf("nav","navlabel","doctitle","cite","abbr","dfn","var","kbd","samp")}
            val exact=passages?.approvedReading(value,{sourceLanguage(value,inline,memberLanguage)},
                "epub:"+path+":"+i,contextual=body&&!label)
            if(exact!=null){
                node.text(exact);translated++;changed=true
                if(body&&latin(exact))bodyLatin++
                for(parent in parents)if(parent.hasAttr("lang")||parent.hasAttr("xml:lang"))languageOwners+=parent
                continue
            }
            if(!NexusTranslationQueue.hasCjk(value)){
                if(foreignLetterRun(value))throw Incomplete("Readable unsupported-language text remains in the proposed English edition")
                if(passages!=null)passages.preserve(value,inline,edition,label,block(node)?.let{blockCounts[it]==1}==true)
                else if(contradictsEnglish(inline,value,label))throw Incomplete("Readable source-language declaration contradicts the English edition")
                if(body&&latin(value))bodyLatin++
                if(latin(value))passages?.reset()
                continue
            }
            val translator=passages?:throw Incomplete("Readable untranslated text remains in the proposed English edition")
            val nextSource=all.getOrNull(i+1)?.takeIf{next->generateSequence(next.parent()){it.parent()}.none(::excluded)}?.getWholeText()
            val result=translator.translateReading(value,inline,memberLanguage,"epub:"+path+":"+i,nextSource,edition,label)
            if(NexusTranslationQueue.hasCjk(result)||unreadable(result)||!latin(result))throw Incomplete("A translated readable EPUB occurrence remains incomplete")
            node.text(result);translated++;changed=true
            if(body)bodyLatin++
            for(parent in parents)if(parent.hasAttr("lang")||parent.hasAttr("xml:lang"))languageOwners+=parent
        }
        if(changed)for(owner in languageOwners){
            if(owner.hasAttr("lang"))owner.attr("lang","en")
            if(owner.hasAttr("xml:lang"))owner.attr("xml:lang","en")
        }
        if(extension=="opf"&&passages!=null&&passages.languageReceipt().optBoolean("qualifiedSourceOrTargetAuthority")){
            val declared=doc.getAllElements().filter{it.nodeName().equals("dc:language",true)||
                it.nodeName().equals("language",true)&&it.attr("xmlns")=="http://purl.org/dc/elements/1.1/"}
            // A complete output is only issued after every readable member
            // passes, so the resulting package language is legitimately English.
            if(declared.isEmpty())throw Incomplete("The EPUB package has no language declaration to update")
            for(node in declared)if(language(node.text())!="en"){node.text("en");changed=true}
        }
        val text=if(changed)doc.outerHtml()else raw
        if(changed&&sourceShape!=null){
            val planned=NexusEpubReadableAttributes.dom(doc,::excluded,stop)
            val reopened=NexusEpubReadback.inspect(text,stop=stop,exclude=::excluded,readingAttributes=true)
            if(sourceShape.shape!=reopened.shape||reopened.attributeDigest!=planned)
                throw Incomplete("The translated EPUB markup changed structural references, protected content or exact readable attributes")
        }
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
    /** Large genuine XHTML/OPF/NCX is validated as a stream. No complete
     * chapter-sized string, Jsoup tree or fixed six-MiB Reader buffer is
     * required. Unsupported XML is not silently treated as English. */
    private fun streamedEnglish(input:java.io.InputStream,path:String,stop:()->Boolean,
                                authority:NexusEnglishAuthority.Ledger?=null,edition:String?=null):Long{
        val parser=android.util.Xml.newPullParser()
        parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
        parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
        parser.setInput(input,"UTF-8")
        data class LanguageScope(val name:String,val language:String?)
        val stack=ArrayList<LanguageScope>();var bodyLatin=0L
        val extension=path.substringAfterLast('.').lowercase(Locale.ROOT)
        var declarationDepth=-1;var declarations=0;var declaration=StringBuilder()
        while(true){
            active(stop)
            when(parser.nextToken()){
                org.xmlpull.v1.XmlPullParser.START_TAG->{
                    if(declarationDepth>=0)throw Incomplete("Nested EPUB package language declaration")
                    if(extension=="opf"&&parser.namespace=="http://purl.org/dc/elements/1.1/"&&parser.name=="language"&&
                        stack.any{it.name=="metadata"}){
                        declarationDepth=parser.depth;declaration=StringBuilder()
                    }
                    val explicit=parser.getAttributeValue("http://www.w3.org/XML/1998/namespace","lang")
                        ?:parser.getAttributeValue("","lang")
                    val scope=LanguageScope(parser.name.lowercase(Locale.ROOT),explicit?:stack.lastOrNull()?.language)
                    stack.add(scope)
                    if(stack.none{it.name in setOf("script","style","code","rt","rp")})
                        for(a in 0 until parser.attributeCount)if(NexusEpubReadableAttributes.readable(parser.name,
                                parser.getAttributeNamespace(a).orEmpty(),parser.getAttributeName(a),
                                parser.getAttributeValue("","type").orEmpty(),parser.getAttributeValue("","name").orEmpty()))
                            checkReadingAttribute(parser.getAttributeValue(a),scope.language,edition,authority)
                }
                org.xmlpull.v1.XmlPullParser.END_TAG->{
                    if(parser.depth==declarationDepth){
                        if(language(declaration.toString())!="en")throw Incomplete("The reopened English package retains a non-English language declaration")
                        declarations=Math.addExact(declarations,1);declarationDepth=-1
                    }
                    if(stack.isEmpty())throw Incomplete("Malformed reading markup")
                    stack.removeAt(stack.lastIndex)
                }
                org.xmlpull.v1.XmlPullParser.DOCDECL->{
                    val text=parser.text.orEmpty()
                    if(text.contains('[')||text.contains("ENTITY",true))throw Incomplete("Unsupported entity declarations")
                }
                org.xmlpull.v1.XmlPullParser.TEXT,org.xmlpull.v1.XmlPullParser.CDSECT,org.xmlpull.v1.XmlPullParser.ENTITY_REF->{
                    val value=parser.text?:throw Incomplete("Unresolved entity in readable markup")
                    if(declarationDepth>=0)declaration.append(value)
                    val readable=when(extension){
                        "opf"->stack.lastOrNull()?.name in setOf("title","description","subject")
                        "ncx"->stack.lastOrNull()?.name=="text"&&stack.any{it.name=="navlabel"||it.name=="doctitle"}
                        "svg"->stack.none{it.name in setOf("script","style","metadata")}&&
                            stack.any{it.name in setOf("title","desc","text","tspan","textpath")}
                        else->stack.none{it.name in setOf("script","style","code","rt","rp")}
                    }
                    if(readable){
                        val label=stack.lastOrNull()?.name in setOf("title","desc","subject","h1","h2","h3","h4","h5","h6")||
                            stack.any{it.name in setOf("nav","navlabel","doctitle","cite","abbr","dfn","var","kbd","samp")}
                        if(unreadable(value)||NexusTranslationQueue.hasCjk(value)||foreignLetterRun(value))
                            throw Incomplete("Readable untranslated or unsupported-language text remains in the proposed English edition")
                        if(authority!=null)authority.observe(value,stack.lastOrNull()?.language,edition,label)
                        else if(contradictsEnglish(stack.lastOrNull()?.language,value,label))
                            throw Incomplete("Readable source-language declaration contradicts the proposed English edition")
                        if(stack.any{it.name=="body"}&&latin(value))bodyLatin++
                    }
                }
                org.xmlpull.v1.XmlPullParser.END_DOCUMENT->{
                    if(stack.isNotEmpty()||declarationDepth>=0)throw Incomplete("Incomplete reading markup")
                    if(extension=="opf"&&declarations<=0)throw Incomplete("The English package has no verified language declaration")
                    return bodyLatin
                }
            }
        }
    }

    private data class StreamMarkup(val shape:String,val languages:Set<String>,val bodyLatin:Long,val changed:Boolean,val matchedBody:Int,
                                    val packageDeclarations:Int,val englishDeclarations:Int,
                                    val sourceAttributes:String,val outputAttributes:String)
    /** Two ordered parser passes over the same verified member give a
     * following-source fragment without collecting a chapter in heap or
     * substituting a different rendition. The spool is an anonymous staged
     * file: both descriptors are opened and its name removed before any
     * source text is written, so cancellation/process death cannot orphan a
     * permanent local original. The first pass uses the same readable-node
     * parser as the second; each nonblank occurrence and language is checked.
     */
    private class StreamLookahead(private val input:DataInputStream,private var remaining:Long,
                                  private val edition:String?,private val stop:()->Boolean){
        private data class Literal(val text:String,val language:String?)
        private fun size():Int{
            active(stop)
            if(remaining<4)throw Incomplete("Truncated streaming source context")
            remaining-=4
            return input.readInt()
        }
        private fun text(length:Int):String{
            if(length<0||length.toLong()>remaining)throw Incomplete("Invalid streaming source context extent")
            val rt=Runtime.getRuntime()
            if(length.toLong()*4L>rt.maxMemory()-(rt.totalMemory()-rt.freeMemory()))
                throw Pending("Waiting for streaming source context memory")
            val bytes=ByteArray(length)
            input.readFully(bytes);remaining-=length
            return strictUtf8(bytes)
        }
        private fun read():Literal?{
            val length=size()
            if(length==-1){
                if(remaining!=0L||input.read()!=-1)throw Incomplete("Trailing streaming source context")
                return null
            }
            val source=text(length)
            val languageSize=size()
            val declared=if(languageSize==-1)null else text(languageSize)
            if(source.isBlank())throw Incomplete("Invalid empty streaming source context")
            return Literal(source,declared)
        }
        private var ahead=read()
        fun following(current:String,declared:String?):String?{
            if(current.isBlank())return null
            val observed=ahead?:throw Incomplete("Streaming source context ended before the member")
            if(observed.text!=current||observed.language!=declared)
                throw Incomplete("Streaming source context moved inside the verified member")
            ahead=read()
            val following=ahead?:return null
            if(!NexusTranslationQueue.hasCjk(current)||!NexusTranslationQueue.hasCjk(following.text))return null
            // Never pass a quotation in an explicitly different language
            // through the selected translator as contextual source.
            return try{
                if(sourceLanguage(current,declared,edition)==sourceLanguage(following.text,following.language,edition))following.text else null
            }catch(_:Incomplete){null}
        }
        fun finish(){if(ahead!=null||remaining!=0L)throw Incomplete("Unconsumed streaming source context")}
    }

    private fun <T> withStreamLookahead(work:File,open:()->InputStream,path:String,edition:String?,
                                        ordinary:Boolean,stop:()->Boolean,body:(StreamLookahead,StreamMarkup)->T):T{
        active(stop)
        val file=File.createTempFile("xhtml-context-",".tmp",work)
        var anonymous=false
        try{
            FileOutputStream(file).use{raw->
                FileInputStream(file).use{read->
                    if(!file.delete())throw IOException("Unable to open anonymous streaming context")
                    anonymous=true
                    var remaining=NexusPhoneBudget.spendable(work)
                    var written=0L
                    val first=DataOutputStream(BufferedOutputStream(raw)).use{out->
                        fun reserve(bytes:Long){
                            active(stop)
                            if(bytes<0||bytes>remaining)throw Pending("Waiting for temporary streaming source context workspace")
                            remaining-=bytes;written=Math.addExact(written,bytes)
                        }
                        fun record(value:String?){
                            if(value==null){reserve(4);out.writeInt(-1);return}
                            val bytes=p.utf8(value)
                            reserve(4L+bytes.size)
                            out.writeInt(bytes.size);out.write(bytes)
                        }
                        val shape=open().use{streamingXhtml(it,null,path,edition,null,stop,ordinary=ordinary,
                            capture={source,declared->if(source.isNotBlank()){record(source);record(declared)}})}
                        reserve(4);out.writeInt(-1);out.flush()
                        shape
                    }
                    DataInputStream(BufferedInputStream(read)).use{input->
                        val contextualEdition=if(!ordinary&&(edition==null||edition=="en"))
                            first.languages.singleOrNull()?:edition else edition
                        val context=StreamLookahead(input,written,contextualEdition,stop)
                        val result=body(context,first)
                        context.finish()
                        return result
                    }
                }
            }
        }finally{if(!anonymous)file.delete()}
    }

    /** Strict streaming XHTML transform. We compare the ordered namespace-
     * resolved element/attribute shape and every protected text byte against
     * independent output parsing. Active content is never interpreted. */
    private fun streamingXhtml(input:java.io.InputStream,out:java.io.OutputStream?,path:String,edition:String?,
                               passages:Passages?,stop:()->Boolean,ordinary:Boolean=false,
                               transform:((String,String?,String?)->String)?=null,expected:(()->String?)?=null,
                               attestedEdition:String?=edition,capture:((String,String?)->Unit)?=null,
                               context:StreamLookahead?=null,readingAttributeSlots:Boolean=true,
                               attributeTransform:((String,String?)->String)?=null):StreamMarkup{
        val parser=android.util.Xml.newPullParser()
        parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
        parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
        parser.setInput(input,"UTF-8")
        val writer=out?.let{android.util.Xml.newSerializer().apply{setOutput(it,"UTF-8");startDocument("UTF-8",null)}}
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        fun field(text:String){val bytes=p.utf8(text);digest.update(p.utf8(bytes.size.toString()+":"));digest.update(bytes)}
        val extension=path.substringAfterLast('.').lowercase(Locale.ROOT)
        data class Scope(val local:String,val language:String?,val excluded:Boolean,val packageLanguage:Boolean,
                         var languageTextSeen:Boolean=false,var readableNodes:Int=0,var uncertainAtom:String?=null,
                         val svgFixedText:Boolean=false,var svgChild:Boolean=false,var svgTranslated:Boolean=false,
                         val svgGeometrySafe:Boolean=true)
        val blockNames=setOf("p","li","dd","dt","td","th","blockquote","div","section","article","body",
            "h1","h2","h3","h4","h5","h6","title","text")
        val stack=ArrayList<Scope>();val scripts=linkedSetOf<String>()
        val pending=StringBuilder();var occurrence=0L;var bodyLatin=0L;var changed=false
        val attrSource=NexusEpubReadableAttributes.Proof();val attrOutput=NexusEpubReadableAttributes.Proof()
        var elementOrdinal=0L
        var phrase=expected?.invoke();var matched=0
        var declarations=0;var englishDeclarations=0
        var svgStyles=false;var svgFixedTranslated=false
        fun subdivideSvg(owner:Scope?){
            if(extension=="svg"&&owner?.svgFixedText==true){
                if(owner.svgTranslated)throw Incomplete("Positioned SVG lettering mixes independently laid out text runs")
                owner.svgChild=true
            }
        }
        fun flush(){
            if(pending.isEmpty())return
            active(stop)
            val text=pending.toString();pending.setLength(0)
            if(unreadable(text))throw Incomplete("Invalid source text encoding inside XHTML")
            val owner=stack.lastOrNull()
            if(owner?.packageLanguage==true){
                if(owner.languageTextSeen||text.isBlank())throw Incomplete("Unresolved EPUB package language declaration")
                owner.languageTextSeen=true
                declarations=Math.addExact(declarations,1)
                // Only this exact resolved field may be revised. Its element
                // identity and occurrence remain in the structural digest;
                // every other protected metadata literal is compared exactly.
                field("package-language")
                val value=when{
                    passages!=null&&passages.languageReceipt().optBoolean("qualifiedSourceOrTargetAuthority")->"en"
                    ordinary&&transform!=null&&NexusEpubLanguage.matches(text,checkNotNull(edition))->"en"
                    else->text
                }
                if(value!=text)changed=true
                if(language(value)=="en")englishDeclarations=Math.addExact(englishDeclarations,1)
                writer?.text(value)
                return
            }
            if(extension=="svg"){
                // Descriptive title/desc wording is freely replaceable.
                // Visible lettering is admitted only with its own explicit,
                // preserved fixed layout witness; other cases cannot be
                // switched to arbitrary glyphs as accessibility metadata.
                if(owner?.local=="style"&&text.isNotBlank())svgStyles=true
                val supported=owner?.excluded!=true&&stack.none{it.local=="metadata"}
                val description=supported&&stack.any{it.local in setOf("title","desc")}
                val visible=supported&&stack.any{it.local in setOf("text","tspan","textpath")}
                // A genuinely authored fixed advance can retain the exact
                // drawing placement while replacing one simple horizontal
                // text occurrence. Never invent a width, resize the artwork
                // or assume transformed/nested positioning is equivalent.
                val fixed=visible&&owner?.svgFixedText==true&&owner.svgChild==false&&
                    text.none{it=='\r'||it=='\n'}
                if(description||fixed){
                    field(if(description)"svg-reading-description" else "svg-fixed-advance-text")
                    val script=NexusTranslationQueue.scriptEvidence(text)
                    if(!script.mixed)script.language?.let(scripts::add)
                    val literalOrdinal=occurrence++
                    val kind=if(description)"svg-description" else "svg-fixed-advance"
                    val actual=if(passages!=null)englishAttribute(text,owner?.language,edition,attestedEdition,passages,
                        kind+":"+path+":"+literalOrdinal)else text
                    if(fixed&&actual.any{it=='\r'||it=='\n'})
                        throw Incomplete("A single authored SVG text advance cannot retain multiline wording")
                    // Reopening must recover the exact planned literal,
                    // not merely a shape with a text slot at this position.
                    attrSource.observe(literalOrdinal,"urn:nexus:"+kind,"#text",text)
                    attrOutput.observe(literalOrdinal,"urn:nexus:"+kind,"#text",actual)
                    if(actual!=text){changed=true;if(fixed){checkNotNull(owner).svgTranslated=true;svgFixedTranslated=true}}
                    writer?.text(actual)
                }else{
                    field("protected");field(text)
                    if(visible){
                        val script=NexusTranslationQueue.scriptEvidence(text)
                        script.language?.let(scripts::add)
                        if(passages!=null){
                            if(NexusTranslationQueue.hasCjk(text)||foreignLetterRun(text))
                                throw Incomplete("Visible SVG lettering requires a layout-preserving translator")
                            passages.preserve(text,owner?.language,attestedEdition,isolatedAtom=true)
                        }
                    }
                    writer?.text(text)
                }
                return
            }
            val readable=when(extension){
                "opf"->owner?.local in setOf("title","description","subject")
                "ncx"->owner?.local=="text"&&stack.any{it.local in setOf("navlabel","doctitle")}
                else->owner?.excluded!=true
            }
            if(!readable){
                field("protected");field(text)
                writer?.text(text)
                return
            }
            val declared=owner?.language
            capture?.invoke(text,declared)
            val following=context?.following(text,declared)
            val block=stack.lastOrNull{it.local in blockNames}
            if(passages!=null&&text.isNotBlank()&&block!=null){
                block.readableNodes++
                if(block.uncertainAtom!=null&&block.readableNodes>1)
                    throw Incomplete("Unqualified Latin fragments are part of a larger readable source block")
            }
            val script=NexusTranslationQueue.scriptEvidence(text)
            if(!script.mixed)script.language?.let(scripts::add)
            val readingLabel=stack.lastOrNull()?.local in setOf("title","subject","h1","h2","h3","h4","h5","h6")||
                stack.any{it.local in setOf("nav","navlabel","doctitle","cite","abbr","dfn","var","kbd","samp")}
            val exact=if(transform==null)passages?.approvedReading(text,{sourceLanguage(text,declared,edition)},
                "stream-epub:"+path+":"+occurrence,contextual=stack.any{it.local=="body"}&&!readingLabel)else null
            val translated=if(transform!=null){
                transform(text,declared,following).also{if(it!=text)changed=true}
            }else if(exact!=null){
                occurrence++;changed=true;exact
            }else if(passages!=null&&NexusTranslationQueue.hasCjk(text)){
                val label=stack.lastOrNull()?.local in setOf("title","subject","h1","h2","h3","h4","h5","h6")||
                    stack.any{it.local in setOf("nav","navlabel","doctitle","cite","abbr","dfn","var","kbd","samp")}
                val result=passages.translateReading(text,declared,edition,"stream-epub:"+path+":"+(occurrence++),nextSource=following,
                    sourceAttestation=attestedEdition,label=label,legacyStreamContext=true)
                if(NexusTranslationQueue.hasCjk(result)||unreadable(result)||!latin(result))throw Incomplete("A streamed translated passage remains incomplete")
                changed=true;result
            }else{
                occurrence++
                if(passages!=null){
                    val label=stack.lastOrNull()?.local in setOf("title","subject","h1","h2","h3","h4","h5","h6")||
                        stack.any{it.local in setOf("nav","navlabel","doctitle","cite","abbr","dfn","var","kbd","samp")}
                    if(foreignLetterRun(text))throw Incomplete("Readable unsupported-language text remains in the streamed source")
                    val inline=stack.lastOrNull()?.language
                    val explicit=language(inline.orEmpty())
                    val uncertain=latin(text)&&!label&&explicit!="en"&&
                        attestedEdition!="en"&&text.trim() !in passages.authority.approved&&
                        NexusEnglishAuthority.label(text,false)&&block!=null
                    if(uncertain){
                        if(block!!.readableNodes!=1)throw Incomplete("Unqualified Latin fragments are part of a larger readable source block")
                        block.uncertainAtom=text
                    }else passages.preserve(text,inline,attestedEdition,label)
                    if(latin(text))passages.reset()
                }
                text
            }
            val body=stack.any{it.local=="body"}
            if(body&&latin(translated))bodyLatin++
            var from=0
            while(true){
                val target=phrase?:break
                check(target.isNotBlank())
                val at=translated.indexOf(target,from)
                if(at<0)break
                if(body)matched++
                from=at+target.length;phrase=expected?.invoke()
            }
            writer?.text(translated)
        }
        while(true){
            active(stop)
            when(parser.nextToken()){
                org.xmlpull.v1.XmlPullParser.START_TAG->{
                    flush()
                    val ns=parser.namespace.orEmpty();val name=parser.name
                    field("start");field(ns);field(name)
                    val attrs=(0 until parser.attributeCount).map{a->
                        Triple(parser.getAttributeNamespace(a).orEmpty(),parser.getAttributeName(a),parser.getAttributeValue(a))
                    }
                    val lang=attrs.firstOrNull{(n,k,_)->k=="lang"&&(n.isBlank()||n=="http://www.w3.org/XML/1998/namespace")}?.third
                    val parent=stack.lastOrNull()
                    if(parent?.packageLanguage==true)throw Incomplete("Nested EPUB package language declaration")
                    subdivideSvg(parent)
                    fun svgValue(key:String)=attrs.singleOrNull{it.first.isEmpty()&&it.second==key}?.third
                    // A simple numeric viewport length, not a percentage,
                    // em-based guess or per-glyph coordinate list.
                    fun length(raw:String?,positive:Boolean=false):Boolean{
                        if(raw==null||!Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?(?:px)?").matches(raw.trim()))return false
                        val n=raw.trim().removeSuffix("px").toDoubleOrNull()?:return false
                        return n.isFinite()&&(!positive||n>0.0)
                    }
                    val svgGeometrySafe=parent?.svgGeometrySafe!=false&&svgValue("style").isNullOrBlank()&&
                        svgValue("direction") in setOf(null,"ltr")&&svgValue("writing-mode") in setOf(null,"lr","lr-tb","horizontal-tb")&&
                        listOf("dx","dy","rotate","text-orientation","glyph-orientation-horizontal","glyph-orientation-vertical").none{svgValue(it)!=null}
                    val fixedSvgText=extension=="svg"&&ns=="http://www.w3.org/2000/svg"&&name=="text"&&
                        svgGeometrySafe&&parent?.excluded!=true&&stack.none{it.local in setOf("metadata","text","tspan","textpath")}&&
                        svgValue("lengthAdjust")=="spacingAndGlyphs"&&length(svgValue("textLength"),true)&&
                        length(svgValue("x"))&&length(svgValue("y"))&&length(svgValue("font-size"),true)&&
                        listOf("dx","dy","rotate","text-orientation","glyph-orientation-horizontal","glyph-orientation-vertical")
                            .none{svgValue(it)!=null}&&
                        svgValue("direction") in setOf(null,"ltr")&&svgValue("writing-mode") in setOf(null,"lr","lr-tb","horizontal-tb")&&
                        svgValue("style").isNullOrBlank()
                    val packageLanguage=extension=="opf"&&ns=="http://purl.org/dc/elements/1.1/"&&name=="language"&&
                        stack.any{it.local=="metadata"}
                    stack.add(Scope(name.lowercase(Locale.ROOT),lang?:parent?.language,
                        parent?.excluded==true||name.lowercase(Locale.ROOT) in setOf("script","style","code","rt","rp")||
                            ordinary&&name.equals("pre",true),packageLanguage,svgFixedText=fixedSvgText,svgGeometrySafe=svgGeometrySafe))
                    val attributeValues=HashMap<Pair<String,String>,String>()
                    val element=elementOrdinal++
                    val type=attrs.firstOrNull{it.first.isEmpty()&&it.second=="type"}?.third.orEmpty()
                    val metaName=attrs.firstOrNull{it.first.isEmpty()&&it.second=="name"}?.third.orEmpty()
                    for((n,k,v) in attrs.sortedWith(compareBy<Triple<String,String,String>>{it.first}.thenBy{it.second})){
                        if(k=="lang"&&(n.isBlank()||n=="http://www.w3.org/XML/1998/namespace"))continue
                        field("attr");field(n);field(k)
                        if(readingAttributeSlots&&stack.lastOrNull()?.excluded!=true&&
                            NexusEpubReadableAttributes.readable(name,n,k,type,metaName)){
                            field("literal-reading-slot")
                            attrSource.observe(element,n,k,v)
                            val script=NexusTranslationQueue.scriptEvidence(v)
                            if(!script.mixed)script.language?.let(scripts::add)
                            val declared=stack.lastOrNull()?.language
                            val actual=when{
                                passages!=null->englishAttribute(v,declared,edition,attestedEdition,passages,
                                    "stream-epub-attribute:"+path+":"+element+":"+k)
                                attributeTransform!=null->attributeTransform(v,declared)
                                else->v
                            }
                            attrOutput.observe(element,n,k,actual)
                            attributeValues[n to k]=actual
                            if(actual!=v)changed=true
                        }else field(v)
                    }
                    if(writer!=null){
                        for(n in parser.getNamespaceCount(parser.depth-1) until parser.getNamespaceCount(parser.depth))
                            writer.setPrefix(parser.getNamespacePrefix(n).orEmpty(),parser.getNamespaceUri(n).orEmpty())
                        writer.startTag(ns,name)
                        val translatedAttribute=attrs.any{(an,ak,av)->attributeValues[an to ak]?.let{it!=av}==true}
                        for((n,k,v) in attrs){
                            val scopedLanguage=when(extension){
                                "opf"->name.lowercase(Locale.ROOT) in setOf("package","metadata","title","description","subject")
                                "ncx"->name.lowercase(Locale.ROOT) in setOf("ncx","navmap","navpoint","navlabel","doctitle","text")
                                "svg"->stack.none{it.local in setOf("metadata","script","style")}
                                else->true
                            }
                            val value=if((scopedLanguage||translatedAttribute)&&(passages!=null||transform!=null)&&k=="lang"&&(n.isBlank()||n=="http://www.w3.org/XML/1998/namespace")&&
                                (if(ordinary)NexusEpubLanguage.unspecified(v)||NexusEpubLanguage.matches(v,checkNotNull(edition)) else
                                    language(v) !in setOf(null,"mul","en"))){
                                if(v!="en")changed=true;"en"
                            }else attributeValues[n to k]?:v
                            writer.attribute(n,k,value)
                        }
                        // The source-language tag may be inherited from a
                        // foreign edition rather than present on this exact
                        // translated literal. Mark the local output only;
                        // ordinary private drafts never relabel unrelated
                        // content from a different selected language.
                        if(!ordinary&&passages!=null&&lang==null&&language(stack.lastOrNull()?.language.orEmpty()) !in setOf(null,"en","mul")&&
                            (translatedAttribute||extension=="svg"&&(name.lowercase(Locale.ROOT) in setOf("title","desc")||fixedSvgText))){
                            writer.attribute("http://www.w3.org/XML/1998/namespace","lang","en");changed=true
                        }
                    }
                }
                org.xmlpull.v1.XmlPullParser.END_TAG->{
                    flush();field("end");field(parser.namespace.orEmpty());field(parser.name)
                    writer?.endTag(parser.namespace.orEmpty(),parser.name)
                    if(stack.isEmpty())throw Incomplete("Malformed reading markup")
                    val owner=stack.removeAt(stack.lastIndex)
                    if(owner.packageLanguage&&!owner.languageTextSeen)throw Incomplete("Empty EPUB package language declaration")
                    owner.uncertainAtom?.let{atom->
                        passages?.preserve(atom,owner.language,attestedEdition,isolatedAtom=true)
                    }
                }
                org.xmlpull.v1.XmlPullParser.TEXT,org.xmlpull.v1.XmlPullParser.CDSECT,
                org.xmlpull.v1.XmlPullParser.ENTITY_REF,org.xmlpull.v1.XmlPullParser.IGNORABLE_WHITESPACE->{
                    pending.append(parser.text?:throw Incomplete("Unresolved entity in readable markup"))
                    // Single huge source text nodes remain bounded at
                    // Unicode-safe logical spans (not a chapter-size cap).
                    if(pending.length>=64*1024&&stack.lastOrNull()?.excluded!=true&&
                        !Character.isHighSurrogate(pending.last()))flush()
                }
                org.xmlpull.v1.XmlPullParser.COMMENT->{flush();subdivideSvg(stack.lastOrNull());field("comment");field(parser.text.orEmpty());writer?.comment(parser.text.orEmpty())}
                org.xmlpull.v1.XmlPullParser.PROCESSING_INSTRUCTION->{
                    flush();subdivideSvg(stack.lastOrNull());val value=parser.text.orEmpty()
                    if(extension=="svg"&&value.trimStart().startsWith("xml-stylesheet",true))svgStyles=true
                    field("pi");field(value);writer?.processingInstruction(value)
                }
                org.xmlpull.v1.XmlPullParser.DOCDECL->{
                    flush();val text=parser.text.orEmpty()
                    if(text.contains('[')||text.contains("ENTITY",true))throw Incomplete("Unsupported entity declarations")
                    field("docdecl");field(text);writer?.docdecl(text)
                }
                org.xmlpull.v1.XmlPullParser.END_DOCUMENT->{
                    flush()
                    if(stack.isNotEmpty())throw Incomplete("Incomplete reading markup")
                    if(svgFixedTranslated&&svgStyles)
                        throw Incomplete("Positioned SVG lettering depends on unresolved stylesheet geometry")
                    context?.finish()
                    writer?.endDocument();writer?.flush()
                    check(phrase==null){"Some translated wording was not found in the reopened chapter"}
                    if(extension=="opf"&&(passages!=null||transform!=null)&&
                        (declarations<=0||if(ordinary)englishDeclarations<=0 else englishDeclarations!=declarations))
                        throw Incomplete("The streamed package has no complete supported English language declaration")
                    return StreamMarkup(digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)},scripts,bodyLatin,changed,matched,declarations,englishDeclarations,
                        attrSource.seal(),attrOutput.seal())
                }
            }
        }
    }
    internal fun ordinaryStreamTranslate(work:File,open:()->InputStream,out:()->OutputStream,path:String,lang:String,
                                          translate:(String,String?)->String,stop:()->Boolean,
                                          translateAttribute:((String,String?)->String)?=null):NexusEpubReadableAttributes.Receipt{
        return withStreamLookahead(work,open,path,lang,true,stop){context,source->
            val translated=open().use{input->streamingXhtml(input,out(),path,lang,null,stop,ordinary=true,
                context=context,transform={text,declared,following->
                    if(!NexusTranslationQueue.hasCjk(text))text
                    else{
                        require(declared==null||!NexusEpubLanguage.mixedDeclaration(declared))
                        if(declared!=null&&!NexusEpubLanguage.unspecified(declared)&&!NexusEpubLanguage.matches(declared,lang))text
                        else{
                            val detected=NexusTranslationQueue.scriptEvidence(text)
                            require(!detected.mixed&&(detected.language==null||detected.language==lang))
                            translate(text,following)
                        }
                    }
                },attributeTransform=translateAttribute)}
            if(translated.shape!=source.shape||translated.sourceAttributes!=source.sourceAttributes)
                throw Incomplete("Streaming translation changed source structure or readable attribute roster")
            NexusEpubReadableAttributes.Receipt(source.sourceAttributes,translated.outputAttributes)
        }
    }
    internal fun ordinaryStreamInspect(input:java.io.InputStream,path:String,expected:(()->String?)?,stop:()->Boolean,
                                       readingAttributes:Boolean=false):NexusEpubReadback.Evidence{
        val state=streamingXhtml(input,null,path,null,null,stop,ordinary=true,expected=expected,readingAttributeSlots=readingAttributes)
        return NexusEpubReadback.Evidence(state.shape,state.matchedBody,if(readingAttributes)state.sourceAttributes else null)
    }
    private fun verifyMarkup(zip:ZipFile,entry:NexusZipExtraction.Entry,stop:()->Boolean):Long{
        // For ordinary modest HTML, retain the established tolerant parser.
        // Oversized genuine XHTML is validated incrementally instead.
        if(entry.length<=2L*1024*1024){
            return markup(strictUtf8(markupBytes(zip,entry,stop)),entry.originalPath,"en",null,stop).bodyLatin.toLong()
        }
        val raw=zip.getEntry(entry.originalPath)?:throw Incomplete("Missing exact markup member")
        return zip.getInputStream(raw).use{streamedEnglish(it,entry.originalPath,stop)}
    }
    /** Reopen an independently issued ordinary English EPUB, including its
     * actual Reader spine, navigation and every supported readable member.
     * This never invokes the translator or represents owner acceptance. */
    internal fun verifyEnglishEpub(c:Context,file:File,stop:()->Boolean):Int=
        verifyEnglishEpub(c,file,stop,emptySet())
    internal fun verifyEnglishEpub(c:Context,file:File,stop:()->Boolean,approved:Set<String>):Int{
        NexusZipExtraction.openPaged(c,file){stop()}.use{archive->
            NexusEpubPagePlan.open(c,file,archive.roster,true,stop,repeatedSpine=true).use{plan->
                var readable=0L
                val actual=if(approved.isEmpty())null else NexusEnglishAuthority.Ledger(approved,NexusLatinLanguageLearning.verifier(c))
                for(i in 0 until plan.count){
                    active(stop);val entry=plan.part(i);val sha=archive.proveOne(entry){stop()}
                    val observed=if(actual!=null||entry.path().substringAfterLast('.').equals("svg",true))
                        exactEpubInput(archive,entry,sha,stop).use{streamedEnglish(it,entry.originalPath(),stop,actual,"en")}
                    else if(entry.length()<=2L*1024*1024)
                        markup(strictUtf8(pagedMarkupBytes(archive,entry,sha,stop)),entry.originalPath(),"en",null,stop).bodyLatin.toLong()
                    else exactEpubInput(archive,entry,sha,stop).use{streamedEnglish(it,entry.originalPath(),stop)}
                    if(i<plan.spineCount)readable=Math.addExact(readable,observed)
                }
                if(readable<=0)throw Incomplete("No readable English body coverage was confirmed")
                BookArchive(c,Uri.fromFile(file),true).use{reader->
                    if(reader.chapterCount()!=plan.readerSpineCount)throw Incomplete("The actual English reading spine changed")
                    for(i in 0 until plan.readerSpineCount){
                        active(stop);val name=plan.spineMember(i)
                        if(reader.chapterMember(i)!=name||NexusTranslationQueue.hasCjk(reader.chapterTitle(i)))
                            throw Incomplete("The actual English reading navigation is unresolved")
                        if(actual==null&&reader.chapterBytes(i)<=2L*1024*1024)markup(reader.chapter(i).getString("html"),name,"en",null,stop)
                        else reader.chapterStream(i).use{streamedEnglish(it,name,stop,actual,"en")}
                    }
                    return plan.readerSpineCount
                }
            }
        }
    }

    /** Paged roster members are exact decoded source extents. Every parser
     * must reach verified EOF, including when its XML END_DOCUMENT precedes
     * the final underlying read. */
    private fun exactEpubInput(session:NexusZipExtraction.PagedSession,entry:NexusZipExtraction.PagedEntry,sha:String,
                               stop:()->Boolean):InputStream=object:FilterInputStream(session.openProven(entry,sha){stop()}){
        override fun close(){
            try{if(!stop()&&!Thread.currentThread().isInterrupted){
                val block=ByteArray(65536)
                while(true){active(stop);val n=read(block);if(n<0)break;if(n==0)throw IOException("Verified EPUB member made no progress")}
            }}finally{super.close()}
        }
    }
    /** Independently re-open either retained literal digest codec from
     * the actual paged output roster, without a whole ZIP directory in heap. */
    internal fun verifyOrdinaryAttributeDigest(session:NexusZipExtraction.PagedSession,entry:NexusZipExtraction.PagedEntry,
                                                expected:String,stop:()->Boolean):String?{
        val sha=session.proveOne(entry){stop()}
        val streamed=try{exactEpubInput(session,entry,sha,stop).use{
            ordinaryStreamInspect(it,entry.originalPath(),null,stop,true).attributeDigest
        }}catch(e:InterruptedIOException){throw e}catch(e:InterruptedException){throw e}catch(_:Exception){null}
        if(streamed==expected)return streamed
        return NexusEpubReadback.inspect(strictUtf8(pagedMarkupBytes(session,entry,sha,stop)),
            stop=stop,readingAttributes=true).attributeDigest
    }
    private fun pagedMarkupBytes(session:NexusZipExtraction.PagedSession,entry:NexusZipExtraction.PagedEntry,sha:String,
                                 stop:()->Boolean):ByteArray{
        val vm=Runtime.getRuntime();val free=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
        if(entry.length() !in 0..minOf(Int.MAX_VALUE.toLong(),free/12))
            throw Pending("The current phone memory cannot admit this complete markup member")
        val bytes=ByteArray(entry.length().toInt())
        exactEpubInput(session,entry,sha,stop).use{input->
            var at=0
            while(at<bytes.size){active(stop);val n=input.read(bytes,at,bytes.size-at);if(n<=0)throw IOException("Verified EPUB markup incomplete");at+=n}
            check(input.read()==-1){"Verified EPUB markup extent changed"}
        }
        return bytes
    }
    private fun pagedXml(session:NexusZipExtraction.PagedSession,entry:NexusZipExtraction.PagedEntry,stop:()->Boolean,
                         expectedSha:String?=null,visit:(org.xmlpull.v1.XmlPullParser,Int)->Unit){
        val sha=expectedSha?:session.proveOne(entry){stop()}
        exactEpubInput(session,entry,sha,stop).use{input->
            val parser=android.util.Xml.newPullParser()
            parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
            parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
            parser.setInput(input,"UTF-8")
            while(true){
                active(stop);val event=parser.nextToken()
                if(event==org.xmlpull.v1.XmlPullParser.DOCDECL)throw Incomplete("Unsupported source package entity declaration")
                visit(parser,event)
                if(event==org.xmlpull.v1.XmlPullParser.END_DOCUMENT)break
            }
        }
    }
    /** Exact Unicode scalar traversal across arbitrary decoded input sizes.
     * Preserve a possible high-surrogate boundary between reader buffers;
     * the member's complete decoded SHA and CRC are still verified at EOF. */
    private fun pagedScalars(session:NexusZipExtraction.PagedSession,entry:NexusZipExtraction.PagedEntry,sha:String,
                             stop:()->Boolean,consume:(Int)->Unit){
        exactEpubInput(session,entry,sha,stop).use{input->
            InputStreamReader(input,Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)).use{reader->
                val chars=CharArray(8192);var high:Char?=null
                while(true){
                    active(stop);val n=reader.read(chars)
                    if(n<0)break
                    if(n==0)throw IOException("Verified text resource made no progress")
                    for(i in 0 until n){
                        val ch=chars[i]
                        val first=high
                        if(first!=null){
                            if(!Character.isLowSurrogate(ch))throw Incomplete("Unsupported malformed text resource scalar")
                            consume(Character.toCodePoint(first,ch));high=null
                        }else if(Character.isHighSurrogate(ch))high=ch
                        else if(Character.isLowSurrogate(ch))throw Incomplete("Unsupported malformed text resource scalar")
                        else consume(ch.code)
                    }
                }
                if(high!=null)throw Incomplete("Incomplete final source scalar")
            }
        }
    }
    private fun checkCjkResource(cp:Int){
        when(Character.UnicodeScript.of(cp)){
            Character.UnicodeScript.HAN,Character.UnicodeScript.HIRAGANA,Character.UnicodeScript.KATAKANA,Character.UnicodeScript.HANGUL->
                throw Incomplete("A text-bearing EPUB resource outside supported reading markup retains unresolved original-language text")
            else->Unit
        }
    }
    private fun verifyNonmarkupResource(session:NexusZipExtraction.PagedSession,entry:NexusZipExtraction.PagedEntry,sha:String,
                                        extension:String,edition:String?,passages:Passages,stop:()->Boolean){
        if(extension in setOf("txt","md")){
            // Match whole-resource language evidence, not a set of
            // separately guessed paragraph labels. Every scalar participates.
            passages.preserveStream(edition){consumer->
                var last:Character.UnicodeScript?=null;var count=0
                pagedScalars(session,entry,sha,stop){cp->
                    checkCjkResource(cp)
                    if(cp==0||cp==0xfffd)throw Incomplete("Unreadable text in an EPUB reading resource")
                    val script=Character.UnicodeScript.of(cp)
                    if(!Character.isLetter(cp)||script==Character.UnicodeScript.LATIN||
                            script==Character.UnicodeScript.COMMON||script==Character.UnicodeScript.INHERITED){
                        last=null;count=0
                    }else{
                        count=if(last==script)count+1 else 1;last=script
                        if(count>=2)throw Incomplete("Readable unsupported-language text remains in an EPUB resource")
                    }
                    consumer(cp)
                }
            }
            return
        }
        // Technical XML/JSON remains an exact source resource. The
        // dedicated SVG reading route is handled with the complete markup
        // roster above, not by scanning geometry/IDs as foreign prose.
        check(extension!="svg"){"SVG requires the complete reading markup plan"}
        pagedScalars(session,entry,sha,stop,::checkCjkResource)
    }

    /** A generated multipage reader can attest a language only through the
     * actual complete, ordered set of individually positive page authorities.
     * Match their physical section bytes against the selected source EPUB;
     * a self-described language on the combined shell is not evidence. */
    private fun pagedReaderLanguage(session:NexusZipExtraction.PagedSession,prefix:String,marker:JSONObject,authority:JSONObject,
                                    positive:String,sourceUrl:String,stop:()->Boolean):Boolean{
        val reader=marker.optJSONObject("readerAuthority")?:return false
        if(reader.optString("schema")!="nexus.chapter-reader-source/1"||reader.optString("mode")!="publisher-declared-paged-chapter"||
            reader.optString("sourceUrl")!=sourceUrl||!reader.optBoolean("positivePublisherCompleteness")||
            reader.optBoolean("independentSemanticAcceptance",true)||reader.optString("outputMember")!="OEBPS/chapter.xhtml")return false
        val pages=reader.optJSONArray("pages")?:return false
        val pageAuthorities=authority.optJSONArray("pageAuthorities")?:return false
        val count=pages.length()
        if(count<2||count!=pageAuthorities.length()||!authority.has("readerRootLanguage")||!authority.isNull("readerRootLanguage"))return false
        fun long(row:JSONObject,key:String):Long?=when(val value=row.opt(key)){is Long->value;is Int->value.toLong();else->null}
        fun optional(row:JSONObject,key:String)=if(row.isNull(key))null else row.optString(key).takeIf{it.isNotBlank()&&it!="null"}
        fun sha(value:String)=value.matches(Regex("[0-9a-f]{64}"))
        val source=try{java.net.URI(sourceUrl)}catch(_:Exception){return false}
        fun publisher(value:java.net.URI)=value.host?.lowercase(Locale.ROOT)?.removePrefix("www.")
        fun port(value:java.net.URI)=if(value.port<0)443 else value.port
        if(source.scheme!="https"||publisher(source).isNullOrBlank()||source.userInfo!=null||source.fragment!=null)return false
        fun samePublisher(raw:String):java.net.URI?{
            val uri=try{java.net.URI(raw)}catch(_:Exception){return null}
            return uri.takeIf{it.scheme=="https"&&it.userInfo==null&&it.fragment==null&&publisher(it)==publisher(source)&&port(it)==port(source)}
        }
        fun sameSelection(a:String,b:String)=com.azrael.galleryflow.AdaptiveProviderUrl.sameSelection(a,b)
        fun normalized(values:JSONArray?)=values?.let{rows->(0 until rows.length()).mapNotNull{language(rows.optString(it))}.toSet()}
        val output=session.roster.find(prefix+reader.getString("outputMember"))?:return false
        val outputSha=reader.optString("outputMemberSha256")
        if(!sha(outputSha)||long(reader,"outputMemberBytes")!=output.length())return false
        val seen=HashSet<String>();val revisions=linkedSetOf<String>()
        var firstId:String?=null;var firstNumber:Double?=null
        var firstOffset=-1L;var end=-1L
        for(i in 0 until count){
            active(stop)
            val page=pages.optJSONObject(i)?:return false
            val scoped=pageAuthorities.optJSONObject(i)?:return false
            val nested=scoped.optJSONObject("authority")?:return false
            val ordinal=i+1L
            val url=page.optString("sourceUrl")
            val uri=samePublisher(url)?:return false
            val selection=publisher(uri)+":"+port(uri)+uri.normalize().rawPath.orEmpty().trimEnd('/')+
                (uri.rawQuery?.let{"?"+it}).orEmpty()
            if(!seen.add(selection)||long(page,"ordinal")!=ordinal||long(scoped,"ordinal")!=ordinal||
                long(page,"total")!=count.toLong()||long(scoped,"total")!=count.toLong()||scoped.optString("sourceUrl")!=url||
                nested.optString("sourceUrl")!=url||nested.optString("schema")!="nexus.reader-language/1"||
                nested.optBoolean("independentlyIdentified",true)||language(nested.optString("language"))!=positive||
                page.optString("proof") !in setOf("complete-static-http-body","rendered-explicit-complete-page"))return false
            val bodyBytes=long(page,"bodyBytes")?:return false
            val bodySha=page.optString("bodySha256")
            if(bodyBytes<=0||!sha(bodySha)||long(scoped,"bodyBytes")!=bodyBytes||scoped.optString("bodySha256")!=bodySha)return false
            val root=optional(page,"chapterRoot")
            val id=optional(page,"chapterId")
            val number=(page.opt("chapterNumber") as? Number)?.toDouble()?.takeIf{it.isFinite()}
            optional(page,"chapterRevision")?.let(revisions::add)
            if(revisions.size>1)return false
            if(i==0){
                if(!sameSelection(url,sourceUrl)||root==null||!sameSelection(root,sourceUrl)||number==null)return false
                firstId=id;firstNumber=number
            }else if(!(root!=null&&sameSelection(root,sourceUrl))&&
                !(firstId!=null&&firstNumber!=null&&id==firstId&&number==firstNumber))return false
            val typed=normalized(nested.optJSONArray("typedChapterLanguages"))?:return false
            val inline=normalized(nested.optJSONArray("inlineLanguages"))?:return false
            if((typed+inline).any{it!=positive})return false
            when(nested.optString("scope")){
                "selected-reader-root"->if(language(nested.optString("readerRootLanguage"))!=positive)return false
                "exact-typed-chapter"->if(typed!=setOf(positive))return false
                else->return false
            }
            val offset=long(page,"outputOffset")?:return false
            val bytes=long(page,"outputBytes")?:return false
            if(page.optString("outputSectionId")!="nexus-chapter-page-"+ordinal||!sha(page.optString("outputSha256"))||
                offset<0||bytes<=0||offset>output.length()||bytes>output.length()-offset||
                i>0&&offset!=end)return false
            if(i==0)firstOffset=offset
            end=offset+bytes
        }
        if(firstOffset<6L||end>=output.length())return false
        // Validate the actual member and every exact generated section range.
        // Input proof includes EOF/CRC/complete expected SHA. Never rely on
        // a page count or a selected marker alone.
        exactEpubInput(session,output,outputSha,stop).use{input->
            val buffer=ByteArray(65536)
            fun consume(extent:Long,bytes:(ByteArray,Int)->Unit){
                var left=extent
                while(left>0L){
                    active(stop);val n=input.read(buffer,0,minOf(left,buffer.size.toLong()).toInt())
                    if(n<=0)throw Incomplete("The combined chapter output section is incomplete")
                    bytes(buffer,n);left-=n
                }
            }
            val bodyOpen="<body>".toByteArray(Charsets.UTF_8)
            val last=ByteArray(bodyOpen.size);var prefixBytes=0L
            consume(firstOffset){data,n->
                for(i in 0 until n){last[(prefixBytes%last.size).toInt()]=data[i];prefixBytes++}
            }
            if(bodyOpen.indices.any{last[((prefixBytes+it)%last.size).toInt()]!=bodyOpen[it]})
                throw Incomplete("The first chapter output section does not begin at the actual reader body")
            for(i in 0 until count){
                active(stop)
                val page=pages.getJSONObject(i);val ordinal=i+1L
                val opening=("<section id=\"nexus-chapter-page-"+ordinal+"\">").toByteArray(Charsets.UTF_8)
                val closing="</section>".toByteArray(Charsets.UTF_8)
                val bytes=checkNotNull(long(page,"outputBytes"))
                if(bytes<opening.size.toLong()+closing.size)throw Incomplete("The declared chapter output section is not complete")
                val digest=MessageDigest.getInstance("SHA-256")
                fun boundary(expected:ByteArray){
                    var at=0
                    consume(expected.size.toLong()){data,n->
                        for(i in 0 until n)if(data[i]!=expected[at+i])throw Incomplete("The declared chapter output section boundary changed")
                        digest.update(data,0,n);at+=n
                    }
                }
                boundary(opening)
                consume(bytes-opening.size-closing.size){data,n->digest.update(data,0,n)}
                boundary(closing)
                val actual=digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)}
                if(actual!=page.getString("outputSha256"))throw Incomplete("The declared chapter output section byte proof changed")
            }
            // The generated body has no omitted trailing reading content.
            val close="</body></html>".toByteArray(Charsets.UTF_8)
            var at=0;consume(close.size.toLong()){data,n->
                for(i in 0 until n)if(data[i]!=close[at+i])throw Incomplete("The chapter page roster does not cover the complete reader body")
                at+=n
            }
            while(true){
                active(stop);val value=input.read()
                if(value<0)break
                if(value !in intArrayOf(9,10,13,32))throw Incomplete("Unexpected content after the generated chapter body")
            }
        }
        // Check actual XML direct body sections as well as raw boundaries.
        var body=-1;var seenBody=false;var sections=0
        pagedXml(session,output,stop,expectedSha=outputSha){parser,event->
            when(event){
                org.xmlpull.v1.XmlPullParser.START_TAG->{
                    if(parser.name=="body"){
                        if(seenBody)throw Incomplete("Multiple combined chapter reading bodies")
                        seenBody=true;body=parser.depth
                    }else if(body>=0){
                        val id=parser.getAttributeValue("","id")
                        if(parser.depth==body+1){
                            sections++
                            if(parser.name!="section"||id!="nexus-chapter-page-"+sections)
                                throw Incomplete("Combined chapter reader section order changed")
                        }else if(id?.startsWith("nexus-chapter-page-")==true)
                            throw Incomplete("Ambiguous nested generated chapter section")
                    }
                }
                org.xmlpull.v1.XmlPullParser.TEXT,org.xmlpull.v1.XmlPullParser.CDSECT,org.xmlpull.v1.XmlPullParser.ENTITY_REF->
                    if(body>=0&&parser.depth==body&&!parser.text.orEmpty().isBlank())
                        throw Incomplete("Readable content lies outside the generated chapter page roster")
                org.xmlpull.v1.XmlPullParser.END_TAG->if(parser.depth==body)body=-1
            }
        }
        if(!seenBody||body>=0||sections!=count)throw Incomplete("The actual chapter page roster has incomplete coverage")
        return true
    }

    /** Source-package attestation is scoped exactly, and its container/OPF
     * metadata can be read irrespective of a giant manifest/spine. */
    private fun pagedPackageLanguages(session:NexusZipExtraction.PagedSession,prefix:String,stop:()->Boolean):Set<String>{
        val roster=session.roster
        val container=roster.find(prefix+"META-INF/container.xml")?:throw Incomplete("Exact source volume container is missing")
        var rootPath:String?=null
        pagedXml(session,container,stop){parser,event->
            if(event==org.xmlpull.v1.XmlPullParser.START_TAG&&parser.name.equals("rootfile",true)){
                if(rootPath!=null)throw Incomplete("Source publication package is ambiguous")
                rootPath=parser.getAttributeValue("","full-path")?.takeIf{it.isNotBlank()}
                    ?:throw Incomplete("Source publication package is unresolved")
            }
        }
        val path=rootPath?:throw Incomplete("Source publication package is unresolved")
        if(path.startsWith('/')||path.contains('\\')||path.split('/').any{it.isEmpty()||it=="."||it==".."})
            throw Incomplete("Source package path is not a local volume member")
        val opf=roster.find(prefix+path)?:throw Incomplete("Exact source publication package is missing")
        val declarations=linkedSetOf<String>();val sources=linkedSetOf<String>()
        var metadataDepth=-1;var captureDepth=-1;var captureName="";var value=StringBuilder()
        pagedXml(session,opf,stop){parser,event->
            when(event){
                org.xmlpull.v1.XmlPullParser.START_TAG->{
                    val name=parser.name.lowercase(Locale.ROOT)
                    if(name=="metadata"&&metadataDepth<0)metadataDepth=parser.depth
                    if(metadataDepth>=0&&captureDepth<0&&parser.depth>metadataDepth&&name in setOf("language","source")){
                        captureDepth=parser.depth;captureName=name;value=StringBuilder()
                    }
                }
                org.xmlpull.v1.XmlPullParser.TEXT,org.xmlpull.v1.XmlPullParser.CDSECT,org.xmlpull.v1.XmlPullParser.ENTITY_REF->{
                    if(captureDepth>=0){
                        val text=parser.text?:throw Incomplete("Unresolved source package metadata")
                        val vm=Runtime.getRuntime()
                        if((value.length.toLong()+text.length)*4L>vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()))
                            throw Pending("Waiting for source package metadata working memory")
                        value.append(text)
                    }
                }
                org.xmlpull.v1.XmlPullParser.END_TAG->{
                    if(parser.depth==captureDepth){
                        val text=value.toString().trim()
                        if(captureName=="language")language(text)?.let(declarations::add)
                        else if(text.isNotBlank())sources+=text
                        captureDepth=-1
                    }
                    if(parser.depth==metadataDepth)metadataDepth=-1
                }
            }
        }
        val marker=roster.find(prefix+"META-INF/asterion-chapter-source.json")?:return declarations
        val markerJson=try{JSONObject(strictUtf8(pagedMarkupBytes(session,marker,session.proveOne(marker){stop()},stop)))}
            catch(e:InterruptedIOException){throw e}
            catch(_:Exception){active(stop);return setOf("mul")}
        val authority=markerJson.optJSONObject("languageAuthority")?:return setOf("mul")
        val url=markerJson.optString("sourceUrl")
        val positive=language(authority.optString("language"))?.takeUnless{it=="mul"}?:return setOf("mul")
        if(url.isBlank()||markerJson.optString("chapterMemberId").isBlank()||sources.singleOrNull()!=url||
            authority.optString("sourceUrl")!=url||authority.optString("schema")!="nexus.reader-language/1"||
            authority.optBoolean("independentlyIdentified",true)||declarations!=setOf(positive))return setOf("mul")
        val uri=try{java.net.URI(url)}catch(_:Exception){return setOf("mul")}
        if(uri.scheme !in setOf("http","https")||uri.host.isNullOrBlank()||uri.userInfo!=null)return setOf("mul")
        val typed=authority.optJSONArray("typedChapterLanguages")?:return setOf("mul")
        val inline=authority.optJSONArray("inlineLanguages")?:return setOf("mul")
        fun normalized(values:JSONArray)=(0 until values.length()).mapNotNull{language(values.optString(it))}.toSet()
        if((normalized(typed)+normalized(inline)).any{it!=positive})return setOf("mul")
        val valid=when(authority.optString("scope")){
            "selected-reader-root"->language(authority.optString("readerRootLanguage"))==positive
            "exact-typed-chapter"->normalized(typed)==setOf(positive)
            "paged-reader-roster"->pagedReaderLanguage(session,prefix,markerJson,authority,positive,url,stop)
            else->false
        }
        return if(valid)setOf(positive)else setOf("mul")
    }
    private fun pagedVolumes(session:NexusZipExtraction.PagedSession,stop:()->Boolean):Map<String,Set<String>>{
        val containerPath=Regex("^(?:volumes/[0-9]{5,}/)+META-INF/container[.]xml$")
        val output=linkedMapOf<String,Set<String>>()
        for(i in 0 until session.roster.fileCount()){
            active(stop);val entry=session.roster.file(i)
            if(containerPath.matches(entry.originalPath())){
                val prefix=entry.originalPath().removeSuffix("META-INF/container.xml")
                output[prefix]=pagedPackageLanguages(session,prefix,stop)
            }
        }
        return output
    }

    private data class Edition(val file:File,val units:Int,val maps:JSONArray,val models:Set<String>,val languages:Set<String>,val comparisons:Long,val translated:Long,val changed:Boolean,val standalone:JSONObject?=null,val languageAuthority:JSONObject,val mapIndex:JSONObject?=null,
                               val verifiedOutput:NexusPrivateResumableHash.Measurement?=null)
    private fun written(c:Context,source:File,work:File,sourceSha:String,declared:String?,terms:NexusLoreStore.Snapshot,
                        stop:()->Boolean,archiveSha:String=sourceSha,occurrences:NexusEpubOccurrenceCorrections.Projection?=null):Edition{
        NexusZipExtraction.openPaged(c,source){stop()}.use{archive->
            val roster=archive.roster
            if(roster.find("META-INF/encryption.xml")!=null||roster.find("META-INF/signatures.xml")!=null)
                throw Incomplete("Protected EPUB cannot be translated")
            val volumes=pagedVolumes(archive,stop)
            val generated=if(roster.find("META-INF/asterion-chapter-source.json")!=null)pagedPackageLanguages(archive,"",stop)else null
            val sourceAuthority=BookArchive(c,Uri.fromFile(source),true).use{reader->
                val tags=reader.metadata().getJSONArray("declaredLanguages")
                val actual=(0 until tags.length()).mapNotNull{language(tags.getString(it))}.toSet()
                val fromSource=actual.singleOrNull()
                if(generated==null&&volumes.isEmpty()&&declared!=null&&declared!="mul"&&fromSource!=null&&declared!=fromSource)
                    throw Incomplete("Publisher and actual EPUB language declarations conflict")
                if(generated!=null)generated.singleOrNull()?.takeUnless{it=="mul"}
                else if(declared=="mul")null else if(volumes.isNotEmpty()){
                    val declaredByVolumes=volumes.values.map{it.singleOrNull()}.toSet()
                    if(declaredByVolumes.size==1&&declaredByVolumes.single()!=null)declaredByVolumes.single()
                    else declared?.takeIf{value->volumes.values.all{it.isEmpty()||it==setOf(value)}}
                }else if(actual.size>1)null else fromSource?:declared
            }
            fun memberAttestation(name:String):String?{
                var cursor=0;var selected:Set<String>?=null
                while(name.startsWith("volumes/",cursor)){
                    val first=cursor+"volumes/".length
                    val slash=name.indexOf('/',first)
                    if(slash<0||slash-first<5||(first until slash).any{name[it] !in '0'..'9'})break
                    cursor=slash+1
                    volumes[name.substring(0,cursor)]?.let{selected=it}
                }
                val declarations=selected?:return sourceAuthority
                return if(declarations.isEmpty())sourceAuthority else declarations.singleOrNull()
            }
            NexusEpubPagePlan.open(c,source,roster,true,stop,repeatedSpine=true).use{plan->
                val mime=roster.find("mimetype")?:throw Incomplete("EPUB mimetype missing")
                val mimeSha=p.digest(epub)
                if(mime.length()!=p.utf8(epub).size.toLong()||archive.proveOne(mime){stop()}!=mimeSha)
                    throw Incomplete("The acquired file is not a genuine EPUB")
                if(occurrences!=null){
                    val correctionMembers=occurrences.edits.map{it.member}.toMutableSet()
                    for(i in 0 until plan.count){
                        active(stop)
                        val entry=plan.part(i);val name=entry.originalPath()
                        if(!correctionMembers.remove(name))continue
                        val sha=archive.proveOne(entry){stop()}
                        NexusEpubOccurrenceCorrections.validateMember(occurrences.member(name)){accept->
                            exactEpubInput(archive,entry,sha,stop).use{input->streamingXhtml(input,null,name,memberAttestation(name),null,stop,
                                capture={literal,_->accept(literal)})}
                        }
                    }
                    if(correctionMembers.isNotEmpty())throw Incomplete("A prior correction references a member outside the actual reading plan")
                }
                var changed=mime.ordinal()!=0||mime.method()!=ZipEntry.STORED
                var body=0L
                val output=File(work,"english.epub")
                val allowedModels=supported.mapNotNull{NexusMarianEngine.expectedIdentity(it)}.toSet()
                Passages(c,work,sourceSha,terms,stop,occurrences).use{passages->
                    val latinRevision=passages.authority.verifier?.revision.orEmpty()
                    var begunNewWork=false
                    fun admitNewUnit(){
                        // Replaying an already sealed prefix is recovery,
                        // not a new native work window. Do not starve the
                        // first unresolved unit solely on receipt traversal.
                        if(!begunNewWork){passages.renewAfterRetainedPrefix();begunNewWork=true}
                        passages.yieldIfNeeded()
                    }
                    fun binding(entry:NexusZipExtraction.PagedEntry,index:Int,kind:String):JSONObject=
                        JSONObject().put("schema","nexus.epub-english-unit/1").put("policy",POLICY).put("kind",kind)
                            .put("source",sourceSha).put("archive",archiveSha).put("terms",terms.policy).put("index",index)
                            .put("archiveOrdinal",entry.ordinal()).put("path",entry.originalPath()).put("sourceBytes",entry.length())
                            .put("crc",entry.crc()).put("memberLanguage",memberAttestation(entry.originalPath())?:JSONObject.NULL)
                            .put("latinVerifier",latinRevision).put("contextBefore",p.digest(p.canonical(passages.legacyContextState())))
                            .put("authorityBefore",p.digest(p.canonical(passages.languageReceipt()))).apply{
                                passages.historyBefore()?.let{put("historyBefore",it)}
                                occurrences?.let{put("occurrenceCorrections",it.digest)}
                            }
                    fun retained(file:File,expected:JSONObject):JSONObject?{
                        val row=load(file)?:return null
                        try{
                            val actualBinding=row.getJSONObject("binding")
                            if(p.canonical(actualBinding)!=p.canonical(expected)){
                                // Earlier independently sealed units did not
                                // carry multiple-prior evidence. Preserve an
                                // exact legacy immediate-context binding; a
                                // newer history-bearing receipt must match in full.
                                if(actualBinding.has("historyBefore")||!expected.has("historyBefore"))return null
                                val legacy=JSONObject(expected.toString()).apply{remove("historyBefore")}
                                if(p.canonical(actualBinding)!=p.canonical(legacy))return null
                            }
                            val stats=row.getJSONObject("stats")
                            val models=stats.getJSONArray("models")
                            if((0 until models.length()).any{models.getString(it) !in allowedModels})return null
                            if(stats.getLong("translations")<0||stats.getLong("comparisons")<0||
                                stats.getLong("nativeTargets")<0||stats.getLong("approvedTranslations")<0)return null
                            NexusEnglishAuthority.Counts.read(stats.getJSONObject("languageAuthority"))
                            val proof=row.getJSONObject("proof")
                            if(!proof.getString("sourceSha256").matches(Regex("[0-9a-f]{64}"))||
                                !proof.getString("outputSha256").matches(Regex("[0-9a-f]{64}"))||
                                proof.getString("sourcePath")!=expected.getString("path")||proof.getString("outputPath")!=expected.getString("path")||
                                proof.getLong("sourceBytes")!=expected.getLong("sourceBytes")||proof.getLong("outputBytes")<0||row.getLong("body")<0)return null
                            if(proof.getBoolean("changed")!=(proof.getString("sourceSha256")!=proof.getString("outputSha256")))return null
                            if(!proof.getBoolean("changed")&&proof.getLong("outputBytes")!=proof.getLong("sourceBytes"))return null
                            row.getJSONObject("contextAfter")
                            return row
                        }catch(e:Exception){active(stop);return null}
                    }
                    fun retainUnit(file:File,expected:JSONObject,proof:JSONObject,bodyCount:Long,
                                   before:Long,beforeComparison:Long,beforeNative:Long,beforeApproved:Long,beforeAuthority:NexusEnglishAuthority.Counts):JSONObject{
                        val row=JSONObject().put("binding",expected).put("proof",proof).put("body",bodyCount)
                            .put("contextAfter",passages.contextState())
                            .put("stats",passages.stats(before,beforeComparison,beforeNative,beforeApproved,beforeAuthority))
                        save(file,row);return row
                    }
                    for(index in 0 until plan.count){
                        active(stop)
                        if(index==plan.spineCount)passages.reset()
                        val entry=plan.part(index);val name=entry.originalPath();val memberEdition=memberAttestation(name)
                        val expected=binding(entry,index,"markup")
                        val checkpoint=File(work,"epub-unit-"+index+".json")
                        val part=NexusTranslationCheckpoint.Identity(sourceSha,POLICY+":"+terms.policy,index,name)
                        var prior=retained(checkpoint,expected)
                        if(prior?.getJSONObject("proof")?.getBoolean("changed")==true){
                            val proof=checkNotNull(prior).getJSONObject("proof")
                            val valid=try{
                                NexusTranslationCheckpoint.verifyDecodedProof(work,part,proof.getLong("outputBytes"),proof.getString("outputSha256"))
                                NexusTranslationCheckpoint.retained(work,part,stop)
                            }catch(_:NexusTranslationCheckpoint.Invalid){false}
                            if(!valid)prior=null
                        }
                        val row=if(prior!=null){
                            passages.restore(prior.getJSONObject("contextAfter"),prior.getJSONObject("stats"))
                            prior
                        }else{
                            admitNewUnit()
                            passages.beginMember(name)
                            val before=passages.translations;val beforeComparison=passages.comparisons
                            val beforeNative=passages.nativeTargets;val beforeApproved=passages.approvedTranslations
                            val beforeAuthority=passages.authority.counts
                            val sha=archive.proveOne(entry){stop()}
                            var proof:JSONObject?=null
                            var count=0L
                            if(name.substringAfterLast('.').equals("svg",true)){
                                // Always stream complete XML, including original
                                // geometry and all ID/URI/reference literals. No
                                // resource-size cutoff and no silent CJK filter on
                                // technical identifiers or metadata.
                                val first=exactEpubInput(archive,entry,sha,stop).use{streamingXhtml(it,null,name,memberEdition,null,stop)}
                                val actualLanguage=if(memberEdition==null||memberEdition=="en")first.languages.singleOrNull()?:memberEdition else memberEdition
                                var transformed:StreamMarkup?=null
                                val length=NexusTranslationCheckpoint.writeBlock(work,part){out->
                                    val guarded=object:FilterOutputStream(out){
                                        var remaining=NexusPhoneBudget.spendable(work)
                                        override fun write(bytes:ByteArray,offset:Int,count:Int){
                                            active(stop);if(count>remaining||remaining<=0)throw Pending("Waiting for private SVG translation workspace")
                                            this.out.write(bytes,offset,count);remaining-=count
                                        }
                                        override fun write(value:Int){write(byteArrayOf(value.toByte()),0,1)}
                                    }
                                    transformed=exactEpubInput(archive,entry,sha,stop).use{
                                        streamingXhtml(it,guarded,name,actualLanguage,passages,stop,attestedEdition=memberEdition)
                                    }
                                }
                                val actual=checkNotNull(transformed);val file=File(work,"part-"+index)
                                val reopened=file.inputStream().use{streamingXhtml(it,null,name,"en",null,stop)}
                                if(actual.shape!=first.shape||reopened.shape!=first.shape||actual.sourceAttributes!=first.sourceAttributes||
                                    reopened.sourceAttributes!=actual.outputAttributes)
                                    throw Incomplete("The translated SVG changed source geometry, references or exact attribute wording")
                                file.inputStream().use{streamedEnglish(it,name,stop)}
                                proof=if(actual.changed)map(name,sha,entry.length(),name,hash(file,stop),length)
                                    else map(name,sha,entry.length(),name,sha,entry.length())
                            }
                            if(proof==null&&memberEdition=="en"&&entry.length()>2L*1024*1024){
                                val localAuthority=NexusEnglishAuthority.Ledger(passages.authority.approved,passages.authority.verifier)
                                val observed=try{exactEpubInput(archive,entry,sha,stop).use{streamedEnglish(it,name,stop,localAuthority,memberEdition)}}
                                    catch(e:Incomplete){null}
                                if(observed!=null){
                                    passages.authority.merge(localAuthority.counts)
                                    if(observed>0)passages.reset()
                                    proof=map(name,sha,entry.length(),name,sha,entry.length());count=observed
                                }
                            }
                            if(proof==null&&entry.length()>2L*1024*1024){
                                var translated:StreamMarkup?=null
                                var originalShape:String?=null;var originalAttributes:String?=null
                                val length=withStreamLookahead(work,{exactEpubInput(archive,entry,sha,stop)},name,memberEdition,false,stop){context,sourceShape->
                                    originalShape=sourceShape.shape;originalAttributes=sourceShape.sourceAttributes
                                    val actualLanguage=if(memberEdition==null||memberEdition=="en")sourceShape.languages.singleOrNull()?:memberEdition else memberEdition
                                    NexusTranslationCheckpoint.writeBlock(work,part){out->
                                        val guarded=object:FilterOutputStream(out){
                                            var remaining=NexusPhoneBudget.spendable(work)
                                            override fun write(bytes:ByteArray,offset:Int,count:Int){
                                                active(stop);if(count>remaining||remaining<=0)throw Pending("Waiting for private EPUB translation workspace")
                                                this.out.write(bytes,offset,count);remaining-=count
                                            }
                                            override fun write(value:Int){write(byteArrayOf(value.toByte()),0,1)}
                                        }
                                        translated=exactEpubInput(archive,entry,sha,stop).use{streamingXhtml(it,guarded,name,actualLanguage,passages,stop,
                                            attestedEdition=memberEdition,context=context)}
                                    }
                                }
                                val observed=checkNotNull(translated)
                                val file=File(work,"part-"+index)
                                val after=file.inputStream().use{streamingXhtml(it,null,name,"en",null,stop)}
                                if(after.shape!=originalShape||observed.shape!=originalShape||after.packageDeclarations!=observed.packageDeclarations||
                                    after.englishDeclarations!=observed.englishDeclarations||observed.sourceAttributes!=originalAttributes||
                                    after.sourceAttributes!=observed.outputAttributes)
                                    throw Incomplete("The streamed translated EPUB markup changed structural references or protected content")
                                file.inputStream().use{streamedEnglish(it,name,stop)}
                                count=after.bodyLatin
                                proof=if(observed.changed)map(name,sha,entry.length(),name,hash(file,stop),length)
                                    else map(name,sha,entry.length(),name,sha,entry.length())
                            }
                            if(proof==null){
                                val raw=pagedMarkupBytes(archive,entry,sha,stop);val original=strictUtf8(raw)
                                val result=markup(original,name,memberEdition,passages,stop)
                                val encoded=p.utf8(result.text)
                                if(result.changed)NexusTranslationCheckpoint.write(work,part,result.text)
                                proof=map(name,sha,entry.length(),name,p.digest(result.text),encoded.size.toLong())
                                count=result.bodyLatin.toLong()
                            }
                            passages.finishMember()
                            retainUnit(checkpoint,expected,checkNotNull(proof),count,before,beforeComparison,beforeNative,beforeApproved,beforeAuthority)
                        }
                        val proof=row.getJSONObject("proof")
                        plan.putProof(entry.ordinal(),proof)
                        changed=changed||proof.getBoolean("changed")
                        if(index<plan.spineCount)body=Math.addExact(body,row.getLong("body"))
                    }
                    if(body<=0)throw Incomplete("No usable English body text was independently observed in the EPUB reading spine")
                    // Text-bearing nonmarkup assets remain within the same
                    // exact language authority; retain their observation
                    // separately from assembly so an interruption cannot
                    // falsely count them as English or repeat their inference.
                    for(i in 0 until roster.fileCount()){
                        active(stop)
                        if(plan.partForArchive(i)!=null)continue
                        val entry=roster.file(i);val name=entry.originalPath()
                        val extension=entry.path().substringAfterLast('.').lowercase(Locale.ROOT)
                        if(extension !in setOf("txt","md","xml","json")||entry.path().startsWith("META-INF/")||
                            entry.path().endsWith("/META-INF/container.xml"))continue
                        val expected=binding(entry,i,"resource-stream-v2")
                        val checkpoint=File(work,"epub-resource-"+i+".json")
                        val saved=retained(checkpoint,expected)
                        val row=if(saved!=null){
                            passages.restore(saved.getJSONObject("contextAfter"),saved.getJSONObject("stats"));saved
                        }else{
                            admitNewUnit()
                            passages.beginMember(name)
                            val before=passages.translations;val beforeComparison=passages.comparisons
                            val beforeNative=passages.nativeTargets;val beforeApproved=passages.approvedTranslations
                            val beforeAuthority=passages.authority.counts
                            val sha=archive.proveOne(entry){stop()}
                            verifyNonmarkupResource(archive,entry,sha,extension,memberAttestation(name),passages,stop)
                            retainUnit(checkpoint,expected,map(name,sha,entry.length(),name,sha,entry.length()),0L,
                                before,beforeComparison,beforeNative,beforeApproved,beforeAuthority)
                        }
                        plan.putProof(i,row.getJSONObject("proof"))
                    }
                    if(!passages.languageReceipt().optBoolean("qualifiedSourceOrTargetAuthority"))
                        throw Incomplete("An English reading edition has no positive source-attested or native English-target authority")
                    // Written EPUB provenance lives in a complete disk index;
                    // inline maps remain only for the other existing routes.
                    var mapIndex:JSONObject?=null
                    val verifyRevision=POLICY+":english-readback/2:"+latinRevision
                    fun proofStage(result:File)=NexusEnglishMemberProofs.Stage(c,work,sourceSha,archiveSha,hash(result,stop),
                        result.length(),terms.policy,verifyRevision,roster.fileCount(),plan.readerSpineCount,stop)
                    fun verifyReader(result:File,stage:NexusEnglishMemberProofs.Stage){
                        BookArchive(c,Uri.fromFile(result),true).use{reader->
                            if(reader.chapterCount()!=plan.readerSpineCount)throw Incomplete("English EPUB reading spine coverage changed")
                            val deadline=SystemClock.elapsedRealtime()+180_000L
                            for(i in 0 until plan.readerSpineCount){
                                active(stop);val name=plan.spineMember(i)
                                val title=reader.chapterTitle(i)
                                if(reader.chapterMember(i)!=name||NexusTranslationQueue.hasCjk(title))
                                    throw Incomplete("English EPUB reading order or navigation changed")
                                val bytes=reader.chapterBytes(i)
                                val proof=JSONObject().put("member",name).put("title",title).put("bytes",bytes)
                                if(stage.reader(i,proof))continue
                                if(SystemClock.elapsedRealtime()>=deadline)throw Pending("English EPUB Reader verification will resume at its next chapter")
                                if(bytes<=2L*1024*1024)markup(reader.chapter(i).getString("html"),name,"en",null,stop)
                                else reader.chapterStream(i).use{streamedEnglish(it,name,stop)}
                                stage.rememberReader(i,proof)
                            }
                        }
                    }
                    val result=if(changed){
                        val revision=POLICY+":written-disk/1:"+sourceSha+":"+terms.policy+":"+latinRevision
                        NexusEpubZipWriter(work,archiveSha,revision,roster.fileCount(),plan.count,stop).use{writer->
                            try{
                                if(!writer.hasFirst)writer.first()
                                val deadline=SystemClock.elapsedRealtime()+180_000L
                                while(writer.cursor<roster.fileCount()){
                                    active(stop)
                                    if(SystemClock.elapsedRealtime()>=deadline){writer.park();throw Pending("English EPUB archive assembly will resume at its next member")}
                                    val entry=roster.file(writer.cursor);val name=entry.originalPath()
                                    if(name=="mimetype"){writer.skipMimetype(entry);continue}
                                    val proof=plan.proof(entry.ordinal())
                                    if(proof?.getBoolean("changed")==true){
                                        val index=checkNotNull(plan.partForArchive(entry.ordinal()))
                                        val id=NexusTranslationCheckpoint.Identity(sourceSha,POLICY+":"+terms.policy,index,name)
                                        writer.translated(entry,NexusTranslationCheckpoint.extent(work,id)){out->NexusTranslationCheckpoint.copy(work,id,out,stop)}
                                    }else{
                                        val sha=proof?.getString("sourceSha256")?:archive.proveOne(entry){stop()}
                                        writer.source(entry,sha){out->archive.copyPackedForReadback(entry,out){stop()}}
                                    }
                                }
                                writer.finish()
                            }catch(e:NexusTranslationCheckpoint.Invalid){writer.discard();throw Pending("An English EPUB markup checkpoint must be recovered")}
                            try{
                                proofStage(writer.file).use{stage->
                                    NexusZipExtraction.openPaged(c,writer.file){stop()}.use{readback->
                                        if(readback.roster.fileCount()!=roster.fileCount())throw Incomplete("The English EPUB member inventory differs from the original")
                                        val first=readback.roster.file(0)
                                        if(first.originalPath()!="mimetype"||first.method()!=ZipEntry.STORED||first.length()!=mime.length())
                                            throw Incomplete("The reopened English EPUB mimetype changed")
                                        val deadline=SystemClock.elapsedRealtime()+180_000L
                                        writer.proofs().use{proofs->
                                            for(i in 0 until readback.roster.fileCount()){
                                                active(stop)
                                                val emitted=readback.roster.file(i);val name=emitted.originalPath()
                                                val original=roster.find(name)?:throw Incomplete("Unexpected English EPUB reading member")
                                                val proof=plan.proof(original.ordinal())
                                                val row=when{
                                                    name=="mimetype"->map(name,mimeSha,original.length(),name,mimeSha,emitted.length())
                                                    proof?.getBoolean("changed")==true->checkNotNull(proof)
                                                    else->{
                                                        val expected=proofs.sha(original)
                                                        if(emitted.length()!=original.length()||emitted.crc()!=original.crc()||
                                                            emitted.method()!=original.method()||emitted.packed()!=original.packed())
                                                            throw Incomplete("An independently reopened English EPUB resource changed")
                                                        if(proof!=null&&(proof.getString("sourceSha256")!=expected||proof.getString("outputSha256")!=expected))
                                                            throw Incomplete("The retained EPUB resource proof differs from assembly")
                                                        proof?:map(name,expected,original.length(),name,expected,emitted.length())
                                                    }
                                                }
                                                if(row.getString("sourcePath")!=name||row.getString("outputPath")!=name||
                                                    row.getLong("sourceBytes")!=original.length()||row.getLong("outputBytes")!=emitted.length())
                                                    throw Incomplete("The reopened EPUB member differs from the independently prepared output")
                                                if(proof?.getBoolean("changed")==true){
                                                    val index=checkNotNull(plan.partForArchive(original.ordinal()))
                                                    NexusTranslationCheckpoint.verifyDecodedProof(work,NexusTranslationCheckpoint.Identity(sourceSha,POLICY+":"+terms.policy,index,name),
                                                        emitted.length(),row.getString("outputSha256"))
                                                }
                                                // The retained receipt is tied to the entire exact
                                                // output bytes and current source/terms. Compare
                                                // every expected row and source proof chain again;
                                                // do not repeat an already observed decompression.
                                                if(stage.member(i)?.let{p.canonical(it)==p.canonical(row)}==true)continue
                                                if(SystemClock.elapsedRealtime()>=deadline)throw Pending("English EPUB member verification will resume at its next original")
                                                if(readback.proveOne(emitted){stop()}!=row.getString("outputSha256"))
                                                    throw Incomplete("The independently reopened EPUB member digest changed")
                                                stage.rememberMember(i,row)
                                            }
                                            proofs.finish()
                                        }
                                    }
                                    verifyReader(writer.file,stage)
                                    mapIndex=stage.seal()
                                }
                            }catch(e:InterruptedIOException){throw e}
                            catch(e:InterruptedException){throw e}
                            catch(e:NexusTranslationCheckpoint.Invalid){writer.discard();throw Pending("An English EPUB markup checkpoint must be recovered")}
                            catch(e:Exception){writer.discard();throw e}
                            writer.promote(output)
                        }
                    }else{
                        proofStage(source).use{stage->
                            val deadline=SystemClock.elapsedRealtime()+180_000L
                            for(i in 0 until roster.fileCount()){
                                active(stop);val entry=roster.file(i);val name=entry.originalPath()
                                val prior=stage.member(i);val prepared=plan.proof(i)
                                if(prior!=null&&prior.getString("sourcePath")==name&&prior.getString("outputPath")==name&&
                                    prior.getLong("sourceBytes")==entry.length()&&prior.getLong("outputBytes")==entry.length()&&
                                    !prior.getBoolean("changed")&&(prepared==null||p.canonical(prepared)==p.canonical(prior)))continue
                                if(SystemClock.elapsedRealtime()>=deadline)throw Pending("English source member verification will resume at its next original")
                                val sha=archive.proveOne(entry){stop()}
                                val row=prepared?:map(name,sha,entry.length(),name,sha,entry.length())
                                if(row.getLong("sourceBytes")!=entry.length()||row.getString("sourceSha256")!=sha||row.getBoolean("changed"))
                                    throw Incomplete("An exact English source member changed")
                                stage.rememberMember(i,row)
                            }
                            verifyReader(source,stage);mapIndex=stage.seal()
                        }
                        source
                    }
                    if(archiveSha!=sourceSha&&hash(source,stop)!=archiveSha)
                        throw Incomplete("The exact canonical source projection changed during English edition construction")
                    return Edition(result,plan.readerSpineCount,JSONArray(),passages.models,passages.languages,passages.comparisons,
                        passages.translations,changed,languageAuthority=passages.languageReceipt(),mapIndex=checkNotNull(mapIndex))
                }
            }
        }
    }
    private fun ocrCoverage(result:NexusBookOcr.Result,w:Int,h:Int){
        if(result.sourceWidth<=0||result.sourceHeight<=0||result.boxesDetected!=result.regions.size||
            result.linesRecognized!=result.regions.size||result.regions.any{it.confidence<0.85||unreadable(it.text)}||
            kotlin.math.abs(result.sourceWidth.toLong()*h-result.sourceHeight.toLong()*w)>maxOf(w,h,result.sourceWidth,result.sourceHeight))
            throw Incomplete("Actual page OCR coverage or native page geometry is unresolved")
    }
    /** A wordless illustrated edition, or one containing only observed
     * lettering outside dialogue under the existing geometry policy, does
     * not need an invented English sentence. This is visual neutrality,
     * not a positive claim that source wording was English or semantic
     * OCR recall is complete. */
    internal fun visualNeutralPage(result:NexusBookOcr.Result,receipt:JSONObject?,w:Int,h:Int):JSONObject?{
        ocrCoverage(result,w,h)
        if(result.modelId.isBlank()||result.modelVersion.isBlank())return null
        val kind=if(result.regions.isEmpty()&&result.text.isBlank())"no-observed-lettering" else {
            if(receipt==null||receipt.optJSONArray("replaced")?.length()!=0||receipt.optJSONArray("unresolved")?.length()!=0||
                !NexusComicDialogue.permitsAutomatic(receipt))return null
            val rows=receipt.optJSONObject("source_layout")?.optJSONArray("untouched")?:return null
            if(rows.length()!=result.regions.size)return null
            val seen=hashSetOf<Int>()
            fun literal(value:String)=java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFKC)
            for(region in result.regions){
                val x=(region.x+region.width/2)*w;val y=(region.y+region.height/2)*h
                val match=(0 until rows.length()).filter{i->
                    val row=rows.getJSONObject(i);val rect=row.getJSONArray("rect")
                    row.optBoolean("outside_dialogue")&&literal(row.getString("source"))==literal(region.text)&&
                        x>=rect.getInt(0)&&x<rect.getInt(2)&&y>=rect.getInt(1)&&y<rect.getInt(3)
                }.singleOrNull()?:return null
                if(!seen.add(match))return null
            }
            "only-observed-outside-dialogue"
        }
        return JSONObject().put("schema","nexus.visual-neutral-page/1").put("kind",kind)
            .put("detected",result.boxesDetected).put("recognized",result.linesRecognized)
            .put("ocrModel",result.modelId).put("ocrVersion",result.modelVersion)
            .put("allLetterRecallIndependentlyProven",false)
    }
    internal fun visualNeutralReading(authority:JSONObject,maps:JSONArray?,units:Int):Boolean{
        val actual=maps?:return false
        if(!authority.optBoolean("visualReadingNeutral")||authority.optString("visualPolicy")!="visual-neutral-no-observed-dialogue/1"||
            authority.optInt("visualNeutralPages")!=units||units<=0||actual.length()!=units)return false
        for(i in 0 until units){
            val row=actual.optJSONObject(i)?:return false
            val neutral=row.optJSONObject("visualNeutralEvidence")?:return false
            val kind=neutral.optString("kind");val seen=neutral.optInt("recognized",-1)
            if(neutral.optString("schema")!="nexus.visual-neutral-page/1"||kind !in setOf("no-observed-lettering","only-observed-outside-dialogue")||
                seen<0||neutral.optInt("detected",-1)!=seen||(kind=="no-observed-lettering")!=(seen==0)||
                neutral.optString("ocrModel").isBlank()||neutral.optString("ocrVersion").isBlank()||
                row.optString("sourceSha256")!=row.optString("outputSha256")||!row.optString("sourceSha256").matches(Regex("[0-9a-f]{64}"))||
                row.optLong("sourceBytes",-1)<=0||row.optLong("sourceBytes")!=row.optLong("outputBytes")||
                row.optInt("letteringRegions",-1)!=0||row.optInt("outsideArtworkChanges",-1)!=0)return false
        }
        return true
    }
    internal fun letteringReadback(result:NexusBookOcr.Result,receipt:JSONObject,w:Int,h:Int){
        ocrCoverage(result,w,h)
        val retained=receipt.optJSONObject("source_layout")?.optJSONArray("untouched")
        for(region in result.regions.filter{NexusTranslationQueue.hasCjk(it.text)||foreignLetterRun(it.text)}){
            val x=(region.x+region.width/2)*w;val y=(region.y+region.height/2)*h
            val matched=retained?.let{data->(0 until data.length()).map{data.getJSONObject(it)}.singleOrNull{row->
                val box=row.getJSONArray("rect")
                row.optBoolean("outside_dialogue")&&x>=box.getInt(0)&&x<box.getInt(2)&&y>=box.getInt(1)&&y<box.getInt(3)&&
                    java.text.Normalizer.normalize(row.getString("source"),java.text.Normalizer.Form.NFKC)==
                    java.text.Normalizer.normalize(region.text,java.text.Normalizer.Form.NFKC)
            }}
            if(matched==null)throw Incomplete("Original-language dialogue or unbound lettering remains on the reopened page")
        }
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
    private fun comic(c:Context,source:File,work:File,sourceSha:String,declared:String?,terms:NexusLoreStore.Snapshot,stop:()->Boolean,
                      actualArchiveSha:String?=null,history:NexusMixedComicAuthority.Snapshot?=null):Edition{
        val files=NexusZipExtraction.open(source){stop()}.use{it.plan.files};val indexed=files.associateBy{it.originalPath}
        val pages=BookArchive(c,Uri.fromFile(source),false).use{reader->List(reader.imageCount()){reader.imageName(it)}}
        if(pages.isEmpty()||pages.distinct().size!=pages.size||pages.any{it !in indexed})throw Incomplete("Illustrated book has no verified complete page order")
        NexusComicResources.readingDirectory(c,pages.size)
        if(history!=null&&(!history.rebindable||history.lastPage>=pages.size))throw Incomplete("Historical illustrated corrections do not cover the current exact page inventory")
        val proofs=ArrayList<JSONObject>();var changed=false;var hasEnglish=false
        val out=File(work,"english.zip")
        val ocrModels=linkedSetOf<String>()
        Passages(c,work,sourceSha,terms,stop).use{passages->
            var begunNewPage=false
            ZipFile(source).use{zip->
                for((i,path) in pages.withIndex()){
                    active(stop)
                    val entry=indexed.getValue(path);val sha=memberHash(zip,entry,stop)
                    val saved=File(work,"page-$i.receipt")
                    val rendered=File(work,"page-$i.png")
                    val retrieved=load(saved)?.takeIf{row->
                        row.optString("policy")==POLICY&&row.optString("source")==sourceSha&&row.optString("sourceSha256")==sha&&
                            row.optString("terms")==terms.policy&&row.optString("sourcePath")==path&&row.optLong("sourceBytes")==entry.length&&
                            row.optInt("page",-1)==i&&row.optBoolean("complete")&&row.has("reading")&&
                            (history==null||row.optString("historicalDigest")==history.digest&&row.has("historicalWordings")&&row.has("historicalOrders"))&&
                            (row.optBoolean("hasEnglish")||row.has("visualNeutralEvidence"))&&
                            row.optString("letteringPolicy")==NexusComicEdition.LETTERING_POLICY&&
                            row.optString("languageAuthorityPolicy")==NexusEnglishAuthority.POLICY&&
                            row.optString("nativeLatinModelRevision")==passages.authority.verifier?.revision.orEmpty()&&
                            (!row.optBoolean("changed")||row.optString("dialogueMethod")==NexusComicDialogue.METHOD)&&
                            (!row.optBoolean("changed")||rendered.isFile&&rendered.length()==row.optLong("outputBytes")&&hash(rendered,stop)==row.optString("outputSha256"))
                    }
                    val row=if(retrieved!=null){
                        passages.restore(retrieved.getJSONObject("context"),retrieved.getJSONObject("stats"));retrieved
                    }else{
                        if(!begunNewPage){passages.renewAfterRetainedPrefix();begunNewPage=true}
                        passages.yieldIfNeeded();ready(c,stop)
                        val raw=zip.getEntry(path)?:throw Incomplete("Missing exact comic page")
                        val bitmap=NexusRasterEdition.raster(c,true){zip.getInputStream(raw)}
                        try {
                            val historical=history?.let{NexusMixedComicAuthority.page(c,sourceSha,i,it,bitmap,stop)}
                            val ocr=zip.getInputStream(raw).use{NexusBookOcr.recognize(c,it,declared?.takeIf{l->l!="en"})}
                            ocrCoverage(ocr,bitmap.width,bitmap.height)
                            val foreign=ocr.regions.filter{NexusTranslationQueue.hasCjk(it.text)}
                            if(ocr.regions.any{!NexusTranslationQueue.hasCjk(it.text)&&foreignLetterRun(it.text)})
                                throw Incomplete("A readable illustrated page contains unsupported-language lettering")
                            val before=passages.translations;val beforeComparison=passages.comparisons
                            val beforeNative=passages.nativeTargets;val beforeApproved=passages.approvedTranslations
                            val beforeAuthority=passages.authority.counts
                            val latinRegions=ocr.regions.filter{!NexusTranslationQueue.hasCjk(it.text)&&latin(it.text)}
                            for(region in latinRegions){
                                val adjacent=latinRegions.any{other->other!==region&&
                                    minOf(region.y+region.height,other.y+other.height)-maxOf(region.y,other.y)>=0.5*minOf(region.height,other.height)&&
                                    maxOf(region.x,other.x)-minOf(region.x+region.width,other.x+other.width)<=1.5*maxOf(region.height,other.height)}
                                passages.preserve(region.text,null,declared,isolatedAtom=!adjacent)
                            }
                            var outputSha=sha;var outputBytes=entry.length
                            var lettering=0;var outputModel="";var reading:JSONObject?=null;var dialogueMethod=""
                            var neutralEvidence:JSONObject?=null
                            var historicalWordings=0;var historicalOrders=0
                            if(foreign.isNotEmpty()){
                                val observed=foreign.mapNotNull{NexusTranslationQueue.scriptEvidence(it.text).language}.toSet()
                                val mixed=declared=="mul"||observed.size>1||foreign.any{NexusTranslationQueue.scriptEvidence(it.text).mixed}
                                val lang=if(mixed)"zh" else declared?.takeIf{it in supported}?:observed.singleOrNull()?:"zh"
                                var occurrence=0;var priorLanguage:String?=null
                                val sourcePlans=hashMapOf<String,List<NexusMixedReadablePassages.Span>?>()
                                fun mixedPlan(literal:String):List<NexusMixedReadablePassages.Span>?{
                                    if(sourcePlans.containsKey(literal))return sourcePlans[literal]
                                    return passages.languagePlan(literal,null,"mul",if(mixed)"mul" else declared).also{sourcePlans[literal]=it}
                                }
                                fun localLanguage(literal:String):String{
                                    val exact=NexusTranslationQueue.scriptEvidence(literal)
                                    if(exact.mixed){
                                        if(mixedPlan(literal)==null)
                                            throw Incomplete("One speech bubble has unresolved mixed script")
                                        return "mul"
                                    }
                                    return sourceLanguage(literal,exact.language,if(mixed)"mul" else declared)
                                }
                                val (image,receipt)=NexusComicEdition.render(bitmap,ocr,lang,{literal->
                                    passages.reset()
                                    val local=localLanguage(literal);priorLanguage=local
                                    passages.translateReading(literal,null,local,"comic:$i:"+(occurrence++),sourceAttestation=local).replace('\r',' ').replace('\n',' ').trim()
                                },stop,contextual={literal,prior,following,leading->
                                    val local=localLanguage(literal)
                                    if(priorLanguage!=null&&priorLanguage!=local||prior==null&&!leading)passages.reset()
                                    priorLanguage=local
                                    val next=following?.takeIf{local!="mul"&&runCatching{localLanguage(it)==local}.getOrDefault(false)}
                                    passages.translateReading(literal,null,local,"comic:$i:"+(occurrence++),next,sourceAttestation=local).replace('\r',' ').replace('\n',' ').trim()
                                },allowMixedLanguages=mixed,mixedPlan=::mixedPlan,historical=historical?.let{page->{current:List<NexusComicHistoricalCorrespondence.Region>->page.bind(current)}},
                                    historicalWording={literal,english->
                                        val local=runCatching{localLanguage(literal)}.getOrNull()
                                        priorLanguage=local
                                        passages.approvedHistory(literal,english,"comic:$i:"+(occurrence++),local)
                                    }){_,_->null}
                                try{
                                    if(receipt.getJSONArray("unresolved").length()!=0)
                                        throw Incomplete("Comic page ${i+1} still has unresolved source lettering or artwork overlap")
                                    if(!NexusComicDialogue.permitsAutomatic(receipt))
                                        throw Incomplete("Comic page ${i+1} has competing source dialogue orders; automatic release held")
                                    dialogueMethod=NexusComicDialogue.METHOD
                                    if(historical!=null){
                                        historicalWordings=receipt.getInt("historicalWordings");historicalOrders=receipt.getInt("historicalOrders")
                                        check(historicalWordings==historical.edits.size&&historicalOrders==historical.orders.size)
                                    }
                                    val layout=receipt.getJSONObject("source_layout")
                                    val actual=receipt.getJSONObject("dialogue_order").getJSONArray("keys")
                                    val full=layout.getJSONArray("keys")
                                    if(layout.optInt("ambiguous_sections",-1)!=0||
                                        full.length()==0||actual.length()==0||
                                        full.getString(full.length()-1)!=actual.getString(actual.length()-1))passages.reset()
                                    val regions=NexusComicReviewPolicy.entries(receipt)
                                    if(regions.any{!it.replaced||!NexusComicReviewPolicy.validWording(it.english)})
                                        throw Incomplete("Comic page ${i+1} retains incomplete lettering evidence")
                                    if(regions.isEmpty()){
                                        // A page containing only external signs or
                                        // sound effects is intentionally unchanged.
                                        // Reuse exact original member bytes.
                                        reading=NexusCertifiedComicText.capture(ocr,receipt,bitmap.width,bitmap.height,lang,sha,entry.length,stop)
                                        neutralEvidence=visualNeutralPage(ocr,receipt,bitmap.width,bitmap.height)
                                    }else{
                                        NexusComicEdition.png(image,rendered,minOf(NexusComicResources.PAGE_BYTES,NexusPhoneBudget.spendable(work)),stop)
                                        val planned=NexusComicOutputProof.planned(image,stop)
                                        image.recycle()
                                        val pixels=NexusComicOutputProof.verify(bitmap,rendered,receipt,planned,stop)
                                        if(pixels.getInt("outside_changes")!=0)throw Incomplete("Comic page artwork changed outside the admitted lettering areas")
                                        val readback=rendered.inputStream().use{NexusBookOcr.recognize(c,it,if(mixed)"mul" else lang)}
                                        letteringReadback(readback,receipt,bitmap.width,bitmap.height)
                                        outputModel=readback.modelId+":"+readback.modelVersion;lettering=regions.size
                                        outputSha=hash(rendered,stop);outputBytes=rendered.length()
                                        reading=NexusCertifiedComicText.capture(readback,receipt,bitmap.width,bitmap.height,lang,outputSha,outputBytes,stop)
                                    }
                                }finally{if(!image.isRecycled)image.recycle()}
                            }else{
                                if(historical!=null&&(historical.edits.isNotEmpty()||historical.orders.isNotEmpty()))
                                    throw Incomplete("Historical illustrated dialogue is absent from the current source OCR")
                                if(ocr.regions.any{latin(it.text)})passages.reset()
                                reading=NexusCertifiedComicText.capture(ocr,null,bitmap.width,bitmap.height,declared,outputSha,outputBytes,stop)
                                neutralEvidence=visualNeutralPage(ocr,null,bitmap.width,bitmap.height)
                            }
                            JSONObject().put("policy",POLICY).put("source",sourceSha).put("terms",terms.policy)
                                .put("page",i).put("sourcePath",path).put("sourceSha256",sha).put("sourceBytes",entry.length)
                                .put("outputSha256",outputSha).put("outputBytes",outputBytes).put("changed",lettering>0)
                                .put("width",bitmap.width).put("height",bitmap.height).put("complete",true)
                                .put("letteringRegions",lettering).put("letteringPolicy",NexusComicEdition.LETTERING_POLICY).put("dialogueMethod",dialogueMethod).put("detected",ocr.boxesDetected).put("ocrModel",ocr.modelId+":"+ocr.modelVersion)
                                .put("outputOcrModel",outputModel).put("hasEnglish",lettering>0||ocr.regions.any{latin(it.text)})
                                .put("reading",reading?:JSONObject.NULL)
                                .put("visualNeutralEvidence",neutralEvidence?:JSONObject.NULL)
                                .put("languageAuthorityPolicy",NexusEnglishAuthority.POLICY)
                                .put("nativeLatinModelRevision",passages.authority.verifier?.revision.orEmpty())
                                .put("stats",passages.stats(before,beforeComparison,beforeNative,beforeApproved,beforeAuthority))
                                .put("context",passages.contextState()).apply{history?.let{
                                    put("historicalDigest",it.digest).put("historicalWordings",historicalWordings).put("historicalOrders",historicalOrders)
                                }}.also{save(saved,it)}
                        }finally{bitmap.recycle()}
                    }
                    proofs+=row
                    changed=changed||row.getBoolean("changed");hasEnglish=hasEnglish||row.getBoolean("hasEnglish")
                    ocrModels+=row.getString("ocrModel");row.getString("outputOcrModel").takeIf(String::isNotBlank)?.let(ocrModels::add)
                }
                val languageProof=passages.languageReceipt()
                if(history!=null){
                    val wordings=proofs.sumOf{it.getLong("historicalWordings")};val orders=proofs.sumOf{it.getLong("historicalOrders")}
                    if(wordings!=history.wordings||orders!=history.orders)throw Incomplete("Not every historic illustrated decision was recovered in the current complete edition")
                    languageProof.put("historicalWordings",wordings).put("historicalOrders",orders)
                }
                if(proofs.all{it.optJSONObject("visualNeutralEvidence")!=null})
                    languageProof.put("visualReadingNeutral",true).put("visualNeutralPages",proofs.size)
                        .put("visualPolicy","visual-neutral-no-observed-dialogue/1")
                if((!hasEnglish||!languageProof.optBoolean("qualifiedSourceOrTargetAuthority"))&&!languageProof.optBoolean("visualReadingNeutral"))
                    throw Incomplete("No supported complete English lettering edition could be established from the observed pages")
                // Prefer the original exact page names when their actual
                // Reader order agrees. Persist an observed fallback decision
                // so an interrupted retry never rebuilds a rejected ordering.
                fun extension(i:Int)=if(proofs[i].getBoolean("changed"))"png"else pages[i].substringAfterLast('.').lowercase(Locale.ROOT)
                val preferred=pages.mapIndexed{i,path->if(proofs[i].getBoolean("changed"))path.substringBeforeLast('.')+".png"else path}
                fun ordinalNames()=pages.indices.map{i->"page-"+(i+1).toString().padStart(12,'0')+"."+extension(i)}
                val needPackage=changed||files.size!=pages.size
                var names=if(preferred.distinct().size==preferred.size)preferred else ordinalNames()
                fun member(i:Int):GeneratedMember{
                    val row=proofs[i];val name=names[i]
                    return GeneratedMember(name,row.getLong("outputBytes"),row.getString("outputSha256")){dest->
                        if(row.getBoolean("changed")){
                            File(work,"page-$i.png").inputStream().use{input->
                                val bytes=ByteArray(65536)
                                while(true){active(stop);val n=input.read(bytes);if(n<0)break;if(n==0)throw IOException("Lettered page made no progress");dest.write(bytes,0,n)}
                            }
                        }else{
                            val actual=memberHash(zip,indexed.getValue(pages[i]),stop){buf,n->dest.write(buf,0,n)}
                            if(actual!=row.getString("outputSha256"))throw Incomplete("A certified original page changed during assembly")
                        }
                    }
                }
                val planBeforeFallback=generatedPlan(pages.size,::member,stop)
                val fallback=File(work,"comic-assembly-order.json")
                var ordinal=names!=preferred
                if(needPackage&&load(fallback)?.let{it.optString("source")==sourceSha&&
                        it.optString("terms")==terms.policy&&it.optString("plan")==planBeforeFallback&&it.optBoolean("ordinal")}==true){
                    names=ordinalNames();ordinal=true
                }
                fun readerOrder(result:File):Boolean=BookArchive(c,Uri.fromFile(result),false).use{reader->
                    if(reader.imageCount()!=pages.size)return@use false
                    for(i in pages.indices){active(stop);if(reader.imageName(i)!=names[i])return@use false}
                    true
                }
                val inputArchiveSha=actualArchiveSha?:NexusPrivateResumableHash.measure(source,File(work,"comic-input-sha.json"),
                    "reading-comic-input:"+sourceSha,stop).sha
                fun verify(result:File,revision:String,writer:NexusEpubZipWriter?,ordered:Boolean=writer!=null):NexusPrivateResumableHash.Measurement=
                    verifyGeneratedReading(c,work,sourceSha,inputArchiveSha,terms.policy,revision,result,pages.size,pages.size,::member,writer,stop,
                        requirePhysicalOrder=ordered){stage,deadline->
                        BookArchive(c,Uri.fromFile(result),false).use{reader->
                            if(reader.imageCount()!=pages.size)throw Incomplete("The English ZIP page count changed")
                            for(i in pages.indices){
                                active(stop);val expected=member(i)
                                if(reader.imageName(i)!=expected.name)throw Incomplete("The English ZIP page sequence changed")
                                val proof=JSONObject().put("member",expected.name).put("title","").put("bytes",expected.bytes)
                                if(stage.reader(i,proof))continue
                                if(SystemClock.elapsedRealtime()>=deadline)throw Pending("Comic Reader verification will resume at its next page")
                                stage.rememberReader(i,proof)
                            }
                        }
                    }
                val result:File
                var verifiedOutput:NexusPrivateResumableHash.Measurement?=null
                if(needPackage){
                    while(true){
                        active(stop)
                        val revision=POLICY+":comic-generated-zip64/1:"+terms.policy+":"+generatedPlan(pages.size,::member,stop)
                        var retryOrder=false
                        // A prior wake may have promoted an already verified
                        // output before the reading certificate was sealed.
                        // Reopen that exact candidate, never reconstruct it
                        // merely because the writer journal was removed.
                        if(out.isFile){
                            val recovered=try{
                                if(readerOrder(out))verify(out,revision,null,ordered=true)else null
                            }catch(e:InterruptedIOException){throw e}
                            catch(e:InterruptedException){throw e}
                            catch(_:Exception){active(stop);null}
                            if(recovered!=null){verifiedOutput=recovered;break}
                        }
                        assembleGenerated(work,sourceSha,revision,pages.size,::member,stop).use{writer->
                            try{
                                if(!readerOrder(writer.file)){
                                    if(ordinal)throw Incomplete("The ordered English ZIP cannot reopen in its exact page sequence")
                                    save(fallback,JSONObject().put("source",sourceSha).put("terms",terms.policy)
                                        .put("plan",planBeforeFallback).put("ordinal",true).put("reason","actual Native Reader reordered original page names"))
                                    writer.discard();names=ordinalNames();ordinal=true;retryOrder=true
                                }else{
                                    val measured=verify(writer.file,revision,writer)
                                    measured.requireCurrent()
                                    writer.promote(out)
                                    verifiedOutput=NexusPrivateResumableHash.rebindPromotion(measured,out,
                                        File(work,"certified-output-sha.json"),"reading-certified:"+sourceSha+":"+terms.policy,stop)
                                }
                            }catch(e:InterruptedIOException){throw e}
                            catch(e:InterruptedException){throw e}
                            catch(e:Exception){writer.discard();throw e}
                        }
                        if(!retryOrder)break
                    }
                    result=out
                }else{
                    if(!readerOrder(source))throw Incomplete("The original English ZIP page sequence changed")
                    verifiedOutput=verify(source,POLICY+":comic-original-readback/1:"+terms.policy+":"+generatedPlan(pages.size,::member,stop),null)
                    result=source
                }
                // A legacy-compatible complete inline source map is still
                // the publication/certified comic-text contract. Actual
                // member bytes were independently checked above.
                val maps=JSONArray()
                for(i in pages.indices){
                    active(stop);val row=proofs[i]
                    maps.put(map(pages[i],row.getString("sourceSha256"),row.getLong("sourceBytes"),names[i],
                        row.getString("outputSha256"),row.getLong("outputBytes")).put("width",row.getInt("width"))
                        .put("height",row.getInt("height")).put("letteringRegions",row.getInt("letteringRegions")).put("outsideArtworkChanges",0)
                        .put("visualNeutralEvidence",row.optJSONObject("visualNeutralEvidence")?:JSONObject.NULL))
                }
                return Edition(result,pages.size,maps,passages.models+ocrModels,passages.languages,passages.comparisons,passages.translations,needPackage,languageAuthority=languageProof,verifiedOutput=checkNotNull(verifiedOutput))
            }
        }
    }


    private fun xml(value:String)=value.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
        .replace("\"","&quot;").replace("'","&apos;")
    /** Stream UTF text in bounded, paragraph-oriented reading sections.
     * Logical sections are not asserted to be source-authored chapters.
     * Every scalar and line break is consumed, including the final one. */
    private fun textReader(source:File):java.io.Reader{
        val raw=java.io.PushbackInputStream(source.inputStream().buffered(),3)
        val head=ByteArray(3);var n=0
        while(n<head.size){val k=raw.read(head,n,head.size-n);if(k<0)break;n+=k}
        val (charset,skip)=when{
            n>=3&&head[0]==0xef.toByte()&&head[1]==0xbb.toByte()&&head[2]==0xbf.toByte()->Charsets.UTF_8 to 3
            n>=2&&head[0]==0xff.toByte()&&head[1]==0xfe.toByte()->Charsets.UTF_16LE to 2
            n>=2&&head[0]==0xfe.toByte()&&head[1]==0xff.toByte()->Charsets.UTF_16BE to 2
            else->Charsets.UTF_8 to 0
        }
        if(n>skip)raw.unread(head,skip,n-skip)
        return java.io.InputStreamReader(raw,charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)).buffered()
    }
    private fun textSections(source:File,stop:()->Boolean,visit:(Int,String)->Unit){
        textReader(source).use{reader->
            val block=StringBuilder(64*1024);var section=0
            while(true){
                active(stop)
                val ch=reader.read();if(ch<0)break
                block.append(ch.toChar())
                val newline=ch=='\n'.code
                // The window is a processing unit, never an input limit.
                // Do not divide a UTF-16 surrogate pair or CRLF sequence.
                if(block.length>=32*1024&&newline ||
                    block.length>=64*1024&&!Character.isHighSurrogate(ch.toChar())&&ch!='\r'.code){
                    visit(section++,block.toString());block.setLength(0)
                }
            }
            if(block.isNotEmpty())visit(section,block.toString())
        }
    }
    /** Ordered generated-member plan. Only the current member is opened;
     * the full exact content roster binds the resumable ZIP64 journal. */
    private data class GeneratedMember(val name:String,val bytes:Long,val sha:String,val copy:(OutputStream)->Unit)
    private fun generatedPlan(total:Int,member:(Int)->GeneratedMember,stop:()->Boolean):String{
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        fun field(value:String){
            val raw=p.utf8(value);digest.update(java.nio.ByteBuffer.allocate(8).putLong(raw.size.toLong()).array());digest.update(raw)
        }
        field("nexus.generated-reading-roster/1");field(total.toString())
        for(i in 0 until total){
            active(stop);val row=member(i);field(i.toString());field(row.name);field(row.bytes.toString());field(row.sha)
        }
        return p.hex(digest.digest())
    }
    private fun generatedBytes(name:String,value:String):GeneratedMember{
        val bytes=p.utf8(value)
        return GeneratedMember(name,bytes.size.toLong(),p.digest(value)){it.write(bytes)}
    }
    private fun generatedFile(name:String,file:File,stop:()->Boolean):GeneratedMember{
        val length=file.length();val sha=hash(file,stop)
        return GeneratedMember(name,length,sha){out->file.inputStream().use{input->
            val buf=ByteArray(65536)
            while(true){active(stop);val n=input.read(buf);if(n<0)break;if(n==0)throw IOException("Generated member made no progress");out.write(buf,0,n)}
        }}
    }
    private fun assembleGenerated(work:File,sourceSha:String,revision:String,total:Int,
                                  member:(Int)->GeneratedMember,stop:()->Boolean):NexusEpubZipWriter{
        val writer=NexusEpubZipWriter(work,sourceSha,revision,total,total,stop,generated=true)
        try{
            val deadline=SystemClock.elapsedRealtime()+180_000L
            while(writer.cursor<total){
                active(stop)
                if(SystemClock.elapsedRealtime()>=deadline){writer.park();throw Pending("Reading archive assembly will resume at its next member")}
                val index=writer.cursor;val row=member(index)
                writer.generated(index,row.name,row.bytes,row.sha,row.copy)
            }
            writer.finish()
            return writer
        }catch(e:Throwable){writer.close();throw e}
    }
    /** Independent final member/Reader verification resumes only for the
     * identical whole output archive and exact ordered generated plan.
     * Legacy-compatible inline source maps remain separate; this private
     * progress index cannot itself publish or authorize any partial archive. */
    private fun verifyGeneratedReading(c:Context,work:File,sourceSha:String,archiveSha:String,terms:String,
                                       revision:String,result:File,total:Int,readerCount:Int,
                                       member:(Int)->GeneratedMember,writer:NexusEpubZipWriter?,stop:()->Boolean,
                                       requirePhysicalOrder:Boolean=writer!=null,
                                       inspect:(NexusZipExtraction.PagedSession,NexusZipExtraction.PagedEntry,String)->Unit={_,_,_->},
                                       reader:(NexusEnglishMemberProofs.Stage,Long)->Unit):NexusPrivateResumableHash.Measurement{
        val promoted=result.parentFile==work&&result.name in setOf("english.epub","english.zip")
        val measurement=NexusPrivateResumableHash.measure(result,
            File(work,if(promoted)"certified-output-sha.json"else "generated-output-sha.json"),
            if(promoted)"reading-certified:"+sourceSha+":"+terms else "reading-generated:"+revision,stop)
        val outputSha=measurement.sha
        NexusEnglishMemberProofs.Stage(c,work,sourceSha,archiveSha,outputSha,result.length(),terms,
            revision,total,readerCount,stop).use{stage->
            val deadline=SystemClock.elapsedRealtime()+180_000L
            NexusZipExtraction.openPaged(c,result){stop()}.use{archive->
                if(archive.roster.fileCount()!=total)throw Incomplete("Generated reading archive member inventory changed")
                fun checkAll(proofs:NexusEpubZipWriter.GeneratedProofs?){
                    for(i in 0 until total){
                        active(stop);val expected=member(i)
                        proofs?.member(i,expected.name,expected.bytes,expected.sha)
                        val entry=(if(requirePhysicalOrder)archive.roster.file(i) else archive.roster.find(expected.name))
                            ?:throw Incomplete("Original reading member missing")
                        if(entry.originalPath()!=expected.name||entry.length()!=expected.bytes)
                            throw Incomplete("Generated reading archive member order or bytes changed")
                        if(expected.name=="mimetype"&&(i!=0||entry.ordinal()!=0||entry.method()!=ZipEntry.STORED))
                            throw Incomplete("Generated EPUB mimetype is not the first stored member")
                        val row=map(expected.name,expected.sha,expected.bytes,expected.name,expected.sha,expected.bytes)
                        if(stage.member(i)?.let{p.canonical(it)==p.canonical(row)}==true)continue
                        if(SystemClock.elapsedRealtime()>=deadline)throw Pending("Reading archive verification will resume at its next member")
                        if(archive.proveOne(entry){stop()}!=expected.sha)
                            throw Incomplete("Independently reopened reading member differs from its sealed output")
                        inspect(archive,entry,expected.sha)
                        stage.rememberMember(i,row)
                    }
                    proofs?.finish()
                }
                if(writer!=null)writer.generatedProofs().use{checkAll(it)}else checkAll(null)
            }
            reader(stage,deadline)
            stage.completeDigest()
        }
        measurement.requireCurrent()
        return measurement
    }
    private fun plainText(c:Context,source:File,work:File,sourceSha:String,declared:String?,
                          terms:NexusLoreStore.Snapshot,stop:()->Boolean):Edition{
        val out=File(work,"english.epub");val maps=JSONArray()
        val title="Reading edition"
        val createdFile=File(work,"construction.json")
        val created=load(createdFile)?.optString("modified")?.takeIf{it.isNotBlank()}?:java.time.Instant.now().toString().also{
            save(createdFile,JSONObject().put("modified",it))
        }
        var latinSeen=false;var sections=0
        Passages(c,work,sourceSha,terms,stop).use{passages->
            var begunNew=false
            val allowedModels=supported.mapNotNull(NexusMarianEngine::expectedIdentity).toSet()
            textSections(source,stop){index,raw->
                if(unreadable(raw)||raw.any{it<' '&&it!='\n'&&it!='\r'&&it!='\t'})
                    throw Incomplete("The source document contains invalid reading characters")
                val path="EPUB/section-"+index+".xhtml"
                val identity=NexusTranslationCheckpoint.Identity(sourceSha,POLICY+":"+terms.policy,index,path)
                val rawSha=p.digest(raw);val rawBytes=p.utf8(raw).size.toLong()
                val checkpoint=File(work,"text-reading-section-"+index+".json")
                val binding=JSONObject().put("schema","nexus.text-reading-section/1").put("source",sourceSha)
                    .put("policy",POLICY).put("terms",terms.policy).put("index",index).put("literal",rawSha).put("bytes",rawBytes)
                    .put("declared",declared?:JSONObject.NULL).put("path",path)
                    .put("contextBefore",p.digest(p.canonical(passages.contextState())))
                    .put("authorityBefore",p.digest(p.canonical(passages.languageReceipt())))
                    .put("latinVerifier",passages.authority.verifier?.revision.orEmpty())
                fun retained():JSONObject?{
                    val row=load(checkpoint)?:return null
                    try{
                        if(p.canonical(row.getJSONObject("binding"))!=p.canonical(binding))return null
                        val proof=row.getJSONObject("map");val stats=row.getJSONObject("stats")
                        val models=stats.getJSONArray("models")
                        if((0 until models.length()).any{models.getString(it) !in allowedModels}||
                            stats.getLong("translations")<0||stats.getLong("comparisons")<0||
                            stats.getLong("nativeTargets")<0||stats.getLong("approvedTranslations")<0)return null
                        NexusEnglishAuthority.Counts.read(stats.getJSONObject("languageAuthority"))
                        if(proof.getString("sourcePath")!="text-section:"+index||proof.getString("sourceSha256")!=rawSha||
                            proof.getLong("sourceBytes")!=rawBytes||proof.getString("outputPath")!=path||
                            !proof.getString("outputSha256").matches(Regex("[0-9a-f]{64}"))||proof.getLong("outputBytes")<=0)return null
                        NexusTranslationCheckpoint.verifyDecodedProof(work,identity,proof.getLong("outputBytes"),proof.getString("outputSha256"))
                        if(!NexusTranslationCheckpoint.retained(work,identity,stop))return null
                        row.getBoolean("latin");row.getJSONObject("contextAfter")
                        return row
                    }catch(e:Exception){active(stop);return null}
                }
                val prior=retained()
                val row=if(prior!=null){
                    passages.restore(prior.getJSONObject("contextAfter"),prior.getJSONObject("stats"));prior
                }else{
                    // Replaying a large sealed prefix is recovery, not a
                    // new 180-second inference window. New source work must
                    // receive a full cooperative window after that prefix.
                    if(!begunNew){passages.renewAfterRetainedPrefix();begunNew=true}
                    passages.yieldIfNeeded()
                    val before=passages.translations;val beforeComparison=passages.comparisons
                    val beforeNative=passages.nativeTargets;val beforeApproved=passages.approvedTranslations
                    val beforeAuthority=passages.authority.counts
                    val result=buildString{
                        // Preserve every exact source separator.
                        var start=0
                        fun addPart(end:Int){
                            val part=raw.substring(start,end)
                            val address="txt:"+index+":"+start
                            val exact=passages.approvedReading(part,{sourceLanguage(part,null,declared)},address)
                            if(exact!=null)append(exact)
                            else if(NexusTranslationQueue.hasCjk(part)){
                                append(passages.translateReading(part,null,declared,address,sourceAttestation=declared))
                            }else{
                                if(foreignLetterRun(part))throw Incomplete("Unsupported original-language text remains in the written source")
                                passages.preserve(part,null,declared,isolatedAtom=true)
                                if(latin(part))passages.reset()
                                append(part)
                            }
                        }
                        for(i in raw.indices)if(raw[i]=='\n'||raw[i]=='\r'){
                            addPart(i);append(raw[i]);start=i+1
                        }
                        addPart(raw.length)
                    }
                    if(NexusTranslationQueue.hasCjk(result)||unreadable(result)||foreignLetterRun(result))
                        throw Incomplete("A text section retains unresolved source-language wording")
                    val html="<?xml version=\"1.0\" encoding=\"UTF-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xml:lang=\"en\"><head><title>Section "+(index+1)+"</title></head><body><pre style=\"white-space:pre-wrap;overflow-wrap:anywhere;\">"+xml(result)+"</pre></body></html>"
                    NexusTranslationCheckpoint.write(work,identity,html)
                    val proof=map("text-section:"+index,rawSha,rawBytes,path,p.digest(html),p.utf8(html).size.toLong())
                    JSONObject().put("binding",binding).put("map",proof).put("latin",latin(result))
                        .put("contextAfter",passages.contextState())
                        .put("stats",passages.stats(before,beforeComparison,beforeNative,beforeApproved,beforeAuthority))
                        .also{save(checkpoint,it)}
                }
                latinSeen=latinSeen||row.getBoolean("latin");maps.put(JSONObject(row.getJSONObject("map").toString()).put("latin",row.getBoolean("latin")));sections=Math.incrementExact(sections)
            }
            if(!latinSeen||sections==0)throw Incomplete("No readable English text was independently observed")
            if(!passages.languageReceipt().optBoolean("qualifiedSourceOrTargetAuthority"))
                throw Incomplete("A source of unknown language cannot be presumed an English edition")
            // The actual large manifest/navigation are separately streamed
            // and sealed before the ZIP writer; no giant metadata string.
            fun metadata(name:String,emit:(Writer)->Unit):File{
                val file=File(work,name);val atomic=android.util.AtomicFile(file)
                val raw=atomic.startWrite()
                try{
                    val guarded=object:FilterOutputStream(raw){
                        var remaining=NexusPhoneBudget.spendable(work)
                        override fun write(bytes:ByteArray,offset:Int,count:Int){active(stop);if(count>remaining)throw Pending("Waiting for private English navigation storage");raw.write(bytes,offset,count);remaining-=count}
                        override fun write(value:Int)=write(byteArrayOf(value.toByte()),0,1)
                    }
                    val output=OutputStreamWriter(guarded,Charsets.UTF_8).buffered();emit(output);output.flush()
                    atomic.finishWrite(raw)
                }catch(e:Throwable){atomic.failWrite(raw);throw e}
                return file
            }
            val packageFile=metadata("plain-reading-package.opf"){w->
                w.write("<?xml version=\"1.0\"?><package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"id\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:identifier id=\"id\">urn:sha256:"+sourceSha+"</dc:identifier><dc:title>"+xml(title)+"</dc:title><dc:language>en</dc:language><meta property=\"dcterms:modified\">"+xml(created)+"</meta></metadata><manifest><item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>")
                for(i in 0 until sections){active(stop);w.write("<item id=\"s"+i+"\" href=\"section-"+i+".xhtml\" media-type=\"application/xhtml+xml\"/>")}
                w.write("</manifest><spine>")
                for(i in 0 until sections){active(stop);w.write("<itemref idref=\"s"+i+"\"/>")}
                w.write("</spine></package>")
            }
            val navFile=metadata("plain-reading-nav.xhtml"){w->
                w.write("<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><head><title>Contents</title></head><body><nav epub:type=\"toc\"><ol>")
                for(i in 0 until sections){active(stop);w.write("<li><a href=\"section-"+i+".xhtml\">Section "+(i+1)+"</a></li>")}
                w.write("</ol></nav></body></html>")
            }
            val header=listOf(generatedBytes("mimetype",epub),
                generatedBytes("META-INF/container.xml","<?xml version=\"1.0\"?><container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"EPUB/package.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>"),
                generatedFile("EPUB/package.opf",packageFile,stop),generatedFile("EPUB/nav.xhtml",navFile,stop))
            val total=Math.addExact(sections,header.size)
            fun member(index:Int):GeneratedMember{
                if(index<header.size)return header[index]
                val section=index-header.size;val row=maps.getJSONObject(section);val name=row.getString("outputPath")
                val id=NexusTranslationCheckpoint.Identity(sourceSha,POLICY+":"+terms.policy,section,name)
                return GeneratedMember(name,row.getLong("outputBytes"),row.getString("outputSha256")){target->
                    NexusTranslationCheckpoint.copy(work,id,target,stop)
                }
            }
            val revision=POLICY+":plain-generated-zip64/1:"+terms.policy+":"+generatedPlan(total,::member,stop)
            fun verifyPlain(file:File,writer:NexusEpubZipWriter?):NexusPrivateResumableHash.Measurement=
                verifyGeneratedReading(c,work,sourceSha,sourceSha,terms.policy,revision,file,total,sections,::member,writer,stop,
                        requirePhysicalOrder=true,inspect={archive,entry,sha->
                            if(entry.originalPath().substringAfterLast('.') in setOf("opf","xhtml"))
                                exactEpubInput(archive,entry,sha,stop).use{streamedEnglish(it,entry.originalPath(),stop)}
                        }){stage,deadline->
                        BookArchive(c,Uri.fromFile(file),true).use{reader->
                            if(reader.chapterCount()!=sections)throw Incomplete("Generated text reading spine coverage changed")
                            for(i in 0 until sections){
                                active(stop);val expected=member(i+header.size);val title=reader.chapterTitle(i)
                                if(reader.chapterMember(i)!=expected.name||reader.chapterBytes(i)!=expected.bytes||title!="Section "+(i+1))
                                    throw Incomplete("Generated text reading order or chapter extent changed")
                                val latinExpected=maps.getJSONObject(i).getBoolean("latin")
                                val proof=JSONObject().put("member",expected.name).put("title",title).put("bytes",expected.bytes).put("latin",latinExpected)
                                if(stage.reader(i,proof))continue
                                if(SystemClock.elapsedRealtime()>=deadline)throw Pending("Generated text Reader verification will resume at its next section")
                                val count=reader.chapterStream(i).use{streamedEnglish(it,expected.name,stop)}
                                if((count>0)!=latinExpected)throw Incomplete("Generated text Reader changed the actual English wording coverage")
                                stage.rememberReader(i,proof)
                            }
                        }
                    }
            var verifiedOutput=if(out.isFile)try{verifyPlain(out,null)}
                catch(e:InterruptedIOException){throw e}
                catch(e:InterruptedException){throw e}
                catch(_:Exception){active(stop);null}else null
            if(verifiedOutput==null)assembleGenerated(work,sourceSha,revision,total,::member,stop).use{writer->
                try{
                    val measured=verifyPlain(writer.file,writer)
                    measured.requireCurrent()
                    writer.promote(out)
                    verifiedOutput=NexusPrivateResumableHash.rebindPromotion(measured,out,
                        File(work,"certified-output-sha.json"),"reading-certified:"+sourceSha+":"+terms.policy,stop)
                }catch(e:InterruptedIOException){throw e}
                catch(e:InterruptedException){throw e}
                catch(e:Exception){writer.discard();throw e}
            }
            return Edition(out,sections,maps,passages.models,passages.languages,passages.comparisons,passages.translations,true,
                languageAuthority=passages.languageReceipt(),verifiedOutput=checkNotNull(verifiedOutput))
        }
    }
    private fun pdfRasterRoster(raster:File,sourceSha:String,sourceBytes:Long,stop:()->Boolean):LinkedHashMap<String,JSONObject>{
        val sourceMap=LinkedHashMap<String,JSONObject>()
        ZipFile(raster).use{zip->
            val metadata=zip.getEntry("nexus-pdf-source.json")?:throw Incomplete("Missing exact PDF render coverage")
            val vm=Runtime.getRuntime();val room=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
            if(metadata.size !in 1..minOf(Int.MAX_VALUE.toLong(),room/8))throw Pending("PDF coverage metadata requires a larger temporary resource budget")
            val evidence=zip.getInputStream(metadata).use{JSONObject(strictUtf8(it.readBytes()))}
            if(evidence.getString("sourceSha256")!=sourceSha||evidence.getLong("sourceBytes")!=sourceBytes)
                throw Incomplete("PDF page coverage source mismatch")
            val rows=evidence.getJSONArray("pages")
            if(rows.length()!=evidence.getInt("pageCount"))throw Incomplete("PDF page coverage incomplete")
            for(i in 0 until rows.length()){
                active(stop);val row=rows.getJSONObject(i);val path=row.getString("image")
                val pixelHash=row.getString("renderedPixelSha256")
                val native=row.optJSONObject("embeddedRasterEvidence")
                val policy=row.getString("renderPolicy")
                val dimensions=when(policy){
                    "complete-300dpi-display-v1"->row.getInt("rasterWidth")==kotlin.math.ceil(row.getInt("sourceWidth")*300.0/72.0).toInt()&&
                        row.getInt("rasterHeight")==kotlin.math.ceil(row.getInt("sourceHeight")*300.0/72.0).toInt()
                    com.azrael.pixivdumpsync.NexusPdfNativeRaster.POLICY->native!=null&&
                        native.optString("policy")==policy&&native.optBoolean("singleFullPagePaint")&&native.optBoolean("allPagePixelsMatched")&&
                        native.optInt("imageWidth")==row.getInt("rasterWidth")&&native.optInt("imageHeight")==row.getInt("rasterHeight")&&
                        native.optString("decodedImagePixelSha256")==pixelHash&&native.optString("independentNativePagePixelSha256")==pixelHash&&
                        native.optString("contentSha256").matches(Regex("[0-9a-f]{64}"))&&native.optString("resourceName").isNotBlank()
                    else->false
                }
                if(row.getInt("page")!=i+1||!pixelHash.matches(Regex("[0-9a-f]{64}"))||
                    row.getInt("sourceWidth")<=0||row.getInt("sourceHeight")<=0||
                    row.getInt("rasterWidth")<=0||row.getInt("rasterHeight")<=0||!dimensions||
                    sourceMap.put(path,row)!=null)throw Incomplete("PDF page geometry or lossless readback was not established")
            }
        }
        return sourceMap
    }

    /** A PDF classified as an illustrated book retains every complete page:
     * exact original embedded raster pixels when the page is provably that
     * single image and independently renders identically, otherwise a native
     * 300 dpi display render at its real PDF point geometry. No editable
     * vector/object fidelity is asserted for the rendered fallback. */
    private fun illustratedPdf(c:Context,source:File,work:File,sourceSha:String,declared:String?,
                               terms:NexusLoreStore.Snapshot,stop:()->Boolean):Edition{
        val converted=com.azrael.pixivdumpsync.NexusPdfBookConversion.convert(c,source,"English illustrated source",
            "ZIP",source.length(),sourceSha,publicationRaster=true,privateRoot=work,stop=stop)
        converted.use{rendered->
            if(rendered.sourceSha!=sourceSha||rendered.sourceBytes!=source.length())throw Incomplete("PDF original identity changed")
            val sourceMap=pdfRasterRoster(rendered.file,sourceSha,source.length(),stop)
            val edition=comic(c,rendered.file,work,sourceSha,declared,terms,stop)
            if(edition.units!=sourceMap.size||edition.maps.length()!=sourceMap.size||edition.file==rendered.file)
                throw Incomplete("The complete clean illustrated PDF reading ZIP was not established")
            for(i in 0 until edition.maps.length()){
                active(stop)
                val output=edition.maps.getJSONObject(i);val row=sourceMap[output.getString("sourcePath")]
                    ?:throw Incomplete("The rendered PDF page has no exact source position")
                if(row.getInt("page")!=i+1||row.getString("imageSha256")!=output.getString("sourceSha256")||
                    row.getLong("imageBytes")!=output.getLong("sourceBytes")||
                    row.getInt("rasterWidth")!=output.getInt("width")||row.getInt("rasterHeight")!=output.getInt("height"))
                    throw Incomplete("The PDF raster/lettering source coverage is incomplete")
                output.put("pdfPage",row.getInt("page")).put("pdfWidthPoints",row.getInt("sourceWidth"))
                    .put("pdfHeightPoints",row.getInt("sourceHeight")).put("pdfPageRasterPolicy",row.getString("renderPolicy"))
                    .put("sourceRenderedPixelSha256",row.getString("renderedPixelSha256"))
                val native=row.optJSONObject("embeddedRasterEvidence")
                if(native!=null)output.put("embeddedRasterEvidence",native).put("intrinsicPageRasterPixelsProven",true)
                else output.put("renderDpi",300).put("intrinsicPageRasterPixelsProven",false)
            }
            // The private render journal is retained through final local
            // receipt sealing; the Download job releases the entire stage
            // only after its verified remote publication.
            return edition
        }
    }


    /** A written PDF has a genuine reflowable English reading layer.
     * Its original full-page raster remains as explicitly labeled visual
     * source evidence (not falsely claimed translated artwork). Selectable
     * and image-borne text are reconciled at the region level before the
     * same local prose engine translates each actual source occurrence. */
    private fun writtenPdf(c:Context,source:File,work:File,sourceSha:String,declared:String?,
                            terms:NexusLoreStore.Snapshot,stop:()->Boolean):Edition{
        if(android.os.Build.VERSION.SDK_INT<35)throw Incomplete("This device cannot independently inspect native PDF text and reading geometry")
        val rendered=com.azrael.pixivdumpsync.NexusPdfBookConversion.convert(c,source,"Written PDF original visual source",
            "ZIP",source.length(),sourceSha,publicationRaster=true,privateRoot=work,stop=stop)
        val out=File(work,"english.epub");val maps=JSONArray()
        val createdFile=File(work,"written-pdf-construction.json")
        val created=load(createdFile)?.optString("modified")?.takeIf{it.isNotBlank()}?:java.time.Instant.now().toString().also{
            save(createdFile,JSONObject().put("modified",it))
        }
        val modelIds=linkedSetOf<String>()
        var actualReading=0L
        fun imageName(i:Int,path:String)="EPUB/images/page-"+i+"."+path.substringAfterLast('.').lowercase(Locale.ROOT)
        fun pageName(i:Int)="EPUB/page-"+i+".xhtml"
        fun imageMime(name:String)=when(name.substringAfterLast('.')){"png"->"image/png";"webp"->"image/webp";"jpg","jpeg"->"image/jpeg";else->throw Incomplete("Unexpected source PDF image encoding")}
        fun nativeBlocks(page:android.graphics.pdf.PdfRenderer.Page,w:Int,h:Int):List<com.azrael.pixivdumpsync.NexusPdfReadingOrder.Block>{
            val x=w.toDouble()/page.width;val y=h.toDouble()/page.height
            return page.textContents.map{content->
                com.azrael.pixivdumpsync.NexusPdfReadingOrder.Block(content.text,content.bounds.map{
                    com.azrael.pixivdumpsync.NexusPdfReadingOrder.Rect(it.left*x,it.top*y,it.right*x,it.bottom*y)
                })
            }.filter{it.text.isNotBlank()}
        }
        fun ocrBlocks(result:NexusBookOcr.Result,w:Int,h:Int):List<com.azrael.pixivdumpsync.NexusPdfReadingOrder.Block>{
            ocrCoverage(result,w,h)
            fun compact(value:String)=java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFKC).filterNot(Char::isWhitespace)
            if(compact(result.text)!=compact(result.regions.joinToString("\n"){it.text}))
                throw Incomplete("Source PDF OCR wording does not match the observed region roster")
            return result.regions.map{r->
                com.azrael.pixivdumpsync.NexusPdfReadingOrder.Block(r.text,listOf(
                    com.azrael.pixivdumpsync.NexusPdfReadingOrder.Rect(r.x*w,r.y*h,(r.x+r.width)*w,(r.y+r.height)*h)))
            }
        }
        Passages(c,work,sourceSha,terms,stop).use{passages->
        rendered.use{projection->
            if(projection.sourceSha!=sourceSha||projection.sourceBytes!=source.length())throw Incomplete("Exact PDF source changed")
            val sourceMap=pdfRasterRoster(projection.file,sourceSha,source.length(),stop)
            val pages=sourceMap.entries.toList()
            val descriptor=android.os.ParcelFileDescriptor.open(source,android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            val actual=try{android.graphics.pdf.PdfRenderer(descriptor)}catch(e:Exception){descriptor.close();throw e}
            actual.use{pdf->
                if(pdf.pageCount!=pages.size)throw Incomplete("Written PDF raster roster is incomplete")
                ZipFile(projection.file).use{foreign->
                    var beganNew=false
                    for(i in 0 until pdf.pageCount){
                        active(stop)
                        val (path,row)=pages[i];val target=pageName(i);val image=imageName(i,path)
                        val member=foreign.getEntry(path)?:throw Incomplete("Original PDF raster missing")
                        val rasterSha=row.getString("imageSha256");val rasterBytes=row.getLong("imageBytes")
                        if(member.size!=rasterBytes||row.getInt("page")!=i+1)throw Incomplete("PDF raster extent changed")
                        val identity=NexusTranslationCheckpoint.Identity(sourceSha,POLICY+":written-pdf-hybrid-v2:"+terms.policy,i,target)
                        val checkpoint=File(work,"written-hybrid-page-"+i+".json")
                        val prior=load(checkpoint)?.takeIf{saved->
                            saved.optString("source")==sourceSha&&saved.optString("terms")==terms.policy&&saved.optInt("page",-1)==i&&
                            saved.optString("sourceRaster")==rasterSha&&saved.optString("pagePath")==target&&saved.optString("imagePath")==image&&
                            saved.optBoolean("actualReadingCompared")&&saved.has("stats")&&saved.has("context")&&saved.has("readingParts")&&
                            saved.optString("nativeLatinModelRevision")==passages.authority.verifier?.revision.orEmpty()&&
                            NexusTranslationCheckpoint.retained(work,identity,stop)
                        }
                        val proof=if(prior!=null){
                            passages.restore(prior.getJSONObject("context"),prior.getJSONObject("stats"));prior
                        }else{
                            if(!beganNew){passages.renewAfterRetainedPrefix();beganNew=true}
                            passages.yieldIfNeeded();ready(c,stop)
                            val w=row.getInt("rasterWidth");val h=row.getInt("rasterHeight")
                            val native=pdf.openPage(i).use{page->
                                if(page.width!=row.getInt("sourceWidth")||page.height!=row.getInt("sourceHeight"))
                                    throw Incomplete("Native PDF page geometry disagrees with source render")
                                nativeBlocks(page,w,h)
                            }
                            if(foreign.getInputStream(member).use{NexusTranslationCheckpoint.member(member,member.name,member.size,member.crc,it,stop){_,_->}}!=rasterSha)
                                throw Incomplete("Actual source PDF raster differs from retained render proof")
                            val ocrLanguage=declared?.takeIf{it!="en"}
                            val sourceOcr=foreign.getInputStream(member).use{NexusBookOcr.recognize(c,it,ocrLanguage)}
                            val observed=ocrBlocks(sourceOcr,w,h)
                            val combined=com.azrael.pixivdumpsync.NexusPdfHybridReading.reconcile(native,observed,w.toDouble(),h.toDouble(),stop)
                                ?:throw Incomplete("Written PDF page "+(i+1)+" has unreconciled native/OCR wording or ambiguous reading geometry")
                            // Without a complete native counterpart, an exact
                            // independently reopened recognition is required.
                            val independent=if(combined.parts.any{it.nativeIndices.isEmpty()}||combined.parts.isEmpty()){
                                val repeat=foreign.getInputStream(member).use{NexusBookOcr.recognize(c,it,ocrLanguage)}
                                if(!com.azrael.pixivdumpsync.NexusPdfHybridReading.sameObservation(observed,ocrBlocks(repeat,w,h),stop))
                                    throw Incomplete("Written PDF page "+(i+1)+" observed scan wording/geometry did not survive independent reopen")
                                repeat
                            }else null
                            val before=passages.translations;val beforeComparison=passages.comparisons
                            val beforeNative=passages.nativeTargets;val beforeApproved=passages.approvedTranslations
                            val beforeAuthority=passages.authority.counts
                            val actualSource=combined.parts.map{it.text}
                            val reading=actualSource.mapIndexed{j,text->
                                active(stop)
                                val address="written-pdf:"+i+":"+j
                                if(NexusTranslationQueue.hasCjk(text)){
                                    val inferred=NexusTranslationQueue.scriptEvidence(text)
                                    val lang=runCatching{sourceLanguage(text,inferred.language,declared)}.getOrNull()
                                    val following=actualSource.getOrNull(j+1)?.takeIf{next->
                                        lang!=null&&NexusTranslationQueue.hasCjk(next)&&runCatching{sourceLanguage(next,NexusTranslationQueue.scriptEvidence(next).language,declared)==lang}.getOrDefault(false)
                                    }
                                    passages.translateReading(text,inferred.language,declared,address,following,sourceAttestation=declared)
                                }else{
                                    val exact=passages.approvedReading(text,{null},address)
                                    if(exact!=null)exact else {passages.preserve(text,null,declared);passages.reset();text}
                                }
                            }.map{it.replace("\r\n","\n").replace('\r','\n')}
                            if(combined.parts.isEmpty())passages.reset()
                            if(reading.size!=actualSource.size||reading.any{unreadable(it)||foreignLetterRun(it)||NexusTranslationQueue.hasCjk(it)})
                                throw Incomplete("Unsupported source wording remains in the English reading layer")
                            val count=reading.count{latin(it)}
                            val html=buildString{
                                append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xml:lang=\"en\"><head><title>Page "+(i+1)+"</title><style>body{font-family:serif;line-height:1.55}p{white-space:pre-wrap}img{max-width:100%;height:auto}</style></head><body>")
                                if(reading.isNotEmpty()){
                                    for(part in reading){append("<p>");append(xml(part));append("</p>")}
                                    append("<details><summary>Original source page — visual layout and illustrations</summary>")
                                }
                                append("<figure><img src=\"");append(xml(image.removePrefix("EPUB/")));append("\" alt=\"Original source page ");append(i+1);append(" visual layout\"/></figure>")
                                if(reading.isNotEmpty())append("</details>")
                                append("</body></html>")
                            }
                            NexusTranslationCheckpoint.write(work,identity,html)
                            JSONObject().put("source",sourceSha).put("terms",terms.policy).put("page",i)
                                .put("sourceRaster",rasterSha).put("pagePath",target).put("imagePath",image)
                                .put("pageSha256",p.digest(html)).put("pageBytes",p.utf8(html).size.toLong())
                                .put("nativeTextSha256",p.digest(native.joinToString("\n"){it.text}))
                                .put("observedSourceTextSha256",p.digest(observed.joinToString("\n"){it.text}))
                                .put("englishTextSha256",p.digest(reading.joinToString("\n"))).put("actualReadingCompared",true)
                                .put("nativeOrder",combined.nativeOrder).put("sourceOcrOrder",combined.observedOrder)
                                .put("meaningfulEnglishBlocks",count).put("sourceBlocks",native.size).put("englishBlocks",reading.size)
                                .put("matchedNativeBlocks",combined.parts.sumOf{it.nativeIndices.size})
                                .put("ocrOnlyBlocks",combined.parts.count{it.nativeIndices.isEmpty()})
                                .put("observedRegionsAccounted",combined.parts.sumOf{it.observedIndices.size})
                                .put("readingParts",JSONArray(combined.parts.mapIndexed{j,part->
                                    JSONObject().put("native",JSONArray(part.nativeIndices)).put("observed",JSONArray(part.observedIndices))
                                        .put("sourceSha256",p.digest(part.text)).put("englishSha256",p.digest(reading[j]))
                                }))
                                .put("sourceOcr",sourceOcr.modelId+":"+sourceOcr.modelVersion)
                                .put("independentOcr",independent?.let{it.modelId+":"+it.modelVersion}?:JSONObject.NULL)
                                .put("readingAuthority",combined.authority).put("detectedSourceRegions",sourceOcr.boxesDetected)
                                .put("allLetterRecallIndependentlyProven",false)
                                .put("sourceVisualPreservedUntranslated",true).put("imageOnly",combined.parts.isEmpty())
                                .put("nativeLatinModelRevision",passages.authority.verifier?.revision.orEmpty())
                                .put("stats",passages.stats(before,beforeComparison,beforeNative,beforeApproved,beforeAuthority))
                                .put("context",passages.contextState()).also{save(checkpoint,it)}
                        }
                        modelIds+=proof.getString("sourceOcr")
                        proof.optString("independentOcr").takeIf{it.isNotBlank()&&it!="null"}?.let(modelIds::add)
                        actualReading+=proof.getInt("meaningfulEnglishBlocks")
                        val pageMap=map(path,rasterSha,rasterBytes,target,proof.getString("pageSha256"),proof.getLong("pageBytes"))
                            .put("pdfPage",i+1).put("pdfWidthPoints",row.getInt("sourceWidth")).put("pdfHeightPoints",row.getInt("sourceHeight"))
                            .put("width",row.getInt("rasterWidth")).put("height",row.getInt("rasterHeight"))
                            .put("pdfPageRasterPolicy",row.getString("renderPolicy"))
                            .put("sourceRenderedPixelSha256",row.getString("renderedPixelSha256"))
                            .put("renderedOutputPath",image).put("renderedOutputSha256",rasterSha).put("renderedOutputBytes",rasterBytes)
                            .put("readingEvidence",JSONObject(proof.toString()).apply{remove("source");remove("terms");remove("context");remove("stats")})
                        val embedded=row.optJSONObject("embeddedRasterEvidence")
                        if(embedded!=null)pageMap.put("embeddedRasterEvidence",embedded).put("intrinsicPageRasterPixelsProven",true)
                        else pageMap.put("renderDpi",300).put("intrinsicPageRasterPixelsProven",false)
                        maps.put(pageMap)
                    }
                    if(actualReading<=0||!passages.languageReceipt().optBoolean("qualifiedSourceOrTargetAuthority"))throw Incomplete("No independently observed complete written English reading content")
                    NexusDraftHandoff.archive(out,stop).use{dest->
                        fun entry(name:String){dest.putNextEntry(NexusDraftHandoff.entry(name))}
                        fun emit(text:String){dest.write(p.utf8(text))}
                        fun add(name:String,data:String){entry(name);emit(data);dest.closeEntry()}
                        val mimeRaw=p.utf8(epub)
                        dest.putNextEntry(NexusDraftHandoff.entry("mimetype").apply{
                            method=ZipEntry.STORED;size=mimeRaw.size.toLong();crc=CRC32().apply{update(mimeRaw)}.value
                        });dest.write(mimeRaw);dest.closeEntry()
                        add("META-INF/container.xml","<?xml version=\"1.0\"?><container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"EPUB/package.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>")
                        entry("EPUB/package.opf")
                        emit("<?xml version=\"1.0\"?><package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"id\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:identifier id=\"id\">urn:sha256:"+sourceSha+":written</dc:identifier><dc:title>English reading edition</dc:title><dc:language>en</dc:language><meta property=\"dcterms:modified\">"+xml(created)+"</meta></metadata><manifest><item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>")
                        for(i in 0 until pdf.pageCount){
                            active(stop);val image=maps.getJSONObject(i).getString("renderedOutputPath")
                            emit("<item id=\"p"+i+"\" href=\"page-"+i+".xhtml\" media-type=\"application/xhtml+xml\"/><item id=\"im"+i+"\" href=\""+xml(image.removePrefix("EPUB/"))+"\" media-type=\""+imageMime(image)+"\"/>")
                        }
                        emit("</manifest><spine>")
                        for(i in 0 until pdf.pageCount){active(stop);emit("<itemref idref=\"p"+i+"\"/>")}
                        emit("</spine></package>");dest.closeEntry()
                        entry("EPUB/nav.xhtml")
                        emit("<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><head><title>Contents</title></head><body><nav epub:type=\"toc\"><ol>")
                        for(i in 0 until pdf.pageCount){active(stop);emit("<li><a href=\"page-"+i+".xhtml\">Page "+(i+1)+"</a></li>")}
                        emit("</ol></nav></body></html>");dest.closeEntry()
                        for(i in 0 until pdf.pageCount){
                            active(stop);val item=maps.getJSONObject(i)
                            val target=pageName(i);entry(target)
                            NexusTranslationCheckpoint.copy(work,NexusTranslationCheckpoint.Identity(sourceSha,POLICY+":written-pdf-hybrid-v2:"+terms.policy,i,target),dest,stop)
                            dest.closeEntry();entry(item.getString("renderedOutputPath"))
                            val src=checkNotNull(foreign.getEntry(item.getString("sourcePath")))
                            val sha=foreign.getInputStream(src).use{NexusTranslationCheckpoint.member(src,src.name,src.size,src.crc,it,stop){data,n->dest.write(data,0,n)}}
                            if(sha!=item.getString("renderedOutputSha256")||src.size!=item.getLong("renderedOutputBytes"))
                                throw Incomplete("Original source visual changed while assembling written edition")
                            dest.closeEntry()
                        }
                    }
                }
            }
        }
        if(verifyEnglishEpub(c,out,stop)!=maps.length())throw Incomplete("Written PDF EPUB spine coverage changed")
        val roster=NexusZipExtraction.open(out){stop()}.use{it.plan.files.associateBy{row->row.originalPath}}
        if(roster.size!=4+2*maps.length())throw Incomplete("Written PDF EPUB package contains unexpected or missing members")
        BookArchive(c,Uri.fromFile(out),true).use{reader->
            ZipFile(out).use{zip->for(i in 0 until maps.length()){
                active(stop)
                val row=maps.getJSONObject(i);val chapter=checkNotNull(reader.chapterMember(i))
                if(chapter!=row.getString("outputPath"))throw Incomplete("Written PDF reading order changed")
                for((path,sha,length) in listOf(
                    Triple(chapter,row.getString("outputSha256"),row.getLong("outputBytes")),
                    Triple(row.getString("renderedOutputPath"),row.getString("renderedOutputSha256"),row.getLong("renderedOutputBytes")))){
                    val member=checkNotNull(roster[path])
                    if(member.length!=length||memberHash(zip,member,stop)!=sha)throw Incomplete("Written PDF text or illustration failed exact readback")
                }
                // Validate actual EPUB image link, not an unattached asset.
                val imageLinks=ArrayList<String>()
                val paragraphs=ArrayList<String>()
                reader.chapterStream(i).use{input->
                    val parser=android.util.Xml.newPullParser()
                    parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
                    parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
                    parser.setInput(input,"UTF-8")
                    while(true){
                        active(stop)
                        val event=parser.nextToken()
                        if(event==org.xmlpull.v1.XmlPullParser.END_DOCUMENT)break
                        if(event==org.xmlpull.v1.XmlPullParser.START_TAG){
                            if(parser.name=="img")imageLinks+=parser.getAttributeValue("","src").orEmpty()
                            else if(parser.name=="p")paragraphs+=parser.nextText()
                        }
                    }
                }
                if(imageLinks!=listOf(row.getString("renderedOutputPath").removePrefix("EPUB/")))
                    throw Incomplete("The actual reading chapter lost its full page illustration")
                val reading=row.getJSONObject("readingEvidence")
                val parts=reading.getJSONArray("readingParts")
                if(paragraphs.size!=parts.length()||p.digest(paragraphs.joinToString("\n"))!=reading.getString("englishTextSha256")||
                    paragraphs.indices.any{j->p.digest(paragraphs[j])!=parts.getJSONObject(j).getString("englishSha256")})
                    throw Incomplete("Reopened PDF-derived EPUB lost, repeated or altered a reading passage")
            }}
        }
        return Edition(out,maps.length(),maps,modelIds,passages.languages,passages.comparisons,passages.translations,true,languageAuthority=passages.languageReceipt())
        }
    }

    /** Embedded artwork is copied exactly, not silently discarded or
     * downsampled. A separate native recognition pass checks the actual
     * observed visual text; unsupported foreign lettering is held rather
     * than pretending an untranslated asset belongs in an English edition. */
    internal fun verifyStandaloneImage(c:Context,file:File,mime:String,declared:String?,stop:()->Boolean):JSONObject{
        ready(c,stop)
        val options=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
        android.graphics.BitmapFactory.decodeFile(file.path,options)
        if(options.outWidth<=0||options.outHeight<=0||options.outMimeType!=mime)
            throw Incomplete("Embedded reading illustration does not match its actual encoded format")
        val observed=file.inputStream().use{NexusBookOcr.recognize(c,it,declared?.takeIf{lang->lang!="en"})}
        ocrCoverage(observed,options.outWidth,options.outHeight)
        if(observed.regions.any{NexusTranslationQueue.hasCjk(it.text)||foreignLetterRun(it.text)})
            throw Incomplete("Embedded illustration contains unresolved original-language lettering")
        val authority=NexusEnglishAuthority.Ledger(verifier=NexusLatinLanguageLearning.verifier(c))
        val latinRegions=observed.regions.filter{latin(it.text)}
        for(region in latinRegions){
            val adjacent=latinRegions.any{other->other!==region&&
                minOf(region.y+region.height,other.y+other.height)-maxOf(region.y,other.y)>=0.5*minOf(region.height,other.height)&&
                maxOf(region.x,other.x)-minOf(region.x+region.width,other.x+other.width)<=1.5*maxOf(region.height,other.height)}
            authority.observe(region.text,null,declared,isolatedAtom=!adjacent)
        }
        return JSONObject().put("englishLanguageAuthority",authority.receipt()).put("width",options.outWidth).put("height",options.outHeight)
            .put("detectedRegions",observed.boxesDetected).put("recognizedRegions",observed.linesRecognized)
            .put("ocrModel",observed.modelId+":"+observed.modelVersion).put("allLetterRecallIndependentlyProven",false)
    }
    private fun standaloneProse(c:Context,source:File,work:File,sourceSha:String,declared:String?,
                                mime:String,terms:NexusLoreStore.Snapshot,stop:()->Boolean):Edition{
        val projection=NexusStandaloneProse.project(c,source,mime,declared,work,sourceSha,stop)
        val result=written(c,projection.file,work,sourceSha,declared,terms,stop,projection.evidence.getString("sourceProjectionSha256"))
        val final=File(work,"english.epub")
        if(!result.changed){
            if(final.exists()&&!final.delete())throw IOException("Cannot replace private English projection")
            if(!result.file.renameTo(final))throw IOException("Cannot retain independently verified English prose edition")
        }
        check(final.isFile)
        // The exact canonical projection has already undergone complete
        // independent Reader verification by the written route. The rename
        // must retain precisely those bytes, not trigger a second full parse.
        val binding=checkNotNull(result.mapIndex).getJSONObject("binding")
        if(binding.getInt("readerCount")!=result.units||binding.getLong("outputBytes")!=final.length()||
            binding.getString("outputSha256")!=hash(final,stop))
            throw Incomplete("The actual standalone English EPUB bytes changed")
        return result.copy(file=final,changed=true,standalone=projection.evidence)
    }

    /** Only callers with an already verified job-owned staging original use
     * this path. Completed output stays in that workspace until the caller
     * verifies and reopens its final TeraBox publication. */
    fun prepare(c:Context,original:File,mime:String,declaredLanguage:String,stage:File,stop:()->Boolean):Certified=
        prepareImpl(c,original,mime,declaredLanguage,stage,null,stop)
    fun prepareCorrectedMixedEpub(c:Context,original:File,stage:File,occurrences:NexusEpubOccurrenceCorrections.Projection,stop:()->Boolean):Certified=
        prepareImpl(c,original,epub,"mul",stage,null,stop,occurrences)
    fun prepareCorrectedMixedComic(c:Context,original:File,mime:String,stage:File,history:NexusMixedComicAuthority.Snapshot,stop:()->Boolean):Certified=
        prepareImpl(c,original,mime,"mul",stage,null,stop,history=history)
    fun prepareIllustratedPdf(c:Context,original:File,declaredLanguage:String,stage:File,stop:()->Boolean):Certified=
        prepareImpl(c,original,"application/pdf",declaredLanguage,stage,"illustrated",stop)
    fun prepareWrittenPdf(c:Context,original:File,declaredLanguage:String,stage:File,stop:()->Boolean):Certified=
        prepareImpl(c,original,"application/pdf",declaredLanguage,stage,"written",stop)
    fun prepareStandaloneProse(c:Context,original:File,mime:String,declaredLanguage:String,stage:File,stop:()->Boolean):Certified=
        prepareImpl(c,original,mime,declaredLanguage,stage,"standalone",stop)
    private fun prepareImpl(c:Context,original:File,mime:String,declaredLanguage:String,stage:File,
                            pdfAdmission:String?,stop:()->Boolean,occurrences:NexusEpubOccurrenceCorrections.Projection?=null,
                            history:NexusMixedComicAuthority.Snapshot?=null):Certified{
        active(stop)
        val source=original.canonicalFile;val root=stage.canonicalFile
        require(source==original.absoluteFile&&source.isFile&&source.length()>0&&root==stage.absoluteFile&&(root.isDirectory||root.mkdirs()||root.isDirectory))
        require(occurrences==null||(mime==epub&&declaredLanguage=="mul"))
        require(history==null||(NexusTranslationQueue.mixedComicMime(mime)&&declaredLanguage=="mul"&&history.rebindable))
        require(source!=root&&(mime in setOf(epub,"text/plain",zipMime,"application/vnd.comicbook+zip","application/x-cbz","application/x-zip-compressed")||mime=="application/pdf"&&pdfAdmission in setOf("illustrated","written")||
            pdfAdmission=="standalone"&&mime in setOf("text/html","application/xhtml+xml",NexusStandaloneProse.DOCX,NexusStandaloneProse.ODT,NexusStandaloneProse.FB2,NexusStandaloneProse.MOBI)))
        val sourceHashJournal=File(root,"source-sha.json")
        val sourceHashScope="reading-source:"+mime+":"+pdfAdmission.orEmpty()
        val originalProof=NexusPrivateResumableHash.measure(source,sourceHashJournal,sourceHashScope,stop)
        val sourceLength=originalProof.bytes;val sourceSha=originalProof.sha
        require(occurrences==null||occurrences.source==sourceSha){"Occurrence correction projection belongs to a different source"}
        fun comicAuthority()=if(NexusTranslationQueue.mixedComicMime(mime))NexusTranslationQueue.DB(c).use{h->
            NexusMixedComicAuthority.snapshot(h.readableDatabase,sourceSha)}else null
        val observedHistory=comicAuthority()
        if(history!=null&&observedHistory!=history)throw Pending("Historical illustrated corrections changed; retry with their current source evidence")
        if(observedHistory?.rebindable==false)throw Incomplete("The prior illustrated review or withdrawal remains unresolved; no replacement was produced")
        val boundHistory=observedHistory?.takeUnless{it.clear}
        fun verifyHistory(){if(comicAuthority()!=observedHistory)throw Pending("Historical illustrated decisions changed during preparation")}
        val declared=language(declaredLanguage)
        val terms=NexusLoreStore(c).snapshot(sourceSha)
        val key=p.digest(JSONObject().put("policy",POLICY).put("source",sourceSha).put("mime",mime)
            .put("language",declared?:JSONObject.NULL).put("terms",terms.policy).apply{
                if(pdfAdmission=="written")put("pdfEdition","hybrid-written-v2")
                occurrences?.let{put("occurrenceCorrections",it.digest)}
                boundHistory?.let{put("comicSourceAuthority",it.digest)}
            })
        val work=File(root,"english-$key").canonicalFile
        require(work.parentFile==root&&source!=work&&(work.isDirectory||work.mkdirs()||work.isDirectory))
        val receipt=File(work,"certified.json")
        val outputHashJournal=File(work,"certified-output-sha.json")
        val outputHashScope="reading-certified:"+sourceSha+":"+terms.policy
        var currentOutput:NexusPrivateResumableHash.Measurement?=null
        fun outputProof(result:File):NexusPrivateResumableHash.Measurement{
            if(result==source&&originalProof.current())return originalProof
            return currentOutput?.takeIf{it.file==result&&it.current()}
                ?:NexusPrivateResumableHash.measure(result,outputHashJournal,outputHashScope,stop).also{currentOutput=it}
        }
        val expectedLatinModel=NexusLatinLanguageLearning.verifier(c)?.revision.orEmpty()
        fun retained():Certified?{
            val row=load(receipt)?:return null
            val certifiedMime=if(mime==epub||mime=="text/plain"||pdfAdmission in setOf("written","standalone"))epub else zipMime
            if(row.optString("schema")!=SCHEMA||row.optString("policy")!=POLICY||row.optString("sourceSha256")!=sourceSha||
                row.optLong("sourceBytes")!=sourceLength||row.optString("terms")!=terms.policy||row.optString("mime")!=certifiedMime||
                !row.optBoolean("independentTechnicalReadiness")||!row.optBoolean("completeReadingCoverage")||row.optBoolean("ownerAccepted")||
                row.optJSONObject("englishLanguageAuthority")?.optString("policy")!=NexusEnglishAuthority.POLICY)return null
            if(occurrences!=null&&row.optJSONObject("occurrenceCorrections")?.let{p.canonical(it)}!=p.canonical(occurrences.proof()))return null
            if(boundHistory!=null&&!boundHistory.certified(row))return null
            val languageProof=row.getJSONObject("englishLanguageAuthority")
            if(!languageProof.optBoolean("qualifiedSourceOrTargetAuthority")&&
                !(certifiedMime==zipMime&&row.optBoolean("languageNeutralReading")&&
                    visualNeutralReading(languageProof,row.optJSONArray("memberMap"),row.optInt("readerUnits"))))return null
            val proofModel=if(languageProof.isNull("nativeLatinModelRevision"))"" else languageProof.optString("nativeLatinModelRevision")
            if(proofModel!=expectedLatinModel)return null
            val changed=row.getBoolean("changed")
            val result=if(changed)File(work,if(certifiedMime==epub)"english.epub"else "english.zip")else source
            if(!result.isFile||result.length()!=row.getLong("outputBytes")||outputProof(result).sha!=row.getString("outputSha256"))return null
            if(row.has("memberMapIndex")){
                try{NexusEnglishMemberProofs.open(c,row,stop).close()}
                catch(e:InterruptedIOException){throw e}
                catch(e:InterruptedException){throw e}
                catch(_:Exception){active(stop);return null}
            }else if(row.optJSONArray("memberMap")==null)return null
            return Certified(result,certifiedMime,row.getString("outputSha256"),result.length(),sourceSha,row,changed)
        }
        retained()?.let{verifyHistory();return it}
        return NexusTranslationQueue.nativeSlice(stop){
            retained()?.let{verifyHistory();return@nativeSlice it}
            val edition=when(mime){epub->written(c,source,work,sourceSha,declared,terms,stop,occurrences=occurrences)
                "text/plain"->plainText(c,source,work,sourceSha,declared,terms,stop)
                "application/pdf"->if(pdfAdmission=="written")writtenPdf(c,source,work,sourceSha,declared,terms,stop) else illustratedPdf(c,source,work,sourceSha,declared,terms,stop)
                "text/html","application/xhtml+xml",NexusStandaloneProse.DOCX,NexusStandaloneProse.ODT,NexusStandaloneProse.FB2,NexusStandaloneProse.MOBI->standaloneProse(c,source,work,sourceSha,declared,mime,terms,stop)
                else->comic(c,source,work,sourceSha,declared,terms,stop,actualArchiveSha=sourceSha,history=boundHistory)}
            active(stop);verifyHistory()
            if(source.length()!=sourceLength||(!originalProof.current()&&
                NexusPrivateResumableHash.measure(source,sourceHashJournal,sourceHashScope,stop).sha!=sourceSha)||
                NexusLoreStore(c).snapshot(sourceSha).policy!=terms.policy)
                throw Incomplete("The exact source or approved terminology changed during English edition construction")
            val certifiedMime=if(mime==epub||mime=="text/plain"||pdfAdmission in setOf("written","standalone"))epub else zipMime
            val neutral=certifiedMime==zipMime&&visualNeutralReading(edition.languageAuthority,edition.maps,edition.units)
            if(!edition.languageAuthority.optBoolean("qualifiedSourceOrTargetAuthority")&&!neutral)
                throw Incomplete("This source has no positive English attestation, native English-target production, exact approved English wording or independently checked visual-only reading")
            edition.verifiedOutput?.takeIf{it.file==edition.file&&it.current()}?.let{currentOutput=it}
            val measuredOutput=outputProof(edition.file)
            val outputHash=measuredOutput.requireCurrent()
            val outputLength=measuredOutput.bytes
            val row=JSONObject().put("schema",SCHEMA).put("policy",POLICY).put("sourceSha256",sourceSha).put("sourceBytes",sourceLength)
                .put("terms",terms.policy).put("outputSha256",outputHash).put("outputBytes",outputLength).put("mime",certifiedMime)
                .put("readerUnits",edition.units).put("sourceMappingKind",when(mime){"text/plain"->"decoded-text-sections";"application/pdf"->if(pdfAdmission=="written")"rendered-written-pdf-pages" else "rendered-pdf-pages";"text/html","application/xhtml+xml",NexusStandaloneProse.DOCX,NexusStandaloneProse.ODT,NexusStandaloneProse.FB2,NexusStandaloneProse.MOBI->"standalone-prose-projection";else->"exact-archive-members"}).put("language","en").put("changed",edition.changed)
                .put("actualSourceLanguages",JSONArray((edition.languages+(if(neutral)emptyList()else listOfNotNull(declared?.takeUnless{it=="mul"}))).sorted()))
                .put("declaredSourceLanguage",declared?:JSONObject.NULL).put("languageNeutralReading",neutral)
                .put("sourceLanguageAuthorityConflict",declared=="mul"||declared in supported&&edition.languages.any{it!=declared})
                .put("models",JSONArray(edition.models.sorted())).put("contextualComparisons",edition.comparisons).put("translatedPassages",edition.translated)
                .put("ownerAccepted",false).put("completeReadingCoverage",true).put("independentTechnicalReadiness",true)
                .put("semanticFidelityIndependentlyProven",false)
                .put("arbitraryLatinLanguageIndependentlyIdentified",false)
                .put("englishLanguageAuthority",edition.languageAuthority)
            occurrences?.let{row.put("occurrenceCorrections",it.proof())}
            boundHistory?.let{
                row.put("comicSourceAuthority",it.digest).put("historicalWordings",edition.languageAuthority.getLong("historicalWordings"))
                    .put("historicalOrders",edition.languageAuthority.getLong("historicalOrders"))
                check(it.certified(row))
            }
            edition.standalone?.let{row.put("standaloneSourceProjection",it)}
            val memberIndex=edition.mapIndex
            if(memberIndex==null)row.put("memberMap",edition.maps)
            else{
                row.put("memberMapIndex",memberIndex)
                NexusEnglishMemberProofs.open(c,row,stop).close()
            }
            if(certifiedMime==zipMime){
                val indexed=try{NexusCertifiedComicText.sealDownload(c,sourceSha,terms.policy,outputHash,outputLength,edition.maps,work,::load,stop)}
                    catch(e:InterruptedIOException){throw e}
                    catch(e:InterruptedException){throw e}
                    catch(_:Exception){active(stop);false}
                row.put("certifiedComicTextRetained",indexed)
            }
            if(mime=="application/pdf"){
                val nativePages=(0 until edition.maps.length()).count{edition.maps.getJSONObject(it).optBoolean("intrinsicPageRasterPixelsProven")}
                row.put("pdfRenderPolicy","native-embedded-raster-or-complete-300dpi-v2")
                    .put("pdfNativeRasterPages",nativePages).put("pdfFallbackRenderedPages",edition.maps.length()-nativePages)
                    .put("intrinsicPdfObjectFidelityProven",false)
            }
            if(pdfAdmission=="written"){
                val scans=(0 until edition.maps.length()).count{idx->
                    edition.maps.getJSONObject(idx).getJSONObject("readingEvidence").getString("readingAuthority")=="rendered-ocr-only-independent-readback"
                }
                val hybrids=(0 until edition.maps.length()).count{idx->
                    edition.maps.getJSONObject(idx).getJSONObject("readingEvidence").getString("readingAuthority")=="hybrid-native-and-ocr-independent-readback"
                }
                row.put("pdfWrittenVisualCoverage",true).put("pdfWrittenReadingOrderVerified",true)
                    .put("pdfWrittenOriginalVisualPreserved",true).put("pdfWrittenHybridPages",hybrids)
                    .put("pdfWrittenOcrBackedPages",scans+hybrids).put("pdfAllLetterRecallIndependentlyProven",false)
            }
            verifyHistory();save(receipt,row)
            // Intermediate payload belongs to this job and is no longer
            // needed after the exact final local output is independently
            // reopened. The caller retains the verified original source
            // until the actual remote publication has succeeded.
            for(file in work.listFiles().orEmpty()){
                if(file==edition.file||file==receipt)continue
                if(file.name.startsWith("part-")||file.name.startsWith("page-")||file.name.startsWith("passages.sqlite")||file.name.startsWith("english-member-readback.sqlite"))
                    file.delete()
            }
            checkNotNull(retained()){ "The independently verified English readiness receipt could not be recovered" }
        }
    }
}
