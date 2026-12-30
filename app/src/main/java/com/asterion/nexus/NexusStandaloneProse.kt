package com.asterion.nexus

import android.content.Context
import android.os.ParcelFileDescriptor
import com.openlocal.office.core.PagedDocxPreview
import com.openlocal.office.core.RichDocxPreview
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Entities
import org.jsoup.parser.Parser
import org.xmlpull.v1.XmlPullParser
import java.io.*
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Canonical source EPUB projection of independently admissible standalone
 * prose. We retain actual reading structure, not an arbitrary extracted
 * text dump. Complex office layout, external dependencies and unsupported
 * embedded objects stay pending; a prose EPUB is not an editable Word/ODF
 * replacement and does not claim print-layout/typographical fidelity.
 */
internal object NexusStandaloneProse {
    const val DOCX="application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    const val ODT="application/vnd.oasis.opendocument.text"
    const val FB2=NexusFb2ProseProjection.MIME
    const val MOBI="application/x-mobipocket-ebook"
    private const val EPUB="application/epub+zip"
    private const val W="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val OF="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
    private const val TX="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
    private val p=NexusCorpusProtocol
    data class Source(val file:File,val kind:String,val evidence:JSONObject)
    private fun incomplete(reason:String):Nothing=throw NexusBookEnglishStaging.Incomplete(reason)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Standalone prose projection paused")}
    private fun esc(s:String)=s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&apos;")
    private fun hex(d:MessageDigest)=d.digest().joinToString(""){"%02x".format(it.toInt()and 255)}
    // Formatting-only whitespace may differ in a reflowed projection.
    // Preserve all actual nonwhitespace Unicode scalars, including punctuation.
    private fun contribute(d:MessageDigest,value:String){
        val points=value.codePoints().iterator()
        while(points.hasNext()){
            val cp=points.nextInt()
            if(cp==0||cp==0xfffd)incomplete("Invalid source reading text")
            if(!Character.isWhitespace(cp)&&!Character.isSpaceChar(cp))d.update(String(Character.toChars(cp)).toByteArray(Charsets.UTF_8))
        }
    }
    private fun compactDigest(value:String)=hex(MessageDigest.getInstance("SHA-256").also{contribute(it,value)})
    private fun sha(file:File,stop:()->Boolean)=file.inputStream().use{NexusTranslationCheckpoint.sha(it,stop)}
    private fun checkedXml(zip:ZipFile,name:String,stop:()->Boolean,visit:(XmlPullParser,Int)->Unit){
        val entry=zip.getEntry(name)?:incomplete("Missing exact document member "+name)
        zip.getInputStream(entry).use{input->
            NexusTranslationCheckpoint.member(entry,name,entry.size,entry.crc,input,stop){_,_->}
        }
        zip.getInputStream(entry).use{input->
            val parser=android.util.Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
            parser.setInput(input,null)
            while(true){
                active(stop)
                val event=parser.nextToken()
                if(event==XmlPullParser.DOCDECL)incomplete("Protected/custom office entity declarations are unsupported")
                visit(parser,event)
                if(event==XmlPullParser.END_DOCUMENT)break
            }
        }
    }
    private fun bodyFile(work:File)=File(work,"standalone.xhtml")
    private fun markupStart(title:String)= "<?xml version=\"1.0\" encoding=\"UTF-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>"+esc(title)+"</title><style>body{font-family:serif;line-height:1.55}p{white-space:pre-wrap}img{max-width:100%;height:auto}.fg-docx-blank{min-height:1em}.fg-docx-quote{margin-left:1.5em}</style></head><body>"
    private fun withOutput(file:File,stop:()->Boolean,body:(Writer)->Unit){
        val pending=File(file.parentFile,file.name+".part")
        try{
            FileOutputStream(pending).use{raw->
                val output=object:FilterOutputStream(raw){
                    var remaining=NexusPhoneBudget.spendable(checkNotNull(file.parentFile))
                    override fun write(bytes:ByteArray,offset:Int,count:Int){
                        active(stop);if(count>remaining)throw NexusBookEnglishStaging.Pending("Waiting for private prose projection storage")
                        out.write(bytes,offset,count);remaining-=count
                    }
                    override fun write(value:Int){write(byteArrayOf(value.toByte()),0,1)}
                }
                val writer=OutputStreamWriter(output,Charsets.UTF_8).buffered()
                body(writer);writer.flush();raw.fd.sync()
            }
            active(stop)
            if(file.exists()&&!file.delete())throw IOException("Cannot replace private source projection")
            if(!pending.renameTo(file))throw IOException("Cannot retain private source projection")
        }finally{pending.delete()}
    }

    /** The verified source HTML must be self-contained. Links to cited
     * external resources remain visible references; external styles,
     * images, scripts/navigation/media dependencies cannot be represented
     * as a complete acquired reading document. */
    private fun html(c:Context,source:File,work:File,declared:String?,stop:()->Boolean,legacyMobi:Boolean=false):Pair<JSONObject,Map<String,File>>{
        val vm=Runtime.getRuntime();val room=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
        if(source.length()<=0)incomplete("Empty standalone HTML source")
        if(source.length()>minOf(Int.MAX_VALUE.toLong(),room/16))
            return streamingHtml(c,source,work,declared,stop,legacyMobi)
        val bytes=source.readBytes()
        if(bytes.size.toLong()!=source.length())incomplete("HTML source changed during projection")
        val head=String(bytes,0,minOf(8192,bytes.size),Charsets.ISO_8859_1)
        val charset=Regex("(?i)<meta[^>]+charset\\s*=\\s*['\"]?([^\\s'\";/>]+)").find(head)?.groupValues?.get(1)
        val bom=bytes.take(3).map{it.toInt()and 255}
        val (encoding,offset)=when{
            bom.size>=3&&bom[0]==239&&bom[1]==187&&bom[2]==191->Charsets.UTF_8 to 3
            bom.size>=2&&bom[0]==255&&bom[1]==254->Charsets.UTF_16LE to 2
            bom.size>=2&&bom[0]==254&&bom[1]==255->Charsets.UTF_16BE to 2
            else->(charset?.let{try{java.nio.charset.Charset.forName(it)}catch(_:Exception){incomplete("Unsupported explicitly declared HTML encoding")}}?:Charsets.UTF_8) to 0
        }
        val raw=encoding.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes,offset,bytes.size-offset)).toString()
        if(raw.contains("<!ENTITY",true))incomplete("HTML custom entity definitions are unsupported")
        if(!Regex("(?i)<html(?:\\s|>)|<!doctype\\s+html").containsMatchIn(raw))
            incomplete("Selected HTML is not an independently complete standalone reading document")
        val doc=Jsoup.parse(raw,"",Parser.htmlParser())
        doc.outputSettings().syntax(Document.OutputSettings.Syntax.xml).escapeMode(Entities.EscapeMode.xhtml).prettyPrint(false)
        if(doc.select("script,iframe,frame,frameset,object,embed,canvas,math,video,audio,source,picture,svg,base,form,link[rel=stylesheet],link[rel=next],link[rel=prev],meta[http-equiv=refresh]").isNotEmpty())
            incomplete("Standalone HTML has active, multimedia or required external reading dependencies")
        if(legacyMobi){
            // Record-indexed images and byte-offset hyperlinks are not
            // equivalent to self-contained HTML. Do not silently erase them.
            if(doc.select("[recindex],[filepos],[mediarecindex]").isNotEmpty())
                incomplete("Legacy MOBI has reading dependencies requiring a native record/offset adapter")
            for(node in doc.getAllElements().filter{it.tagName().equals("mbp:pagebreak",true)}){
                if(node.childNodeSize()!=0||node.attributes().size()!=0)
                    incomplete("Unresolved legacy MOBI pagination structure")
                node.tagName("div").attr("class","mobi-pagebreak").attr("style","break-before:page")
            }
            val targets=doc.select("[id],a[name]").flatMap{node->listOf(node.id(),node.attr("name"))}.filter{it.isNotBlank()}.toSet()
            for(link in doc.select("a[href]")){
                val ref=link.attr("href")
                if(ref.startsWith("#")&&ref.length>1&&ref.substring(1) !in targets)
                    incomplete("Legacy MOBI hyperlink target is unavailable")
            }
            for(meta in doc.select("meta[http-equiv=content-type]"))meta.attr("content","text/html; charset=UTF-8")
        }
        val root=doc.selectFirst("html")?:incomplete("No standalone HTML document root")
        val languageTags=mutableSetOf<String>()
        NexusBookEnglishStaging.language(root.attr("lang").ifBlank{root.attr("xml:lang")})?.let(languageTags::add)
        for(meta in doc.select("meta[http-equiv=content-language]")){
            for(tag in meta.attr("content").split(','))NexusBookEnglishStaging.language(tag)?.let(languageTags::add)
        }
        if(languageTags.size>1||declared!=null&&languageTags.singleOrNull()?.let{it!=declared}==true)
            incomplete("Publisher and actual HTML language declarations disagree")
        val lang=languageTags.singleOrNull()?:declared
        if(doc.select("[srcset],[poster],[background],[data-src],[data-original],[data-lazy-src]").isNotEmpty())
            incomplete("Standalone HTML contains unaccounted deferred or alternative visual assets")
        for(node in doc.getAllElements()){
            active(stop)
            for(attr in node.attributes()){
                if(attr.key.startsWith("on",true))incomplete("Active HTML event content cannot be projected")
                // Literal reading attributes remain exact in the source
                // projection. The native English edition stage translates
                // them before independent English readback.
                if(attr.key.equals("style",true)&&Regex("(?i)url\\s*\\(|@import").containsMatchIn(attr.value))
                    incomplete("HTML style references a resource not present in the selected original")
            }
            if(node.tagName()=="link"&&node.attr("rel").lowercase(Locale.ROOT) !in setOf("canonical","author","license","icon"))
                incomplete("Standalone HTML has an unavailable linked reading dependency")
            if(node.tagName()=="style"&&Regex("(?i)url\\s*\\(|@import").containsMatchIn(node.data()))
                incomplete("HTML style references a resource not present in the selected original")
            if(node.hasAttr("href")&&node.tagName()=="a"){
                val ref=node.attr("href")
                if(ref.isNotBlank()&&!ref.startsWith("#")&&!ref.startsWith("https://",true)&&!ref.startsWith("http://",true)&&!ref.startsWith("mailto:",true))
                    incomplete("Standalone HTML has a relative link to another unavailable reading file")
            }
        }
        val sourceText=compactDigest(doc.body().wholeText())
        val assets=linkedMapOf<String,File>();val proofs=JSONArray()
        for((i,image) in doc.select("img").withIndex()){
            active(stop)
            val src=image.attr("src")
            val match=Regex("(?is)^data:(image/(?:png|jpeg|webp));base64,(.+)$").matchEntire(src)
                ?:incomplete("Standalone HTML contains an image without exact embedded bytes")
            val mime=match.groupValues[1].lowercase(Locale.ROOT)
            val extension=when(mime){"image/png"->"png";"image/jpeg"->"jpg";else->"webp"}
            val target=File(work,"html-asset-"+i+"."+extension)
            val data=try{java.util.Base64.getDecoder().decode(match.groupValues[2].filterNot{it in " \t\r\n"})}
                catch(_:IllegalArgumentException){incomplete("Malformed embedded HTML image")}
            if(data.isEmpty()||data.size.toLong()>NexusPhoneBudget.spendable(work))
                throw NexusBookEnglishStaging.Pending("Embedded HTML image exceeds available private storage")
            target.writeBytes(data)
            val visual=NexusBookEnglishStaging.verifyStandaloneImage(c,target,mime,lang,stop)
            val path="EPUB/assets/image-"+i+"."+extension
            image.attr("src",path.removePrefix("EPUB/"))
            assets[path]=target;proofs.put(JSONObject().put("path",path).put("sha256",sha(target,stop))
                .put("bytes",target.length()).put("visual",visual))
        }
        // Never reinterpret display-affecting source HTML from another URI.
        root.attr("xmlns","http://www.w3.org/1999/xhtml")
        lang?.let{root.attr("lang",it).attr("xml:lang",it)}
        doc.select("meta[charset]").remove()
        doc.head().prependElement("meta").attr("charset","UTF-8")
        val canonical=doc.outerHtml()
        val actualBody=Jsoup.parse(canonical,"",Parser.xmlParser()).body()
        if(compactDigest(actualBody.wholeText())!=sourceText)incomplete("HTML reading text changed during its XHTML projection")
        withOutput(bodyFile(work),stop){it.write(canonical)}
        val evidence=JSONObject().put("sourceFormat","standalone-html").put("language",lang?:JSONObject.NULL)
            .put("readingMarkupPreserved",true).put("sourceBodyTextSha256",sourceText)
            .put("bodySha256",sha(bodyFile(work),stop)).put("embeddedImageCoverage",proofs)
            .put("externalRequiredAssets",false).put("title",doc.title().ifBlank{"Reading document"})
        return evidence to assets
    }

    /** Resource-aware fallback for genuine, self-contained XHTML. The DOM
     * path remains available for tolerant HTML and ordinary documents. This
     * path never flattens an inaccessible reading dependency, and preserves
     * all actual text/formatting through an independently parsed output. */
    private fun streamingHtml(c:Context,source:File,work:File,declared:String?,stop:()->Boolean,legacyMobi:Boolean=false):Pair<JSONObject,Map<String,File>>{
        val xhtml="http://www.w3.org/1999/xhtml"
        val xml="http://www.w3.org/XML/1998/namespace"
        val deps=setOf("script","iframe","frame","frameset","object","embed","canvas","math","video","audio","source","picture","svg","base","form")
        val deferred=setOf("srcset","poster","background","data-src","data-original","data-lazy-src")
        val cssReference=Regex("(?i)url\\s*\\(|@import|expression\\s*\\(|behavior\\s*:")
        data class Asset(val file:File,val mime:String)
        data class Proof(val shape:String,val body:String,val title:String,val language:String?,val images:Int)
        val assets=linkedMapOf<String,Asset>()
        fun style(value:String){
            // CSS escapes may spell resource/function names which the
            // strict dependency check cannot yet resolve. Don't remove them.
            if(cssReference.containsMatchIn(value)||'\\' in value)
                incomplete("Standalone XHTML has a style dependency outside verified self-contained reading")
        }
        fun textSourceEncoding(file:File):String?{
            val bytes=ByteArray(8192)
            val used=file.inputStream().use{input->
                var n=0
                while(n<bytes.size){
                    active(stop);val got=input.read(bytes,n,bytes.size-n)
                    if(got<0)break
                    if(got==0)throw IOException("HTML source encoding probe did not progress")
                    n+=got
                };n
            }
            val bom=bytes.take(minOf(used,3)).map{it.toInt() and 255}
            if(bom.size>=3&&bom[0]==239&&bom[1]==187&&bom[2]==191||
                bom.size>=2&&((bom[0]==255&&bom[1]==254)||(bom[0]==254&&bom[1]==255)))return null
            val head=String(bytes,0,used,Charsets.ISO_8859_1)
            if(head.trimStart().startsWith("<?xml"))return null // actual XML parser handles its declared encoding
            val charset=Regex("(?i)<meta[^>]+charset\\s*=\\s*['\"]?([^\\s'\";/>]+)").find(head)?.groupValues?.get(1)
            return charset?.let{try{java.nio.charset.Charset.forName(it).name()}catch(_:Exception){incomplete("Unsupported HTML source encoding")}}
        }
        fun image(src:String,index:Int):String{
            val comma=src.indexOf(',')
            if(comma<0)incomplete("Standalone XHTML image has no exact embedded bytes")
            val mime=when(src.substring(0,comma).lowercase(Locale.ROOT)){
                "data:image/png;base64"->"image/png";"data:image/jpeg;base64"->"image/jpeg";"data:image/webp;base64"->"image/webp"
                else->incomplete("Standalone XHTML image encoding unsupported")
            }
            val ext=if(mime=="image/jpeg")"jpg" else mime.substringAfter('/')
            val path="EPUB/assets/image-"+index+"."+ext
            val file=File(work,"html-asset-"+index+"."+ext)
            val partial=File(work,file.name+".part")
            try{
                // Avoid a second giant base64 copy. XML already holds this
                // attribute; only bounded decoded chunks reach private disk.
                val encoded=object:InputStream(){
                    var at=comma+1
                    override fun read():Int{
                        while(at<src.length){
                            val ch=src[at++]
                            if(ch in " \t\r\n")continue
                            if(ch.code>127)throw IOException("Non-ASCII embedded image encoding")
                            return ch.code
                        }
                        return -1
                    }
                }
                java.util.Base64.getDecoder().wrap(encoded).use{input->
                    FileOutputStream(partial).use{out->
                        var available=NexusPhoneBudget.spendable(work)
                        val block=ByteArray(65536)
                        while(true){
                            active(stop);val n=input.read(block)
                            if(n<0)break
                            if(n==0)throw IOException("Embedded image decoding did not progress")
                            if(n>available)throw NexusBookEnglishStaging.Pending("Waiting for embedded XHTML image storage")
                            out.write(block,0,n);available-=n
                        }
                        if(encoded.read()!=-1||out.channel.size()<=0)incomplete("Embedded XHTML image has an incomplete or trailing encoding")
                        out.fd.sync()
                    }
                }
                active(stop)
                if(file.exists()&&!file.delete()||!partial.renameTo(file))throw IOException("Cannot seal exact embedded XHTML image")
                if(assets.put(path,Asset(file,mime))!=null)incomplete("Repeated XHTML image name")
                return path.removePrefix("EPUB/")
            }finally{partial.delete()}
        }
        fun scan(file:File,encoding:String?,writer:org.xmlpull.v1.XmlSerializer?,readback:Boolean):Proof{
            val shape=MessageDigest.getInstance("SHA-256");val bodyHash=MessageDigest.getInstance("SHA-256")
            val textHash=MessageDigest.getInstance("SHA-256");var inText=false
            fun field(value:String){
                val data=p.utf8(value)
                shape.update(p.utf8(data.size.toString()+":"));shape.update(data)
            }
            fun flushText(){if(inText){field("text");field(hex(textHash));inText=false}}
            val tags=ArrayList<String>()
            val languages=linkedSetOf<String>()
            val title=StringBuilder();var inTitle=false;var seenTitle=false;var styleText:StringBuilder?=null
            fun appendBounded(destination:StringBuilder,value:String){
                val vm=Runtime.getRuntime()
                if((destination.length.toLong()+value.length)*4L>vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()))
                    throw NexusBookEnglishStaging.Pending("Waiting for XHTML metadata/style working memory")
                destination.append(value)
            }
            var root=false;var body=-1;var seenBody=false;var seenHead=false;var imageCount=0
            file.inputStream().use{input->
                val parser=android.util.Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
                parser.setInput(input,encoding)
                while(true){
                    active(stop)
                    when(parser.nextToken()){
                        XmlPullParser.START_TAG->{
                            flushText()
                            val ns=parser.namespace.orEmpty()
                            val name=parser.name
                            if(ns.isNotEmpty()&&ns!=xhtml||readback&&ns!=xhtml||name!=name.lowercase(Locale.ROOT)||name in deps)
                                incomplete("Unsupported active or non-XHTML reading structure")
                            if(inTitle||styleText!=null)incomplete("Nested XHTML title/style markup")
                            if(parser.depth==1){
                                if(root||name!="html")incomplete("No exact standalone XHTML document root")
                                root=true;writer?.setPrefix("",xhtml)
                            }else if(parser.depth==2){
                                if(tags.singleOrNull()!="html")incomplete("Invalid XHTML root structure")
                                when(name){
                                    "head"->{if(seenHead||seenBody)incomplete("XHTML head order changed");seenHead=true}
                                    "body"->{if(seenBody)incomplete("Multiple XHTML reading bodies");seenBody=true;body=parser.depth}
                                    else->incomplete("Unexpected standalone XHTML root child")
                                }
                            }else if(name in setOf("html","head","body"))incomplete("Nested XHTML document structure")
                            val attrs=(0 until parser.attributeCount).map{i->
                                Triple(parser.getAttributeNamespace(i).orEmpty(),parser.getAttributeName(i),parser.getAttributeValue(i))
                            }
                            if(legacyMobi&&attrs.any{it.second.lowercase(Locale.ROOT) in setOf("recindex","filepos","mediarecindex")})
                                incomplete("Legacy MOBI has unresolved record/offset reading dependencies")
                            val values=attrs.filter{it.first.isEmpty()}.associate{it.second to it.third}
                            fun language(raw:String?){raw?.split(',')?.forEach{tag->NexusBookEnglishStaging.language(tag)?.let(languages::add)}}
                            if(parser.depth==1){
                                language(values["lang"])
                                attrs.singleOrNull{it.first==xml&&it.second=="lang"}?.let{language(it.third)}
                            }
                            if(name=="meta"&&values["http-equiv"].equals("content-language",true))language(values["content"])
                            if(name=="meta"&&values["http-equiv"].equals("refresh",true))incomplete("Active XHTML metadata navigation")
                            if(name=="link"&&values["rel"].orEmpty().lowercase(Locale.ROOT) !in setOf("canonical","author","license","icon"))
                                incomplete("Standalone XHTML has an unavailable linked reading dependency")
                            if(name=="title"&&tags.lastOrNull()=="head"){
                                if(seenTitle)incomplete("Ambiguous XHTML document title")
                                seenTitle=true;inTitle=true
                            }
                            if(name=="style"){
                                if(styleText!=null)incomplete("Nested XHTML style")
                                styleText=StringBuilder()
                            }
                            val normalized=attrs.map{(n,k,v)->
                                if(n.isNotBlank()&&n!=xml||k!=k.lowercase(Locale.ROOT)||k.startsWith("on",true)||k in deferred)
                                    incomplete("Unsupported active, namespaced or deferred XHTML attribute")
                                // Preserve readable foreign wording in the
                                // canonical source; native English staging
                                // owns its exact translated occurrence.
                                if(k=="style")style(v)
                                if(k=="href"){
                                    if(name!="a"&&name!="link")incomplete("Unexpected XHTML link dependency")
                                    if(v.isNotBlank()&&!v.startsWith("#")&&!v.startsWith("https://",true)&&!v.startsWith("http://",true)&&!v.startsWith("mailto:",true))
                                        incomplete("Unavailable or active XHTML link dependency")
                                }
                                if(k=="src"&&name!="img")incomplete("Unavailable XHTML media source")
                                val value=when{
                                    name=="img"&&k=="src"->{
                                        if(readback){
                                            if(!assets.containsKey("EPUB/"+v))incomplete("XHTML projection changed exact embedded image")
                                            imageCount++;v
                                        }else image(v,imageCount++)
                                    }
                                    name=="meta"&&k=="charset"->"UTF-8"
                                    name=="meta"&&k=="content"&&values["http-equiv"].equals("content-type",true)->
                                        v.replace(Regex("(?i)charset\\s*=\\s*[^;\\s]+"),"charset=UTF-8")
                                    else->v
                                }
                                Triple(n,k,value)
                            }
                            if(name=="img"&&values["src"].isNullOrBlank())incomplete("XHTML image source missing")
                            field("start");field(name)
                            for((n,k,v) in normalized.sortedWith(compareBy<Triple<String,String,String>>{it.first}.thenBy{it.second})){
                                field("attribute");field(n);field(k);field(v)
                            }
                            writer?.startTag(xhtml,name)
                            normalized.forEach{(n,k,v)->writer?.attribute(n,k,v)}
                            tags+=name
                        }
                        XmlPullParser.END_TAG->{
                            flushText();val name=parser.name
                            if(tags.lastOrNull()!=name)incomplete("XHTML document nesting changed")
                            if(name=="style"){style(checkNotNull(styleText).toString());styleText=null}
                            if(name=="title"&&inTitle)inTitle=false
                            if(parser.depth==body)body=-1
                            field("end");field(name);writer?.endTag(xhtml,name);tags.removeAt(tags.lastIndex)
                        }
                        XmlPullParser.TEXT,XmlPullParser.CDSECT,XmlPullParser.ENTITY_REF,XmlPullParser.IGNORABLE_WHITESPACE->{
                            val value=parser.text?:incomplete("Unresolved XHTML source entity")
                            if(tags.isEmpty()){
                                if(value.isNotBlank())incomplete("Readable content outside XHTML root")
                            }else if(value.isNotEmpty()){
                                inText=true;textHash.update(p.utf8(value))
                                if(body>0)contribute(bodyHash,value)
                                if(inTitle)appendBounded(title,value)
                                styleText?.let{appendBounded(it,value)}
                                writer?.text(value)
                            }
                        }
                        XmlPullParser.COMMENT->{flushText();field("comment");field(parser.text.orEmpty());writer?.comment(parser.text.orEmpty())}
                        XmlPullParser.DOCDECL->{
                            flushText();val value=parser.text.orEmpty()
                            if(!value.trim().equals("html",true))incomplete("External/custom XHTML document declaration")
                            field("doctype");field(value.trim());writer?.docdecl(value)
                        }
                        XmlPullParser.PROCESSING_INSTRUCTION->incomplete("XHTML processing instruction has unresolved reading semantics")
                        XmlPullParser.END_DOCUMENT->{
                            flushText()
                            if(!root||!seenBody||tags.isNotEmpty()||body>=0||styleText!=null)incomplete("Incomplete standalone XHTML reading body")
                            break
                        }
                    }
                }
            }
            if(languages.size>1||declared!=null&&languages.singleOrNull()?.let{it!=declared}==true)
                incomplete("Publisher and actual XHTML language declarations disagree")
            return Proof(hex(shape),hex(bodyHash),title.toString().trim().ifBlank{"Reading document"},languages.singleOrNull()?:declared,imageCount)
        }
        var original:Proof?=null
        withOutput(bodyFile(work),stop){destination->
            val writer=android.util.Xml.newSerializer().apply{setOutput(destination);startDocument("UTF-8",null)}
            original=scan(source,textSourceEncoding(source),writer,false)
            writer.endDocument();writer.flush()
        }
        val before=checkNotNull(original)
        val after=scan(bodyFile(work),"UTF-8",null,true)
        if(before!=after||before.images!=assets.size)incomplete("XHTML projection changed reading text, order, references or exact presentation structure")
        val proofs=JSONArray()
        val outputAssets=linkedMapOf<String,File>()
        for((path,asset) in assets){
            active(stop)
            val visual=NexusBookEnglishStaging.verifyStandaloneImage(c,asset.file,asset.mime,before.language,stop)
            outputAssets[path]=asset.file
            proofs.put(JSONObject().put("path",path).put("sha256",sha(asset.file,stop)).put("bytes",asset.file.length()).put("visual",visual))
        }
        return JSONObject().put("sourceFormat","standalone-streaming-xhtml").put("language",before.language?:JSONObject.NULL)
            .put("readingMarkupPreserved",true).put("sourceBodyTextSha256",before.body).put("exactReadingStructureSha256",before.shape)
            .put("bodySha256",sha(bodyFile(work),stop)).put("embeddedImageCoverage",proofs).put("externalRequiredAssets",false)
            .put("title",before.title) to outputAssets
    }

    /** Digest the actual canonical Reader markup, including table structure,
     * spans, ordered inline tags/attributes and exact text. Event-adjacent
     * text is combined independently of parser token/entity boundaries. */
    private class WordProjectionShape{
        private val digest=MessageDigest.getInstance("SHA-256")
        private var pending:MessageDigest?=null
        private val xhtml="http://www.w3.org/1999/xhtml"
        private fun field(value:String){
            val raw=value.toByteArray(Charsets.UTF_8)
            digest.update(java.nio.ByteBuffer.allocate(8).putLong(raw.size.toLong()).array());digest.update(raw)
        }
        private fun flush(){
            pending?.let{field("text");digest.update(it.digest())};pending=null
        }
        private fun start(ns:String,name:String,attributes:List<Triple<String,String,String>>){
            flush();field("start");field(ns);field(name)
            for((n,k,v) in attributes.sortedWith(compareBy<Triple<String,String,String>>{it.first}.thenBy{it.second})){
                field("attr");field(n);field(k);field(v)
            }
        }
        private fun end(ns:String,name:String){flush();field("end");field(ns);field(name)}
        private fun text(value:String){
            if(value.isEmpty())return
            val d=pending?:MessageDigest.getInstance("SHA-256").also{pending=it}
            // UTF-16 code-unit hashing keeps the exact text sequence even if
            // one parser exposes a surrogate pair or an entity in two events.
            for(ch in value){d.update((ch.code ushr 8).toByte());d.update(ch.code.toByte())}
        }
        fun event(parser:XmlPullParser,event:Int){
            when(event){
                XmlPullParser.START_TAG->{
                    if(parser.namespace!=xhtml)incomplete("Word projection has non-XHTML reading markup")
                    start(parser.namespace,parser.name,(0 until parser.attributeCount).map{i->
                        Triple(parser.getAttributeNamespace(i).orEmpty(),parser.getAttributeName(i),parser.getAttributeValue(i))
                    })
                }
                XmlPullParser.END_TAG->end(parser.namespace.orEmpty(),parser.name)
                XmlPullParser.TEXT,XmlPullParser.CDSECT,XmlPullParser.ENTITY_REF,XmlPullParser.IGNORABLE_WHITESPACE->
                    text(parser.text?:incomplete("Unresolved Word XHTML entity"))
                XmlPullParser.COMMENT->{flush();field("comment");field(parser.text.orEmpty())}
                XmlPullParser.PROCESSING_INSTRUCTION,XmlPullParser.DOCDECL->incomplete("Unexpected active Word projection markup")
            }
        }
        fun paragraph(html:String,stop:()->Boolean){
            val parser=android.util.Xml.newPullParser().apply{
                setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
                setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
                setInput(StringReader("<root xmlns=\""+xhtml+"\">"+html+"</root>"))
            }
            while(true){
                active(stop);val event=parser.nextToken()
                if(event==XmlPullParser.END_DOCUMENT)break
                if(parser.depth>1||event !in setOf(XmlPullParser.START_TAG,XmlPullParser.END_TAG)&&parser.depth==1)
                    this.event(parser,event)
            }
        }
        fun wrapper(markup:String,caption:String?=null,description:String?=null){
            fun open(name:String,vararg attrs:Pair<String,String>)=start(xhtml,name,attrs.map{Triple("",it.first,it.second)})
            fun close(name:String)=end(xhtml,name)
            when(markup){
                "<div class=\"fg-docx-table-scroll\"><table class=\"fg-docx-table\"><tbody>"->{
                    open("div","class" to "fg-docx-table-scroll")
                    val attrs=mutableListOf("class" to "fg-docx-table")
                    caption?.let{attrs.add("aria-label" to it)}
                    description?.let{attrs.add("aria-description" to it)}
                    open("table",*attrs.toTypedArray());open("tbody")
                }
                "</tbody></table></div>"->{close("tbody");close("table");close("div")}
                "<tr>"->open("tr")
                "</tr>"->close("tr")
                "<td>"->open("td")
                "</td>"->close("td")
                "&nbsp;"->text("\u00a0")
                else->{
                    val span=Regex("<td colspan=\"([1-9][0-9]*)\">").matchEntire(markup)?.groupValues?.get(1)
                        ?:incomplete("Unrecognized native Word table markup")
                    open("td","colspan" to span)
                }
            }
        }
        fun hash():String{flush();return hex(digest)}
    }
    private fun reopenedWordShape(file:File,stop:()->Boolean):String{
        val proof=WordProjectionShape()
        file.inputStream().use{input->
            val parser=android.util.Xml.newPullParser().apply{
                setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
                setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false)
                setInput(input,"UTF-8")
            }
            var body=-1;var seen=false
            while(true){
                active(stop);val event=parser.nextToken()
                if(event==XmlPullParser.END_DOCUMENT)break
                if(event==XmlPullParser.DOCDECL)incomplete("Unexpected Word XHTML declaration")
                if(event==XmlPullParser.START_TAG&&parser.name=="body"&&parser.namespace=="http://www.w3.org/1999/xhtml"){
                    if(seen)incomplete("Duplicate Word XHTML body");seen=true;body=parser.depth;continue
                }
                if(event==XmlPullParser.END_TAG&&parser.depth==body){body=-1;continue}
                if(body>=0)proof.event(parser,event)
            }
            if(!seen||body>=0)incomplete("Incomplete Word XHTML body")
        }
        return proof.hash()
    }

    /** Exact rich Word reading subset understood by the existing Reader.
     * Direct tables, rows, cells, nested admitted tables and visible
     * paragraphs remain in native markup. Complex print-only layout,
     * merged vertical cells, notes, drawings, custom numbering and hidden
     * content are held rather than silently flattened or dropped. */
    private fun docx(c:Context,source:File,work:File,declared:String?,stop:()->Boolean):Pair<JSONObject,Map<String,File>>{
        val ledger=File(work,"docx-source-blocks.txt")
        var count=0;var paragraphCount=0L;var tableCount=0L;var rowCount=0L;var cellCount=0L
        val all=MessageDigest.getInstance("SHA-256");val languages=linkedSetOf<String>()
        val usedStyles=linkedSetOf("normal")
        val permitted=setOf("document","body","p","pPr","pStyle","jc","spacing","outlineLvl","keepNext","keepLines","widowControl","r","rPr","t",
            "b","i","u","strike","vertAlign","lang","tab","br","cr","noBreakHyphen","softHyphen","sectPr","pgSz","pgMar","docGrid","cols",
            // Structural table boundaries are preserved exactly; spacing,
            // borders and print dimensions may reflow as ordinary Reader HTML.
            "tbl","tr","tc","tblPr","tblGrid","gridCol","tblW","tblLayout","tblBorders","tblCellMar","tblInd","tblCellSpacing","tblCaption","tblDescription",
            "tcPr","tcW","gridSpan","tcBorders","tcMar","trPr","trHeight","tblHeader","cantSplit","shd","vAlign","tblLook","tblStyle",
            "top","bottom","left","right","start","end","insideH","insideV")
        ZipFile(source).use{zip->
            val entries=zip.entries().asSequence().filterNot{it.isDirectory}.map{it.name}.toList()
            if(entries.any{it.startsWith("word/media/")||it.matches(Regex("word/(header[0-9]+|footer[0-9]+|footnotes|endnotes|comments[^/]*|documentProtection)\\.xml"))||
                it.startsWith("word/embeddings/")||it.endsWith("vbaProject.bin")})
                incomplete("Word document includes separately styled, visual, note or executable parts that cannot be losslessly projected")
            if(zip.getEntry("word/settings.xml")!=null)checkedXml(zip,"word/settings.xml",stop){parser,event->
                if(event==XmlPullParser.START_TAG&&parser.namespace==W&&parser.name in setOf("documentProtection","trackRevisions","showHiddenText"))
                    incomplete("Word source has protection, tracked or hidden reading semantics")
            }
            withOutput(ledger,stop){writer->
                var body=-1;var paragraph=-1;var block=-1;var textDepth=-1;var expected="p";var digest=MessageDigest.getInstance("SHA-256")
                var seenBody=false;var hasText=false
                data class Frame(val kind:String,val depth:Int,var opened:Boolean=false,var any:Boolean=false,
                    var propertiesDepth:Int=-1,var seenProperties:Boolean=false,var span:Int=1,
                    var caption:String?=null,var description:String?=null)
                val tables=ArrayList<Frame>()
                val names=ArrayList<String>()
                fun wrapper(value:String,caption:String?=null,description:String?=null){
                    if(block<0)incomplete("Word table outside a reading block")
                    val entry=JSONObject().put("block",block).put("kind","wrapper").put("markup",value)
                    caption?.let{entry.put("caption",it)}
                    description?.let{entry.put("description",it)}
                    writer.write(entry.toString());writer.write("\n")
                }
                fun openTable(table:Frame){
                    if(table.opened)return
                    wrapper("<div class=\"fg-docx-table-scroll\"><table class=\"fg-docx-table\"><tbody>",
                        table.caption,table.description)
                    table.opened=true
                }
                fun openCell(cell:Frame){
                    if(cell.opened)return
                    wrapper(if(cell.span==1)"<td>" else "<td colspan=\""+cell.span+"\">")
                    cell.opened=true
                }
                checkedXml(zip,"word/document.xml",stop){parser,event->
                    val ns=parser.namespace;val name=parser.name.orEmpty();val depth=parser.depth
                    fun attr(k:String)=parser.getAttributeValue(W,k)
                    when(event){
                        XmlPullParser.START_TAG->{
                            if(ns!=W||name !in permitted)incomplete("Unsupported Word reading structure: "+name)
                            val parent=names.lastOrNull();names.add(name)
                            if(name=="body"){if(seenBody)incomplete("Duplicate Word body");seenBody=true;body=depth}
                            when(name){
                                "tbl"->{
                                    if(body<0||paragraph>=0)incomplete("Word table outside supported reading body")
                                    val outer=tables.lastOrNull()
                                    if(parent=="body"&&depth==body+1&&outer==null&&block<0){
                                        block=count;count=Math.incrementExact(count)
                                    }else if(parent=="tc"&&outer!=null&&outer.kind=="tc"&&depth==outer.depth+1){
                                        if(tables.count{it.kind=="tbl"}>=6)incomplete("Nested Word table exceeds actual Reader layout support")
                                        openCell(outer);outer.any=true
                                    }else incomplete("Word table outside a direct reading cell")
                                    tables.add(Frame("tbl",depth));tableCount++
                                }
                                "tr"->{
                                    val outer=tables.lastOrNull()
                                    if(parent!="tbl"||outer==null||outer.kind!="tbl"||depth!=outer.depth+1||paragraph>=0)
                                        incomplete("Word row outside a direct table")
                                    openTable(outer);wrapper("<tr>");tables.add(Frame("tr",depth));rowCount++
                                }
                                "tblPr"->{
                                    val table=tables.lastOrNull()
                                    if(parent!="tbl"||table==null||table.kind!="tbl"||depth!=table.depth+1||table.opened||table.seenProperties)
                                        incomplete("Ambiguous Word table properties")
                                    table.seenProperties=true;table.propertiesDepth=depth
                                }
                                "tblCaption","tblDescription"->{
                                    val table=tables.lastOrNull()
                                    if(parent!="tblPr"||table==null||table.kind!="tbl"||table.opened||
                                        table.propertiesDepth<0||depth!=table.propertiesDepth+1)
                                        incomplete("Word table reading description outside its exact table")
                                    val literal=attr("val")?:incomplete("Missing Word table reading description")
                                    if(name=="tblCaption"){
                                        if(table.caption!=null)incomplete("Duplicate Word table caption")
                                        table.caption=literal
                                    }else{
                                        if(table.description!=null)incomplete("Duplicate Word table description")
                                        table.description=literal
                                    }
                                }
                                "tc"->{
                                    val outer=tables.lastOrNull()
                                    if(parent!="tr"||outer==null||outer.kind!="tr"||depth!=outer.depth+1||paragraph>=0)
                                        incomplete("Word cell outside a direct table row")
                                    tables.add(Frame("tc",depth));cellCount++
                                }
                                "tcPr"->{
                                    val cell=tables.lastOrNull()
                                    if(parent!="tc"||cell==null||cell.kind!="tc"||depth!=cell.depth+1||cell.seenProperties)
                                        incomplete("Ambiguous Word cell properties")
                                    cell.seenProperties=true;cell.propertiesDepth=depth
                                }
                                "gridSpan"->{
                                    val cell=tables.lastOrNull()
                                    if(parent!="tcPr"||cell==null||cell.kind!="tc"||cell.propertiesDepth<0||depth!=cell.propertiesDepth+1)
                                        incomplete("Word grid span outside a supported cell")
                                    val span=attr("val")?.toIntOrNull()?:incomplete("Invalid Word cell column span")
                                    if(span !in 1..1000)incomplete("Word cell span exceeds XHTML table cell representation")
                                    if(cell.opened&&span!=cell.span)incomplete("Word cell span appeared after visible content")
                                    cell.span=span;cell.propertiesDepth=-1
                                }
                                "p"->{
                                    if(body<0||paragraph>=0)incomplete("Nested or unsupported Word reading paragraph")
                                    val cell=tables.lastOrNull()
                                    if(parent=="body"&&depth==body+1&&cell==null&&block<0){
                                        block=count;count=Math.incrementExact(count)
                                    }else if(parent=="tc"&&cell!=null&&cell.kind=="tc"&&depth==cell.depth+1){
                                        openCell(cell);cell.any=true
                                    }else incomplete("Word paragraph outside a supported body or direct table cell")
                                    paragraph=depth;expected="p";digest=MessageDigest.getInstance("SHA-256");hasText=false
                                }
                            }
                            if(name=="pStyle"){
                                if(paragraph<0)incomplete("Word paragraph style outside reading text")
                                attr("val")?.lowercase(Locale.ROOT)?.let(usedStyles::add)
                                expected=when(attr("val")?.lowercase(Locale.ROOT)){
                                    null,"normal","quote"->"p";"title"->"h1";"heading1"->"h2";"heading2"->"h3";"heading3"->"h4"
                                    else->incomplete("Custom Word paragraph style is outside the verified reflow subset")
                                }
                            }
                            if(name=="tblStyle")attr("val")?.lowercase(Locale.ROOT)?.let(usedStyles::add)
                            if(name=="outlineLvl"){if(paragraph<0)incomplete("Word heading level outside a paragraph");expected=when(attr("val")){"0"->"h2";"1"->"h3";"2"->"h4";else->incomplete("Unsupported Word heading level")}}
                            if(name=="lang")NexusBookEnglishStaging.language(attr("val").orEmpty())?.let(languages::add)
                            if(name=="u"&&attr("val")?.let{it !in setOf("single","none","0","1","true","false")}==true)
                                incomplete("Unsupported Word underline formatting")
                            if(name=="jc"&&attr("val")?.let{it !in setOf("left","right","center","both")}==true)
                                incomplete("Unsupported Word paragraph alignment")
                            if(name=="cols"&&attr("num")?.toIntOrNull()?.let{it!=1}==true)incomplete("Multicolumn Word print layout cannot be preserved by this reflow")
                            if(name=="br"&&attr("type")?.let{it!="textWrapping"}==true)incomplete("Explicit Word pagination is outside the verified reflow subset")
                            if(name=="t"){if(paragraph<0||textDepth>=0)incomplete("Word text outside a reading paragraph");textDepth=depth}
                            if(name=="noBreakHyphen"){if(paragraph<0)incomplete("Word glyph outside reading text");contribute(digest,"\u2011");contribute(all,"\u2011");hasText=true}
                            if(name=="softHyphen"){if(paragraph<0)incomplete("Word glyph outside reading text");contribute(digest,"\u00ad");contribute(all,"\u00ad");hasText=true}
                        }
                        XmlPullParser.TEXT,XmlPullParser.CDSECT,XmlPullParser.ENTITY_REF->{
                            val value=parser.text?:incomplete("Unresolved Word text entity")
                            if(textDepth>=0){contribute(digest,value);contribute(all,value);if(value.isNotBlank())hasText=true}
                            else if(body>=0&&value.isNotBlank())incomplete("Word reading text is outside its supported text runs")
                        }
                        XmlPullParser.END_TAG->{
                            if(names.lastOrNull()!=name)incomplete("Word reading XML ancestry changed")
                            names.removeAt(names.lastIndex)
                            if(depth==textDepth)textDepth=-1
                            if(depth==paragraph&&name=="p"){
                                writer.write(JSONObject().put("block",block).put("kind","paragraph").put("index",paragraphCount)
                                    .put("tag",if(hasText)expected else "p").put("text",hex(digest)).toString())
                                writer.write("\n");paragraphCount++;paragraph=-1
                                if(tables.isEmpty())block=-1
                            }
                            val frame=tables.lastOrNull()
                            if(frame?.propertiesDepth==depth)frame.propertiesDepth=-1
                            if(frame!=null&&depth==frame.depth){
                                if(frame.kind!=name)incomplete("Word table wrapper changed")
                                when(name){
                                    "tc"->{openCell(frame);if(!frame.any)wrapper("&nbsp;");wrapper("</td>")}
                                    "tr"->wrapper("</tr>")
                                    "tbl"->{openTable(frame);wrapper("</tbody></table></div>")}
                                }
                                tables.removeAt(tables.lastIndex)
                                if(tables.isEmpty())block=-1
                            }
                            if(depth==body)body=-1
                        }
                    }
                }
                if(!seenBody||count==0||paragraphCount==0L||paragraph>=0||block>=0||tables.isNotEmpty()||names.isNotEmpty())
                    incomplete("Word reading body is incomplete")
            }
            if(zip.getEntry("word/styles.xml")!=null){
                // Only actual paragraph ancestry affects the reading
                // source. Unused built-in hidden styles do not block
                // otherwise supported ordinary prose.
                val parentStyles=linkedMapOf<String,String>();val hidden=linkedSetOf<String>()
                var selected:String?=null;var defaults=-1
                checkedXml(zip,"word/styles.xml",stop){parser,event->
                    if(parser.namespace==W){
                        when(event){
                            XmlPullParser.START_TAG->when(parser.name){
                                "style"->selected=parser.getAttributeValue(W,"styleId")?.lowercase(Locale.ROOT)
                                "docDefaults"->defaults=parser.depth
                                "basedOn"->selected?.let{id->parser.getAttributeValue(W,"val")?.lowercase(Locale.ROOT)?.let{parentStyles[id]=it}}
                                "vanish","webHidden","specVanish"->{
                                    if(parser.getAttributeValue(W,"val") !in setOf("0","false","off")){
                                        if(defaults>=0)incomplete("Word default style hides reading content")
                                        selected?.let(hidden::add)
                                    }
                                }
                            }
                            XmlPullParser.END_TAG->{if(parser.name=="style")selected=null;if(parser.depth==defaults)defaults=-1}
                        }
                    }
                }
                for(style in usedStyles){
                    val seen=HashSet<String>();var next:String?=style
                    while(next!=null){
                        if(!seen.add(next))incomplete("Cyclic Word paragraph style ancestry")
                        if(next in hidden)incomplete("An actual Word reading style hides source content")
                        next=parentStyles[next]
                    }
                }
            }
        }
        if(languages.size>1||declared!=null&&languages.singleOrNull()?.let{it!=declared}==true)
            incomplete("Word source contains distinct or contradictory language declarations")
        val actualLanguage=languages.singleOrNull()?:declared
        val sourceText=hex(all);val renderedText=MessageDigest.getInstance("SHA-256")
        val session=File(work,"docx-reader")
        // A killed private reader may leave its previous incomplete disk
        // projection. It is not a retained source and must never be reused.
        if(session.exists()&&!session.deleteRecursively())throw IOException("Cannot release incomplete private Word projection")
        if(!session.mkdirs())throw IOException("Cannot prepare private Word projection")
        val fd=ParcelFileDescriptor.open(source,ParcelFileDescriptor.MODE_READ_ONLY)
        val reader=PagedDocxPreview.open(fd,source.length(),session,Closeable{session.deleteRecursively()},AtomicBoolean(stop()))
        val shape=WordProjectionShape()
        reader.use{projection->
            if(projection.blockCount()!=count)incomplete("Native Word Reader block count differs from actual source body")
            ledger.bufferedReader().use{expected->
                withOutput(bodyFile(work),stop){writer->
                    writer.write(markupStart("Reading document"))
                    var paragraphs=0L
                    for(block in 0 until count){
                        active(stop)
                        projection.visitBlockMarkup(block){paragraph,html->
                            active(stop)
                            val binding=JSONObject(expected.readLine()?:incomplete("Missing exact Word reading fragment"))
                            if(binding.getInt("block")!=block)incomplete("Native Word Reader changed table or paragraph order")
                            if(paragraph){
                                if(binding.getString("kind")!="paragraph"||binding.getLong("index")!=paragraphs)
                                    incomplete("Native Word Reader changed a paragraph occurrence")
                                val parsed=Jsoup.parseBodyFragment(html)
                                parsed.outputSettings().syntax(Document.OutputSettings.Syntax.xml).escapeMode(Entities.EscapeMode.xhtml).prettyPrint(false)
                                val visible=parsed.body()
                                if(visible.children().size!=1||visible.child(0).tagName()!=binding.getString("tag")||
                                    compactDigest(visible.wholeText())!=binding.getString("text")||
                                    visible.select("img,.fg-docx-image-fallback,.fg-docx-marker").isNotEmpty())
                                    incomplete("Native Word Reader omitted or altered an original reading paragraph")
                                contribute(renderedText,visible.wholeText())
                                val canonical=visible.html();shape.paragraph(canonical,stop);writer.write(canonical)
                                paragraphs++
                            }else{
                                if(binding.getString("kind")!="wrapper"||binding.getString("markup")!=html)
                                    incomplete("Native Word Reader changed table, row, cell or span structure")
                                val caption=binding.optString("caption").takeIf{binding.has("caption")}
                                val description=binding.optString("description").takeIf{binding.has("description")}
                                // Native Reader confirms the original table
                                // structure; the exact source table metadata
                                // is separately projected into its literal
                                // accessibility slots, rather than lost.
                                shape.wrapper(html,caption,description)
                                if(caption!=null||description!=null){
                                    fun attr(value:String)=esc(value).replace("\t","&#9;").replace("\r","&#13;").replace("\n","&#10;")
                                    val attrs=buildString{
                                        caption?.let{append(" aria-label=\"").append(attr(it)).append('"')}
                                        description?.let{append(" aria-description=\"").append(attr(it)).append('"')}
                                    }
                                    writer.write(html.replace("<table class=\"fg-docx-table\">","<table class=\"fg-docx-table\""+attrs+">"))
                                }else writer.write(if(html=="&nbsp;")"&#160;" else html)
                            }
                        }
                    }
                    if(paragraphs!=paragraphCount||expected.readLine()!=null)incomplete("Word Reader omitted source paragraphs or table structure")
                    writer.write("</body></html>")
                }
            }
        }
        val expectedShape=shape.hash()
        if(reopenedWordShape(bodyFile(work),stop)!=expectedShape)
            incomplete("The independently reopened Word XHTML changed reading markup or text")
        if(hex(renderedText)!=sourceText)incomplete("Word body wording changed during reflow")
        return JSONObject().put("sourceFormat","docx-rich-reader-projection").put("language",actualLanguage?:JSONObject.NULL)
            .put("sourceBodyTextSha256",sourceText).put("actualReaderBlocks",count).put("actualReaderParagraphs",paragraphCount)
            .put("actualReaderTables",tableCount).put("actualReaderRows",rowCount).put("actualReaderCells",cellCount)
            .put("exactReadingStructureSha256",expectedShape).put("readingMarkupPreserved",true)
            .put("editableSourceLayoutFidelityProven",false).put("sourceTableReadingMetadataPreserved",true).put("title","Reading document") to emptyMap()
    }

    /** Basic OpenDocument prose uses real paragraph/heading structure; the
     * existing streaming native ODT reader independently confirms every
     * source text scalar. Complex styled spans, notes, frames and tables
     * require a richer original-layout adapter and are not flattened. */
    private fun odt(c:Context,source:File,work:File,declared:String?,stop:()->Boolean):Pair<JSONObject,Map<String,File>>{
        val all=MessageDigest.getInstance("SHA-256");var blocks=0;val languages=linkedSetOf<String>()
        ZipFile(source).use{zip->
            val entries=zip.entries().asSequence().filterNot{it.isDirectory}.map{it.name}.toList()
            val mime=zip.getEntry("mimetype")?:incomplete("OpenDocument type declaration missing")
            if(mime.size!=ODT.toByteArray().size.toLong()||zip.getInputStream(mime).use{it.readBytes().toString(Charsets.UTF_8)}!=ODT)
                incomplete("Selected OpenDocument is not a genuine text document")
            if(entries.any{it.startsWith("Pictures/")||it.startsWith("Object")||it.startsWith("Scripts/")||it.startsWith("Basic/")})
                incomplete("OpenDocument has visual, embedded or active objects outside verified prose reflow")
            if(zip.getEntry("META-INF/manifest.xml")!=null)checkedXml(zip,"META-INF/manifest.xml",stop){parser,event->
                if(event==XmlPullParser.START_TAG&&parser.name=="encryption-data")incomplete("Protected OpenDocument cannot be translated")
            }
            if(zip.getEntry("meta.xml")!=null){
                var capture=-1;var value=StringBuilder()
                checkedXml(zip,"meta.xml",stop){parser,event->
                    if(event==XmlPullParser.START_TAG&&parser.namespace=="http://purl.org/dc/elements/1.1/"&&parser.name=="language"){
                        capture=parser.depth;value=StringBuilder()
                    }else if(capture>=0&&event in setOf(XmlPullParser.TEXT,XmlPullParser.CDSECT,XmlPullParser.ENTITY_REF))value.append(parser.text.orEmpty())
                    else if(event==XmlPullParser.END_TAG&&parser.depth==capture){
                        NexusBookEnglishStaging.language(value.toString())?.let(languages::add);capture=-1
                    }
                }
            }
            if(zip.getEntry("styles.xml")!=null)checkedXml(zip,"styles.xml",stop){parser,event->
                if(event==XmlPullParser.START_TAG&&parser.name in setOf("header","footer","header-left","footer-left"))
                    incomplete("OpenDocument has separate header/footer reading content")
            }
            withOutput(bodyFile(work),stop){writer->
                writer.write(markupStart("Reading document"))
                var body=-1;var block=-1;var tag="";var seen=false
                checkedXml(zip,"content.xml",stop){parser,event->
                    val ns=parser.namespace;val name=parser.name.orEmpty();val depth=parser.depth
                    when(event){
                        XmlPullParser.START_TAG->{
                            if(ns==OF&&name=="text"){
                                if(seen)incomplete("Repeated OpenDocument body");seen=true;body=depth
                            }else if(body>=0&&depth>body){
                                if(ns!=TX)incomplete("Unsupported OpenDocument reading structure")
                                when(name){
                                    "p","h"->{
                                        if(depth!=body+1||block>=0)incomplete("Nested OpenDocument reading block")
                                        val style=parser.getAttributeValue(TX,"style-name")?.replace("_20_"," ")?.lowercase(Locale.ROOT)
                                        if(style!=null&&style !in setOf("standard","text body","heading","heading 1","heading 2","heading 3","heading 4","heading 5","heading 6","title"))
                                            incomplete("Custom OpenDocument paragraph style cannot be faithfully represented")
                                        tag=if(name=="p")"p" else{
                                            val level=parser.getAttributeValue(TX,"outline-level")?.toIntOrNull()?:1
                                            if(level !in 1..6)incomplete("Unsupported OpenDocument heading level")
                                            "h"+level
                                        }
                                        block=depth;writer.write("<"+tag+">");blocks++
                                    }
                                    "s"->{
                                        if(block<0)incomplete("OpenDocument spacing outside text")
                                        var remaining=parser.getAttributeValue(TX,"c")?.toLongOrNull()?:1L
                                        if(remaining<=0)incomplete("Invalid OpenDocument spacing")
                                        while(remaining>0){active(stop);val n=minOf(remaining,4096L).toInt();writer.write(" ".repeat(n));remaining-=n}
                                    }
                                    "tab"->{if(block<0)incomplete("OpenDocument tab outside text");writer.write("\t")}
                                    "line-break"->{if(block<0)incomplete("OpenDocument line break outside text");writer.write("<br/>")}
                                    "span"->{
                                        if(block<0)incomplete("OpenDocument span outside text")
                                        if(!parser.getAttributeValue(TX,"style-name").isNullOrBlank())incomplete("Styled OpenDocument span requires a richer layout adapter")
                                        writer.write("<span>")
                                    }
                                    else->incomplete("Unsupported OpenDocument reading structure: "+name)
                                }
                            }
                        }
                        XmlPullParser.TEXT,XmlPullParser.CDSECT,XmlPullParser.ENTITY_REF->{
                            val value=parser.text?:incomplete("Unresolved OpenDocument text entity")
                            if(block>=0){contribute(all,value);writer.write(esc(value))}
                            else if(body>=0&&value.isNotBlank())incomplete("OpenDocument reading text appears outside supported paragraph blocks")
                        }
                        XmlPullParser.END_TAG->{
                            if(body>=0&&ns==TX&&name=="span")writer.write("</span>")
                            if(depth==block){writer.write("</"+tag+">");block=-1}
                            if(depth==body)body=-1
                        }
                    }
                }
                if(!seen||blocks==0||block>=0)incomplete("OpenDocument prose body incomplete")
                writer.write("</body></html>")
            }
        }
        if(languages.size>1||declared!=null&&languages.singleOrNull()?.let{it!=declared}==true)
            incomplete("OpenDocument source language declarations disagree")
        val actualLanguage=languages.singleOrNull()?:declared
        val actual=hex(all);val readback=MessageDigest.getInstance("SHA-256")
        val fd=ParcelFileDescriptor.open(source,ParcelFileDescriptor.MODE_READ_ONLY)
        NexusOfficeTextStream.open(c,fd,source.length(),NexusSpreadsheetStream.StreamSource{source.inputStream()},"odt").use{reader->
            for(i in 0 until reader.count()){active(stop);contribute(readback,reader.page(i))}
        }
        if(hex(readback)!=actual)incomplete("Native OpenDocument reader wording differs from actual ordered body")
        return JSONObject().put("sourceFormat","odt-native-reader-projection").put("language",actualLanguage?:JSONObject.NULL)
            .put("sourceBodyTextSha256",actual).put("actualReaderBlocks",blocks).put("readingMarkupPreserved",true)
            .put("editableSourceLayoutFidelityProven",false).put("title","Reading document") to emptyMap()
    }

    /** Clear legacy Mobipocket/PalmDOC only. The existing native decoder
     * verifies declared text record lengths and every original byte; the
     * independently paged native reader subsequently verifies all projected
     * reading wording. No DRM, KF8 or incomplete dependency conversion. */
    private fun mobi(c:Context,source:File,work:File,sourceSha:String,declared:String?,stop:()->Boolean):Pair<JSONObject,Map<String,File>>{
        class Wording {
            val digest=MessageDigest.getInstance("SHA-256");var count=0L
            fun add(value:String){
                for(ch in value){
                    if(ch=='\u0000'||ch=='\ufffd')incomplete("Invalid MOBI reading scalar")
                    if(Character.isWhitespace(ch)||Character.isSpaceChar(ch))continue
                    digest.update((ch.code ushr 8).toByte());digest.update(ch.code.toByte());count=Math.incrementExact(count)
                }
            }
            fun seal()=hex(digest)
        }
        val decoded=File(work,"mobi-decoded.html")
        var markup=false;var encoding=""
        val sourcePlain=Wording()
        source.inputStream().use{original->
            val book=NexusMobiText(original,source.length())
            markup=book.html();encoding=book.charset().name()
            val reader=InputStreamReader(book,book.charset().newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT))
            val chars=CharArray(8192)
            if(markup){
                // The actual native header determines encoding. An UTF-8
                // BOM makes the decoded private HTML unambiguous even if
                // its historic in-band charset declaration used CP1252.
                withOutput(decoded,stop){writer->
                    writer.write("\uFEFF")
                    while(true){active(stop);val n=reader.read(chars);if(n<0)break;if(n==0)throw IOException("Incomplete MOBI text");writer.write(chars,0,n)}
                }
            }else withOutput(bodyFile(work),stop){writer->
                writer.write(markupStart("Mobipocket reading document"));writer.write("<p>")
                var cr=false
                while(true){
                    active(stop);val n=reader.read(chars);if(n<0)break;if(n==0)throw IOException("Incomplete MOBI text")
                    val block=String(chars,0,n);sourcePlain.add(block)
                    var from=0
                    for(i in 0 until n){
                        val ch=chars[i]
                        if(ch=='\r'||ch=='\n'){
                            if(i>from)writer.write(esc(String(chars,from,i-from)))
                            if(ch=='\r'||!cr)writer.write("</p><p>")
                            cr=ch=='\r';from=i+1
                        }else cr=false
                    }
                    if(from<n)writer.write(esc(String(chars,from,n-from)))
                }
                writer.write("</p></body></html>")
            }
            book.completeOriginal()
        }
        val (evidence,assets)=if(markup)html(c,decoded,work,declared,stop,true)
            else JSONObject().put("sourceFormat","mobi-native-plain-records").put("language",declared?:JSONObject.NULL)
                .put("readingMarkupPreserved",true).put("title","Mobipocket reading document") to emptyMap()
        val native=Wording()
        NexusOfficeTextStream.mobiReader(c,NexusSpreadsheetStream.StreamSource{source.inputStream()},source.length(),sourceSha,null).use{reader->
            for(i in 0 until reader.count()){active(stop);native.add(reader.page(i))}
        }
        val reopened=Wording()
        bodyFile(work).inputStream().use{input->
            NexusHtmlTextStream.project(InputStreamReader(input,Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT))){value->
                active(stop);reopened.add(value)
            }
        }
        val actual=native.seal()
        if(native.count<=0||native.count!=reopened.count||actual!=reopened.seal()||
            !markup&&(sourcePlain.count!=native.count||sourcePlain.seal()!=actual))
            incomplete("Native MOBI Reader wording differs from independently reopened complete reading projection")
        evidence.put("decodedProjectionFormat",evidence.getString("sourceFormat")).put("sourceFormat","mobi-native-reader-projection")
            .put("actualSourceEncoding",encoding).put("sourceHtmlRecords",markup)
            .put("sourceBodyTextSha256",actual).put("nativeReaderWordingVerified",true).put("completeClearOriginalRead",true)
            .put("bodySha256",sha(bodyFile(work),stop)).put("printLayoutFidelityProven",false)
        if(decoded.exists())decoded.delete()
        return evidence to assets
    }

    fun project(c:Context,source:File,mime:String,declared:String?,work:File,sourceSha:String,stop:()->Boolean):Source{
        active(stop)
        val output=File(work,"source-projection.epub")
        val receipt=android.util.AtomicFile(File(work,"standalone-projection.json"))
        val retained=try{
            receipt.openRead().use{input->
                val vm=Runtime.getRuntime();val room=vm.maxMemory()-(vm.totalMemory()-vm.freeMemory())
                if(input.channel.size() !in 1..minOf(Int.MAX_VALUE.toLong(),room/12))null
                else JSONObject(input.readBytes().toString(Charsets.UTF_8))
            }
        }catch(e:InterruptedIOException){throw e}
        catch(_:Exception){null}
        if(retained!=null&&retained.optString("sourceProjectionSchema")=="nexus.standalone-prose/1"&&
            retained.optString("sourceMime")==mime&&retained.optString("declaredLanguage")==declared.orEmpty()&&
            retained.optString("exactOuterSourceSha256")==sourceSha&&retained.optLong("exactOuterSourceBytes")==source.length()&&
            retained.optBoolean("readingMarkupPreserved")&&retained.has("ownerAccepted")&&!retained.optBoolean("ownerAccepted",true)&&
            output.isFile&&output.length()==retained.optLong("sourceProjectionBytes")&&
            sha(output,stop)==retained.optString("sourceProjectionSha256")){
            return Source(output,retained.getString("sourceFormat"),retained)
        }
        val (evidence,assets)=when(mime){
            "text/html","application/xhtml+xml"->html(c,source,work,declared,stop)
            DOCX->docx(c,source,work,declared,stop)
            ODT->odt(c,source,work,declared,stop)
            FB2->NexusFb2ProseProjection.project(c,source,work,bodyFile(work),declared,stop)
            MOBI->mobi(c,source,work,sourceSha,declared,stop)
            else->incomplete("Standalone prose format unsupported")
        }
        val body=bodyFile(work);val title=evidence.getString("title")
        val lang=evidence.optString("language").takeIf{it.isNotBlank()&&it!="null"}?:declared?:"und"
        val created=java.time.Instant.ofEpochMilli(source.lastModified().takeIf{it>0}?:System.currentTimeMillis()).toString()
        NexusDraftHandoff.archive(output,stop).use{dest->
            fun add(name:String,data:String){dest.putNextEntry(NexusDraftHandoff.entry(name));dest.write(p.utf8(data));dest.closeEntry()}
            val mimeRaw=p.utf8(EPUB)
            dest.putNextEntry(NexusDraftHandoff.entry("mimetype").apply{
                method=ZipEntry.STORED;size=mimeRaw.size.toLong();crc=CRC32().apply{update(mimeRaw)}.value
            });dest.write(mimeRaw);dest.closeEntry()
            add("META-INF/container.xml","<?xml version=\"1.0\"?><container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"EPUB/package.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>")
            val inventory=assets.keys.mapIndexed{i,path->
                val media=when(path.substringAfterLast('.')){"png"->"image/png";"jpg"->"image/jpeg";"webp"->"image/webp";"bmp"->"image/bmp";"gif"->"image/gif";else->incomplete("Unsupported embedded reading image")}
                "<item id=\"im"+i+"\" href=\""+esc(path.removePrefix("EPUB/"))+"\" media-type=\""+media+"\"/>"
            }.joinToString("")
            add("EPUB/package.opf","<?xml version=\"1.0\"?><package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"id\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:identifier id=\"id\">urn:sha256:"+sourceSha+"</dc:identifier><dc:title>"+esc(title)+"</dc:title><dc:language>"+esc(lang)+"</dc:language><meta property=\"dcterms:modified\">"+esc(created)+"</meta></metadata><manifest><item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/><item id=\"body\" href=\"reading.xhtml\" media-type=\"application/xhtml+xml\"/>"+inventory+"</manifest><spine><itemref idref=\"body\"/></spine></package>")
            add("EPUB/nav.xhtml","<?xml version=\"1.0\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><head><title>Contents</title></head><body><nav epub:type=\"toc\"><ol><li><a href=\"reading.xhtml\">Reading document</a></li></ol></nav></body></html>")
            for((name,file) in linkedMapOf("EPUB/reading.xhtml" to body)+assets){
                active(stop);dest.putNextEntry(NexusDraftHandoff.entry(name))
                file.inputStream().use{input->val bytes=ByteArray(65536);while(true){active(stop);val n=input.read(bytes);if(n<0)break;if(n>0)dest.write(bytes,0,n)}}
                dest.closeEntry()
            }
        }
        val sourceMap=JSONArray()
        ZipFile(output).use{zip->
            for((name,file) in linkedMapOf("EPUB/reading.xhtml" to body)+assets){
                val entry=zip.getEntry(name)?:incomplete("Canonical source EPUB lost a reading member")
                val actual=zip.getInputStream(entry).use{NexusTranslationCheckpoint.member(entry,name,entry.size,entry.crc,it,stop){_,_->}}
                if(file.length()!=entry.size||sha(file,stop)!=actual)incomplete("Canonical source EPUB changed a reading member")
                sourceMap.put(JSONObject().put("path",name).put("sha256",actual).put("bytes",entry.size))
            }
        }
        evidence.put("sourceProjectionSchema","nexus.standalone-prose/1").put("sourceMime",mime).put("declaredLanguage",declared.orEmpty())
            .put("exactOuterSourceSha256",sourceSha).put("exactOuterSourceBytes",source.length())
            .put("generatedSourceMembers",sourceMap).put("sourceProjectionSha256",sha(output,stop))
            .put("sourceProjectionBytes",output.length()).put("ownerAccepted",false)
        active(stop)
        val committed=receipt.startWrite()
        try{committed.write(p.utf8(p.canonical(evidence)));receipt.finishWrite(committed)}
        catch(error:Throwable){receipt.failWrite(committed);throw error}
        return Source(output,evidence.getString("sourceFormat"),evidence)
    }
}
