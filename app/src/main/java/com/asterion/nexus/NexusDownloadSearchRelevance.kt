package com.asterion.nexus

import java.text.Normalizer
import java.util.Locale
import java.net.URI
import java.net.URLDecoder

/** Search evidence is positive entity correspondence, not index insertion
 * order. Never infer ownership, equivalence or appreciation from its score. */
internal object NexusDownloadSearchRelevance {
    private val words = Regex("[\\p{L}\\p{N}\\p{M}]+")
    fun normalize(value:String):String = Normalizer.normalize(value,Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT)
    private fun tokens(value:String) = words.findAll(normalize(value)).map{it.value}.toList()
    private fun compact(value:String)=tokens(value).joinToString("")
    private fun urlEvidence(value:String):String = runCatching {
        val uri=URI(value)
        URLDecoder.decode(uri.rawPath.orEmpty().replace("+","%2B"),"UTF-8")+" "+
            URLDecoder.decode(uri.rawQuery.orEmpty(),"UTF-8")
    }.getOrDefault("")
    fun correspondence(query:String, fields:Iterable<String>):Int {
        val q=tokens(query)
        if(q.isEmpty())return 0
        val compactQuery=q.joinToString("")
        val normalized=fields.map(::tokens).filter{it.isNotEmpty()}
        if(normalized.any{it==q})return 100
        if(normalized.any{it.joinToString("")==compactQuery})return 95
        if(normalized.any{f->f.windowed(q.size).any{it==q}})return 90
        // Japanese / Chinese unsegmented names can be embedded in titles.
        // Do not match arbitrary Latin prefixes inside unrelated product names.
        val cjk=compactQuery.any{Character.UnicodeScript.of(it.code) in setOf(
            Character.UnicodeScript.HAN,Character.UnicodeScript.HIRAGANA,Character.UnicodeScript.KATAKANA)}
        if(cjk&&normalized.any{it.joinToString("").contains(compactQuery)})return 85
        if(normalized.any{f->
            // Exact adjacent lexical components also match a username
            // split by spaces, punctuation or width variants.
            f.indices.any{from->
                var joined=""
                var i=from
                while(i<f.size&&joined.length<compactQuery.length){joined+=f[i];i++}
                joined==compactQuery
            }
        })return 80
        if(q.size>1&&normalized.flatten().containsAll(q))return 60
        return 0
    }
    fun publisher(query:String,title:String,description:String?,url:String):Int=
        correspondence(query,listOf(title,description.orEmpty(),urlEvidence(url)))
    fun work(query:String,title:String,fields:Iterable<String>,url:String):Int=
        maxOf(correspondence(query,listOf(title)+fields),correspondence(query,listOf(urlEvidence(url)))/2)
    /** Only lexical forms of the same requested spelling. No speculative
     * unrelated interests or fixed per-site name lists. */
    fun normalizedVariants(query:String):List<String>{
        val n=normalize(query).trim()
        return listOf(n,tokens(query).joinToString(" "),compact(query))
            .filter{it.isNotBlank()&&it!=query.trim()}.distinct()
    }
    /** Aliases must be attached to a single selected publisher identity.
     * A matched title or tag does not authorize exploring an unrelated
     * creator simply because both appear on the same work. */
    fun qualifiedAliasVariants(query:String,groups:List<List<String>>):List<String> =
        groups.filter{correspondence(query,it)>0}.flatten().map(String::trim)
            .filter{it.isNotBlank()&&it!=query.trim()}.distinct()
}
