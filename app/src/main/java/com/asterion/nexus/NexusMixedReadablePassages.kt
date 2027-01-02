package com.asterion.nexus

import java.util.BitSet

/** Resolve exact source-language spans without inserting fictitious source
 * delimiters. First respect authored sentence separators. Within a sentence,
 * mutually exclusive script evidence (kana versus hangul) can locate an
 * undelimited change precisely, but cannot resolve a shared Han or Latin
 * word lying between the two languages. Never split an approved term,
 * surrogate pair, combining cluster or ambiguously attributable word. */
internal object NexusMixedReadablePassages {
    data class Span(val start:Int,val end:Int,val language:String?,val independentlyEnglish:Boolean=false)
    enum class LatinDecision{PRESERVE,ATTESTED,CONTRADICTED,UNKNOWN}

    private fun decisive(cp:Int)=when(Character.UnicodeScript.of(cp)){
        Character.UnicodeScript.HIRAGANA,Character.UnicodeScript.KATAKANA->"ja"
        Character.UnicodeScript.HANGUL->"ko"
        else->null
    }
    private fun extension(cp:Int)=Character.getType(cp) in setOf(
        Character.NON_SPACING_MARK.toInt(),Character.COMBINING_SPACING_MARK.toInt(),Character.ENCLOSING_MARK.toInt())||
        cp==0x200D||cp==0x200C

    /** The gap between opposite decisive-script anchors is a safe cut only
     * when it contains no readable content. A word (including a number or
     * nonexclusive character) could be a noun or qualifier belonging to
     * either side. A combining cluster stays on its preceding base. */
    private fun bridgeIsBounded(text:String,start:Int,end:Int):Boolean{
        var cursor=start
        while(cursor<end){
            val cp=text.codePointAt(cursor)
            if(cp==0x200D||cp==0x200C)return false
            if(!extension(cp)&&!Character.isWhitespace(cp)&&!Character.isSpaceChar(cp)&&Character.getType(cp) !in setOf(
                    Character.START_PUNCTUATION.toInt(),Character.END_PUNCTUATION.toInt(),Character.CONNECTOR_PUNCTUATION.toInt(),
                    Character.DASH_PUNCTUATION.toInt(),Character.INITIAL_QUOTE_PUNCTUATION.toInt(),Character.FINAL_QUOTE_PUNCTUATION.toInt(),
                    Character.OTHER_PUNCTUATION.toInt()))return false
            cursor+=Character.charCount(cp)
        }
        return true
    }

    /** A genuinely qualified English interval need not have an authored
     * sentence delimiter. Preserve it in place instead of passing its words
     * through a Korean/Japanese/Chinese model. Short names and other
     * unqualified Latin atoms remain part of the ordinary source context;
     * an independently bounded foreign/ambiguous prose sentence is held. */
    fun planReading(text:String,inline:String?,edition:String?,terms:Map<String,String>,
                    originalContext:List<String> = emptyList(),assess:(String)->LatinDecision):List<Span>?{
        if(!NexusTranslationQueue.hasCjk(text))return null
        val mixed=NexusTranslationQueue.scriptEvidence(text).mixed
        // Page-level publisher language is useful prior information, not
        // authority to ignore an independently observed second script.
        val localEdition=if(mixed&&inline==null)"mul" else edition
        val protected=BitSet();NexusLorePolicy.occurrences(text,terms){start,end,_->protected.set(start+1,end)}
        val english=mutableListOf<Span>()
        var runStart=0;var cursor=0
        fun latinLetter(cp:Int)=Character.isLetter(cp)&&Character.UnicodeScript.of(cp)==Character.UnicodeScript.LATIN
        fun consider(end:Int){
            if(end<=runStart)return
            var at=runStart;var first=-1;var letters=0;var words=0;var word=false
            while(at<end){
                val cp=text.codePointAt(at);val isLatin=latinLetter(cp)
                if(isLatin){if(first<0)first=at;letters++;if(!word)words++;word=true}
                else if(Character.isWhitespace(cp)||Character.isSpaceChar(cp))word=false
                at+=Character.charCount(cp)
            }
            if(letters==0)return
            // Leading closing punctuation belongs to the preceding CJK
            // utterance. Keep opening quote/bracket of an English run with
            // that run; never move a word or modify the source bytes.
            var start=first
            while(start>runStart&&text[start-1] in "\"'“‘([{「『")start--
            if(protected.get(start)||protected.get(end)||start>0&&extension(text.codePointAt(start))||
                end<text.length&&extension(text.codePointAt(end)))return
            val literal=text.substring(start,end)
            var prior=start
            while(prior>0){val cp=text.codePointBefore(prior);if(!Character.isWhitespace(cp)&&!Character.isSpaceChar(cp))break;prior-=Character.charCount(cp)}
            val before=if(prior==0)null else text[prior-1]
            val boundedStart=before==null||before in "。！？.!?；;"
            val boundedEnd=end==text.length||literal.trimEnd().lastOrNull()?.let{it in ".!?。！？；;"}==true
            val decision=assess(literal)
            if(decision==LatinDecision.PRESERVE&&(words>=2||boundedStart&&boundedEnd)||
                decision==LatinDecision.ATTESTED&&boundedStart&&boundedEnd){english.add(Span(start,end,null,true));return}
            if(decision==LatinDecision.CONTRADICTED)throw NexusBookEnglishStaging.Incomplete("An independently observed Latin-language interval is not verified English")
            if(boundedStart&&boundedEnd&&words>=2)throw NexusBookEnglishStaging.Incomplete("A distinct Latin-language source sentence has no independently established English wording")
        }
        while(cursor<text.length){
            val cp=text.codePointAt(cursor)
            if(Character.isLetter(cp)&&!latinLetter(cp)){
                consider(cursor);runStart=cursor+Character.charCount(cp)
            }
            cursor+=Character.charCount(cp)
        }
        consider(text.length)
        if(english.isEmpty())return plan(text,inline,localEdition,terms,originalContext)
        val out=ArrayList<Span>();var offset=0
        fun append(end:Int){
            if(end<=offset)return
            val literal=text.substring(offset,end)
            if(NexusTranslationQueue.scriptEvidence(literal).mixed){
                val spans=plan(literal,inline,localEdition,terms,originalContext+text)
                    ?:throw NexusBookEnglishStaging.Incomplete("An original-language interval has unresolved script-transition boundaries")
                out.addAll(spans.map{it.copy(start=it.start+offset,end=it.end+offset)})
            }else{
                val language=if(NexusTranslationQueue.hasCjk(literal))NexusBookEnglishStaging.sourceLanguage(literal,inline,localEdition)else null
                out.add(Span(offset,end,language))
            }
            offset=end
        }
        for(span in english){append(span.start);out.add(span);offset=span.end}
        append(text.length)
        return out
    }

    /** Learn a passage-local source boundary from recurring exact original
     * fragments, without consulting generated translations. Only clauses
     * containing one decisive script are observations; an undelimited mixed
     * clause cannot teach itself. Distinct original clauses must support
     * the same anchored fragment, and contradictory assignments abstain.
     * The vocabulary is derived from the current source, not a token list. */
    private class BoundaryEvidence(text:String,originalContext:List<String>){
        private val clauses=linkedMapOf<String,MutableSet<String>>()
        // Phrase custody from distinct, unmixed source clauses. These are
        // actual contiguous Han runs bracketed by independently decisive
        // script or separators, not a generic list of Chinese/Japanese words.
        private val runSupport=linkedMapOf<String,MutableMap<String,Int>>()
        init{
            // The caller supplies only exact original neighbours from the same
            // admitted reading edition, never an English target or a guessed
            // language label. Deduplication below counts each clause once even
            // when it is present in the current node and its retained context.
            val boundaries=Regex("[。！？!?；;\\r\\n]+")
            for(clause in (sequenceOf(text)+originalContext.asSequence()).flatMap{boundaries.splitToSequence(it)}){
                if(Thread.currentThread().isInterrupted)throw InterruptedException()
                val scripts=mutableSetOf<String>()
                val points=clause.codePoints().iterator()
                while(points.hasNext())decisive(points.nextInt())?.let{scripts.add(it)}
                if(scripts.size==1){
                    val script=scripts.single()
                    val literal=clause.trim()
                    if(literal.isNotEmpty()&&clauses.getOrPut(script){linkedSetOf()}.add(literal)){
                        val runs=linkedSetOf<String>();var at=0;var beginning=-1
                        while(at<literal.length){
                            val cp=literal.codePointAt(at);val han=Character.UnicodeScript.of(cp)==Character.UnicodeScript.HAN
                            if(han&&beginning<0)beginning=at
                            if(!han&&beginning>=0){runs.add(literal.substring(beginning,at));beginning=-1}
                            at+=Character.charCount(cp)
                        }
                        if(beginning>=0)runs.add(literal.substring(beginning))
                        val support=runSupport.getOrPut(script){linkedMapOf()}
                        for(run in runs)if(run.codePointCount(0,run.length)>=2)support[run]=(support[run]?:0)+1
                    }
                }
            }
        }
        // A probe that stops inside a shared-script run isn't independent
        // evidence for a lexical boundary. The adjacent glyph itself must
        // be a definite script anchor or a genuine separator.
        private fun boundary(cp:Int)=decisive(cp)!=null||(!Character.isLetterOrDigit(cp)&&!extension(cp))
        private fun supports(language:String,probe:String,left:Boolean):Boolean{
            if(probe.isEmpty())return false
            var supporting=0
            for(clause in clauses[language].orEmpty()){
                if(Thread.currentThread().isInterrupted)throw InterruptedException()
                var at=clause.indexOf(probe)
                while(at>=0){
                    val end=at+probe.length
                    val outside=if(left){end==clause.length||boundary(clause.codePointAt(end))}
                        else{at==0||boundary(clause.codePointBefore(at))}
                    if(outside){supporting++;break}
                    at=clause.indexOf(probe,at+1)
                }
                if(supporting>=2)return true
            }
            return false
        }
        /** Independently witnessed multi-character runs can compose an
         * unfamiliar shared-Han phrase. Use dynamic reachability instead of
         * greedy segmentation: every admitted run needs two distinct source
         * clauses and NONE in the competing script. Every readable glyph
         * must be covered, and cut() still rejects competing ownership. */
        private fun reachable(text:String,start:Int,end:Int,language:String,forward:Boolean):BitSet{
            val competing=runSupport.filterKeys{it!=language}.values
            val vocabulary=runSupport[language].orEmpty().filter{(run,count)->count>=2&&competing.none{it.containsKey(run)}}.keys
                .groupBy{run->if(forward)run.codePointAt(0)else run.codePointBefore(run.length)}
            val reached=BitSet(end-start+1);reached.set(if(forward)0 else end-start)
            var at=if(forward)start else end
            while(if(forward)at<end else at>start){
                if(Thread.currentThread().isInterrupted)throw InterruptedException()
                val cp=if(forward)text.codePointAt(at)else text.codePointBefore(at)
                val advance=if(forward)Character.charCount(cp)else -Character.charCount(cp)
                if(reached.get(at-start)){
                    if(!Character.isLetterOrDigit(cp)&&!extension(cp))reached.set(at+advance-start)
                    else if(Character.UnicodeScript.of(cp)==Character.UnicodeScript.HAN){
                        for(run in vocabulary[cp].orEmpty()){
                            val from=if(forward)at else at-run.length;val to=from+run.length
                            if(from>=start&&to<=end&&text.regionMatches(from,run,0,run.length))
                                reached.set((if(forward)to else from)-start)
                        }
                    }
                }
                at+=advance
            }
            return reached
        }
        fun cut(text:String,leftAnchor:Int,afterLeft:Int,rightAnchor:Int,leftLanguage:String,rightLanguage:String,protected:BitSet):Int?{
            if(leftAnchor<0||afterLeft>rightAnchor)return null
            val afterRight=rightAnchor+Character.charCount(text.codePointAt(rightAnchor))
            val shared=text.substring(afterLeft,rightAnchor)
            // This evidence only resolves a real shared-script interval;
            // names, ASCII numbers and other foreign words require a
            // different source authority.
            if(shared.codePoints().anyMatch{cp->Character.isLetterOrDigit(cp)&&Character.UnicodeScript.of(cp)!=Character.UnicodeScript.HAN})return null
            val leftReach=reachable(text,afterLeft,rightAnchor,leftLanguage,true)
            val rightReach=reachable(text,afterLeft,rightAnchor,rightLanguage,false)
            var selected:Int?=null
            var candidate=afterLeft
            while(candidate<=rightAnchor){
                if(Thread.currentThread().isInterrupted)throw InterruptedException()
                if(!protected.get(candidate)&&!extension(text.codePointAt(candidate))){
                    val left=text.substring(afterLeft,candidate);val right=text.substring(candidate,rightAnchor)
                    val leftHas=left.codePoints().anyMatch{Character.UnicodeScript.of(it)==Character.UnicodeScript.HAN}
                    val rightHas=right.codePoints().anyMatch{Character.UnicodeScript.of(it)==Character.UnicodeScript.HAN}
                    val leftOK=!leftHas||supports(leftLanguage,text.substring(leftAnchor,candidate),true)||leftReach.get(candidate-afterLeft)
                    val rightOK=!rightHas||supports(rightLanguage,text.substring(candidate,afterRight),false)||rightReach.get(candidate-afterLeft)
                    if(leftOK&&rightOK){
                        // Ignore a mere movement of punctuation/space;
                        // different ownership of readable glyphs is a real
                        // competing interpretation and must be withheld.
                        val prior=selected
                        if(prior!=null&&text.substring(prior,candidate).codePoints().anyMatch{Character.isLetterOrDigit(it)})return null
                        selected=candidate
                    }
                }
                if(candidate==rightAnchor)break
                candidate+=Character.charCount(text.codePointAt(candidate))
            }
            return selected
        }
    }

    fun plan(text:String,inline:String?,edition:String?,terms:Map<String,String>,originalContext:List<String> = emptyList()):List<Span>? {
        if(!NexusTranslationQueue.scriptEvidence(text).mixed)return null
        val protected=BitSet()
        NexusLorePolicy.occurrences(text,terms){start,end,_->protected.set(start+1,end)}
        val spans=ArrayList<Span>()
        val evidence by lazy{BoundaryEvidence(text,originalContext)}
        var start=0
        fun emit(end:Int):Boolean {
            if(end<=start)return true
            if(end<text.length&&(protected.get(end)||extension(text.codePointAt(end))))return false
            val literal=text.substring(start,end)
            if(NexusTranslationQueue.scriptEvidence(literal).mixed)return false
            val language=if(NexusTranslationQueue.hasCjk(literal))try{
                NexusBookEnglishStaging.sourceLanguage(literal,inline,edition)
            }catch(_:NexusBookEnglishStaging.Incomplete){return false}else null
            spans.add(Span(start,end,language));start=end
            return true
        }
        fun append(end:Int):Boolean {
            if(!NexusTranslationQueue.scriptEvidence(text.substring(start,end)).mixed)return emit(end)
            var priorLanguage:String?=null
            var priorEnd=start
            var priorAnchor=-1
            var cursor=start
            while(cursor<end){
                val cp=text.codePointAt(cursor)
                val lang=decisive(cp)
                if(lang!=null){
                    if(priorLanguage!=null&&priorLanguage!=lang){
                        // Unique adjacent transition, or a gap containing
                        // only separator/format glyphs. Do not assign shared
                        // Han words by proximity or consult a prior predicted
                        // translation as if it were source-language evidence.
                        val cut=if(bridgeIsBounded(text,priorEnd,cursor))cursor else
                            evidence.cut(text,priorAnchor,priorEnd,cursor,priorLanguage,lang,protected)?:return false
                        if(!emit(cut))return false
                    }
                    priorLanguage=lang
                    priorAnchor=cursor
                    priorEnd=cursor+Character.charCount(cp)
                }
                cursor+=Character.charCount(cp)
            }
            return emit(end)
        }
        var cut=0
        while(cut<text.length){
            val ch=text[cut];cut++
            // Durable source delimiters supply additional evidence for
            // otherwise ambiguous Han-only sentence boundaries.
            val cjkPeriod=ch=='.'&&cut>=2&&NexusTranslationQueue.hasCjk(text.substring(cut-2,cut-1))&&
                (cut==text.length||text[cut].isWhitespace()||NexusTranslationQueue.hasCjk(text.substring(cut,cut+1)))
            if(ch !in "。！？!?；;\r\n"&&!cjkPeriod)continue
            while(cut<text.length&&text[cut] in "。！？!?；;\r\n」』）)]}\u2019\u201D")cut++
            if(cut<text.length&&protected.get(cut))continue
            if(!append(cut))return null
        }
        if(!append(text.length))return null
        if(spans.mapNotNull{it.language}.toSet().size<2)return null
        return spans
    }
}
