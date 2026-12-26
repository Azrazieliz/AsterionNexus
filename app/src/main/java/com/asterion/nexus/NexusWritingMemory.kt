package com.asterion.nexus

import java.text.Normalizer
import java.util.Locale
import kotlin.math.ln

/** Manuscript-local incremental term memory. Only verified effective passages
 * enter it. The model's own earlier literals are context, not training data or
 * new canonical Knowledge. Frequencies are acquired once per exact source.
 * Selection uses term rarity across the manuscript, not a fixed vocabulary. */
internal object NexusWritingMemory {
    data class Profile(val frequencies:Map<String,Int>,val length:Int)
    data class Passage(val section:Int,val sha:String,val bytes:Long,val profile:Profile)

    fun profile(text:String):Profile {
        val words=Regex("[\\p{L}\\p{N}\\p{M}]+")
        val counts=mutableMapOf<String,Int>()
        var length=0
        val body=Normalizer.normalize(text,Normalizer.Form.NFC).lowercase(Locale.ROOT)
        for(match in words.findAll(body)){
            val word=match.value
            // Scripts without spaces benefit from adjacent scalar pairs;
            // keep the word too, with no external tokenizer or dictionary.
            fun add(key:String){counts[key]=(counts[key]?:0)+1;length++}
            add(word)
            if(word.codePoints().anyMatch{Character.UnicodeScript.of(it) in setOf(Character.UnicodeScript.HAN,Character.UnicodeScript.HIRAGANA,Character.UnicodeScript.KATAKANA)}){
                val chars=word.codePoints().toArray()
                for(i in 0 until chars.lastIndex)add(String(chars,i,2))
            }
        }
        return Profile(counts,length)
    }

    /** BM25 evidence with diminishing returns for duplicate term coverage.
     * A term that occurs in every eligible passage contributes less. A new
     * passage is selected only when it adds evidence the prior choice lacks.
     * Return chronological order for the actual native continuation. */
    fun select(query:Profile,passages:List<Passage>,available:Long):List<Passage>{
        if(passages.isEmpty()||query.length==0||available<=0)return emptyList()
        val df=mutableMapOf<String,Int>()
        for(p in passages)for(key in p.profile.frequencies.keys)if(key in query.frequencies)df[key]=(df[key]?:0)+1
        val mean=passages.map{it.profile.length.toDouble()}.average().coerceAtLeast(1.0)
        val n=passages.size.toDouble()
        val candidates=passages.mapNotNull{p->
            val evidence=mutableMapOf<String,Double>()
            for((term,qf) in query.frequencies){
                val tf=p.profile.frequencies[term]?.toDouble()?:continue
                val frequency=df.getValue(term).toDouble()
                // Ignore ubiquitous terms whenever there is contrasting
                // evidence in a multi-passage manuscript.
                if(frequency==n&&n>1)continue
                val idf=ln(1+(n-frequency+0.5)/(frequency+0.5))
                val norm=1.2*(0.25+0.75*p.profile.length/mean)
                evidence[term]=idf*(tf*2.2/(tf+norm))*(1+ln(qf.toDouble()))
            }
            if(evidence.isEmpty())null else p to evidence
        }.toMutableList()
        var remaining=available
        val selected=mutableListOf<Passage>()
        val covered=mutableSetOf<String>()
        while(true){
            val best=candidates.filter{it.first.bytes in 1..remaining}.maxWithOrNull(compareBy<Pair<Passage,Map<String,Double>>>{pair->
                pair.second.filterKeys{it !in covered}.values.sum()
            }.thenBy{it.first.section})?:break
            if(best.second.keys.all{it in covered})break
            selected+=best.first;covered+=best.second.keys;remaining-=best.first.bytes;candidates.remove(best)
        }
        return selected.sortedBy{it.section}
    }
}
