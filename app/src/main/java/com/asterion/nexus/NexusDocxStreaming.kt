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

/** Bounded structural Word-part rewrite. Only a genuine outer paragraph is
 * materialized; table/row/cell wrappers and other member bytes are streamed. Preserve exact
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
        private var paragraphDepth=0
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
                    if(word(p.namespace)&&p.name=="p")paragraphDepth++
                    val text=paragraphDepth>0&&word(p.namespace)&&p.name=="t"
                    if(text)reading=p.depth
                    val attrs=(0 until p.attributeCount).filterNot{text&&p.getAttributeNamespace(it)==XML&&p.getAttributeName(it)=="space"}
                        .map{listOf(p.getAttributeNamespace(it)?: "",p.getAttributePrefix(it)?: "",p.getAttributeName(it),p.getAttributeValue(it))}
                        .sortedWith(compareBy({it[0]},{it[2]}))
                    for(a in attrs){add("attr");a.forEach(::add)}
                }
                XmlPullParser.END_TAG->{finishText();add("end");add(p.namespace?: "");add(p.name);if(p.depth==reading)reading=-1
                    if(word(p.namespace)&&p.name=="p")paragraphDepth--}
                XmlPullParser.TEXT,XmlPullParser.CDSECT,XmlPullParser.ENTITY_REF,XmlPullParser.IGNORABLE_WHITESPACE->
                    if(reading<0){if(pending==null)pending=MessageDigest.getInstance("SHA-256");pending!!.update((p.text?: "").toByteArray(Charsets.UTF_8))}
                XmlPullParser.COMMENT,XmlPullParser.PROCESSING_INSTRUCTION->{finishText();add(event.toString());add(p.text?: "")}
            }
        }
        fun hash():ByteArray{finishText();return digest.digest()}
    }
    /** Each table, row and cell is an ordinary event wrapper. Keep only
     * the current outer paragraph DOM, including any nested drawing/textbox
     * paragraph whose placement and exclusions must be preserved. */
    private class ParagraphStream(private val stop:()->Boolean,
                                  private val raw:(XmlPullParser,Int)->Unit,
                                  private val paragraph:(Document,Int?,Boolean)->Unit){
        private data class Frame(val ns:String?,val local:String,val block:Int?)
        private val order=BodyOrder()
        private val frames=ArrayList<Frame>()
        private val builder=DocumentBuilderFactory.newInstance().apply{isNamespaceAware=true}.newDocumentBuilder()
        private var doc:Document?=null
        private var at:Element?=null
        private var rootDepth=-1
        private var estimate=0L
        private var allowance=0L
        private var block:Int?=null
        private var outsideExcluded=false
        val count get()=order.count
        private fun charge(n:Long){
            estimate=Math.addExact(estimate,n)
            check(estimate<=allowance){"A real Word paragraph exceeds available working memory"}
        }
        private fun paragraphBlock():Int?{
            // Mirror RichDocxPreview.BodyOrder.block: visible W paragraphs
            // may ascend only exact tc / tr / tbl triples to the original
            // top-level block. A wrapper, textbox, strict namespace, or
            // unsupported nested depth cannot invent a Reader location.
            var i=frames.lastIndex
            if(frames[i].ns!=W)return null
            for(depth in 0..6){
                frames[i].block?.let{return it}
                for(name in listOf("tc","tr","tbl")){
                    i--
                    if(i<0||frames[i].ns!=W||frames[i].local!=name)return null
                }
            }
            return null
        }
        private fun element(p:XmlPullParser):Element{
            val e=checkNotNull(doc).createElementNS(p.namespace.takeUnless{it.isNullOrEmpty()},q(p.prefix,p.name))
            charge(320L+2L*e.nodeName.length)
            namespaces(p){k,v->e.setAttributeNS(XMLNS,if(k.isEmpty())"xmlns" else "xmlns:$k",v);charge(128L+2L*(k.length+v.length))}
            for(i in 0 until p.attributeCount){
                val name=q(p.getAttributePrefix(i),p.getAttributeName(i));val value=p.getAttributeValue(i)
                e.setAttributeNS(p.getAttributeNamespace(i).takeUnless{it.isNullOrEmpty()},name,value)
                charge(128L+2L*(name.length+value.length))
            }
            return e
        }
        fun event(p:XmlPullParser,event:Int){
            active(stop)
            val index=order.event(p,event)
            when(event){
                XmlPullParser.START_TAG->{
                    frames.add(Frame(p.namespace,p.name,index))
                    if(doc!=null){val e=element(p);checkNotNull(at).appendChild(e);at=e}
                    else if(word(p.namespace)&&p.name=="p"){
                        outsideExcluded=frames.dropLast(1).any{word(it.ns)&&it.local in excluded}
                        block=paragraphBlock()
                        doc=builder.newDocument();estimate=0;allowance=availableHeap()/3;rootDepth=p.depth
                        at=element(p);checkNotNull(doc).appendChild(at)
                    }else raw(p,event)
                }
                XmlPullParser.END_TAG->{
                    require(frames.isNotEmpty()&&frames.last().local==p.name&&frames.last().ns==p.namespace)
                    if(doc!=null){
                        if(p.depth==rootDepth){
                            paragraph(checkNotNull(doc),block,outsideExcluded)
                            doc=null;at=null;rootDepth=-1;block=null;outsideExcluded=false
                        }else at=checkNotNull(at).parentNode as Element
                    }else raw(p,event)
                    frames.removeAt(frames.lastIndex)
                }
                XmlPullParser.TEXT,XmlPullParser.CDSECT,XmlPullParser.ENTITY_REF,XmlPullParser.IGNORABLE_WHITESPACE->{
                    if(doc!=null){
                        val value=checkNotNull(p.text);charge(64L+2L*value.length)
                        checkNotNull(at).appendChild(checkNotNull(doc).createTextNode(value))
                    }else raw(p,event)
                }
                XmlPullParser.COMMENT,XmlPullParser.PROCESSING_INSTRUCTION->{
                    if(doc!=null){
                        val value=checkNotNull(p.text);charge(64L+2L*value.length)
                        val node=if(event==XmlPullParser.COMMENT)checkNotNull(doc).createComment(value)
                            else checkNotNull(doc).createProcessingInstruction(value.substringBefore(' '),value.substringAfter(' ',""))
                        checkNotNull(at).appendChild(node)
                    }else raw(p,event)
                }
            }
        }
        fun finish(){check(doc==null&&frames.isEmpty()){"Incomplete streamed Word paragraph structure"}}
    }
    private fun eligible(doc:Document,outsideExcluded:Boolean,stop:()->Boolean):List<Element>{
        if(outsideExcluded)return emptyList()
        val nodes=doc.getElementsByTagNameNS("*","p")
        return buildList{
            for(i in 0 until nodes.length){
                active(stop)
                val p=nodes.item(i) as Element
                if(!word(p.namespaceURI))continue
                var parent=p.parentNode;var forbidden=false
                while(parent is Element){
                    if(word(parent.namespaceURI)&&parent.localName in excluded){forbidden=true;break}
                    parent=parent.parentNode
                }
                if(forbidden)continue
                val children=p.childNodes;var field=false
                for(j in 0 until children.length){
                    val r=children.item(j).childNodes
                    for(k in 0 until r.length){
                        val n=r.item(k)
                        if(word(n.namespaceURI)&&n.localName in setOf("fldChar","instrText"))field=true
                    }
                }
                if(!field)add(p)
            }
        }
    }
    /** Complement the independent structural hash's reading-text holes.
     * Field-result paragraphs, tracked/excluded wrappers, opaque runs and
     * nested non-readable drawing text must reopen with identical wording
     * and xml:space attributes, even though their w:t tags look ordinary. */
    private class ProtectedWording{
        private val digest=MessageDigest.getInstance("SHA-256")
        private fun add(value:String){
            val bytes=value.toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(8).putLong(bytes.size.toLong()).array());digest.update(bytes)
        }
        fun paragraph(doc:Document,allowed:List<Element>,stop:()->Boolean){
            val mutable=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Element,Boolean>())
            for(p in allowed)NexusDocxEdition.mutableTextNodes(p){mutable.add(it)}
            add("paragraph")
            val all=doc.getElementsByTagNameNS("*","t")
            for(i in 0 until all.length){
                if(i%64==0)active(stop)
                val node=all.item(i) as Element
                if(!word(node.namespaceURI))continue
                add(i.toString())
                if(node in mutable){add("reading");continue}
                add("protected");add(node.textContent);add(node.hasAttributeNS(XML,"space").toString())
                if(node.hasAttributeNS(XML,"space"))add(node.getAttributeNS(XML,"space"))
            }
        }
        fun hash()=digest.digest()
    }
    fun rewrite(zip:ZipFile,part:NexusZipExtraction.Entry,file:File,stop:()->Boolean,locate:((NexusDocxEdition.Block?)->Unit)?,translate:(String)->String){
        val inventory=BodyOrder();val expected=Shape()
        source(zip,part,stop){p,event->inventory.event(p,event);expected.event(p,event)}
        val total=inventory.count
        val pending=File(file.parentFile,file.name+".working")
        val raw=FileOutputStream(pending,false)
        try{
            var remaining=NexusPhoneBudget.spendable(checkNotNull(file.parentFile))
            val output=object:FilterOutputStream(raw){
                override fun write(b:ByteArray,off:Int,len:Int){active(stop);check(len<=remaining){"Word translation requires more staging space"};out.write(b,off,len);remaining-=len}
                override fun write(value:Int){active(stop);check(remaining>0);out.write(value);remaining--}
            }
            val writer=Xml.newSerializer();writer.setOutput(BufferedOutputStream(output),"UTF-8");writer.startDocument("UTF-8",null)
            val protectedSource=ProtectedWording()
            val stream=ParagraphStream(stop,{p,event->
                when(event){
                    XmlPullParser.START_TAG->start(writer,p)
                    XmlPullParser.END_TAG->writer.endTag(p.namespace?: "",p.name)
                    XmlPullParser.TEXT,XmlPullParser.CDSECT,XmlPullParser.ENTITY_REF,XmlPullParser.IGNORABLE_WHITESPACE->writer.text(checkNotNull(p.text))
                    XmlPullParser.COMMENT->writer.comment(checkNotNull(p.text))
                    XmlPullParser.PROCESSING_INSTRUCTION->writer.processingInstruction(checkNotNull(p.text))
                    else->Unit
                }
            }){doc,block,outsideExcluded->
                val paragraphs=eligible(doc,outsideExcluded,stop)
                protectedSource.paragraph(doc,paragraphs,stop)
                for(p in paragraphs){
                    active(stop)
                    locate?.invoke(if(p===doc.documentElement&&block!=null&&total>0)NexusDocxEdition.Block(block,total) else null)
                    NexusDocxEdition.translateContainer(p,stop,translate)
                }
                emit(writer,doc.documentElement)
            }
            source(zip,part,stop,stream::event)
            stream.finish()
            check(stream.count==total)
            writer.endDocument();writer.flush()
            // Verify before committing, independently reopening actual bytes.
            val emitted=Shape()
            val actualProtected=ProtectedWording()
            val readback=ParagraphStream(stop,{_,_->}){doc,_,outsideExcluded->
                actualProtected.paragraph(doc,eligible(doc,outsideExcluded,stop),stop)
            }
            raw.fd.sync()
            pending.inputStream().use{input->walk(input,stop){parser,event->
                emitted.event(parser,event);readback.event(parser,event)
            }}
            readback.finish()
            check(readback.count==total&&expected.hash().contentEquals(emitted.hash())&&
                protectedSource.hash().contentEquals(actualProtected.hash())){"Translated Word structure or protected wording changed; original retained"}
            raw.close()
            android.system.Os.rename(pending.absolutePath,file.absolutePath)
        }catch(e:Throwable){try{raw.close()}finally{pending.delete()};throw e}
    }
}
