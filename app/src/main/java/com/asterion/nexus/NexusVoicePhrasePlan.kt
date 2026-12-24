package com.asterion.nexus

import java.text.BreakIterator
import java.util.Locale

/** Editorial text boundaries only. No inferred phones and no synthetic
 * continuation. A split remains an editable owner draft until used. */
internal object NexusVoicePhrasePlan {
    data class Draft(val text:String,val created:Int)
    private fun utf8At(text:String):IntArray{
        val out=IntArray(text.length+1)
        var at=0
        while(at<text.length){
            val scalar=text.codePointAt(at)
            require(scalar !in 0xd800..0xdfff){"A phrase contains an incomplete Unicode character"}
            val width=Character.charCount(scalar)
            if(width==2)out[at+1]=out[at]
            out[at+width]=Math.addExact(out[at],when{
                scalar<=0x7f->1
                scalar<=0x7ff->2
                scalar<=0xffff->3
                else->4
            })
            at+=width
        }
        return out
    }
    private fun ends(iterator:BreakIterator,text:String):IntArray{
        iterator.setText(text)
        val bounds=ArrayList<Int>()
        var at=iterator.first()
        while(at!=BreakIterator.DONE){
            if(at>0&&(at==text.length||!text[at].isLowSurrogate()))bounds.add(at)
            at=iterator.next()
        }
        return bounds.toIntArray()
    }
    private fun lastFit(bounds:IntArray,byteAt:IntArray,max:Long):Int{
        var lo=0;var hi=bounds.size
        while(lo<hi){
            val mid=(lo+hi) ushr 1
            if(byteAt[bounds[mid]]<=max)lo=mid+1 else hi=mid
        }
        return if(lo==0)0 else bounds[lo-1]
    }
    fun draft(script:String,bytesPerPhrase:Int,check:()->Unit={},literalText:Boolean=false):Draft{
        require(bytesPerPhrase>0&&script.length<=131072&&utf8At(script).last()<=131072)
        val result=ArrayList<String>()
        var created=0
        for(raw in script.lines()){
            check()
            if(raw.isBlank()){result.add(raw);continue}
            val fields=if(literalText)listOf(raw) else raw.split('|',limit=5)
            require(fields.size<=4){"Check the phrase's language, words and explicit controls."}
            val text=(if(fields.size==1)fields[0] else fields[1]).trim()
            require(text.isNotEmpty()){"A phrase has no words"}
            val byteAt=utf8At(text)
            if(byteAt.last()<=bytesPerPhrase){result.add(raw);continue}
            if(fields.size>2&&fields.drop(2).any{it.isNotBlank()})
                throw IllegalArgumentException("Keep explicit phone and note pairs together. Split this corrected or sung phrase yourself.")
            val language=if(fields.size>1)fields[0].trim() else ""
            val locale=language.takeIf{it.isNotEmpty()}?.let(Locale::forLanguageTag)?:Locale.ROOT
            val sentences=ends(BreakIterator.getSentenceInstance(locale),text)
            val lines=ends(BreakIterator.getLineInstance(locale),text)
            var previous=0
            var parts=0
            while(previous<text.length){
                check()
                val cut=byteAt[previous].toLong()+bytesPerPhrase
                val end=if(byteAt.last()<=cut)text.length else
                    lastFit(sentences,byteAt,cut).takeIf{it>previous}?:lastFit(lines,byteAt,cut)
                require(end>previous){"One text segment cannot fit without cutting an acquired phrase. Add a meaningful break or edit that segment."}
                val section=text.substring(previous,end).trim()
                if(section.isNotEmpty()){
                    result.add(if(fields.size>1)language+" | "+section else section)
                    parts++
                }
                previous=end
            }
            created=Math.addExact(created,parts-1)
        }
        require(result.count{it.isNotBlank()}<=1024){"Keep at most 1,024 phrases in this retained performance."}
        val next=result.joinToString("\n")
        require(utf8At(next).last()<=131072){"The proposed editable dialogue is larger than the retained script allowance."}
        return Draft(next,created)
    }

    /** Plan actual learned pronunciation and timing before rendering any
     * phrase. Split only where the exact native planner cannot cover the
     * original; don't guess a phone count from the number of characters. */
    fun measuredDraft(script:String,check:()->Unit={},fits:(String)->Boolean):Draft{
        val rows=NexusVoiceScript.rows(script,true)
        val output=ArrayList<String>()
        val pending=java.util.ArrayDeque<String>()
        for(line in rows.asReversed())pending.addFirst(line.getString("text"))
        while(pending.isNotEmpty()){
            check()
            val text=pending.removeFirst()
            if(fits(text)){output.add(text);continue}
            val sentence=ends(BreakIterator.getSentenceInstance(Locale.ROOT),text)
            val word=ends(BreakIterator.getLineInstance(Locale.ROOT),text)
            val cut=(sentence.filter{it in 1 until text.length}.ifEmpty{word.filter{it in 1 until text.length}})
                .minByOrNull{kotlin.math.abs(it-text.length/2)}
                ?:error("The acquired Voice cannot yet plan this complete text segment: "+text.take(80))
            val left=text.substring(0,cut).trimEnd();val right=text.substring(cut).trimStart()
            require(left.isNotEmpty()&&right.isNotEmpty())
            require(output.size+pending.size+2<=1024){"The actual native plan exceeds one retained performance; split it into separate takes."}
            pending.addFirst(right);pending.addFirst(left)
        }
        return Draft(output.joinToString("\n"),output.size-rows.size)
    }
}
