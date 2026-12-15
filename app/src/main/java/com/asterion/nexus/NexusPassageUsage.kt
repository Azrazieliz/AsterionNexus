package com.asterion.nexus

/** Literal source concordance over captured original/draft pairs. Suggestions
 * are *observed strings*, not inferred entity identities or translations.
 * Space is bounded by the current passage and one row from the edition. */
internal object NexusPassageUsage {
    data class Evidence(val source:String,val english:String,val passages:Long,val together:Long,
                        val alternatives:List<Form>,val previous:String?)
    data class Form(val text:String,val together:Long,val outside:Long)
    private val sourceScripts=setOf(Character.UnicodeScript.HAN,Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.HANGUL)
    private val name=Regex("""[\p{Lu}][\p{L}\p{M}'’-]{1,63}""")
    private val articles=setOf("A","An","The","He","She","They","We","You","His","Her","My","Its",
        "It","And","But","Then","When","Who","What","Why","How","That","This","As","If","No","Yes")

    /** Convenient search seeds only. Allow the owner to supply a longer
     * expression, one ideograph, a suffix-free name, or any other literal. */
    fun spellings(original:String):List<String>{
        val terms=linkedSetOf<String>()
        var start=0
        while(start<original.length){
            val cp=original.codePointAt(start)
            val script=Character.UnicodeScript.of(cp)
            var end=start+Character.charCount(cp)
            if(script in sourceScripts){
                while(end<original.length){
                    val next=original.codePointAt(end)
                    if(Character.UnicodeScript.of(next)!=script &&
                        !(script==Character.UnicodeScript.KATAKANA && next in setOf(0x30fc,0x30fb)))break
                    end+=Character.charCount(next)
                }
                if(end-start<=512)terms.add(original.substring(start,end))
            }
            start=end
        }
        return terms.sortedByDescending{it.codePointCount(0,it.length)>1}
    }

    class Counter(val source:String,val english:String,anchor:String,private val previous:String?){
        private val expected=english.takeIf(String::isNotBlank)?.let(NexusLorePolicy::targetPattern)
        private class Tally(val word:String){
            val pattern=NexusLorePolicy.targetPattern(word)
            var both=0L
            var outside=0L
        }
        private val forms:List<Tally> = buildList {
            var last:MatchResult?=null
            val spellings=linkedSetOf<String>()
            for(hit in name.findAll(anchor)){
                if(hit.value in articles){last=null;continue}
                val earlier=last
                if(earlier!=null && hit.range.first==earlier.range.last+2 &&
                    anchor[hit.range.first-1]==' ')spellings.add(earlier.value+" "+hit.value)
                spellings.add(hit.value)
                last=hit
                if(spellings.size>=16)break
            }
            for(word in spellings)if(word!=english)add(Tally(word))
        }
        private var matches=0L
        private var together=0L
        init{
            require(source.isNotBlank() && source.length<=512 && NexusTranslationQueue.hasCjk(source) &&
                !source.any(Char::isISOControl)){"Enter a name or phrase in the original language."}
            require(english.length<=512 && !NexusTranslationQueue.hasCjk(english) &&
                !english.any(Char::isISOControl)){"Use English for the comparison wording."}
        }
        fun offer(original:String,draft:String){
            val present=source in original
            if(present){
                matches++
                if(expected?.containsMatchIn(draft)==true)together++
            }
            for(tally in forms){
                if(tally.pattern.containsMatchIn(draft)){
                    if(present)tally.both++ else tally.outside++
                }
            }
        }
        fun evidence():Evidence{
            // Rank repeated co-occurrences by Dice association. Never insert
            // any result into approved memory or rewrite a single passage.
            val options=forms.filter{it.both>=2}.sortedWith(compareByDescending<Tally>{
                2.0*it.both/(matches+it.both+it.outside)
            }.thenByDescending{it.both}.thenByDescending{it.word.length}).take(4)
                .map{Form(it.word,it.both,it.outside)}
            return Evidence(source,english,matches,together,options,previous)
        }
    }
}
