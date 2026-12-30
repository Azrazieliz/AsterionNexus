package com.asterion.nexus

import android.content.Context
import android.net.Uri
import com.openlocal.office.core.BookArchive
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import java.io.File
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/**
 * Structural readback, not a linguistic or rendered-layout judgment. Uses
 * the same chapter resolver and limits as the reader, never a WebView or
 * network request. Both files are private and remain in the worker scope.
 */
internal object NexusEpubReadback {
    fun member(name:String):String=Normalizer.normalize(name,Normalizer.Form.NFC)

    // Visiting all immediate text children first puts a paragraph's tail
    // before its inline emphasis. Traverse actual text occurrences instead.
    fun inReadingOrder(doc:Document):List<TextNode> = buildList {
        NodeTraversor.traverse(object:NodeVisitor{
            override fun head(node:Node,depth:Int){if(node is TextNode)add(node)}
            override fun tail(node:Node,depth:Int){}
        },doc)
    }

    fun local(node:Node)=node.nodeName().substringAfter(':').lowercase(Locale.ROOT)
    fun excluded(node:Node)=when(local(node)){
        "script","style","code","pre","rt","rp"->true
        else->false
    }
    data class Evidence(val shape:String,val matchedInBody:Int,val attributeDigest:String?=null)

    /** Bind the ordered element tree, local anchors, asset references, link
     * targets, page styles and all other non-language attributes. Walk the
     * draft's real text nodes in sequence; an earlier matching word cannot
     * discharge a second occurrence. Neither a title nor an attribute counts
     * as body wording. */
    fun inspect(html:String,expected:(()->String?)?=null,stop:()->Boolean={false},exclude:(Node)->Boolean=::excluded,
                readingAttributes:Boolean=false):Evidence {
        val digest=MessageDigest.getInstance("SHA-256")
        fun field(value:String){
            val bytes=value.toByteArray(Charsets.UTF_8)
            digest.update((bytes.size.toString()+":").toByteArray(Charsets.US_ASCII))
            digest.update(bytes)
        }
        val document=Jsoup.parse(html,"",Parser.xmlParser())
        var phrase=expected?.invoke()
        var body=0;var skip=0;var matched=0;var nodes=0
        NodeTraversor.traverse(object:NodeVisitor{
            override fun head(node:Node,depth:Int){
                if(++nodes%1024==0 && (stop()||Thread.currentThread().isInterrupted))throw InterruptedException()
                if(node is Element){
                    field("open");field(node.nodeName())
                    if(local(node)=="body")body++
                    if(exclude(node))skip++
                    for(attr in node.attributes().asList().sortedBy{it.key}){
                        if(attr.key=="lang"||attr.key=="xml:lang")continue
                        field("attribute");field(attr.key)
                        if(readingAttributes&&skip==0&&NexusEpubReadableAttributes.readable(node,attr.key))field("literal-reading-slot")
                        else field(attr.value)
                    }
                }else if(node is TextNode){
                    val text=node.getWholeText()
                    if(skip>0){field("retained");field(text);return}
                    var from=0
                    while(true){
                        val target=phrase?:break
                        check(target.isNotBlank())
                        val at=text.indexOf(target,from)
                        if(at<0)break
                        if(body>0)matched++
                        from=at+target.length
                        phrase=expected?.invoke()
                    }
                }
            }
            override fun tail(node:Node,depth:Int){
                if(node is Element){
                    if(local(node)=="body")body--
                    if(exclude(node))skip--
                    field("close")
                }
            }
        },document)
        check(phrase==null){"Some translated wording was not found in the reopened chapter. The original was retained."}
        return Evidence(digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)},matched,
            if(readingAttributes)NexusEpubReadableAttributes.dom(document,exclude,stop)else null)
    }

    fun verify(context:Context,source:File,output:File,review:NexusProseReview.Recorder,stop:()->Boolean) {
        fun active(){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedException()}
        active()
        BookArchive(context,Uri.fromFile(source),true).use { original->
            BookArchive(context,Uri.fromFile(output),true).use { draft->
                val count=original.chapterCount()
                check(count>0 && count==draft.chapterCount()){"Translated book changed the reading sequence."}
                var anyBody=false
                for(i in 0 until count){
                    active()
                    val name=checkNotNull(original.chapterMember(i))
                    check(name==draft.chapterMember(i)){"Translated chapter order changed."}
                    val streamed=original.chapterBytes(i)>NexusEpubSourceSlices.DOM_MARKUP
                    val attributes=review.epubAttributes(member(name))
                    val sourceEvidence=if(streamed)original.chapterStream(i).use{
                        NexusBookEnglishStaging.ordinaryStreamInspect(it,name,null,stop,attributes!=null)
                    }else original.chapterStream(i).use{stream->
                        val bytes=stream.readBytes();inspect(bytes.toString(Charsets.UTF_8),stop=stop,readingAttributes=attributes!=null)
                    }
                    active()
                    check(original.chapterFixedLayout(i)==draft.chapterFixedLayout(i)){
                        "Translated chapter layout mode changed."
                    }
                    val readback=review.readWording(member(name)){next->
                        if(streamed)draft.chapterStream(i).use{NexusBookEnglishStaging.ordinaryStreamInspect(it,name,next,stop,attributes!=null)}
                        else draft.chapterStream(i).use{stream->
                            val vm=Runtime.getRuntime();val free=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
                            require(draft.chapterBytes(i)<=free/12){"Waiting for chapter readback working memory"}
                            inspect(stream.readBytes().toString(Charsets.UTF_8),next,stop,readingAttributes=attributes!=null)
                        }
                    }
                    check(sourceEvidence.shape==readback.shape){"Chapter structure or references changed during translation."}
                    if(attributes!=null){
                        check(sourceEvidence.attributeDigest==attributes.source&&readback.attributeDigest==attributes.target){
                            "Exact source or translated readable attribute occurrence changed."
                        }
                        if(attributes.changed)anyBody=true
                    }
                    if(readback.matchedInBody>0)anyBody=true
                }
                check(anyBody||review.hasChangedEpubAttributes()){"No translated body text or verified readable attribute was confirmed in the edition. The original was retained."}
            }
        }
        active()
    }
}
