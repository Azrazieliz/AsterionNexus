package com.asterion.nexus

import android.util.Xml
import org.w3c.dom.*
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlSerializer
import java.io.*
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/** Bounded structural Word-part rewrite. Only a genuine paragraph or visible
 * table block is materialized; other member bytes are streamed. Preserve exact
 * source occurrence order and independently verify the emitted structure. */
internal object NexusDocxStreaming {
    private const val W="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val STRICT_W="http://purl.oclc.org/ooxml/wordprocessingml/main"
    private const val XML="http://www.w3.org/XML/1998/namespace"
    private const val XMLNS="http://www.w3.org/2000/xmlns/"
    private val wrappers=setOf("sdt","sdtContent","customXml","ins")
    private val excluded=setOf("del","moveFrom","ins","moveTo","fldSimple","sdt")
    private fun word(ns:String?)=ns==W||ns==STRICT_W
    fun availableHeap():Long=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}.coerceAtLeast(0)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Word translation stopped")}
    private fun walk(input:InputStream,stop:()->Boolean,visit:(XmlPullParser,Int)->Unit){
        val p=Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
        p.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
        p.setInput(input,null)
        while(true){
            active(stop)
            val event=p.nextToken()
            if(event==XmlPullParser.END_DOCUMENT)break
            check(event!=XmlPullParser.DOCDECL){"Word DTD prohibited"}
            if(event==XmlPullParser.ENTITY_REF)check(p.text!=null){"Unresolved Word entity"}
            visit(p,event)
        }
    }
    private fun source(zip:ZipFile,part:NexusZipExtraction.Entry,stop:()->Boolean,visit:(XmlPullParser,Int)->Unit){
        val e=checkNotNull(zip.getEntry(part.originalPath))
        check(e.name==part.originalPath&&e.size==part.length&&e.crc==part.crc)
        val crc=CRC32();var count=0L
        zip.getInputStream(e).use{raw->
            val checked=object:FilterInputStream(raw){
                private fun consumed(n:Int){active(stop);count=Math.addExact(count,n.toLong());check(count<=part.length)}
                override fun read():Int=super.read().also{if(it>=0){consumed(1);crc.update(it)}}
                override fun read(b:ByteArray,off:Int,len:Int):Int=super.read(b,off,len).also{if(it>0){consumed(it);crc.update(b,off,it)}}
                override fun skip(n:Long):Long{val b=ByteArray(8192);var k=0L;while(k<n){val got=read(b,0,minOf(b.size.toLong(),n-k).toInt());if(got<0)break;k+=got};return k}
            }
            walk(checked,stop,visit)
            val tail=ByteArray(8192)
            while(checked.read(tail)>=0)active(stop)
            check(count==part.length&&crc.value==part.crc){"Word source part changed"}
        }
    }
    private class BodyOrder {
        private var body=-1
        private var found=false
        private val wrapped=hashSetOf<Int>()
        var count=0;private set
        fun event(p:XmlPullParser,event:Int):Int?{
            val d=p.depth
            if(event==XmlPullParser.START_TAG){
                if(p.namespace==W&&p.name=="body"){
                    check(!found);found=true;body=d
                }else if(body>=0&&(d==body+1||d-1 in wrapped)&&p.namespace==W){
                    if(p.name=="p"||p.name=="tbl"){val index=count;count=Math.incrementExact(count);return index}
                    if(p.name in wrappers)wrapped.add(d)
                }
            }else if(event==XmlPullParser.END_TAG){wrapped.remove(d);if(d==body)body=-1}
            return null
        }
    }
    private fun namespaces(p:XmlPullParser,accept:(String,String)->Unit){
        for(i in p.getNamespaceCount(p.depth-1) until p.getNamespaceCount(p.depth))
            accept(p.getNamespacePrefix(i)?: "",p.getNamespaceUri(i)?: "")
    }
    private fun q(prefix:String?,local:String)=if(prefix.isNullOrEmpty())local else "$prefix:$local"
    private fun start(writer:XmlSerializer,p:XmlPullParser){
        namespaces(p){prefix,ns->writer.setPrefix(prefix,ns)}
        writer.startTag(p.namespace?: "",p.name)
        for(i in 0 until p.attributeCount)writer.attribute(p.getAttributeNamespace(i)?: "",p.getAttributeName(i),p.getAttributeValue(i))
    }
    private fun emit(writer:XmlSerializer,node:Node){
        when(node.nodeType){
            Node.ELEMENT_NODE->{
                val e=node as Element
                for(i in 0 until e.attributes.length){
                    val a=e.attributes.item(i)
                    if(a.namespaceURI==XMLNS)writer.setPrefix(if(a.nodeName=="xmlns")"" else a.localName,a.nodeValue)
                }
                writer.startTag(e.namespaceURI?: "",e.localName)
                for(i in 0 until e.attributes.length){
                    val a=e.attributes.item(i)
                    if(a.namespaceURI!=XMLNS)writer.attribute(a.namespaceURI?: "",a.localName?:a.nodeName,a.nodeValue)
                }
                var c=e.firstChild;while(c!=null){emit(writer,c);c=c.nextSibling}
                writer.endTag(e.namespaceURI?: "",e.localName)
            }
            Node.TEXT_NODE,Node.CDATA_SECTION_NODE->writer.text(node.nodeValue)
            Node.COMMENT_NODE->writer.comment(node.nodeValue)
            Node.PROCESSING_INSTRUCTION_NODE->writer.processingInstruction(node.nodeName+" "+node.nodeValue)
            else->error("Unsupported Word XML node")
        }
    }
    /** Exact structural identity including attributes, namespaces and all
     * non-reading text. The only permitted changes are w:t contents and their
     * xml:space attributes. Event-adjacent text is combined before hashing. */
    private class Shape {
        private val digest=MessageDigest.getInstance("SHA-256")
        private var reading=-1
        private var pending:MessageDigest?=null
        private fun add(value:String){
            val bytes=value.toByteArray(Charsets.UTF_8);digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array());digest.update(bytes)
        }
        private fun finishText(){pending?.let{add("text");digest.update(it.digest())};pending=null}
        fun event(p:XmlPullParser,event:Int){
            when(event){
                XmlPullParser.START_TAG->{
                    finishText();add("start");add(p.namespace?: "");add(p.name);add(p.prefix?: "")
                    val ns=sortedMapOf<String,String>();namespaces(p){k,v->ns[k]=v};ns.forEach{(k,v)->add("ns");add(k);add(v)}
                    val text=word(p.namespace)&&p.name=="t"
                    if(text)reading=p.depth
                    val attrs=(0 until p.attributeCount).filterNot{text&&p.getAttributeNamespace(it)==XML&&p.getAttributeName(it)=="space"}
                        .map{listOf(p.getAttributeNamespace(it)?: "",p.getAttributePrefix(it)?: "",p.getAttributeName(it),p.getAttributeValue(it))}
                        .sortedWith(compareBy({it[0]},{it[2]}))
                    for(a in attrs){add("attr");a.forEach(::add)}
                }
                XmlPullParser.END_TAG->{finishText();add("end");add(p.namespace?: "");add(p.name);if(p.depth==reading)reading=-1}
                XmlPullParser.TEXT,XmlPullParser.CDSECT,XmlPullParser.ENTITY_REF,XmlPullParser.IGNORABLE_WHITESPACE->
                    if(reading<0){if(pending==null)pending=MessageDigest.getInstance("SHA-256");pending!!.update((p.text?: "").toByteArray(Charsets.UTF_8))}
                XmlPullParser.COMMENT,XmlPullParser.PROCESSING_INSTRUCTION->{finishText();add(event.toString());add(p.text?: "")}
            }
        }
        fun hash():ByteArray{finishText();return digest.digest()}
    }
    fun rewrite(zip:ZipFile,part:NexusZipExtraction.Entry,file:File,stop:()->Boolean,locate:((NexusDocxEdition.Block?)->Unit)?,translate:(String)->String){
        val inventory=BodyOrder();val expected=Shape()
        source(zip,part,stop){p,event->inventory.event(p,event);expected.event(p,event)}
        val total=inventory.count
        val order=BodyOrder()
        val pending=File(file.parentFile,file.name+".working")
        val raw=FileOutputStream(pending,false)
        try{
            var remaining=NexusPhoneBudget.spendable(checkNotNull(file.parentFile))
            val output=object:FilterOutputStream(raw){
                override fun write(b:ByteArray,off:Int,len:Int){active(stop);check(len<=remaining){"Word translation requires more staging space"};out.write(b,off,len);remaining-=len}
                override fun write(value:Int){active(stop);check(remaining>0);out.write(value);remaining--}
            }
            val writer=Xml.newSerializer();writer.setOutput(BufferedOutputStream(output),"UTF-8");writer.startDocument("UTF-8",null)
            val builder=DocumentBuilderFactory.newInstance().apply{isNamespaceAware=true}.newDocumentBuilder()
            var doc:Document?=null;var at:Element?=null;var rootDepth=-1;var block:Int?=null
            var estimate=0L;var allowance=0L
            val skip=hashSetOf<Int>()
            fun charge(n:Long){estimate=Math.addExact(estimate,n);check(estimate<=allowance){"A real Word paragraph/table exceeds available working memory"}}
            fun element(p:XmlPullParser):Element{
                val e=checkNotNull(doc).createElementNS(p.namespace.takeUnless{it.isNullOrEmpty()},q(p.prefix,p.name));charge(320L+2L*e.nodeName.length)
                namespaces(p){k,v->e.setAttributeNS(XMLNS,if(k.isEmpty())"xmlns" else "xmlns:$k",v);charge(128L+2L*(k.length+v.length))}
                for(i in 0 until p.attributeCount){
                    val name=q(p.getAttributePrefix(i),p.getAttributeName(i));val value=p.getAttributeValue(i)
                    e.setAttributeNS(p.getAttributeNamespace(i).takeUnless{it.isNullOrEmpty()},name,value);charge(128L+2L*(name.length+value.length))
                }
                return e
            }
            fun finish(){
                val d=checkNotNull(doc);val root=d.documentElement
                val nodes=d.getElementsByTagNameNS("*","p")
                for(i in 0 until nodes.length){
                    active(stop)
                    val p=nodes.item(i) as Element
                    if(!word(p.namespaceURI)||skip.isNotEmpty())continue
                    var parent=p.parentNode;var forbidden=false
                    while(parent is Element){if(word(parent.namespaceURI)&&parent.localName in excluded){forbidden=true;break};parent=parent.parentNode}
                    if(forbidden)continue
                    val children=p.childNodes
                    var field=false
                    for(j in 0 until children.length){val r=children.item(j).childNodes;for(k in 0 until r.length){val n=r.item(k);if(word(n.namespaceURI)&&n.localName in setOf("fldChar","instrText"))field=true}}
                    if(field)continue
                    // Match the native reader's actual paragraph-to-table path.
                    var anchor:Node=p;var depth=0
                    while(anchor!==root&&depth<=6){
                        for(name in listOf("tc","tr","tbl")){
                            val next=anchor.parentNode
                            if(next !is Element||next.namespaceURI!=W||next.localName!=name){anchor=p;depth=99;break}
                            anchor=next
                        }
                        depth++
                    }
                    locate?.invoke(if(anchor===root&&block!=null&&total>0)NexusDocxEdition.Block(block!!,total) else null)
                    NexusDocxEdition.translateContainer(p,stop,translate)
                }
                emit(writer,root);doc=null;at=null;rootDepth=-1;block=null
            }
            source(zip,part,stop){p,event->
                val index=order.event(p,event)
                if(event==XmlPullParser.START_TAG){
                    if(doc!=null){val e=element(p);checkNotNull(at).appendChild(e);at=e}
                    else if(word(p.namespace)&&(p.name=="p"||index!=null&&p.name=="tbl")){
                        doc=builder.newDocument();estimate=0;allowance=availableHeap()/3;rootDepth=p.depth;block=index
                        at=element(p);checkNotNull(doc).appendChild(at)
                    }else{
                        if(word(p.namespace)&&p.name in excluded)skip.add(p.depth)
                        start(writer,p)
                    }
                }else if(event==XmlPullParser.END_TAG){
                    if(doc!=null){if(p.depth==rootDepth)finish()else at=checkNotNull(at).parentNode as Element}
                    else{writer.endTag(p.namespace?: "",p.name);skip.remove(p.depth)}
                }else if(event in setOf(XmlPullParser.TEXT,XmlPullParser.CDSECT,XmlPullParser.ENTITY_REF,XmlPullParser.IGNORABLE_WHITESPACE)){
                    val value=checkNotNull(p.text)
                    if(doc!=null){charge(64L+2L*value.length);checkNotNull(at).appendChild(checkNotNull(doc).createTextNode(value))}else writer.text(value)
                }else if(event==XmlPullParser.COMMENT||event==XmlPullParser.PROCESSING_INSTRUCTION){
                    val value=checkNotNull(p.text)
                    if(doc!=null){
                        charge(64L+2L*value.length)
                        val node=if(event==XmlPullParser.COMMENT)checkNotNull(doc).createComment(value)
                            else checkNotNull(doc).createProcessingInstruction(value.substringBefore(' '),value.substringAfter(' ',""))
                        checkNotNull(at).appendChild(node)
                    }else if(event==XmlPullParser.COMMENT)writer.comment(value)else writer.processingInstruction(value)
                }
            }
            check(doc==null&&order.count==total)
            writer.endDocument();writer.flush()
            // Verify before committing, independently reopening actual bytes.
            val emitted=Shape()
            raw.fd.sync()
            pending.inputStream().use{walk(it,stop,emitted::event)}
            check(expected.hash().contentEquals(emitted.hash())){"Translated Word structure changed; original retained"}
            raw.close()
            android.system.Os.rename(pending.absolutePath,file.absolutePath)
        }catch(e:Throwable){try{raw.close()}finally{pending.delete()};throw e}
    }
}
