package com.asterion.nexus

/** Give the embedded translator neighbouring sentences where a text node permits it. */
internal object NexusTranslationParagraphs {
    private val lineBreak = Regex("\\r\\n|\\r|\\n")
    private val sentenceEnd = Regex("(?<=[。！？!?])")

    fun translate(text: String, fits: (String) -> Boolean, infer: (String) -> String): String {
        if (!NexusTranslationQueue.hasCjk(text)) return text
        return buildString {
            var from = 0
            for (separator in lineBreak.findAll(text)) {
                append(translateLine(text.substring(from, separator.range.first), fits, infer))
                append(separator.value)
                from = separator.range.last + 1
            }
            append(translateLine(text.substring(from), fits, infer))
        }
    }

    private fun translateLine(line: String, fits: (String) -> Boolean, infer: (String) -> String): String {
        if (!NexusTranslationQueue.hasCjk(line)) return line
        val source = line.trim()
        val lead = line.takeWhile(Char::isWhitespace)
        val tail = line.takeLastWhile(Char::isWhitespace)
        if (fits(source)) return lead + infer(source) + tail

        val segments = sentenceEnd.split(source).filter(String::isNotBlank)
        return buildString {
            append(lead)
            var buffered = ""
            fun emit(part: String, translate: Boolean) {
                if (part.isBlank()) return
                val hasExplicitSeparator = part.first().isWhitespace()
                if (isNotEmpty() && !last().isWhitespace() && !hasExplicitSeparator) append(' ')
                append(part.takeWhile(Char::isWhitespace))
                append(if (translate) inferBounded(part.trim(),fits,infer) else part.trim())
            }
            for (segment in segments) {
                if (!NexusTranslationQueue.hasCjk(segment)) {
                    emit(buffered, true)
                    buffered = ""
                    emit(segment, false)
                } else if (buffered.isBlank() || fits((buffered + segment).trim())) {
                    buffered += segment
                } else {
                    emit(buffered, true)
                    buffered = segment
                }
            }
            emit(buffered, true)
            append(tail)
        }
    }
    /** A single long sentence may exceed the model's real token limit.
     * Split only at Unicode code-point boundaries, preferring punctuation
     * and spaces. Never pass an oversized span or silently drop characters. */
    internal fun inferBounded(source:String,fits:(String)->Boolean,infer:(String)->String):String{
        if(fits(source))return infer(source)
        val points=source.codePoints().toArray()
        var start=0
        val output=StringBuilder()
        while(start<points.size){
            if(Thread.currentThread().isInterrupted)throw InterruptedException("Translation interrupted")
            var low=1;var high=points.size-start;var accepted=0
            while(low<=high){
                val middle=low+(high-low)/2
                if(fits(String(points,start,middle))){accepted=middle;low=middle+1}else high=middle-1
            }
            require(accepted>0){"Source character exceeds translation token budget"}
            var length=accepted
            if(start+accepted<points.size){
                for(i in accepted downTo maxOf(1,accepted*2/3)){
                    val code=points[start+i-1]
                    if(Character.isWhitespace(code)||code in intArrayOf(0x3001,0x3002,0xff0c,0xff1b,44,59)){
                        if(fits(String(points,start,i))){length=i;break}
                    }
                }
            }
            val part=String(points,start,length)
            val translated=if(NexusTranslationQueue.hasCjk(part))infer(part) else part
            if(output.isNotEmpty()&&!output.last().isWhitespace()&&translated.isNotEmpty()&&!translated.first().isWhitespace())output.append(' ')
            output.append(translated)
            start+=length
        }
        return output.toString()
    }

}
