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
                    assess:(String)->LatinDecision):List<Span>?{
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
        if(english.isEmpty())return plan(text,inline,localEdition,terms)
        val out=ArrayList<Span>();var offset=0
        fun append(end:Int){
            if(end<=offset)return
            val literal=text.substring(offset,end)
            if(NexusTranslationQueue.scriptEvidence(literal).mixed){
                val spans=plan(literal,inline,localEdition,terms)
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

    fun plan(text:String,inline:String?,edition:String?,terms:Map<String,String>):List<Span>? {
        if(!NexusTranslationQueue.scriptEvidence(text).mixed)return null
        val protected=BitSet()
        NexusLorePolicy.occurrences(text,terms){start,end,_->protected.set(start+1,end)}
        val spans=ArrayList<Span>()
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
                        if(!bridgeIsBounded(text,priorEnd,cursor)||!emit(cursor))return false
                    }
                    priorLanguage=lang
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
