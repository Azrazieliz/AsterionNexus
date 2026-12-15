package com.asterion.nexus

import java.util.BitSet

/** Use the *same* literal, longest-first matches as the approved glossary.
 * Sentence delimiters, spaces and model windows may not cut through them.
 * Keep using the normal aligned passage route (including the owner's edits)
 * even when a spelling occupies the entire inference window by itself. */
internal object NexusProseSpans {
    const val MARKER = ":whole-terms-v1"
    private val breaks=Regex("\\r\\n|\\r|\\n")
    private const val SENTENCE="。！？!?"
    private const val PHRASE="、，；,;"

    fun translate(text:String, terms:Map<String,String>, fits:(String)->Boolean, stop:()->Boolean,
                  infer:(String)->String):String {
        if(terms.isEmpty() || !NexusTranslationQueue.hasCjk(text))
            return NexusTranslationParagraphs.translate(text,fits,infer)
        return buildString {
            var start=0
            fun line(end:Int) {
                if(stop() || Thread.currentThread().isInterrupted)throw InterruptedException()
                val original=text.substring(start,end)
                val blocked=BitSet()
                NexusLorePolicy.occurrences(original,terms){first,after,_->
                    blocked.set(first+1,after)
                }
                if(blocked.isEmpty)append(NexusTranslationParagraphs.translate(original,fits,infer))
                else append(partition(original,blocked,terms,fits,stop,infer))
            }
            for(separator in breaks.findAll(text)){
                line(separator.range.first)
                append(separator.value)
                start=separator.range.last+1
            }
            line(text.length)
        }
    }

    private fun partition(source:String,blocked:BitSet,terms:Map<String,String>,
                          fits:(String)->Boolean,stop:()->Boolean,infer:(String)->String):String {
        val out=StringBuilder()
        var start=0
        fun active(){
            if(stop() || Thread.currentThread().isInterrupted)throw InterruptedException()
        }
        // UTF-16 indices, with no array of all code points. A retained spelling
        // and a grapheme extension at its boundary stay in the same window.
        fun edge(candidate:Int):Int{
            var at=blocked.previousClearBit(candidate)
            while(at>start && at<source.length){
                val cp=source.codePointAt(at)
                if(!Character.isLowSurrogate(source[at]) && cp!=0x200d && source[at-1]!='\u200d' &&
                    Character.getType(cp)!=Character.NON_SPACING_MARK.toInt() &&
                    Character.getType(cp)!=Character.COMBINING_SPACING_MARK.toInt() &&
                    Character.getType(cp)!=Character.ENCLOSING_MARK.toInt())break
                at=blocked.previousClearBit(at-1)
            }
            return maxOf(at,start)
        }
        fun allowed(end:Int):Boolean {
            if(end<=start)return false
            active()
            val value=source.substring(start,end).trim()
            // Exact terms are returned by NexusLoreStore before decoding.
            return value in terms || value.isEmpty() || fits(value)
        }
        while(start<source.length){
            active()
            // Bound tokenizer probes to a growing prefix of this window. A
            // rejected cut never goes to the decoder; token counts need not
            // be monotonic. Each chosen endpoint was individually admitted.
            var low=start
            var probe=start+minOf(64,source.length-start)
            while(true){
                val at=edge(probe)
                if(at>low && !allowed(at)){
                    var left=low+1
                    var high=at-1
                    while(left<=high){
                        val mid=left+(high-left)/2
                        val next=edge(mid)
                        // A whole protected spelling can collapse many probes
                        // to the left edge. Continue past the plateau to find
                        // the first complete term instead of rejecting it.
                        if(next<=low || allowed(next)){
                            low=maxOf(low,next)
                            left=mid+1
                        }else high=next-1
                    }
                    break
                }
                low=maxOf(low,at)
                if(probe==source.length)break
                probe+=minOf(probe-start,source.length-probe)
            }
            require(low>start){"An indivisible text span exceeds the translator's context. Check the original and glossary."}
            var cut=low
            if(low<source.length){
                val minimum=start+maxOf(1,(low-start)*2/3)
                var pause=0
                var at=low
                while(at>=minimum){
                    val last=source[at-1]
                    if(last in SENTENCE && allowed(at)){cut=at;pause=0;break}
                    if(pause==0 && (last.isWhitespace() || last in PHRASE) && allowed(at))pause=at
                    at=edge(at-1)
                }
                if(pause!=0)cut=pause
            }
            val fragment=source.substring(start,cut)
            val changed=if(NexusTranslationQueue.hasCjk(fragment)){
                fragment.takeWhile(Char::isWhitespace)+infer(fragment.trim())+fragment.takeLastWhile(Char::isWhitespace)
            }else fragment
            if(out.isNotEmpty() && !out.last().isWhitespace() && changed.isNotEmpty() &&
                !changed.first().isWhitespace() && changed.first() !in ".,;:!?)]}」』。！？、" &&
                out.last() !in "([{「『")out.append(' ')
            out.append(changed)
            start=cut
        }
        return out.toString()
    }
}
