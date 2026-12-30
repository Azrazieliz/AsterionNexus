package com.asterion.nexus

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2
import java.io.*
import java.security.MessageDigest
import java.util.Locale
import javax.xml.parsers.SAXParserFactory

/** Exact, passive FB2 reading projection. The established native parser
 * independently supplies ordered visible text and verified raster assets;
 * this separate structural pass cannot silently drop sections or images. */
internal object NexusFb2ProseProjection {
    const val MIME="application/x-fictionbook+xml"
    const val FORMAT="fb2-native-reader-projection"
    private const val NS="http://www.gribuser.ru/xml/fictionbook/2.0"
    private const val XLINK="http://www.w3.org/1999/xlink"
    private const val XML="http://www.w3.org/XML/1998/namespace"
    private const val XHTML="http://www.w3.org/1999/xhtml"
    private fun fail(message:String):Nothing=throw NexusBookEnglishStaging.Incomplete(message)
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("FictionBook projection paused")}
    private fun esc(value:String)=value.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&apos;")
    private fun attribute(value:String)=esc(value).replace("\r","&#13;").replace("\n","&#10;").replace("\t","&#9;")
    private fun newDigest()=MessageDigest.getInstance("SHA-256")
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it.toInt()and 255)}
    private class Wording{
        private val digest=newDigest()
        var count=0L;private set
        fun add(s:String){
            for(ch in s){
                if(ch=='\u0000'||ch=='\ufffd')fail("Invalid FictionBook reading text")
                if(Character.isWhitespace(ch)||Character.isSpaceChar(ch))continue
                digest.update((ch.code ushr 8).toByte());digest.update(ch.code.toByte());count=Math.incrementExact(count)
            }
        }
        fun seal()=hex(digest.digest())
    }
    /** Independent XML output traversal measures the exact planned element
     * order, literal fields and complete text, without retaining the book. */
    private class Shape{
        private val digest=newDigest();private var text:MessageDigest?=null
        private fun field(s:String){val b=s.toByteArray(Charsets.UTF_8);digest.update(java.nio.ByteBuffer.allocate(8).putLong(b.size.toLong()).array());digest.update(b)}
        private fun flush(){text?.let{field("text");digest.update(it.digest())};text=null}
        fun start(name:String,attrs:Map<String,String>){flush();field("start");field(name);attrs.toSortedMap().forEach{(k,v)->field(k);field(v)}}
        fun end(name:String){flush();field("end");field(name)}
        fun text(s:String){if(s.isEmpty())return;val d=text?:newDigest().also{text=it};for(ch in s){d.update((ch.code ushr 8).toByte());d.update(ch.code.toByte())}}
        fun seal():String{flush();return hex(digest.digest())}
    }
    private fun parse(source:File,handler:DefaultHandler2){
        val factory=SAXParserFactory.newInstance().apply{
            isNamespaceAware=true
            setFeature("http://xml.org/sax/features/external-general-entities",false)
            setFeature("http://xml.org/sax/features/external-parameter-entities",false)
        }
        val parser=factory.newSAXParser().xmlReader
        parser.setProperty("http://xml.org/sax/properties/lexical-handler",handler)
        parser.contentHandler=handler;parser.entityResolver=handler;parser.errorHandler=handler;parser.dtdHandler=handler
        source.inputStream().use{parser.parse(InputSource(it))}
    }
    private abstract class Passive:DefaultHandler2(){
        override fun startDTD(name:String?,publicId:String?,systemId:String?):Unit=throw SAXException("FictionBook DTD prohibited")
        override fun resolveEntity(publicId:String?,systemId:String?):InputSource=throw SAXException("FictionBook external entity prohibited")
        override fun resolveEntity(name:String?,publicId:String?,baseURI:String?,systemId:String?):InputSource=throw SAXException("FictionBook external entity prohibited")
        override fun skippedEntity(name:String?):Unit=throw SAXException("Unresolved FictionBook entity")
        override fun error(e:org.xml.sax.SAXParseException):Unit=throw e
        override fun fatalError(e:org.xml.sax.SAXParseException):Unit=throw e
    }
    private val tags=mapOf("section" to "section","title" to "header","p" to "p","subtitle" to "h3",
        "epigraph" to "blockquote","cite" to "blockquote","poem" to "div","stanza" to "div","v" to "p",
        "text-author" to "p","date" to "p","annotation" to "section","table" to "table","tr" to "tr","td" to "td","th" to "th",
        "emphasis" to "em","strong" to "strong","strikethrough" to "s","sub" to "sub","sup" to "sup","code" to "code",
        "a" to "a","style" to "span","empty-line" to "br")
    private val paragraphs=setOf("p","v","subtitle","text-author","td","th","date")
    private fun mimeExtension(mime:String)=when(mime){"image/jpeg"->"jpg";"image/png"->"png";"image/webp"->"webp";"image/bmp"->"bmp";"image/gif"->"gif"
        else->fail("FictionBook embedded image requires a supported complete static raster edition")}
    /** Do not certify an unexamined animation's first frame as its whole
     * reading image. Check the exact length-framed PNG/WebP chunk roster. */
    private fun staticRaster(file:File,mime:String,stop:()->Boolean){
        if(mime=="image/gif"){
            DataInputStream(BufferedInputStream(file.inputStream())).use{input->
                fun discard(n:Int){
                    var left=n
                    while(left>0){active(stop);val got=input.skipBytes(left);if(got<=0){input.readUnsignedByte();left--}else left-=got}
                }
                fun blocks(){while(true){active(stop);val count=input.readUnsignedByte();if(count==0)return;discard(count)}}
                val header=ByteArray(6);input.readFully(header)
                if(String(header,Charsets.US_ASCII) !in setOf("GIF87a","GIF89a"))fail("Invalid FictionBook GIF header")
                val screen=ByteArray(7);input.readFully(screen)
                val packed=screen[4].toInt()and 255
                if(packed and 128!=0)discard(3*(1 shl ((packed and 7)+1)))
                var frames=0
                while(true){
                    active(stop)
                    when(input.readUnsignedByte()){
                        0x2c->{
                            frames=Math.incrementExact(frames)
                            if(frames>1)fail("Animated FictionBook GIF needs complete frame lettering verification")
                            val frame=ByteArray(9);input.readFully(frame)
                            val flags=frame[8].toInt()and 255
                            if(flags and 128!=0)discard(3*(1 shl ((flags and 7)+1)))
                            if(input.readUnsignedByte() !in 2..8)fail("Invalid FictionBook GIF image coding")
                            blocks()
                        }
                        0x21->{
                            if(input.readUnsignedByte()==0x01)fail("FictionBook GIF contains independently unresolved visible text extension")
                            blocks()
                        }
                        0x3b->{if(frames!=1||input.read()!=-1)fail("Incomplete FictionBook GIF frame roster");break}
                        else->fail("Unsupported FictionBook GIF block")
                    }
                }
            }
            return
        }
        if(mime!="image/png"&&mime!="image/webp")return
        DataInputStream(BufferedInputStream(file.inputStream())).use{input->
            val png=mime=="image/png";val head=if(png)8 else 12
            val header=ByteArray(head);input.readFully(header);var remaining=file.length()-head
            if(!png){
                val n=java.nio.ByteBuffer.wrap(header,4,4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int.toLong()and 0xffffffffL
                if(n+8L!=file.length())fail("FictionBook WebP framing differs from exact original")
            }
            var ended=false
            while(remaining>0){
                active(stop);if(remaining<8)fail("Incomplete FictionBook raster chunk")
                val h=ByteArray(8);input.readFully(h);remaining-=8
                val tag=String(h,if(png)4 else 0,4,Charsets.US_ASCII)
                val n=java.nio.ByteBuffer.wrap(h,if(png)0 else 4,4).order(if(png)java.nio.ByteOrder.BIG_ENDIAN else java.nio.ByteOrder.LITTLE_ENDIAN).int.toLong()and 0xffffffffL
                if(tag in setOf("acTL","ANIM","ANMF"))fail("Animated FictionBook image needs complete frame lettering verification")
                val extent=Math.addExact(n,if(png)4L else n%2L)
                if(extent>remaining)fail("Incomplete FictionBook raster extent")
                var skip=extent
                while(skip>0){active(stop);val amount=input.skip(skip);if(amount<=0){if(input.read()<0)fail("Incomplete FictionBook raster");skip--}else skip-=amount}
                remaining-=extent
                if(png&&tag=="IEND"){if(n!=0L||remaining!=0L)fail("FictionBook PNG has trailing data");ended=true}
            }
            if(png&&!ended)fail("FictionBook PNG has no complete end chunk")
        }
    }
    fun project(c:Context,source:File,work:File,body:File,declared:String?,stop:()->Boolean):Pair<JSONObject,Map<String,File>>{
        val directory=File(work,"fb2-projection-assets")
        if(directory.exists()&&!directory.deleteRecursively())throw IOException("Cannot clear incomplete FictionBook projection")
        if(!directory.mkdirs())throw IOException("Cannot prepare FictionBook projection")
        val native=Wording();var chars=0L
        val assets=linkedMapOf<String,File>();val imageProofs=JSONArray()
        val planned=Shape();var bodies=0L;var sections=0L;var occurrence=0L
        var title="";val languages=linkedSetOf<String>()
        val ids=hashSetOf<String>();val links=hashSetOf<String>()
        var nativeHash=""
        NexusFb2Images(directory){chars}.use{images->
            source.inputStream().use{input->NexusFictionBookText.project(input,{value->
                active(stop);native.add(value);chars=Math.addExact(chars,value.length.toLong())
            },images)}
            images.seal()
            nativeHash=native.seal()
            if(native.count<=0)fail("FictionBook has no complete written reading body")
            val pending=File(body.parentFile,body.name+".part")
            try{
                FileOutputStream(pending).use{raw->
                    val output=object:FilterOutputStream(raw){
                        var remaining=NexusPhoneBudget.spendable(directory)
                        override fun write(bytes:ByteArray,offset:Int,count:Int){active(stop);if(count>remaining)throw NexusBookEnglishStaging.Pending("Waiting for private FictionBook storage");out.write(bytes,offset,count);remaining-=count}
                        override fun write(value:Int)=write(byteArrayOf(value.toByte()),0,1)
                    }
                    val writer=OutputStreamWriter(output,Charsets.UTF_8).buffered()
                    fun open(tag:String,attrs:Map<String,String> = emptyMap()){
                        planned.start(tag,attrs);writer.write("<"+tag)
                        for((k,v)in attrs){writer.write(" "+k+"=\""+attribute(v)+"\"")}
                        writer.write(">")
                    }
                    fun close(tag:String){planned.end(tag);writer.write("</"+tag+">")}
                    fun text(s:String){planned.text(s);writer.write(esc(s))}
                    writer.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?><html xmlns=\""+XHTML+"\"><head><title>FictionBook reading document</title><style>body{font-family:serif;line-height:1.55}img{max-width:100%;height:auto}.fb2-v{white-space:pre-wrap}.fb2-stanza{margin:1em 0}</style></head><body>")
                    data class Frame(val local:String,val tag:String?,val capture:String?=null)
                    val stack=ArrayList<Frame>()
                    var bodyDepth=-1;var coverDepth=-1;var annotationDepth=-1;var binaryDepth=-1
                    var captured:StringBuilder?=null;var captureDepth=-1
                    var paragraphDepth=-1
                    parse(source,object:Passive(){
                        private fun scoped()=bodyDepth>=0||coverDepth>=0||annotationDepth>=0
                        private fun identity(a:Attributes,attrs:MutableMap<String,String>){
                            a.getValue("id")?.let{if(it.isBlank()||!ids.add(it))fail("Ambiguous FictionBook reading identity");attrs["id"]=it}
                            a.getValue(XML,"lang")?.let{attrs["xml:lang"]=it}
                        }
                        override fun startElement(uri:String,local:String,q:String,a:Attributes){
                            active(stop);val depth=stack.size+1
                            if(depth==1){if(uri!=NS||local!="FictionBook")fail("Not exact FictionBook 2 XML");stack.add(Frame(local,null));return}
                            if(binaryDepth>=0){fail("Nested FictionBook binary markup")}
                            if(stack.lastOrNull()?.local=="image"&&scoped())fail("Nested FictionBook image markup")
                            if(depth==2&&uri==NS&&local=="binary"){binaryDepth=depth;stack.add(Frame(local,null));return}
                            if(depth==2&&uri==NS&&local=="body"){
                                if(scoped())fail("Nested FictionBook body")
                                bodyDepth=depth;bodies=Math.incrementExact(bodies)
                                val attrs=linkedMapOf("class" to "fb2-reading-body")
                                a.getValue("name")?.let{attrs["data-fb2-name"]=it}
                                identity(a,attrs)
                                open("section",attrs);stack.add(Frame(local,"section"));return
                            }
                            if(bodyDepth<0&&uri==NS&&local=="coverpage"){
                                if(scoped())fail("Nested FictionBook cover")
                                coverDepth=depth;val attrs=linkedMapOf("class" to "fb2-cover");identity(a,attrs)
                                open("section",attrs);stack.add(Frame(local,"section"));return
                            }
                            if(!scoped()&&uri==NS&&local=="annotation"&&stack.lastOrNull()?.local=="title-info"){
                                annotationDepth=depth;val attrs=linkedMapOf("class" to "fb2-annotation");identity(a,attrs)
                                open("section",attrs);stack.add(Frame(local,"section"));return
                            }
                            if(!scoped()){
                                val key=local.takeIf{uri==NS&&stack.lastOrNull()?.local=="title-info"&&local in setOf("book-title","lang")}
                                if(key!=null){if(captured!=null)fail("Nested FictionBook title metadata");captured=StringBuilder();captureDepth=depth}
                                else if(captured!=null)fail("Complex FictionBook title metadata unsupported")
                                stack.add(Frame(local,null,key));return
                            }
                            if(uri!=NS)fail("Unsupported foreign namespace in FictionBook reading content")
                            if(local=="image"){
                                if(coverDepth<0&&bodyDepth<0)fail("Unbound image outside the native FictionBook reader")
                                val href=a.getValue(XLINK,"href")?:fail("FictionBook image lacks embedded fragment")
                                occurrence=Math.incrementExact(occurrence)
                                val asset=images.projectionAsset(occurrence,href)
                                val path="EPUB/images/fb2-"+asset.ordinal+"."+mimeExtension(asset.mime)
                                if(assets.putIfAbsent(path,asset.file)==null){staticRaster(asset.file,asset.mime,stop)}
                                val attrs=linkedMapOf("src" to path.removePrefix("EPUB/"),"alt" to (a.getValue("alt")?:""))
                                a.getValue("title")?.let{attrs["title"]=it};identity(a,attrs)
                                open("img",attrs);close("img");stack.add(Frame(local,null));return
                            }
                            if(coverDepth>=0)fail("Unsupported FictionBook cover reading structure")
                            val tag=tags[local]?:fail("Unsupported FictionBook reading element "+local)
                            val attrs=linkedMapOf("class" to "fb2-"+local)
                            identity(a,attrs)
                            a.getValue("title")?.let{attrs["title"]=it}
                            a.getValue("style")?.let{attrs["data-fb2-style"]=it}
                            if(local=="style")a.getValue("name")?.let{attrs["data-fb2-style-name"]=it}
                            if(local=="section")sections=Math.incrementExact(sections)
                            if(local=="a"){
                                val href=a.getValue(XLINK,"href")?:fail("FictionBook link lacks a target")
                                if(href.startsWith("#")&&href.length>1)links.add(href.substring(1))
                                else if(!href.startsWith("https://")&&!href.startsWith("http://"))fail("Unsupported FictionBook external reading dependency")
                                attrs["href"]=href;a.getValue("type")?.let{attrs["data-fb2-link-type"]=it}
                            }
                            if(local in setOf("td","th"))for(k in listOf("colspan","rowspan","align","valign")){
                                a.getValue(k)?.let{v->
                                    if(k in setOf("colspan","rowspan")&&(v.toLongOrNull()?:0L)<=0L)fail("Invalid FictionBook table span")
                                    attrs[k]=v
                                }
                            }
                            if(local=="date")a.getValue("value")?.let{attrs["data-fb2-date"]=it}
                            if(bodyDepth>=0&&local in paragraphs&&paragraphDepth<0)paragraphDepth=depth
                            open(tag,attrs);stack.add(Frame(local,tag))
                        }
                        override fun characters(ch:CharArray,start:Int,length:Int){
                            active(stop);if(binaryDepth>=0)return
                            val value=String(ch,start,length)
                            captured?.let{buf->
                                val vm=Runtime.getRuntime()
                                if((buf.length.toLong()+length)*4L>vm.maxMemory()-(vm.totalMemory()-vm.freeMemory()))
                                    throw NexusBookEnglishStaging.Pending("Waiting for FictionBook title metadata memory")
                                buf.append(value);return
                            }
                            if(scoped()){
                                if(stack.lastOrNull()?.local=="image"&&value.isNotBlank())fail("Unexpected text inside embedded FictionBook image")
                                // Source formatting whitespace is retained,
                                // but unsupported uncontained prose is not
                                // silently recast as a reading paragraph.
                                if(bodyDepth>=0&&paragraphDepth<0&&value.isNotBlank())fail("Uncontained FictionBook reading prose")
                                text(value)
                            }
                        }
                        override fun endElement(uri:String,local:String,q:String){
                            active(stop);val depth=stack.size
                            val node=stack.removeAt(depth-1);if(node.local!=local)fail("FictionBook source structure changed")
                            if(depth==captureDepth){
                                val value=checkNotNull(captured).toString();captured=null;captureDepth=-1
                                if(node.capture=="book-title"){if(title.isNotEmpty())fail("Duplicate FictionBook title");title=value}
                                else NexusBookEnglishStaging.language(value)?.let(languages::add)
                            }
                            node.tag?.let(::close)
                            if(depth==paragraphDepth)paragraphDepth=-1
                            if(depth==bodyDepth)bodyDepth=-1
                            if(depth==annotationDepth)annotationDepth=-1
                            if(depth==coverDepth)coverDepth=-1
                            if(depth==binaryDepth)binaryDepth=-1
                        }
                    })
                    if(stack.isNotEmpty()||bodies<=0||occurrence!=images.referenceCount()||!ids.containsAll(links))
                        fail("FictionBook reading sections, links or image roster are incomplete")
                    writer.write("</body></html>");writer.flush();raw.fd.sync()
                }
                if(body.exists()&&!body.delete())throw IOException("Cannot replace FictionBook reading projection")
                if(!pending.renameTo(body))throw IOException("Cannot retain FictionBook reading projection")
            }finally{pending.delete()}
        }
        if(languages.size>1||declared!=null&&languages.singleOrNull()?.let{it!=declared}==true)
            fail("Contradictory FictionBook source language")
        val language=languages.singleOrNull()?:declared
        val actualShape=Shape();val readback=Wording()
        var depth=0;var bodyDepth=-1;var readingDepth=-1;var imageCount=0L
        parse(body,object:Passive(){
            override fun startElement(uri:String,local:String,q:String,a:Attributes){
                active(stop);depth++
                if(uri!=XHTML)fail("Non-XHTML FictionBook reading projection")
                if(local=="body"){if(bodyDepth>=0)fail("Duplicate FictionBook output body");bodyDepth=depth;return}
                if(bodyDepth<0)return
                val attrs=linkedMapOf<String,String>()
                for(i in 0 until a.length){val name=if(a.getURI(i)==XML)"xml:"+a.getLocalName(i)else a.getLocalName(i);attrs[name]=a.getValue(i)}
                actualShape.start(local,attrs)
                if(local=="section"&&attrs["class"]=="fb2-reading-body"){if(readingDepth>=0)fail("Nested FictionBook reading body");readingDepth=depth}
                if(local=="img"){
                    val path="EPUB/"+attrs.getValue("src")
                    if(path !in assets)fail("FictionBook projected image lacks exact source asset")
                    imageCount=Math.incrementExact(imageCount)
                    if(readingDepth>=0)readback.add(attrs["alt"].orEmpty())
                }
            }
            override fun characters(ch:CharArray,start:Int,length:Int){
                active(stop);if(bodyDepth<0)return
                val value=String(ch,start,length);actualShape.text(value)
                if(readingDepth>=0)readback.add(value)
            }
            override fun endElement(uri:String,local:String,q:String){
                active(stop)
                if(depth==readingDepth)readingDepth=-1
                if(depth==bodyDepth)bodyDepth=-1 else if(bodyDepth>=0)actualShape.end(local)
                depth--
            }
        })
        val shape=planned.seal()
        if(actualShape.seal()!=shape||readback.seal()!=nativeHash||imageCount!=occurrence)
            fail("Independently reopened FictionBook text, structure or image occurrence differs from native source")
        for((path,file)in assets){
            active(stop)
            val mime=when(path.substringAfterLast('.')){"jpg"->"image/jpeg";"png"->"image/png";"webp"->"image/webp";"bmp"->"image/bmp";"gif"->"image/gif";else->fail("Unsupported FictionBook image")}
            val proof=NexusBookEnglishStaging.verifyStandaloneImage(c,file,mime,language,stop)
            imageProofs.put(JSONObject().put("path",path).put("bytes",file.length()).put("sha256",file.inputStream().use{NexusTranslationCheckpoint.sha(it,stop)}).put("visual",proof))
        }
        return JSONObject().put("sourceFormat",FORMAT).put("language",language?:JSONObject.NULL)
            .put("title",title.ifBlank{"FictionBook reading document"}).put("actualReaderBodies",bodies)
            .put("actualSections",sections).put("actualImageOccurrences",occurrence).put("exactEmbeddedImages",imageProofs)
            .put("sourceBodyTextSha256",nativeHash).put("exactReadingStructureSha256",shape)
            .put("readingMarkupPreserved",true).put("printLayoutFidelityProven",false) to assets
    }
}
