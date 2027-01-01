package com.asterion.nexus

import java.text.Normalizer
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.ln

/** Manuscript-local incremental term memory. Only verified effective passages
 * enter it. The model's own earlier literals are context, not training data or
 * new canonical Knowledge. Frequencies are acquired once per exact source.
 * Selection uses term rarity across the manuscript, not a fixed vocabulary. */
internal object NexusWritingMemory {
    private val words=Regex("[\\p{L}\\p{N}\\p{M}]+")
    private val unsegmentedScripts=setOf(Character.UnicodeScript.HAN,Character.UnicodeScript.HIRAGANA,Character.UnicodeScript.KATAKANA,Character.UnicodeScript.HANGUL,
        Character.UnicodeScript.THAI,Character.UnicodeScript.LAO,Character.UnicodeScript.KHMER,Character.UnicodeScript.MYANMAR)
    data class Profile(val frequencies:Map<String,Int>,val length:Int)
    data class Passage(val section:Int,val sha:String,val bytes:Long,val profile:Profile)
    data class Excerpt(val section:Int,val sourceSha256:String,val startByte:Int,val bytes:Int,val excerptSha256:String){
        init{require(section>=2&&startByte>=0&&bytes>0&&listOf(sourceSha256,excerptSha256).all{it.matches(Regex("[0-9a-f]{64}"))})}
        fun verify(text:String,sourceDigest:String){
            val original=text.toByteArray(Charsets.UTF_8)
            require(sourceDigest==sourceSha256&&hash(original,0,original.size)==sourceSha256&&bytes<=original.size&&startByte<=original.size-bytes)
            require(hash(original,startByte,bytes)==excerptSha256){"Earlier Writing excerpt changed."}
            // Validate independently that the selected bytes are complete
            // Unicode, not a cut codepoint which happens to hash correctly.
            val part=original.copyOfRange(startByte,startByte+bytes)
            require(String(part,Charsets.UTF_8).toByteArray(Charsets.UTF_8).contentEquals(part))
        }
        private fun hash(bytes:ByteArray,start:Int,size:Int):String=MessageDigest.getInstance("SHA-256").run{
            update(bytes,start,size);digest().joinToString(""){(it.toInt()and 255).toString(16).padStart(2,'0')}
        }
    }

    /** Keep only current query terms for candidate ranking; the full acquired
     * manuscript profile may remain cached but does not need to be retained
     * again across thousands of earlier passages. */
    fun matching(profile:Profile,query:Profile)=Profile(profile.frequencies.filterKeys{it in query.frequencies},profile.length)

    /** Cache is bounded by the actual remaining runtime heap, not fixed
     * section counts or text lengths. Eviction only discards a reconstructible
     * lexical profile: the exact source passage is retained elsewhere. */
    class Cache(private val available:()->Long){
        private data class Entry(val profile:Profile,val bytes:Long)
        private val entries=LinkedHashMap<String,Entry>(16,0.75f,true)
        private var used=0L
        fun acquire(sha:String,text:()->String):Profile{
            val grant=(available()/16).coerceAtLeast(0L)
            resize(grant)
            entries[sha]?.let{return it.profile}
            val profile=profile(text())
            val bytes=profile.frequencies.keys.sumOf{it.length.toLong()*2+128L}+128L
            if(bytes<=grant){resize(grant-bytes);entries[sha]=Entry(profile,bytes);used+=bytes}
            return profile
        }
        private fun resize(grant:Long){
            val iterator=entries.entries.iterator()
            while(used>grant&&iterator.hasNext()){used-=iterator.next().value.bytes;iterator.remove()}
        }
    }


    fun profile(text:String):Profile {
        val counts=mutableMapOf<String,Int>()
        var length=0
        val body=Normalizer.normalize(text,Normalizer.Form.NFC).lowercase(Locale.ROOT)
        for(match in words.findAll(body)){
            val word=match.value
            // Scripts without spaces benefit from adjacent scalar pairs;
            // keep the word too, with no external tokenizer or dictionary.
            fun add(key:String){counts[key]=(counts[key]?:0)+1;length++}
            add(word)
            if(word.codePoints().anyMatch{Character.UnicodeScript.of(it) in unsegmentedScripts}){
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
    fun select(query:Profile,passages:List<Passage>,available:Long,semantic:Map<Int,Map<String,Double>> = emptyMap(),
               learned:Map<Int,Double> = emptyMap(), contextual:Map<Int,Map<String,Double>> = emptyMap()):List<Passage>{
        if(passages.isEmpty()||(query.length==0&&semantic.isEmpty()&&learned.isEmpty()&&contextual.isEmpty())||available<=0)return emptyList()
        val df=mutableMapOf<String,Int>()
        for(p in passages)for(key in p.profile.frequencies.keys)if(key in query.frequencies)df[key]=(df[key]?:0)+1
        val mean=passages.map{it.profile.length.toDouble()}.average().coerceAtLeast(1.0)
        val n=passages.size.toDouble()
        val lexical=passages.map{p->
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
            p to evidence
        }
        // Both actual evidence routes compete for the same real byte grant.
        // Normalize the lexical score per manuscript, retain typed semantic
        // variant novelty separately, and avoid treating repeated words as
        // new story events. Legacy lexical ordering remains byte-for-byte.
        val lexicalScale=lexical.maxOfOrNull{(_,e)->e.values.sum()}?.coerceAtLeast(1e-12)?:1.0
        val candidates=lexical.mapNotNull{(passage,e)->
            if(semantic.isEmpty()&&learned.isEmpty()&&contextual.isEmpty()){if(e.isEmpty())null else passage to e.toMap()}
            else{
                val merged=linkedMapOf<String,Double>()
                for((key,weight)in e)merged["lex:$key"]=weight/lexicalScale
                for((key,weight)in semantic[passage.section].orEmpty())if(weight.isFinite()&&weight>0)merged["typed:$key"]=weight
                // One coherent learned-context contribution competes with
                // the prior exact lexical/typed evidence. Duplicate similar
                // latent contexts do not consume the whole actual grant.
                learned[passage.section]?.takeIf{it.isFinite()&&it>0}?.let{merged["acquired:context-contrast"]=it}
                for((term,weight)in contextual[passage.section].orEmpty())if(weight.isFinite()&&weight>0)merged["literal:$term"]=weight
                if(merged.isEmpty())null else passage to merged.toMap()
            }
        }.toMutableList()
        var remaining=available
        val selected=mutableListOf<Passage>()
        val covered=mutableSetOf<String>()
        while(true){
            val best=candidates.filter{it.first.bytes in 1..remaining}.maxWithOrNull(compareBy<Pair<Passage,Map<String,Double>>>{pair->
                val novelty=pair.second.filterKeys{it !in covered}.values.sum()
                if(semantic.isEmpty()&&learned.isEmpty()&&contextual.isEmpty())novelty else novelty/kotlin.math.sqrt(pair.first.bytes.toDouble())
            }.thenBy{it.first.section})?:break
            if(best.second.keys.all{it in covered})break
            selected+=best.first;covered+=best.second.keys;remaining-=best.first.bytes;candidates.remove(best)
        }
        return selected.sortedBy{it.section}
    }
}
