package com.asterion.nexus

import android.util.AtomicFile
import android.os.ParcelFileDescriptor
import com.openlocal.office.core.RichDocxPreview
import com.openlocal.office.core.PagedDocxPreview
import org.jsoup.Jsoup
import java.io.*
import java.util.zip.*
import javax.xml.transform.TransformerFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.w3c.dom.*
import org.json.JSONObject

/** A translated draft edits only readable w:t runs in a separate DOCX.
 * Numbering, drawings, fields, layout attributes and relationship targets
 * remain structurally intact. Translation can change text wrapping. */
internal object NexusDocxEdition{
    const val MIME="application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    const val BODY="word/document.xml"
    data class Block(val index:Int,val count:Int){
        init{require(count>0&&index in 0 until count)}
        val page get()=index/RichDocxPreview.BLOCKS_PER_PAGE
    }
    data class Wording(val english:String,val location:Block?)
    private val spaces=Regex("[\\s\\p{Z}]+")
    private fun normal(text:String)=text.replace(spaces," ").trim()
    /** The same word in a list number, alt text, or a different block does
     * not establish that Reader shows a particular translated occurrence. */
    internal class VisibleBody(private val extent:Int,private val next:()->Wording?){
        private var target=next()
        private var seen=0
        private var matched=0
        private var activeBlock=-1
        private var attributeOnlyAllowed=false
        fun permitIndependentlyVerifiedAttributeOnly(){attributeOnlyAllowed=true}
        fun begin(index:Int){
            check(activeBlock<0&&index==seen&&index<extent){"Word reading order changed."}
            activeBlock=index;seen++
        }
        /** The Reader can render a large logical table as independently
         * stored paragraph fragments. An expected located occurrence may
         * be in a later cell of the SAME block, never in a different block.
         * A translation run cannot cross a Word paragraph boundary. */
        fun fragment(html:String){
            val index=activeBlock
            check(index>=0){"Word block was not opened."}
            val body=Jsoup.parseBodyFragment(html).body()
            body.select(".fg-docx-marker,.fg-docx-image-fallback,img").remove()
            val text=normal(body.wholeText())
            var from=0
            while(true){
                val expected=target?:break
                val slot=expected.location
                if(slot!=null){
                    check(slot.count==extent&&slot.index>=index){"Word passage moved."}
                    if(slot.index!=index)break
                }
                val phrase=normal(expected.english)
                check(phrase.isNotBlank())
                val found=text.indexOf(phrase,from)
                if(found<0)break
                from=found+phrase.length
                matched++
                target=next()
            }
        }
        fun end(){
            val index=activeBlock
            check(index>=0)
            val slot=target?.location
            check(slot==null||slot.count==extent&&slot.index>index){"The selected passage is missing from its Word block."}
            activeBlock=-1
        }
        fun visit(index:Int,html:String){begin(index);fragment(html);end()}
        fun finish(){
            check(activeBlock<0&&seen==extent&&target==null&&(matched>0||attributeOnlyAllowed)){
                "The Word draft did not reopen with the captured body wording. The original was retained."
            }
        }
    }
    fun verifyBody(out:File,review:NexusProseReview.Recorder,stop:()->Boolean){
        if(stop())throw InterruptedException()
        val projection=File(out.parentFile,"word-readback")
        if(projection.exists()&&!projection.deleteRecursively())throw IOException("Cannot clear incomplete Word readback")
        check(projection.mkdir())
        PagedDocxPreview.open(ParcelFileDescriptor.open(out,ParcelFileDescriptor.MODE_READ_ONLY),
            out.length(),projection,Closeable{projection.deleteRecursively()},java.util.concurrent.atomic.AtomicBoolean(stop())).use{reader->
            val count=reader.blockCount()
            review.readWordBody{next->
                val visible=VisibleBody(count,next)
                if(review.hasChangedReadableAttributes())visible.permitIndependentlyVerifiedAttributeOnly()
                for(index in 0 until count){
                    if(stop())throw InterruptedException()
                    visible.begin(index)
                    // Reopen the very same rendered Reader body fragments
                    // stored on disk; a table's HTML is never joined into
                    // one potentially unbounded string for verification.
                    reader.visitBlockFragments(index){html->
                        if(stop())throw InterruptedException()
                        visible.fragment(html)
                    }
                    visible.end()
                }
                visible.finish()
            }
        }
    }
    private const val W="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val STRICT_W="http://purl.oclc.org/ooxml/wordprocessingml/main"
    private const val XML="http://www.w3.org/XML/1998/namespace"
    private const val MAX_PART=16*1024*1024
    private val parts=Regex("word/(document|header[0-9]+|footer[0-9]+|footnotes|endnotes|comments)\\.xml")
    internal fun supported(n:Node)=n.namespaceURI in setOf(W,STRICT_W)
    private fun document(bytes:ByteArray):Document{
        require(bytes.isNotEmpty()){"Empty Word XML part"}
        return try{RichDocxPreview.parsePart(bytes)}
        catch(e:Exception){throw IllegalArgumentException("Word XML is invalid or protected",e)}
    }
    private fun elements(parent:Node):List<Element>{
        val list=ArrayList<Element>()
        var c=parent.firstChild
        while(c!=null){if(c.nodeType==Node.ELEMENT_NODE)list.add(c as Element);c=c.nextSibling}
        return list
    }
    private fun paragraphs(doc:Document):List<Element>{
        val list=ArrayList<Element>()
        // DOM wildcard traversal preserves actual body, tables and textbox order.
        val all=doc.getElementsByTagNameNS("*","p")

        for(i in 0 until all.length){
            val p=all.item(i) as Element
            if(supported(p))list.add(p)
        }
        return list
    }
    private fun readableRun(run:Element):List<Element>?{
        if(!supported(run)||run.localName!="r")return null
        val children=elements(run)
        if(children.any{!supported(it)||it.localName !in setOf("rPr","t")})return null
        return children.filter{it.localName=="t"}.takeIf{it.isNotEmpty()}
    }
    private fun properties(run:Element):Element?=elements(run).firstOrNull{supported(it)&&it.localName=="rPr"}
    /** Same structural eligibility as translateContainer, used for
     * independent protected-text custody on a streamed paragraph. */
    internal fun mutableTextNodes(container:Element,accept:(Element)->Unit){
        for(child in elements(container)){
            val runs=readableRun(child)
            if(runs!=null)runs.forEach(accept)
            else if(supported(child)&&child.localName=="hyperlink")mutableTextNodes(child,accept)
        }
    }
    private fun same(a:Element?,b:Element?)=if(a==null)b==null else b!=null&&a.isEqualNode(b)
    /** Adjacent identical-format runs are translated together, preventing
     * artificial token boundaries introduced by Word spellchecking edits. */
    internal fun translateContainer(container:Element,stop:()->Boolean,translate:(String)->String){
        val group=ArrayList<Element>()
        var style:Element?=null
        fun flush(){
            if(group.isEmpty())return
            if(stop())throw InterruptedException()
            val original=group.joinToString(""){it.textContent}
            if(NexusTranslationQueue.hasCjk(original)){
                val changed=translate(original)
                require(changed.isNotBlank()){"Empty DOCX translation"}
                // All runs in this group have identical formatting. Leave
                // the nodes in place so their attributes/relationships survive.
                group[0].textContent=changed
                if(changed.firstOrNull()?.isWhitespace()==true||changed.lastOrNull()?.isWhitespace()==true)
                    group[0].setAttributeNS(XML,"xml:space","preserve")
                for(i in 1 until group.size)group[i].textContent=""
            }
            group.clear();style=null
        }
        for(child in elements(container)){
            if(stop())throw InterruptedException()
            val runs=readableRun(child)
            if(runs!=null){
                val p=properties(child)
                if(group.isNotEmpty()&&!same(style,p))flush()
                if(group.isEmpty())style=p
                group.addAll(runs)
            }else{
                flush()
                // Explicit hyperlinks preserve target and boundaries. Field
                // codes, tracked revisions, SDT content and hidden text are
                // not rewritten by a generic text adapter.
                if(supported(child)&&child.localName=="hyperlink")translateContainer(child,stop,translate)
            }
        }
        flush()
    }
    internal fun rewrite(bytes:ByteArray,stop:()->Boolean,translate:(String)->String):ByteArray=
        rewriteLocated(bytes,stop,null,translate)
    internal fun rewriteLocated(bytes:ByteArray,stop:()->Boolean,locate:((Block?)->Unit)?,
                                translate:(String)->String):ByteArray{
        val doc=document(bytes)
        val order=if(locate==null)null else RichDocxPreview.BodyOrder(doc)
        val source=paragraphs(doc)
        for(p in source){
            if(stop())throw InterruptedException()
            // Never change a field-result paragraph or a tracked deletion.
            var ancestor:Node?=p.parentNode
            var excluded=false
            while(ancestor!=null){
                if(supported(ancestor)&&ancestor.localName in setOf("del","moveFrom","ins","moveTo","fldSimple","sdt")){excluded=true;break}
                ancestor=ancestor.parentNode
            }
            if(excluded)continue
            val field=elements(p).any{r->elements(r).any{supported(it)&&it.localName in setOf("fldChar","instrText")}}
            if(!field){
                if(order!=null&&locate!=null){
                    val index=order.block(p)
                    locate(if(index<0)null else Block(index,order.size()))
                }
                translateContainer(p,stop,translate)
            }
        }
        val factory=TransformerFactory.newInstance()
        factory.setURIResolver{_,_->throw javax.xml.transform.TransformerException("External Word references prohibited")}
        val transformer=factory.newTransformer()
        transformer.setOutputProperty(OutputKeys.ENCODING,"UTF-8")
        transformer.setOutputProperty(OutputKeys.INDENT,"no")
        val out=object:ByteArrayOutputStream(){
            private fun room(length:Int){
                if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Word processing stopped")
                require(length>=0&&length.toLong()+size()<=NexusDocxStreaming.availableHeap()/3){"Word part needs more working memory"}
            }
            override fun write(bytes:ByteArray,offset:Int,length:Int){room(length);super.write(bytes,offset,length)}
            override fun write(value:Int){room(1);super.write(value)}
        }
        transformer.transform(DOMSource(doc),StreamResult(out))
        val result=out.toByteArray()
        // The English package must open with the same block map. Neither
        // a repeated sentence nor translated run count proves a location.
        val reopened=document(result)
        if(order!=null&&order.size()>0){
            val exported=RichDocxPreview.BodyOrder(reopened)
            val target=paragraphs(reopened)
            require(exported.size()==order.size()&&source.size==target.size){"Word block inventory changed"}
            source.indices.forEach { i->
                if(i%256==0&&stop())throw InterruptedException()
                require(order.block(source[i])==exported.block(target[i])){"Word paragraph moved during translation"}
            }
        }
        return result
    }
    internal fun member(zip:ZipFile,part:NexusZipExtraction.Entry,stop:()->Boolean,
                        write:(ByteArray,Int)->Unit):String{
        val name=part.originalPath
        val entry=zip.getEntry(name)?:throw IOException("Missing Word member")
        return zip.getInputStream(entry).use{input->
            NexusTranslationCheckpoint.member(entry,name,part.length,part.crc,input,stop,write)
        }
    }
    private fun atomic(file:File,data:ByteArray){
        check(NexusPhoneBudget.spendable(checkNotNull(file.parentFile))>=data.size){
            "Free phone storage to resume. Earlier Word parts have been kept."
        }
        val f=AtomicFile(file);val out=f.startWrite()
        try{out.write(data);f.finishWrite(out)}catch(e:Exception){f.failWrite(out);throw e}
    }
    fun step(source:File,work:File,next:Int,sourceSha:String,model:String,stop:()->Boolean,
             translate:(String)->String,checkpoint:(Int,Int)->Unit,
             begin:(Int,String)->Unit,seal:()->Unit,locate:(Block?)->Unit):File?=
        step(source,work,next,sourceSha,model,stop,translate,checkpoint,begin,seal,locate,null,null,null)
    fun step(source:File,work:File,next:Int,sourceSha:String,model:String,stop:()->Boolean,
             translate:(String)->String,checkpoint:(Int,Int)->Unit,
             begin:(Int,String)->Unit,seal:()->Unit,locate:(Block?)->Unit,
             translateAttribute:((String,String?)->String)?,
             attributeReceipt:((NexusEpubReadableAttributes.Receipt)->Unit)?,
             attributeNeeded:((String)->Boolean)?):File?{
        val plan=NexusZipExtraction.open(source){stop()}.use{it.plan}
        require(plan.files.none{it.path.startsWith("_xmlsignatures/",true)||it.path.endsWith("vbaProject.bin",true)}){"Signed or macro-enabled documents unsupported"}
        val selected=plan.files.filter{parts.matches(it.path)}
        require(selected.any{it.path=="word/document.xml"}&&next in 0..selected.size){"Word document part missing"}
        fun retained(i:Int)=NexusTranslationCheckpoint.retainedPage(File(work,"docx-"+i+".json"),64*1024,stop,{j->
            j.getString("source")==sourceSha&&j.getString("model")==model&&j.getString("part")==selected[i].path&&
                (translateAttribute==null||j.optString("sourceAttributeDigest").matches(Regex("[0-9a-f]{64}"))&&
                    j.optString("targetAttributeDigest").matches(Regex("[0-9a-f]{64}"))&&j.has("changedAttributes"))
        },mapOf("sha256" to File(work,"docx-"+i+".xml")))
        ZipFile(source).use{zip->
            val end=(next+1).coerceAtMost(selected.size)
            for(i in next until end){
                if(stop())throw InterruptedException()
                if(retained(i)!=null){checkpoint(i+1,selected.size);continue}
                val part=selected[i]
                require(part.length>0)
                val file=File(work,"docx-"+i+".xml")
                // Preserve previous small-part passage cuts and review addresses.
                // Large XML never needs whole-member residency.
                begin(i,part.path)
                if(part.length<=MAX_PART && part.length*12L<=NexusDocxStreaming.availableHeap()){
                    val bytes=ByteArray(part.length.toInt())
                    var position=0
                    member(zip,part,stop){buffer,n->buffer.copyInto(bytes,position,0,n);position+=n}
                    val rewritten=rewriteLocated(bytes,stop,if(part.path==BODY)locate else null,translate)
                    atomic(file,rewritten)
                }else{
                    NexusDocxStreaming.rewrite(zip,part,file,stop,if(part.path==BODY)locate else null,translate)
                }
                val attributes=translateAttribute?.let{transform->
                    val entry=zip.getEntry(part.originalPath)?:error("Missing original Word metadata member")
                    val expected=zip.getInputStream(entry).use{NexusWordReadableAttributes.inspect(it,stop)}
                    NexusWordReadableAttributes.rewrite(file,expected,stop,attributeNeeded?:{value->NexusTranslationQueue.hasCjk(value)},transform).also{receipt->
                        checkNotNull(attributeReceipt).invoke(receipt)
                    }
                }
                seal()
                val digest=file.inputStream().use{NexusTranslationCheckpoint.sha(it,stop)}
                val proof=JSONObject().put("source",sourceSha).put("model",model).put("part",part.path).put("sha256",digest)
                attributes?.let{
                    proof.put("sourceAttributeDigest",it.source).put("targetAttributeDigest",it.target).put("changedAttributes",it.changed)
                }
                atomic(File(work,"docx-"+i+".json"),proof.toString().toByteArray(Charsets.UTF_8))
                checkpoint(i+1,selected.size)
            }
            if(end<selected.size)return null
            val changes=linkedMapOf<String,File>()
            val hashes=linkedMapOf<String,String>()
            val attributeTargets=linkedMapOf<String,String>()
            for((i,p) in selected.withIndex()){
                val j=retained(i)
                if(j==null){checkpoint(i,selected.size);return null}
                changes[p.path]=File(work,"docx-"+i+".xml");hashes[p.path]=j.getString("sha256")
                if(translateAttribute!=null)attributeTargets[p.path]=j.getString("targetAttributeDigest")
            }
            val out=File(work,"edition.docx")
            NexusDraftHandoff.archive(out,stop).use{dest->
                for((index,part) in plan.files.withIndex()){
                    if(stop())throw InterruptedException()
                    dest.putNextEntry(NexusDraftHandoff.entry(part.originalPath))
                    val changed=changes[part.path]
                    if(changed!=null){
                        val length=changed.length()
                        require(length>0)
                        changed.inputStream().use{input->
                            NexusTranslationCheckpoint.verifyAndCopy(index,input,dest,length,hashes.getValue(part.path),stop)
                        }
                    }else hashes[part.path]=member(zip,part,stop){buffer,n->dest.write(buffer,0,n)}
                    dest.closeEntry()
                }
            }
            val verified=NexusZipExtraction.open(out){stop()}.use{it.plan}
            require(verified.files.size==plan.files.size){"Word package inventory mismatch"}
            ZipFile(out).use{result->
                for((index,part) in verified.files.withIndex()){
                    if(stop())throw InterruptedException()
                    val sourcePart=plan.files[index]
                    val length=changes[part.path]?.length()?:sourcePart.length
                    check(part.originalPath==sourcePart.originalPath&&part.length==length){"Word package member changed"}
                    val actual=member(result,part,stop){_,_->}
                    require(actual==hashes.getValue(part.path)){"Word package readback mismatch"}
                    if(translateAttribute!=null&&part.path in changes){
                        val emitted=result.getEntry(part.originalPath)?:error("Missing output Word metadata member")
                        val actualAttributes=result.getInputStream(emitted).use{NexusWordReadableAttributes.inspect(it,stop)}
                        check(actualAttributes==attributeTargets.getValue(part.path)){"Reopened Word accessibility wording differs from verified output"}
                    }
                }
            }
            return out
        }
    }
}
