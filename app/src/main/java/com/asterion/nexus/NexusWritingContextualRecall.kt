package com.asterion.nexus

import java.text.BreakIterator
import java.text.Normalizer
import java.util.Locale
import kotlin.math.sqrt

/**
 * Manuscript-local distributional retrieval from literal, unannotated prose.
 * Independent source clauses give a word's directional context; shared
 * contexts may retrieve a passage using different vocabulary. This does not
 * assert aliases, canonical facts, or identity, and never enters training or
 * Knowledge. The original exact passage is the only evidence carried forward.
 */
internal object NexusWritingContextualRecall {
    const val POLICY = "literal-context-contrast/1"
    data class Source(val section: Int, val literal: String)
    private data class Context(val side: Int, val word: String)
    private class Term {
        val clauses = HashSet<Int>()
        val contexts = HashMap<Context, MutableSet<Int>>()
        val sections = HashSet<Int>()
    }

    fun evidence(query: String, sources: Sequence<Source>, memoryBytes: Long,
                 checkCancellation: () -> Unit = {}): Map<Int, Map<String, Double>> {
        if (memoryBytes <= 0) return emptyMap()
        val queryWords = tokens(query).toSet()
        if (queryWords.isEmpty()) return emptyMap()
        val terms = HashMap<String, Term>()
        val clauses = HashMap<List<String>, Int>()
        val contextFrequency = HashMap<Context, Int>()
        var remaining = memoryBytes
        fun charge(bytes: Long): Boolean {
            if (bytes > remaining) return false
            remaining -= bytes
            return true
        }
        for (source in sources) {
            checkCancellation()
            val sentences = BreakIterator.getSentenceInstance(Locale.ROOT).apply { setText(source.literal) }
            var start = sentences.first()
            var end = sentences.next()
            while (end != BreakIterator.DONE) {
                val words = tokens(source.literal.substring(start, end))
                if (words.isNotEmpty()) {
                    // Duplicate source clauses are not additional witnesses,
                    // while their retained sections can still be retrieved.
                    val clause = clauses[words] ?: run {
                        if (!charge(128 + words.sumOf { 64L + it.length * 2L })) return emptyMap()
                        clauses.size.also { clauses[words] = it }
                    }
                    for ((i, word) in words.withIndex()) {
                        val term = terms[word] ?: run {
                            if (!charge(256 + 2L * word.length)) return emptyMap()
                            Term().also { terms[word] = it }
                        }
                        if (term.clauses.add(clause) && !charge(48)) return emptyMap()
                        if (term.sections.add(source.section) && !charge(48)) return emptyMap()
                        for (offset in -2..2) {
                            if (offset == 0) continue
                            val neighbor = words.getOrNull(i + offset) ?: continue
                            if (neighbor == word) continue
                            val context = Context(offset, neighbor)
                            val witnesses = term.contexts[context] ?: run {
                                if (!charge(208 + 2L * neighbor.length)) return emptyMap()
                                contextFrequency[context] = (contextFrequency[context] ?: 0) + 1
                                HashSet<Int>().also { term.contexts[context] = it }
                            }
                            if (witnesses.add(clause) && !charge(48)) return emptyMap()
                        }
                    }
                }
                checkCancellation()
                start = end
                end = sentences.next()
            }
        }
        // Inverted context postings avoid pairwise comparisons over the
        // complete vocabulary. They contain only source-observed contexts.
        val postings = HashMap<Context, MutableList<String>>()
        for ((word, term) in terms) for (context in term.contexts.keys) {
            if (!charge(72)) return emptyMap()
            postings.getOrPut(context) { ArrayList() }.add(word)
        }
        val scores = HashMap<Int, MutableMap<String, Double>>()
        for (word in queryWords) {
            checkCancellation()
            val original = terms[word] ?: continue
            if (original.clauses.size < 2) continue
            val candidates = HashMap<String, MutableSet<Context>>()
            for (context in original.contexts.keys) for (alternative in postings[context].orEmpty()) {
                if (alternative in queryWords) continue
                val other = terms.getValue(alternative)
                if (other.clauses.size < 2) continue
                // Shared occurrence isn't independent support for substitution.
                if (original.clauses.all { it in other.clauses } ||
                    other.clauses.all { it in original.clauses }) continue
                val overlap = candidates.getOrPut(alternative) { HashSet() }
                if (overlap.add(context) && !charge(72)) return emptyMap()
            }
            fun weight(c: Context) = 1.0 / sqrt(contextFrequency.getValue(c).toDouble())
            val originalMass = original.contexts.keys.sumOf(::weight)
            for ((alternative, overlap) in candidates) {
                // Both directions and distinct lexical anchors are required:
                // one recurring neighboring word cannot establish an edge.
                if (overlap.none { it.side < 0 } || overlap.none { it.side > 0 } ||
                    overlap.map { it.word }.distinct().size < 2) continue
                val other = terms.getValue(alternative)
                // Shared features must be observed across independent clauses
                // on both sides, not just one coincidentally similar sentence.
                fun independentSupport(term: Term, opponent: Term): Boolean {
                    var witness: Int? = null
                    for (context in overlap) for (clause in term.contexts.getValue(context)) {
                        if (clause in opponent.clauses) continue
                        if (witness == null) witness = clause
                        else if (witness != clause) return true
                    }
                    return false
                }
                if (!independentSupport(original, other) || !independentSupport(other, original)) continue
                val mass = overlap.sumOf(::weight)
                val denominator = sqrt(originalMass * other.contexts.keys.sumOf(::weight))
                val score = (mass / denominator).coerceIn(0.0, 1.0)
                for (section in other.sections) if (section !in original.sections) {
                    val evidence = scores.getOrPut(section) { HashMap() }
                    if (word !in evidence && !charge(128)) return emptyMap()
                    evidence[word] = maxOf(evidence[word] ?: 0.0, score)
                }
            }
        }
        return scores
    }

    private fun tokens(text: String): List<String> {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFC).lowercase(Locale.ROOT)
        val boundaries = BreakIterator.getWordInstance(Locale.ROOT).apply { setText(normalized) }
        val result = ArrayList<String>()
        var start = boundaries.first()
        var end = boundaries.next()
        while (end != BreakIterator.DONE) {
            val part = normalized.substring(start, end)
            if (part.codePoints().anyMatch { Character.isLetterOrDigit(it) }) result += part
            start = end
            end = boundaries.next()
        }
        return result
    }
}
