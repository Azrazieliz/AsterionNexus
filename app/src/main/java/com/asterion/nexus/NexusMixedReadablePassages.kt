package com.asterion.nexus

import java.util.BitSet

/** Resolve exact source-language spans without inserting fictitious source
 * delimiters. First respect authored sentence separators. Within a sentence,
 * mutually exclusive script evidence (kana versus hangul) can locate an
 * undelimited change precisely, but cannot resolve a shared Han or Latin
 * word lying between the two languages. Never split an approved term,
 * surrogate pair, combining cluster or ambiguously attributable word. */
internal object NexusMixedReadablePassages {
    data class Span(val start:Int,val end:Int,val language:String?)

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
