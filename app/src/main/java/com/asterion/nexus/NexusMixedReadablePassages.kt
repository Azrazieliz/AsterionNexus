package com.asterion.nexus

import java.util.BitSet

/** An actual source occurrence may contain independently delimited sentences
 * in more than one script even when it is a single XML text node or OCR line.
 * Do not turn a script switch into an arbitrary word boundary: only durable
 * source separators outside approved terminology are eligible cuts. Every
 * resulting source span must be admitted by the same language authority as
 * ordinary prose. Unseparated code-switching and ambiguous Han-only wording
 * remain unresolved rather than being sent to a guessed native model. */
internal object NexusMixedReadablePassages {
    data class Span(val start:Int,val end:Int,val language:String?)

    fun plan(text:String,inline:String?,edition:String?,terms:Map<String,String>):List<Span>? {
        if(!NexusTranslationQueue.scriptEvidence(text).mixed)return null
        val protected=BitSet()
        NexusLorePolicy.occurrences(text,terms){start,end,_->protected.set(start+1,end)}
        val spans=ArrayList<Span>()
        var start=0
        fun append(end:Int):Boolean {
            if(end<=start)return true
            val literal=text.substring(start,end)
            if(NexusTranslationQueue.scriptEvidence(literal).mixed)return false
            val language=if(NexusTranslationQueue.hasCjk(literal))try{
                NexusBookEnglishStaging.sourceLanguage(literal,inline,edition)
            }catch(_:NexusBookEnglishStaging.Incomplete){return false}else null
            spans.add(Span(start,end,language));start=end
            return true
        }
        var cut=0
        while(cut<text.length){
            val ch=text[cut];cut++
            // These are actual sentence/explicit paragraph delimiters, not
            // spaces between words or changes of Unicode script. Follow a
            // closing quotation mark belonging to that same sentence.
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
