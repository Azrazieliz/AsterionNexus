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
    private val readerSelector="#article,#chapter-content,.chapter-content,#chapterContent,.reading-content,.read-content,.novel-content,#chapter-body,#chapter-body-content,.txtnav,.text-left,[itemprop=articleBody]"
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

    /** Pick the actual readable source's longest retained body, not the
     * surrounding listing or an inferred title. Preserve the observed tree's
     * text and inline media order. */
    internal fun body(document:Document):Element{
        val candidates=document.select(readerSelector).map{candidate->
            candidate.clone().apply{select(excluded).remove()}
        }
        require(candidates.isNotEmpty()){"No actual chapter reader was found"}
        fun payload(candidate:Element):String=candidate.clone().apply{
            select("h1,h2,h3,h4,h5,h6,.chapter-title,.chapter-name,.reader-title,[itemprop=headline]").remove()
        }.text().trim()
        val selected=checkNotNull(candidates.maxWithOrNull(compareBy<Element>{payload(it).length}.thenBy{it.select("img").size}))
        require(payload(selected).isNotBlank()||selected.select("img").isNotEmpty()){"The actual reader has no chapter payload beyond its title"}
        require(selected.select("audio,video,object,embed,canvas,svg,iframe").isEmpty()){
            "Chapter contains an unsupported embedded media format; retain the complete original EPUB instead."
        }
        return selected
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

    private data class Image(val href:String,val mime:String,val bytes:Long,val sha:String,val source:String)

    fun materialize(context:Context,source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,
                    member:NexusDownloadV11Contract.Member,document:Document,title:String,language:String,
                    destination:File,stop:()->Boolean):File{
        val selected=body(document)
        // A series label and the shell's HTML language describe the
        // catalogue/interface, not necessarily this selected reader.
        // Preserve actual source-scoped reader and exact typed chapter
        // declarations; never synthesize an English package claim.
        val rootLanguage=NexusDownloadV11BookLanguage.language(selected.attr("lang").ifBlank{selected.attr("xml:lang")})
        val typedLanguages=NexusDownloadV11Web.subjects(document).mapNotNull{row->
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
        val declared=listOfNotNull(rootLanguage).toSet()+typedLanguages
        val inlineLanguages=selected.getAllElements().filter{it.hasAttr("lang")||it.hasAttr("xml:lang")}.mapNotNull{node->
            NexusDownloadV11BookLanguage.language(node.attr("lang").ifBlank{node.attr("xml:lang")})
        }.toSet()
        val mixed=(declared+inlineLanguages).size>1
        val actualLanguage=if(mixed)"mul" else declared.singleOrNull()?:"und"
        val languageAuthority=JSONObject().put("schema","nexus.reader-language/1").put("sourceUrl",member.url)
            .put("language",actualLanguage).put("scope",when{mixed->"mixed-scoped-reader";rootLanguage!=null->"selected-reader-root";typedLanguages.size==1->"exact-typed-chapter";else->"unknown"})
            .put("readerRootLanguage",rootLanguage?:JSONObject.NULL).put("typedChapterLanguages",JSONArray(typedLanguages.sorted()))
            .put("inlineLanguages",JSONArray(inlineLanguages.sorted())).put("independentlyIdentified",false)
        val root=checkNotNull(destination.parentFile).canonicalFile
        val stage=File(root,destination.name+".source-epub.part")
        val imageDir=File(root,destination.name+".illustrations")
        require(stage.canonicalFile.parentFile==root&&imageDir.canonicalFile.parentFile==root)
        require(imageDir.isDirectory||imageDir.mkdirs())
        try{
            ZipOutputStream(stage.outputStream().buffered()).use{zip->
                fun add(path:String,data:ByteArray,stored:Boolean=false){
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
                fun image(node:Element):Image{
                    val address=imageAddress(node,member.url)
                    val expectedSha=node.attr("data-sha256").takeIf{p.sha.matches(it.lowercase())}?.lowercase()
                    images[address]?.let{prior->require(expectedSha==null||expectedSha==prior.sha);return prior}
                    val ordinal=images.size+1
                    val suffix=ext(address)
                    val name="image-"+ordinal+"."+(suffix.takeIf{it in extensionTypes}?:"bin")
                    val exact=NexusDownloadV11Contract.Member(p.digest(member.id+"\n"+address),address,name,
                        extensionTypes[suffix]?:"application/octet-stream",sha256=expectedSha,method="direct",
                        metadata=JSONObject().put("referer",member.url).put("sourcePage",member.url).put("role","book-illustration").toString())
                    val input=File(imageDir,p.digest(address)+"."+name.substringAfterLast('.'))
                    val obtained=// Exact inline illustration was observed inside this
                    // admitted chapter. The shared transport's membership
                    // fence must receive the actual new leaf, not falsely
                    // require it to be an independent title-roster chapter.
                    NexusDownloadV11Web.retrieve(context,source,work.copy(members=listOf(exact)),exact,input,stop)
                    val file=obtained.canonicalFile
                    require(file.parentFile==imageDir.canonicalFile&&file.isFile&&file.length()>0){"Illustration retrieval escaped its exact chapter stage"}
                    try{
                        file.inputStream().buffered().use{stream->
                            val header=stream.readNBytes(16);val type=checkNotNull(originalType(header)){"Reader illustration response is not a supported image"}
                            val href="assets/"+ordinal.toString().padStart(6,'0')+"."+type
                            val digest=MessageDigest.getInstance("SHA-256")
                            val length=file.length();var count=header.size.toLong()
                            zip.putNextEntry(ZipEntry("OEBPS/"+href).apply{time=0L})
                            zip.write(header);digest.update(header)
                            val buffer=ByteArray(128*1024)
                            while(true){active(stop);val n=stream.read(buffer);if(n<0)break;if(n==0)continue;zip.write(buffer,0,n);digest.update(buffer,0,n);count+=n}
                            zip.closeEntry()
                            val sha=p.hex(digest.digest())
                            require(count==length&&(expectedSha==null||expectedSha==sha))
                            val result=Image(href,extensionTypes.getValue(type),count,sha,address)
                            images[address]=result
                            return result
                        }
                    }finally{file.delete()}
                }
                val html=StringBuilder()
                fun attrs(element:Element):String=buildString{
                    for(key in listOf("id","title","lang","xml:lang","dir","colspan","rowspan","start","value")){
                        if(element.hasAttr(key))append(" ").append(key).append("=\"").append(xml(element.attr(key))).append("\"")
                    }
                }
                fun node(value:Node){
                    active(stop)
                    when(value){
                        is TextNode->html.append(xml(value.wholeText))
                        is Element->{
                            val tag=value.normalName()
                            when(tag){
                                "img"->{
                                    val exact=image(value)
                                    html.append("<img src=\"").append(xml(exact.href)).append("\" alt=\"")
                                        .append(xml(value.attr("alt"))).append("\"").append(attrs(value)).append("/>")
                                }
                                "br","hr"->html.append("<").append(tag).append("/>")
                                "source"->Unit // Exact img in the picture element supplies the representative original.
                                "picture"->{
                                    require(value.select("img").size==1){"Reader picture has no single supported original"}
                                    value.childNodes().forEach(::node)
                                }
                                "a"->{
                                    // Preserve local cross-references; never reinterpret an outside work as an image.
                                    val href=value.attr("href")
                                    val resolved=runCatching{URI(member.url).resolve(href)}.getOrNull()
                                    val link=if(href.startsWith("#"))href else resolved?.takeIf{it.scheme in setOf("https","http")&&
                                        !it.host.isNullOrBlank()&&it.userInfo==null}?.toASCIIString()
                                    if(link!=null){
                                        html.append("<a href=\"").append(xml(link)).append("\"").append(attrs(value)).append(">")
                                        value.childNodes().forEach(::node);html.append("</a>")
                                    }else{
                                        html.append("<span").append(attrs(value)).append(">")
                                        value.childNodes().forEach(::node);html.append("</span>")
                                    }
                                }
                                in tags->{
                                    html.append("<").append(tag).append(attrs(value)).append(">")
                                    value.childNodes().forEach(::node);html.append("</").append(tag).append(">")
                                }
                                else->value.childNodes().forEach(::node)
                            }
                        }
                    }
                }
                selected.childNodes().forEach(::node)
                require(html.isNotBlank())
                val rootLang=rootLanguage?.let{" lang=\""+xml(it)+"\""}.orEmpty()
                val chapter="""<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>${xml(title)}</title><meta charset="utf-8"/></head><body$rootLang>"""+html+"</body></html>"
                add("OEBPS/chapter.xhtml",chapter.toByteArray(Charsets.UTF_8))
                val navigation="""<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body><nav epub:type="toc"><ol><li><a href="chapter.xhtml">${xml(title)}</a></li></ol></nav></body></html>"""
                add("OEBPS/nav.xhtml",navigation.toByteArray(Charsets.UTF_8))
                val manifest=images.values.mapIndexed{i,img->"""<item id="img-${i+1}" href="${xml(img.href)}" media-type="${img.mime}"/>"""}.joinToString("")
                val identifier=UUID.nameUUIDFromBytes(member.url.toByteArray(Charsets.UTF_8))
                val opf="""<?xml version="1.0" encoding="UTF-8"?><package xmlns="http://www.idpf.org/2007/opf" unique-identifier="bookid" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="bookid">urn:uuid:$identifier</dc:identifier><dc:title>${xml(title)}</dc:title><dc:language>${xml(actualLanguage)}</dc:language><dc:source>${xml(member.url)}</dc:source><meta property="dcterms:modified">2026-01-01T00:00:00Z</meta></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>$manifest</manifest><spine><itemref idref="chapter"/></spine></package>"""
                add("OEBPS/content.opf",opf.toByteArray(Charsets.UTF_8))
                // The merged EPUB preserves this local provenance alongside
                // the untouched original image members as part of the archive.
                add("META-INF/asterion-chapter-source.json",JSONObject().put("sourceUrl",member.url)
                    .put("chapterMemberId",member.id).put("languageAuthority",languageAuthority).put("images",JSONArray(images.values.map{img->
                        JSONObject().put("sourceUrl",img.source).put("path","OEBPS/"+img.href)
                            .put("sha256",img.sha).put("bytes",img.bytes)
                    })).toString().toByteArray(Charsets.UTF_8))
            }
            active(stop)
            require(!destination.exists()||destination.delete())
            require(stage.renameTo(destination))
            return destination
        }finally{stage.delete();imageDir.deleteRecursively()}
    }
}
