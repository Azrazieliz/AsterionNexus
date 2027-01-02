package com.asterion.nexus

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import java.security.MessageDigest
import java.util.Locale

/** Only literal reading/accessibility wording, never IDs, selectors,
 * relationship targets, data keys, paths, ARIA reference lists or scripts. */
internal object NexusEpubReadableAttributes {
    private val common=setOf("alt","title","aria-label","aria-description","aria-valuetext","aria-roledescription",
        "aria-braillelabel","aria-brailleroledescription","placeholder","summary")
    fun readable(owner:String,namespace:String,key:String,type:String="",metaName:String=""):Boolean{
        if(namespace.isNotEmpty()||':' in key)return false
        val local=owner.substringAfter(':').lowercase(Locale.ROOT)
        val name=key.lowercase(Locale.ROOT)
        return name in common||name=="abbr"&&local in setOf("td","th")||
            name=="label"&&local in setOf("option","optgroup","track")||
            name=="value"&&local=="input"&&type.lowercase(Locale.ROOT) in setOf("button","submit","reset")||
            name=="content"&&local=="meta"&&metaName.lowercase(Locale.ROOT) in setOf("description","keywords","title")
    }
    /** Reading projection and translation share the same literal exclusion
     * boundary, so code, ruby pronunciation and scripts cannot become
     * independent evidence of a foreign reading edition. */
    fun excludedElement(name:String)=name.substringAfter(':').lowercase(Locale.ROOT) in
        setOf("script","style","code","pre","rt","rp")
    fun readable(owner:Element,key:String)=readable(owner.tagName(),"",key,owner.attr("type"),owner.attr("name"))
    /** Exact value digest is separate from structural identity. Only the
     * approved literal slots can vary; every source and planned target
     * occurrence is bound to an element ordinal, attribute name and value.
     * This is an incremental digest, not an in-memory chapter roster. */
    class Proof{
        private val digest=MessageDigest.getInstance("SHA-256")
        private var count=0L
        private fun field(value:String){
            val raw=value.toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(8).putLong(raw.size.toLong()).array());digest.update(raw)
        }
        fun observe(element:Long,namespace:String,key:String,value:String){
            field(element.toString());field(namespace);field(key);field(value);count=Math.incrementExact(count)
        }
        fun seal():String{field(count.toString());return digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}}
    }
    data class Receipt(val source:String,val target:String,val changed:Boolean=source!=target){
        init{require(source.matches(Regex("[0-9a-f]{64}"))&&target.matches(Regex("[0-9a-f]{64}"))&&(!changed||source!=target))}
    }
    fun dom(doc:Document,excluded:(Node)->Boolean,stop:()->Boolean):String{
        val proof=Proof();var ordinal=0L
        for(node in doc.getAllElements()){
            if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()
            if(generateSequence(node as Node){it.parent()}.none(excluded)){
                for(attr in node.attributes().asList().sortedBy{it.key})
                    if(readable(node,attr.key))proof.observe(ordinal,"",attr.key,attr.value)
            }
            ordinal=Math.incrementExact(ordinal)
        }
        return proof.seal()
    }
}
