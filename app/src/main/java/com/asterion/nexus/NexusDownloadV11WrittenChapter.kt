package com.asterion.nexus

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.io.File
import java.io.InterruptedIOException
import java.io.IOException
import java.io.Writer
import java.nio.ByteBuffer
import java.util.zip.ZipFile
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A source-authorized chapter is materialized into one private EPUB member.
 * Images explicitly present in its actual reader body enter through the same
 * adaptive transport and retain their original bytes; they are not generated
 * or copied from a listing thumbnail. The combined book merges this member
 * through its ordinary EPUB spine and keeps local relative resource paths. */
internal object NexusDownloadV11WrittenChapter {
    private val p=NexusCorpusProtocol
    internal const val READER_SELECTOR="#article,#chapter-content,.chapter-content,#chapterContent,.reading-content,.read-content,.novel-content,#chapter-body,#chapter-body-content,.txtnav,.text-left,[itemprop=articleBody]"
    private val excluded="script,style,form,aside,nav,.ads,.ad,.advertisement,.chapter-nav,.chapter-controls,.reading-settings,.related-posts"
    private val tags=setOf("p","div","span","section","article","h1","h2","h3","h4","h5","h6","blockquote",
        "ul","ol","li","dl","dt","dd","em","strong","b","i","u","s","sup","sub","ruby","rt","rp","pre","code",
        "figure","figcaption","table","thead","tbody","tfoot","tr","td","th")
    private val extensionTypes=mapOf("jpg" to "image/jpeg","jpeg" to "image/jpeg","png" to "image/png",
        "webp" to "image/webp","gif" to "image/gif","avif" to "image/avif","bmp" to "image/bmp")
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Written chapter paused")}
    private fun xml(raw:String):String{
        require(raw.none{it<' '&&it !in setOf('\t','\n','\r')||it=='\uFFFE'||it=='\uFFFF'}){"Reader contains invalid XML text"}
        return raw.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
            .replace("\"","&quot;").replace("'","&apos;")
    }
    private fun ext(uri:String)=runCatching{URI(uri).path.substringAfterLast('.',"").lowercase(java.util.Locale.ROOT)}.getOrDefault("")
    private fun originalType(header:ByteArray):String?{
        fun ascii(start:Int,n:Int)=if(header.size>=start+n)String(header,start,n,Charsets.US_ASCII) else ""
        return when{
            header.size>=3&&header[0]==0xff.toByte()&&header[1]==0xd8.toByte()&&header[2]==0xff.toByte()->"jpg"
            header.size>=8&&header.copyOf(8).contentEquals(byteArrayOf(-119,80,78,71,13,10,26,10))->"png"
            ascii(0,4)=="RIFF"&&ascii(8,4)=="WEBP"->"webp"
            ascii(0,6) in setOf("GIF87a","GIF89a")->"gif"
            ascii(4,4)=="ftyp"&&ascii(8,4) in setOf("avif","avis")->"avif"
            ascii(0,2)=="BM"->"bmp"
            else->null
        }
    }

    private const val staticUnsupported="audio,video,object,embed,canvas,svg,iframe"
    private const val unsupported="audio,video,object,embed,canvas,svg,iframe,math,[data-nexus-reader-unsupported]"
    private const val headings="h1,h2,h3,h4,h5,h6,.chapter-title,.chapter-name,.reader-title,[itemprop=headline]"
    private val proseBlocks=setOf("p","div","section","article","h1","h2","h3","h4","h5","h6","blockquote",
        "ul","ol","li","dl","dt","dd","pre","figure","figcaption","table","thead","tbody","tfoot","tr","td","th","br","hr")
    private data class TextWitness(val scalars:Long,val sha:String)
    private data class SelectedReader(val element:Element,val proof:String,val witness:TextWitness?=null,
                                      val images:Int?=null)
    private class NormalizedText(private val stop:()->Boolean){
        private val digest=MessageDigest.getInstance("SHA-256")
        private var count=0L
        private var pending=false
        fun boundary(){if(count>0L)pending=true}
        private fun emit(cp:Int){
            // Exact Unicode scalar UTF-8; no language/word rewriting.
            require(cp !in 0xd800..0xdfff)
            fun byte(value:Int)=digest.update(value.toByte())
            when{
                cp<0x80->byte(cp)
                cp<0x800->{byte(0xc0 or (cp shr 6));byte(0x80 or (cp and 63))}
                cp<0x10000->{byte(0xe0 or (cp shr 12));byte(0x80 or ((cp shr 6) and 63));byte(0x80 or (cp and 63))}
                else->{byte(0xf0 or (cp shr 18));byte(0x80 or ((cp shr 12) and 63));byte(0x80 or ((cp shr 6) and 63));byte(0x80 or (cp and 63))}
            }
            count=Math.addExact(count,1L)
        }
        fun text(raw:String){
            var at=0;var nextCheck=0
            while(at<raw.length){
                if(at>=nextCheck){active(stop);nextCheck=if(at>Int.MAX_VALUE-8192)Int.MAX_VALUE else at+8192}
                val cp=Character.codePointAt(raw,at)
                if(Character.isWhitespace(cp)||Character.isSpaceChar(cp))boundary()
                else{
                    if(pending&&count>0L)emit(32)
                    pending=false;emit(cp)
                }
                at+=Character.charCount(cp)
            }
        }
        fun finish()=TextWitness(count,p.hex(digest.digest()))
    }
    private fun textWitness(element:Element,stop:()->Boolean,omitTitle:String?=null):TextWitness{
        val out=NormalizedText(stop)
        data class Walk(val iterator:Iterator<Node>,val boundary:Boolean)
        val stack=java.util.ArrayDeque<Walk>()
        stack.addLast(Walk(element.childNodes().iterator(),false))
        var sawPayload=false
        var omittedTitle=false
        while(stack.isNotEmpty()){
            active(stop)
            val frame=stack.peekLast()
            if(!frame.iterator.hasNext()){
                stack.removeLast();if(frame.boundary)out.boundary();continue
            }
            when(val node=frame.iterator.next()){
                is TextNode->{
                    val raw=node.wholeText
                    if(raw.any{!it.isWhitespace()&&!Character.isSpaceChar(it)})sawPayload=true
                    out.text(raw)
                }
                is Element->{
                    // The typed body sometimes excludes its exact displayed
                    // chapter heading. Only that literal, not an arbitrary
                    // heading or any prose, may be excluded in this witness.
                    if(omitTitle!=null&&!sawPayload&&!omittedTitle&&node.matches(headings)&&node.text().trim()==omitTitle){
                        omittedTitle=true;continue
                    }
                    val boundary=node.normalName() in proseBlocks
                    if(boundary)out.boundary()
                    stack.addLast(Walk(node.childNodes().iterator(),boundary))
                }
            }
        }
        return out.finish()
    }
    private fun typedChapterRows(document:Document):List<JSONObject> =NexusDownloadV11Web.subjects(document).filter{row->
        val address=row.optString("url").ifBlank{row.optString("@id")}
        val exact=com.azrael.galleryflow.AdaptiveProviderUrl.resolve(document.location(),address)
            ?.let{com.azrael.galleryflow.AdaptiveProviderUrl.sameSelection(document.location(),it)}==true
        val types=when(val value=row.opt("@type")){
            is String->listOf(value)
            is JSONArray->(0 until value.length()).map{value.optString(it)}
            else->emptyList()
        }
        exact&&types.any{it.substringAfterLast('/').substringAfterLast('#')=="Chapter"}
    }
    internal data class PageExtent(val ordinal:Long,val total:Long)
    /** Positive publisher page numbers are distinct from title chapter
     * numbers. A total alone does not make a full reader paginated. */
    internal fun pageExtent(element:Element):PageExtent?{
        val ordinalKeys=listOf("data-chapter-page-number","data-page-number","data-current-page")
        if(ordinalKeys.none(element::hasAttr))return null
        val (ordinalValid,ordinal)=declaredCount(element,ordinalKeys)
        val (totalValid,total)=declaredCount(element,listOf("data-chapter-page-count","data-page-count","data-total-pages"))
        require(ordinalValid&&totalValid&&ordinal!=null&&total!=null&&ordinal in 1L..total){"Conflicting or incomplete chapter page extent"}
        return PageExtent(checkNotNull(ordinal),checkNotNull(total))
    }
    private fun loadingReader(element:Element):Boolean=(listOf(element)+element.select("[aria-busy],[data-loading],[data-hydration-pending],[data-reader-state]")).any{node->
        node.attr("aria-busy").equals("true",true)||node.attr("data-loading").lowercase() in setOf("true","1")||
            node.attr("data-hydration-pending").lowercase() in setOf("true","1")||node.attr("data-reader-state").lowercase() in setOf("loading","pending","incomplete")
    }
    private fun completeRenderedPage(element:Element,images:Int):Boolean{
        if(pageExtent(element)==null||loadingReader(element))return false
        val states=listOf("data-complete-page","data-page-complete").filter(element::hasAttr).map{element.attr(it).lowercase()}
        if(states.none{it in setOf("true","1")}||states.any{it in setOf("false","0")})return false
        val (valid,count)=declaredCount(element,listOf("data-image-count","data-illustration-count"))
        return valid&&(count==null||count==images.toLong())&&(images==0||count!=null)
    }
    private fun staticPageReady(selected:Element):Boolean=pageExtent(selected)!=null&&!loadingReader(selected)&&
        listOf("data-complete-page","data-page-complete").none{selected.hasAttr(it)&&selected.attr(it).lowercase() in setOf("false","0")}
    internal fun staticPageReady(document:Document,stop:()->Boolean):Boolean{
        val selected=try{selectBody(document,stop).element}catch(e:Exception){active(stop);return false}
        return staticPageReady(selected)
    }
    internal fun sourceReader(document:Document,stop:()->Boolean):Pair<Element,String> = selectBody(document,stop).let{it.element to it.proof}
    private fun pendingReader(element:Element):Boolean{
        val markers=listOf(element)+element.select("[data-has-more],[data-next-cursor],[data-load-more],[data-infinite-scroll],[aria-busy],[data-loading],[data-hydration-pending],[data-reader-state]")
        if(markers.any{node->
            node.attr("data-has-more").lowercase() in setOf("true","1")||node.attr("data-next-cursor").isNotBlank()||
                node.attr("data-load-more").lowercase() in setOf("true","1","present")||node.attr("aria-busy").equals("true",true)||
                node.attr("data-loading").lowercase() in setOf("true","1")||node.attr("data-hydration-pending").lowercase() in setOf("true","1")||
                node.attr("data-reader-state").lowercase() in setOf("loading","pending","incomplete")
        })return true
        val explicitEnd=markers.any{it.attr("data-has-more").lowercase() in setOf("false","0")}
        return !explicitEnd&&markers.any{it.hasAttr("data-infinite-scroll")&&it.attr("data-infinite-scroll").lowercase() !in setOf("false","0")}
    }
    private fun declaredCount(element:Element,keys:List<String>):Pair<Boolean,Long?>{
        val raw=keys.filter(element::hasAttr).map{element.attr(it).trim()}
        val parsed=raw.mapNotNull{it.toLongOrNull()?.takeIf{n->n>=0L}}.distinct()
        return (raw.all{it.toLongOrNull()?.let{n->n>=0L}==true}&&parsed.size<=1) to parsed.singleOrNull()
    }
    private fun fullReaderDeclaration(element:Element,imageCount:Int):Boolean{
        if(pendingReader(element))return false
        val explicit=listOf("data-complete-chapter","data-chapter-complete","data-all-pages").filter(element::hasAttr)
            .map{element.attr(it).lowercase()}
        if(explicit.any{it in setOf("false","0")})return false
        val (pagesValid,pages)=declaredCount(element,listOf("data-page-count","data-chapter-page-count"))
        val (loadedValid,loaded)=declaredCount(element,listOf("data-loaded-page-count"))
        val (imagesValid,images)=declaredCount(element,listOf("data-image-count","data-illustration-count"))
        if(!pagesValid||!loadedValid||!imagesValid||pages==0L||loaded==0L||loaded!=null&&pages!=null&&loaded!=pages)return false
        // For a rendered image-bearing chapter the declared page completion
        // alone does not prove that all inline illustrations entered the DOM.
        if(images!=null&&images!=imageCount.toLong()||imageCount>0&&images==null)return false
        return explicit.any{it in setOf("true","1")}||
            pages!=null&&loaded==pages&&element.attr("data-has-more").lowercase() in setOf("false","0")
    }
    private fun conflictingExtent(element:Element,imageCount:Int):Boolean{
        if(listOf("data-complete-chapter","data-chapter-complete","data-all-pages").any{element.hasAttr(it)&&element.attr(it).lowercase() in setOf("false","0")})return true
        val (pagesValid,pages)=declaredCount(element,listOf("data-page-count","data-chapter-page-count"))
        val (loadedValid,loaded)=declaredCount(element,listOf("data-loaded-page-count"))
        val (imagesValid,images)=declaredCount(element,listOf("data-image-count","data-illustration-count"))
        return !pagesValid||!loadedValid||!imagesValid||pages==0L||loaded==0L||
            loaded!=null&&pages!=null&&loaded!=pages||images!=null&&images!=imageCount.toLong()
    }
    private fun payload(candidate:Element):String=candidate.clone().apply{select(headings).remove()}.text().trim()
    private fun hasNonHeadingText(candidate:Element,stop:()->Boolean):Boolean{
        val stack=java.util.ArrayDeque<Iterator<Node>>()
        stack.addLast(candidate.childNodes().iterator())
        while(stack.isNotEmpty()){
            active(stop)
            val current=stack.peekLast()
            if(!current.hasNext()){stack.removeLast();continue}
            when(val node=current.next()){
                is TextNode->if(node.wholeText.any{!it.isWhitespace()&&!Character.isSpaceChar(it)})return true
                is Element->if(!node.matches(headings))stack.addLast(node.childNodes().iterator())
            }
        }
        return false
    }
    private fun sanitizedVisible(root:Element,stop:()->Boolean):Element?{
        val candidate=root.clone().apply{select(excluded).remove()}
        val hidden=candidate.select("[data-nexus-reader-hidden]")
        if(hidden.any{textWitness(it,stop).scalars>0L||it.matches("img,$unsupported")||it.select("img,$unsupported").isNotEmpty()})return null
        hidden.remove()
        return candidate
    }
    /** Actual rendered DOM is eligible only with a scoped publisher-provided
     * completeness witness. Two stable snapshots, a quiet network or the
     * presence of chapter text alone cannot establish the whole chapter. */
    private fun renderedSelection(document:Document,stop:()->Boolean,allowPage:Boolean=false):SelectedReader{
        data class Proven(val root:Element,val proof:String,val witness:TextWitness,val full:TextWitness,val orderedImages:List<String>)
        val typed=typedChapterRows(document)
        val typedBodies=typed.mapNotNull{(it.opt("articleBody") as? String)?.takeIf(String::isNotBlank)}
            .map{raw->NormalizedText(stop).apply{text(raw)}.finish()}.distinct()
        require(typedBodies.size<=1){"Conflicting exact publisher chapter prose declarations"}
        val typedWitness=typedBodies.singleOrNull()?.takeIf{it.scalars>0L}
        val titles=typed.flatMap{listOf(it.optString("headline"),it.optString("name"))}.filter(String::isNotBlank).distinct()
        val proven=mutableListOf<Proven>()
        for(root in document.select(READER_SELECTOR).filter{it.attr("data-nexus-reader-visible")=="1"&&it.closest(excluded)==null}){
            active(stop)
            // Concealed text or media may be another page, a spoiler or a
            // responsive duplicate. Never silently drop it from a claimed
            // complete rendered reader.
            val candidate=sanitizedVisible(root,stop)?:continue
            if(candidate.select(unsupported).isNotEmpty()||loadingReader(candidate))continue
            val imageNodes=candidate.select("img")
            val scopedPage=allowPage&&pageExtent(candidate)?.total?.let{it>1L}==true
            val pageProved=scopedPage&&completeRenderedPage(candidate,imageNodes.size)
            if(scopedPage&&!pageProved||!scopedPage&&(pendingReader(candidate)||conflictingExtent(candidate,imageNodes.size)))continue
            val full=textWitness(candidate,stop)
            if(full.scalars==0L&&imageNodes.isEmpty())continue
            val typedMatch=!scopedPage&&imageNodes.isEmpty()&&typedWitness!=null&&
                (full==typedWitness||titles.any{title->textWitness(candidate,stop,title.trim())==typedWitness})
            val fullDeclared=!scopedPage&&fullReaderDeclaration(candidate,imageNodes.size)
            if(!typedMatch&&!fullDeclared&&!pageProved)continue
            if(!scopedPage&&imageNodes.isEmpty()&&typedWitness!=null&&!typedMatch)continue
            val order=mutableListOf<String>()
            var invalidImage=false
            for(image in imageNodes){
                val address=try{imageAddress(image,document.location())}catch(_:Exception){invalidImage=true;break}
                order+=address+"\u0000"+image.attr("data-sha256")+"\u0000"+image.attr("data-bytes")
            }
            if(invalidImage)continue
            val proof=when{pageProved->"rendered-explicit-complete-page";typedMatch->"rendered-exact-typed-chapter-prose";else->"rendered-explicit-complete-reader"}
            proven+=Proven(root,proof,if(typedMatch)checkNotNull(typedWitness) else full,full,order)
        }
        require(proven.isNotEmpty()){"Rendered chapter has no positive scoped completeness evidence"}
        // Multiple wrapper selectors may describe one nested reader. They
        // can agree, but disjoint or different complete-looking panes are
        // not interchangeable. Retain the one containing its equivalent
        // descendants; no length-based guess among rendered readers.
        val chosen=proven.singleOrNull()?:proven.singleOrNull{outer->
            proven.all{inner->inner.root===outer.root||inner.root.parents().any{it===outer.root}}&&
                proven.all{it.full==outer.full&&it.orderedImages==outer.orderedImages}
        }?:throw IOException("Rendered chapter has ambiguous positively declared readers")
        val selected=checkNotNull(sanitizedVisible(chosen.root,stop))
        require(hasNonHeadingText(selected,stop)||chosen.orderedImages.isNotEmpty()){"The actual reader has no chapter payload beyond its title"}
        return SelectedReader(selected,chosen.proof,chosen.witness,chosen.orderedImages.size)
    }
    /** Existing complete static HTTP HTML retains its ordinary reader
     * selection. Browser projections use the stronger scoped completeness
     * contract above and never masquerade as a complete transport body. */
    private fun selectBody(document:Document,stop:()->Boolean):SelectedReader{
        if(NexusDownloadV11Rendered.liveWrittenEvidence(document))return renderedSelection(document,stop,NexusDownloadV11Rendered.liveWrittenPages(document))
        val candidates=document.select(READER_SELECTOR).map{candidate->
            active(stop);candidate.clone().apply{select(excluded).remove()}
        }
        require(candidates.isNotEmpty()){"No actual chapter reader was found"}
        val selected=checkNotNull(candidates.maxWithOrNull(compareBy<Element>{payload(it).length}.thenBy{it.select("img").size}))
        require(payload(selected).isNotBlank()||selected.select("img").isNotEmpty()){"The actual reader has no chapter payload beyond its title"}
        require(selected.select(staticUnsupported).isEmpty()){
            "Chapter contains an unsupported embedded media format; retain the complete original EPUB instead."
        }
        return SelectedReader(selected,"complete-static-http-body")
    }
    internal fun body(document:Document,stop:()->Boolean={false}):Element=selectBody(document,stop).element
    internal fun renderedReady(document:Document,stop:()->Boolean,allowPage:Boolean=false):Boolean=
        try{renderedSelection(document,stop,allowPage);true}catch(e:Exception){active(stop);false}
    internal fun staticNeedsRendered(document:Document,stop:()->Boolean,allowPage:Boolean=false):Boolean{
        try{
            val selected=selectBody(document,stop).element
            if(allowPage&&staticPageReady(selected))return false
            if(pendingReader(selected)||listOf("data-complete-page","data-page-complete").any{
                selected.hasAttr(it)&&selected.attr(it).lowercase() in setOf("false","0")
            })return true
            // A positive exact typed publisher prose witness can disclose
            // an incomplete script shell even when its placeholder contains
            // visible text. Do not guess from a keyword or length.
            if(selected.select("img").isEmpty()){
                val typed=typedChapterRows(document)
                val witnesses=typed.mapNotNull{(it.opt("articleBody") as? String)?.takeIf(String::isNotBlank)}
                    .map{raw->NormalizedText(stop).apply{text(raw)}.finish()}.distinct()
                if(witnesses.size>1)return true
                val witness=witnesses.singleOrNull()?.takeIf{it.scalars>0L}
                if(witness!=null&&textWitness(selected,stop)!=witness){
                    val titles=typed.flatMap{listOf(it.optString("headline"),it.optString("name"))}
                        .filter(String::isNotBlank).distinct()
                    if(titles.none{title->textWitness(selected,stop,title.trim())==witness})return true
                }
            }
            return false
        }catch(e:Exception){
            active(stop)
            // Unsupported actual content is not a shell to be projected
            // away. Preserve the ordinary refusal rather than lose media.
            if(document.select(READER_SELECTOR).any{it.select(staticUnsupported).isNotEmpty()})throw e
            return true
        }
    }

    internal fun imageAddress(node:Element,source:String):String{
        val direct=listOf("data-original-url","data-original","data-full","data-src","src")
            .firstNotNullOfOrNull{attribute->node.attr(attribute).trim().takeIf{it.isNotBlank()&&!it.startsWith("data:image/gif;base64,R0lGOD",true)}}
            ?:error("Reader illustration has no exact original URL")
        val address=URI(source).resolve(direct).normalize()
        require(address.scheme in setOf("https","http")&&!address.host.isNullOrBlank()&&address.userInfo==null&&address.fragment==null){
            "Reader illustration is not an explicit downloadable source URL"
        }
        return address.toASCIIString()
    }

    private data class Image(val href:String,val mime:String,val bytes:Long,val sha:String,val source:String,val sourcePages:MutableSet<String>)
    private data class ExactEntry(val bytes:Long,val sha:String)
    private fun fileDigest(file:File,stop:()->Boolean):String{
        val md=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use{input->
            val buffer=ByteArray(256*1024)
            while(true){active(stop);val n=input.read(buffer);if(n<0)break;if(n>0)md.update(buffer,0,n)}
        }
        return p.hex(md.digest())
    }
    private fun readReceipt(file:File)=runCatching{
        JSONObject(android.util.AtomicFile(file).readFully().toString(Charsets.UTF_8))
    }.getOrNull()
    private fun writeReceipt(file:File,row:JSONObject){
        val atomic=android.util.AtomicFile(file);val out=atomic.startWrite()
        try{out.write(row.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(out)}
        catch(e:Throwable){atomic.failWrite(out);throw e}
    }
    /** Bind retry custody to the actual selected chapter tree, not merely a
     * URL or a filename. Hash ordered nodes and every retained attribute
     * incrementally, with a depth stack and bounded UTF-8 text chunks. */
    private fun sourceBinding(source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,
                              member:NexusDownloadV11Contract.Member,selected:Element,title:String,language:String,stop:()->Boolean):String{
        val md=MessageDigest.getInstance("SHA-256")
        fun field(value:String){
            md.update(ByteBuffer.allocate(8).putLong(value.length.toLong()).array())
            var at=0
            while(at<value.length){
                active(stop)
                var end=minOf(value.length,at+8192)
                if(end<value.length&&Character.isHighSurrogate(value[end-1]))end--
                md.update(value.substring(at,end).toByteArray(Charsets.UTF_8));at=end
            }
        }
        field("nexus-written-stage/2")
        for(value in listOf(source.id,source.url,work.id,work.edition,member.id,member.url,member.method,member.mime,
            member.bytes?.toString().orEmpty(),member.sha256.orEmpty(),member.metadata,title,language))field(value)
        data class Frame(val children:Iterator<Node>)
        val stack=java.util.ArrayDeque<Frame>()
        fun element(node:Element){
            field("element");field(node.normalName())
            val attrs=node.attributes().asList().sortedBy{it.key}
            field(attrs.size.toString());for(attr in attrs){field(attr.key);field(attr.value)}
            stack.addLast(Frame(node.childNodes().iterator()))
        }
        element(selected)
        while(stack.isNotEmpty()){
            active(stop)
            val frame=stack.peekLast()
            if(!frame.children.hasNext()){stack.removeLast();field("end");continue}
            when(val node=frame.children.next()){
                is Element->element(node)
                is TextNode->{field("text");field(node.wholeText)}
                else->{field("ignored");field(node.nodeName())}
            }
        }
        return p.hex(md.digest())
    }
    private fun writeXml(out:Writer,raw:String,stop:()->Boolean,space:()->Unit){
        var start=0
        for(i in raw.indices){
            val ch=raw[i]
            if(i%8192==0){active(stop);space()}
            if(i-start>=8192&&!Character.isLowSurrogate(ch)){
                out.write(raw,start,i-start);start=i
            }
            if(Character.isHighSurrogate(ch))require(i+1<raw.length&&Character.isLowSurrogate(raw[i+1])){"Reader contains invalid Unicode"}
            if(Character.isLowSurrogate(ch))require(i>0&&Character.isHighSurrogate(raw[i-1])){"Reader contains invalid Unicode"}
            require(!(ch<' '&&ch !in setOf('\t','\n','\r')||ch=='\uFFFE'||ch=='\uFFFF')){"Reader contains invalid XML text"}
            val escape=when(ch){'&'->"&amp;";'<'->"&lt;";'>'->"&gt;";'"'->"&quot;";'\''->"&apos;";else->null}
            if(escape!=null){
                if(i>start)out.write(raw,start,i-start)
                out.write(escape);start=i+1
            }
        }
        if(start<raw.length)out.write(raw,start,raw.length-start)
    }
    private fun verifyArchive(file:File,entries:Map<String,ExactEntry>,stop:()->Boolean){
        ZipFile(file).use{zip->
            val names=linkedSetOf<String>();val enumeration=zip.entries();val buffer=ByteArray(256*1024)
            while(enumeration.hasMoreElements()){
                active(stop);val entry=enumeration.nextElement()
                val expected=entries[entry.name]?:throw IOException("Unexpected chapter package member")
                if(names.isEmpty())require(entry.name=="mimetype"&&entry.method==ZipEntry.STORED)
                require(!entry.isDirectory&&names.add(entry.name)&&entry.size==expected.bytes)
                val md=MessageDigest.getInstance("SHA-256");val crc=CRC32();var count=0L
                zip.getInputStream(entry).use{input->while(true){
                    active(stop);val n=input.read(buffer);if(n<0)break;if(n==0)continue
                    count=Math.addExact(count,n.toLong());require(count<=expected.bytes)
                    md.update(buffer,0,n);crc.update(buffer,0,n)
                }}
                require(count==expected.bytes&&p.hex(md.digest())==expected.sha&&crc.value==entry.crc){
                    "Completed chapter package member failed exact readback"
                }
            }
            require(names==entries.keys){"Completed chapter package omitted a source member"}
        }
    }

    fun materialize(context:Context,source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,
                    member:NexusDownloadV11Contract.Member,document:Document,title:String,language:String,
                    destination:File,stop:()->Boolean):File{
        val paged=NexusDownloadV11ChapterPages.evidence(document)
        val selection=if(paged==null)selectBody(document,stop)else null
        val selected=selection?.element
        if(selected!=null){
            val extent=pageExtent(selected)
            require(extent==null||extent.ordinal==1L&&extent.total==1L){
                "A positively paged chapter requires its complete verified page roster before materialization"
            }
            require(!pendingReader(selected)&&selected.attr("data-chapter-next-page").lowercase() in setOf("","false","0")){
                "Chapter declares unfinished or additional reader content"
            }
            val listing=JSONObject(member.metadata)
            val listed=listing.optString("sourceRevision").takeIf{it.isNotBlank()&&listing.optString("sourceRevisionKind")=="version"}
            val observed=selected.attr("data-chapter-revision").takeIf(String::isNotBlank)
            require(listed==null||observed==null||listed==observed){"Actual chapter revision differs from its admitted title roster"}
        }
        val mode=selection?.proof?:"publisher-declared-paged-chapter"
        val readerAuthority=JSONObject().put("schema","nexus.chapter-reader-source/1").put("sourceUrl",member.url)
            .put("mode",mode).put("positivePublisherCompleteness",paged!=null||mode.startsWith("rendered-"))
            .put("normalizedTextSha256",selection?.witness?.sha?:JSONObject.NULL)
            .put("normalizedTextScalars",selection?.witness?.scalars?:JSONObject.NULL)
            .put("observedInlineImageCount",selection?.images?:JSONObject.NULL)
            .put("independentSemanticAcceptance",false)
        if(paged!=null){
            require(paged.sourceUrl==member.url&&paged.pages.isNotEmpty())
            readerAuthority.put("pages",paged.pagesWire())
        }
        // A synthetic combined page handle has no publisher root language.
        // Each exact page keeps its own actual scoped declaration, and
        // aggregate English is positive only when every page agrees.
        val rootLanguage=selected?.let{node->NexusDownloadV11BookLanguage.language(node.attr("lang").ifBlank{node.attr("xml:lang")})}
        fun languageSet(array:JSONArray?)=if(array==null)emptySet()else
            (0 until array.length()).mapNotNull{NexusDownloadV11BookLanguage.language(array.optString(it))}.toSet()
        val typedLanguages=if(paged!=null)paged.pages.flatMap{languageSet(it.languageAuthority.optJSONArray("typedChapterLanguages"))}.toSet()
            else NexusDownloadV11Web.subjects(document).mapNotNull{row->
                val address=row.optString("url").ifBlank{row.optString("@id")}
                val exact=com.azrael.galleryflow.AdaptiveProviderUrl.resolve(document.location(),address)
                    ?.let{com.azrael.galleryflow.AdaptiveProviderUrl.sameSelection(member.url,it)}==true
                val types=when(val value=row.opt("@type")){
                    is String->listOf(value)
                    is JSONArray->(0 until value.length()).map{value.optString(it)}
                    else->emptyList()
                }
                if(exact&&types.any{it.substringAfterLast('/').substringAfterLast('#')=="Chapter"})
                    NexusDownloadV11BookLanguage.language(row.opt("inLanguage") as? String)else null
            }.toSet()
        val inlineLanguages=if(paged!=null)paged.pages.flatMap{languageSet(it.languageAuthority.optJSONArray("inlineLanguages"))}.toSet()
            else checkNotNull(selected).getAllElements().filter{it.hasAttr("lang")||it.hasAttr("xml:lang")}.mapNotNull{node->
                NexusDownloadV11BookLanguage.language(node.attr("lang").ifBlank{node.attr("xml:lang")})
            }.toSet()
        val declared=listOfNotNull(rootLanguage).toSet()+typedLanguages
        val pageLanguages=paged?.pages?.map{it.languageAuthority.optString("language")}?:emptyList()
        val positivePages=pageLanguages.mapNotNull{NexusDownloadV11BookLanguage.language(it)?.takeUnless{lang->lang in setOf("mul","und")}}
        val mixed=if(paged!=null)"mul" in pageLanguages||positivePages.distinct().size>1||(positivePages.toSet()+typedLanguages+inlineLanguages).size>1
            else (declared+inlineLanguages).size>1
        val actualLanguage=if(mixed)"mul" else if(paged!=null){
            positivePages.distinct().singleOrNull()?.takeIf{positivePages.size==paged.pages.size}?:"und"
        }else declared.singleOrNull()?:"und"
        val languageAuthority=JSONObject().put("schema","nexus.reader-language/1").put("sourceUrl",member.url)
            .put("language",actualLanguage).put("scope",when{paged!=null->"paged-reader-roster";mixed->"mixed-scoped-reader";rootLanguage!=null->"selected-reader-root";typedLanguages.size==1->"exact-typed-chapter";else->"unknown"})
            .put("readerRootLanguage",rootLanguage?:JSONObject.NULL).put("typedChapterLanguages",JSONArray(typedLanguages.sorted()))
            .put("inlineLanguages",JSONArray(inlineLanguages.sorted())).put("independentlyIdentified",false)
        if(paged!=null)languageAuthority.put("pageAuthorities",paged.pageLanguages())
        val root=checkNotNull(destination.parentFile).canonicalFile
        val languageBinding=language+"\u0000"+languageAuthority.toString()
        // Existing static stages retain their prior exact binding. Rendered
        // and multipage source authorities are part of their own revisions.
        val binding=if(paged!=null)p.digest(JSONObject().put("schema","nexus-paged-chapter-output/1")
            .put("rosterBinding",paged.binding).put("roster",paged.pagesWire()).put("title",title)
            .put("language",languageBinding).put("readerAuthority",readerAuthority).toString())
            else sourceBinding(source,work,member,checkNotNull(selected),title,
                if(mode.startsWith("rendered-"))languageBinding+"\u0000"+readerAuthority.toString() else languageBinding,stop)
        val stage=File(root,destination.name+".source-epub.part")
        val completed=File(root,destination.name+".source-epub.verified")
        val imageRoot=File(root,destination.name+".illustrations")
        val imageDir=File(imageRoot,binding)
        require(listOf(destination,stage,completed,imageRoot,imageDir).all{it.canonicalFile==it.absoluteFile}&&
            destination.parentFile==root&&imageDir.canonicalFile.parentFile==imageRoot)
        require(imageDir.isDirectory||imageDir.mkdirs())
        val chapterStage=File(imageDir,"chapter.xhtml")
        require(chapterStage.canonicalFile==chapterStage.absoluteFile)
        // Actual complete, independently reopened archive bytes can resume
        // after a process death before or after promotion. Do not require
        // another network transfer, paragraph rendering or image packaging.
        val prior=readReceipt(completed)?.takeIf{it.optString("binding")==binding&&it.optLong("bytes")>0&&
            p.sha.matches(it.optString("sha256"))}
        fun exact(file:File)=prior!=null&&file.isFile&&file.length()==prior.optLong("bytes")&&fileDigest(file,stop)==prior.optString("sha256")
        fun promote():File{
            active(stop)
            java.nio.file.Files.move(stage.toPath(),destination.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            return destination
        }
        if(exact(destination))return destination
        if(exact(stage))return promote()
        val entries=linkedMapOf<String,ExactEntry>()
        var sealedArchive=false
        try{
            ZipOutputStream(stage.outputStream().buffered()).use{zip->
                fun add(path:String,data:ByteArray,stored:Boolean=false){
                    require(entries.putIfAbsent(path,ExactEntry(data.size.toLong(),p.hex(MessageDigest.getInstance("SHA-256").digest(data))))==null)
                    active(stop)
                    require(data.size.toLong()<=NexusPhoneBudget.spendable(root))
                    zip.putNextEntry(ZipEntry(path).apply{
                        time=0L
                        if(stored){method=ZipEntry.STORED;size=data.size.toLong();compressedSize=size
                            crc=CRC32().apply{update(data)}.value}
                    })
                    zip.write(data);zip.closeEntry()
                }
                add("mimetype","application/epub+zip".toByteArray(Charsets.US_ASCII),true)
                add("META-INF/container.xml","""<?xml version="1.0" encoding="UTF-8"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray())
                val images=linkedMapOf<String,Image>()
                fun image(node:Element,pageUrl:String):Image{
                    val address=imageAddress(node,pageUrl)
                    val expectedSha=node.attr("data-sha256").takeIf{p.sha.matches(it.lowercase())}?.lowercase()
                    val expectedBytes=node.attr("data-bytes").toLongOrNull()?.takeIf{it>0L}
                    images[address]?.let{prior->
                        require((expectedSha==null||expectedSha==prior.sha)&&(expectedBytes==null||expectedBytes==prior.bytes))
                        prior.sourcePages.add(pageUrl);return prior
                    }
                    val ordinal=images.size+1
                    val suffix=ext(address)
                    val name="image-"+ordinal+"."+(suffix.takeIf{it in extensionTypes}?:"bin")
                    val exact=NexusDownloadV11Contract.Member(p.digest(member.id+"\n"+address),address,name,
                        extensionTypes[suffix]?:"application/octet-stream",bytes=expectedBytes,sha256=expectedSha,method="direct",
                        metadata=JSONObject().put("referer",pageUrl).put("sourcePage",pageUrl).put("role","book-illustration").toString())
                    val input=File(imageDir,p.digest(address)+"."+name.substringAfterLast('.'))
                    val receipt=File(imageDir,p.digest(address)+".source.verified")
                    require(input.canonicalFile==input.absoluteFile&&receipt.canonicalFile==receipt.absoluteFile)
                    val saved=readReceipt(receipt)?.takeIf{it.optString("binding")==binding&&it.optString("source")==address&&
                        it.optLong("bytes")>0&&p.sha.matches(it.optString("sha256"))&&
                        (expectedSha==null||expectedSha==it.optString("sha256"))&&(expectedBytes==null||expectedBytes==it.optLong("bytes"))}
                    // Complete earlier illustrations are private source
                    // custody for this exact chapter transaction. Reuse the
                    // original bytes, not a preview, and rehash as the ZIP
                    // member is actually written. Missing/altered custody is
                    // never a valid source merely because the pathname exists.
                    if(saved!=null&&input.isFile&&input.length()!=saved.optLong("bytes")){
                        require(input.delete()){"Altered private illustration could not be retired"}
                        android.util.AtomicFile(receipt).delete()
                    }
                    val reuse=saved!=null&&input.isFile&&input.length()==saved.optLong("bytes")
                    val obtained=if(reuse)input else NexusDownloadV11Web.retrieve(context,source,work.copy(members=listOf(exact)),exact,input,stop)
                    val file=obtained.canonicalFile
                    require(file.parentFile==imageDir.canonicalFile&&file.isFile&&file.length()>0){"Illustration retrieval escaped its exact chapter stage"}
                    file.inputStream().buffered().use{stream->
                        val header=stream.readNBytes(16);val type=checkNotNull(originalType(header)){"Reader illustration response is not a supported image"}
                        val href="assets/"+ordinal.toString().padStart(6,'0')+"."+type
                        val digest=MessageDigest.getInstance("SHA-256")
                        val length=file.length();var count=header.size.toLong()
                        val path="OEBPS/"+href
                        zip.putNextEntry(ZipEntry(path).apply{time=0L})
                        zip.write(header);digest.update(header)
                        val buffer=ByteArray(128*1024)
                        while(true){
                            active(stop);val n=stream.read(buffer);if(n<0)break;if(n==0)continue
                            if(n.toLong()>NexusPhoneBudget.spendable(root))throw IOException("Insufficient chapter package staging space")
                            count=Math.addExact(count,n.toLong());require(count<=length)
                            zip.write(buffer,0,n);digest.update(buffer,0,n)
                        }
                        zip.closeEntry()
                        val sha=p.hex(digest.digest())
                        if(count!=length||(reuse&&sha!=checkNotNull(saved).optString("sha256"))||
                            (expectedSha!=null&&expectedSha!=sha)||(expectedBytes!=null&&expectedBytes!=count)){
                            // This is a conclusively altered disposable file,
                            // not a user original or another chapter's stage.
                            android.util.AtomicFile(receipt).delete()
                            require(file.delete()){"Altered private illustration could not be retired"}
                            throw IOException("Reader illustration failed exact custody verification")
                        }
                        require(entries.putIfAbsent(path,ExactEntry(count,sha))==null)
                        writeReceipt(receipt,JSONObject().put("binding",binding).put("source",address)
                            .put("sha256",sha).put("bytes",count).put("mime",extensionTypes.getValue(type)))
                        val result=Image(href,extensionTypes.getValue(type),count,sha,address,linkedSetOf(pageUrl))
                        images[address]=result
                        return result
                    }
                }
                // Materialize actual XHTML to a private stream, not a
                // chapter-sized StringBuilder and then another UTF-8 copy.
                // The iterative walk preserves source text/inline order and
                // avoids a recursive call per authored nesting level.
                chapterStage.outputStream().use{disk->
                    // Count actual emitted UTF-8 bytes and hash each page
                    // section independently. A later reading-edition stage
                    // can reopen the precise raw XHTML ranges, not trust a
                    // marker-only assertion about which page was translated.
                    val counted=object:java.io.OutputStream(){
                        var bytes=0L
                        var section:MessageDigest?=null
                        override fun write(b:Int){disk.write(b);section?.update(b.toByte());bytes=Math.addExact(bytes,1L)}
                        override fun write(b:ByteArray,off:Int,len:Int){
                            disk.write(b,off,len);section?.update(b,off,len);bytes=Math.addExact(bytes,len.toLong())
                        }
                        override fun flush(){disk.flush()}
                    }
                    java.io.OutputStreamWriter(counted.buffered(),Charsets.UTF_8).use{html->
                        val rootLang=rootLanguage?.let{" lang=\""+xml(it)+"\""}.orEmpty()
                        html.write("""<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>${xml(title)}</title><meta charset="utf-8"/></head><body$rootLang>""")
                        var spaceChecks=0L
                        fun space(){
                            if((spaceChecks++ and 63L)==0L&&NexusPhoneBudget.spendable(root)<=0L)
                                throw IOException("Insufficient chapter text staging space")
                        }
                        fun tree(reader:Element,pageUrl:String,pageOrdinal:Long?){
                            // IDs from separate publisher page documents can
                            // repeat legitimately. Preserve authored local
                            // links under a page-specific namespace instead
                            // of merging them into ambiguous EPUB anchors.
                            val idPrefix=pageOrdinal?.let{"nexus-source-page-"+it+"-"}
                            val ids=linkedSetOf<String>()
                            if(idPrefix!=null)for(node in reader.select("[id]")){
                                if(node!==reader&&node.attr("id").isNotBlank()&&(node.normalName() in tags||node.normalName() in setOf("img","a")))
                                    require(ids.add(node.attr("id"))){"Reader page contains duplicate local identifiers"}
                            }
                            fun attrs(element:Element){
                                for(key in listOf("id","title","lang","xml:lang","dir","colspan","rowspan","start","value")){
                                    if(element.hasAttr(key)){
                                        val value=if(key=="id"&&idPrefix!=null&&element.attr(key) in ids)idPrefix+element.attr(key)else element.attr(key)
                                        html.append(" ").append(key).append("=\"");writeXml(html,value,stop,::space);html.append("\"")
                                    }
                                }
                            }
                            data class Walk(val children:Iterator<Node>,val close:String?)
                            val walk=java.util.ArrayDeque<Walk>()
                            walk.addLast(Walk(reader.childNodes().iterator(),null))
                            while(walk.isNotEmpty()){
                                active(stop)
                                space()
                                val frame=walk.peekLast()
                                if(!frame.children.hasNext()){
                                    walk.removeLast();frame.close?.let{html.append("</").append(it).append(">")};continue
                                }
                                when(val value=frame.children.next()){
                                    is TextNode->writeXml(html,value.wholeText,stop,::space)
                                    is Element->{
                                        val tag=value.normalName()
                                        when(tag){
                                            "img"->{
                                                val exact=image(value,pageUrl)
                                                html.append("<img src=\"");writeXml(html,exact.href,stop,::space);html.append("\" alt=\"")
                                                writeXml(html,value.attr("alt"),stop,::space);html.append("\"");attrs(value);html.append("/>")
                                            }
                                            "br","hr"->html.append("<").append(tag).append("/>")
                                            "source"->Unit
                                            "picture"->{
                                                require(value.select("img").size==1){"Reader picture has no single supported original"}
                                                walk.addLast(Walk(value.childNodes().iterator(),null))
                                            }
                                            "a"->{
                                                val href=value.attr("href")
                                                val resolved=runCatching{URI(pageUrl).resolve(href)}.getOrNull()
                                                val link=when{
                                                    href.startsWith("#")&&idPrefix==null->href
                                                    href.startsWith("#")&&href.substring(1) in ids->"#"+checkNotNull(idPrefix)+href.substring(1)
                                                    else->resolved?.takeIf{it.scheme in setOf("https","http")&&!it.host.isNullOrBlank()&&it.userInfo==null}?.toASCIIString()
                                                }
                                                val emitted=if(link!=null){
                                                    html.append("<a href=\"");writeXml(html,link,stop,::space);html.append("\"");"a"
                                                }else{html.append("<span");"span"}
                                                attrs(value);html.append(">")
                                                walk.addLast(Walk(value.childNodes().iterator(),emitted))
                                            }
                                            in tags->{
                                                html.append("<").append(tag);attrs(value);html.append(">")
                                                walk.addLast(Walk(value.childNodes().iterator(),tag))
                                            }
                                            else->walk.addLast(Walk(value.childNodes().iterator(),null))
                                        }
                                    }
                                }
                            }
                        }
                        if(paged==null)tree(checkNotNull(selected),member.url,null)
                        else for((index,page) in paged.pages.withIndex()){
                            active(stop)
                            val body=page.body(stop)
                            require(page.ordinal==index.toLong()+1L&&page.total==paged.pages.size.toLong())
                            val sectionId="nexus-chapter-page-"+page.ordinal
                            html.flush()
                            val offset=counted.bytes
                            counted.section=MessageDigest.getInstance("SHA-256")
                            html.append("<section id=\"").append(sectionId).append("\">")
                            // Preserve actual scoped root or exact typed page
                            // language within this page, not as a fabricated
                            // publisher declaration on the combined book.
                            val observedRoot=NexusDownloadV11BookLanguage.language(page.languageAuthority.optString("readerRootLanguage"))
                            val typedPage=page.languageAuthority.optString("language").takeIf{
                                page.languageAuthority.optString("scope")=="exact-typed-chapter"
                            }?.let(NexusDownloadV11BookLanguage::language)
                            val observedLanguage=observedRoot?:typedPage
                            if(observedLanguage!=null&&observedLanguage !in setOf("und","mul")){
                                html.append("<div lang=\"");writeXml(html,observedLanguage,stop,::space);html.append("\">")
                            }
                            tree(body,page.sourceUrl,page.ordinal)
                            if(observedLanguage!=null&&observedLanguage !in setOf("und","mul"))html.append("</div>")
                            html.append("</section>")
                            html.flush()
                            val extent=Math.subtractExact(counted.bytes,offset)
                            val sha=p.hex(checkNotNull(counted.section).digest());counted.section=null
                            require(extent>0L)
                            readerAuthority.getJSONArray("pages").getJSONObject(index)
                                .put("outputSectionId",sectionId).put("outputOffset",offset)
                                .put("outputBytes",extent).put("outputSha256",sha)
                        }
                        html.write("</body></html>")
                    }
                }
                val chapterExtent=chapterStage.length();require(chapterExtent>0L)
                val chapterDigest=MessageDigest.getInstance("SHA-256")
                zip.putNextEntry(ZipEntry("OEBPS/chapter.xhtml").apply{time=0L})
                var chapterBytes=0L
                chapterStage.inputStream().buffered().use{input->
                    val buffer=ByteArray(128*1024)
                    while(true){
                        active(stop);val n=input.read(buffer);if(n<0)break;if(n==0)continue
                        if(n.toLong()>NexusPhoneBudget.spendable(root))throw IOException("Insufficient chapter package staging space")
                        chapterBytes=Math.addExact(chapterBytes,n.toLong());require(chapterBytes<=chapterExtent)
                        zip.write(buffer,0,n);chapterDigest.update(buffer,0,n)
                    }
                }
                zip.closeEntry()
                val chapterSha=p.hex(chapterDigest.digest())
                require(chapterBytes==chapterExtent&&entries.putIfAbsent("OEBPS/chapter.xhtml",ExactEntry(chapterBytes,chapterSha))==null)
                if(paged!=null)readerAuthority.put("outputMember","OEBPS/chapter.xhtml").put("outputMemberSha256",chapterSha).put("outputMemberBytes",chapterBytes)
                val navigation="""<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body><nav epub:type="toc"><ol><li><a href="chapter.xhtml">${xml(title)}</a></li></ol></nav></body></html>"""
                add("OEBPS/nav.xhtml",navigation.toByteArray(Charsets.UTF_8))
                val manifest=images.values.mapIndexed{i,img->"""<item id="img-${i+1}" href="${xml(img.href)}" media-type="${img.mime}"/>"""}.joinToString("")
                val identifier=UUID.nameUUIDFromBytes(member.url.toByteArray(Charsets.UTF_8))
                val opf="""<?xml version="1.0" encoding="UTF-8"?><package xmlns="http://www.idpf.org/2007/opf" unique-identifier="bookid" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="bookid">urn:uuid:$identifier</dc:identifier><dc:title>${xml(title)}</dc:title><dc:language>${xml(actualLanguage)}</dc:language><dc:source>${xml(member.url)}</dc:source><meta property="dcterms:modified">2026-01-01T00:00:00Z</meta></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>$manifest</manifest><spine><itemref idref="chapter"/></spine></package>"""
                add("OEBPS/content.opf",opf.toByteArray(Charsets.UTF_8))
                // The merged EPUB preserves this local provenance alongside
                // the untouched original image members as part of the archive.
                add("META-INF/asterion-chapter-source.json",JSONObject().put("sourceUrl",member.url)
                     .put("chapterMemberId",member.id).put("languageAuthority",languageAuthority).put("readerAuthority",readerAuthority).put("images",JSONArray(images.values.map{img->
                        JSONObject().put("sourceUrl",img.source).put("path","OEBPS/"+img.href)
                            .put("sha256",img.sha).put("bytes",img.bytes).put("sourcePages",JSONArray(img.sourcePages.toList()))
                    })).toString().toByteArray(Charsets.UTF_8))
            }
            active(stop)
            java.io.RandomAccessFile(stage,"rw").use{it.fd.sync()}
            verifyArchive(stage,entries,stop)
            val sha=fileDigest(stage,stop)
            writeReceipt(completed,JSONObject().put("binding",binding).put("sha256",sha)
                .put("bytes",stage.length()).put("members",entries.size))
            sealedArchive=true
            return promote()
        }finally{
            // Keep exact acquired illustration custody and verified package
            // through interruption. The common work workspace is released
            // only after ordinary verified cloud delivery.
            if(!sealedArchive)stage.delete()
        }
    }
}
