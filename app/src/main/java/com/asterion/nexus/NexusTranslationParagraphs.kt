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
                append(if (translate) infer(part.trim()) else part.trim())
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
}
