package com.asterion.nexus

import com.openlocal.office.core.BookArchive
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** Actual book assembly. Comic pages retain their bytes and one global
 * reading sequence. EPUB resources keep their relative layout in separate
 * volume directories, with one combined manifest and authored spine. */
internal class NexusBookJoiner(private val output:File,private val title:String,
                               private val epub:Boolean,private val stop:()->Boolean,
                               private val capacity:()->Long,
                               private val constructionModified:java.time.Instant=java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)):java.io.Closeable {
    private data class Proof(val length:Long,val crc:Long)
    private data class Item(val id:String,val href:String,val media:String,val properties:String,
                            val fallback:String?,val overlay:String?)
    private data class Spine(val id:String,val linear:String,val properties:String)
    private val proofs=linkedMapOf<String,Proof>()
    private val manifest=ArrayList<Item>()
    private val spine=ArrayList<Spine>()
    private val nav=ArrayList<Pair<String,String>>()
    private val volumeLanguages=ArrayList<String?>()
    private val progression=linkedSetOf<String>()
    private var pages=0L
    private var volumes=0
    private var finished=false
    private val zip=ZipOutputStream(output.outputStream().buffered()).apply{setLevel(0)}
    init{
        if(epub){
            val bytes="application/epub+zip".toByteArray(Charsets.US_ASCII)
            val crc=CRC32().apply{update(bytes)}.value
            zip.putNextEntry(ZipEntry("mimetype").apply{
                time=constructionModified.toEpochMilli();method=ZipEntry.STORED;size=bytes.size.toLong();compressedSize=size;this.crc=crc
            })
            zip.write(bytes);zip.closeEntry();proofs["mimetype"]=Proof(bytes.size.toLong(),crc)
        }
    }
    private fun active(){if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Book assembly stopped")}
    private fun safePath(name:String):String{
        require(name.isNotBlank()&&!name.startsWith("/")&&!name.contains('\\')&&
            name.split('/').none{it==".."||it=="."||it.isEmpty()}&&name.none{it.isISOControl()}){"Unsafe book member"}
        return name
    }
    private fun xml(value:String)=value.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
        .replace("\"","&quot;").replace("'","&apos;")
    private fun href(path:String)=URI(null,null,path,null).toASCIIString()
    private fun write(name:String,bytes:ByteArray){
        safePath(name);check(name !in proofs)
        active();check(capacity()>=bytes.size){"Insufficient space for assembled book"}
        zip.putNextEntry(ZipEntry(name).apply{time=constructionModified.toEpochMilli()});zip.write(bytes);zip.closeEntry()
        proofs[name]=Proof(bytes.size.toLong(),CRC32().apply{update(bytes)}.value)
    }
    private fun copy(input:ZipFile,entry:ZipEntry,destination:String){
        safePath(entry.name);safePath(destination)
        check(destination !in proofs && entry.size>=0 && entry.crc>=0){"Invalid or duplicate book member"}
        active();check(capacity()>=entry.size){"Insufficient space for assembled book"}
        // The source central directory gives exact size and CRC. A stored
        // destination avoids deflating unchanged resources and the streaming
        // checksum still verifies their original decoded bytes.
        zip.putNextEntry(ZipEntry(destination).apply{
            time=constructionModified.toEpochMilli();method=ZipEntry.STORED;size=entry.size;compressedSize=size;crc=entry.crc
        })
        val crc=CRC32();var count=0L
        input.getInputStream(entry).use{source->
            val buffer=ByteArray(256*1024)
            while(true){
                active()
                val n=source.read(buffer);if(n<0)break
                check(n>0&&n<=entry.size-count){"Book member changed during assembly"}
                zip.write(buffer,0,n);crc.update(buffer,0,n);count+=n
            }
        }
        check(count==entry.size&&crc.value==entry.crc){"Book member checksum mismatch"}
        zip.closeEntry();proofs[destination]=Proof(count,crc.value)
    }
    private fun image(name:String):Boolean{
        val ext=name.substringAfterLast('.',"").lowercase(Locale.ROOT)
        return ext in setOf("jpg","jpeg","png","gif","webp","avif","bmp","svg")&&
            name.split('/').none{it.startsWith(".")||it.equals("__MACOSX",true)}
    }
    fun add(original:File,caption:String,readingLabels:Map<String,String>?=null){
        active();volumes++
        ZipFile(original).use{source->
            val entries=source.entries().toList().filterNot{it.isDirectory}
            check(entries.map{it.name}.distinct().size==entries.size){"Duplicate archive member"}
            if(!epub){
                val images=entries.filter{image(it.name)}.sortedWith{a,b->BookArchive.compareNatural(a.name,b.name)}
                check(images.isNotEmpty()){"This ZIP contains no readable comic pages"}
                for(entry in images){
                    pages++
                    val ext=entry.name.substringAfterLast('.').lowercase(Locale.ROOT)
                    copy(source,entry,pages.toString().padStart(8,'0')+"."+ext)
                }
                return
            }
            check(source.getEntry("META-INF/encryption.xml")==null){"Encrypted or obfuscated EPUB resources require separate handling"}
            val container=readXml(source,"META-INF/container.xml")
            val root=container.getElementsByTagNameNS("*","rootfile")
            check(root.length==1){"Choose an EPUB with one publication package"}
            val packagePath=safePath((root.item(0) as Element).getAttribute("full-path"))
            val packageDoc=readXml(source,packagePath)
            val prefix="volumes/"+volumes.toString().padStart(5,'0')+"/"
            val idPrefix="v"+volumes+"_"
            fun localPath(raw:String):String{
                check(raw.isNotBlank())
                val target=URI(null,null,packagePath,null).resolve(URI(raw)).normalize()
                check(!target.isAbsolute&&target.rawAuthority==null&&target.rawQuery==null&&target.rawFragment==null){"EPUB contains a nonlocal manifest resource"}
                return safePath(target.path)
            }
            val metadata=packageDoc.getElementsByTagNameNS("*","language")
            val declarations=(0 until metadata.length).mapNotNull{NexusBookEnglishStaging.language(metadata.item(it).textContent)}.toSet()
            volumeLanguages.add(declarations.singleOrNull())
            val items=packageDoc.getElementsByTagNameNS("*","item")
            val byId=linkedMapOf<String,Item>()
            for(i in 0 until items.length){
                val item=items.item(i) as Element
                check(!item.hasAttribute("xml:base")){"EPUB manifest uses an unsupported XML base"}
                val id=item.getAttribute("id")
                val path=localPath(item.getAttribute("href"))
                check(id.isNotBlank()&&id !in byId&&source.getEntry(path)?.isDirectory==false){"Missing EPUB manifest resource"}
                val media=item.getAttribute("media-type").trim()
                check(media.isNotBlank()){"EPUB resource has no media type"}
                // A combined publication has one navigation document and
                // cover designation; retained source navigation remains an
                // ordinary linked resource in its own volume.
                val properties=item.getAttribute("properties").split(Regex("\\s+")).filter{
                    it.isNotBlank()&&it!="nav"&&(it!="cover-image"||volumes==1)
                }.joinToString(" ")
                val row=Item(idPrefix+id,href(prefix+path),media,properties,
                    item.getAttribute("fallback").takeIf{it.isNotBlank()}?.let{idPrefix+it},
                    item.getAttribute("media-overlay").takeIf{it.isNotBlank()}?.let{idPrefix+it})
                byId[id]=row;manifest.add(row)
            }
            check(byId.isNotEmpty())
            val spineElement=packageDoc.getElementsByTagNameNS("*","spine").item(0) as? Element
            spineElement?.getAttribute("page-progression-direction")?.takeIf{it in setOf("ltr","rtl")}?.let{progression.add(it)}
            val refs=packageDoc.getElementsByTagNameNS("*","itemref")
            check(refs.length>0){"EPUB has no authored spine"}
            val seenLabels=linkedSetOf<String>()
            for(i in 0 until refs.length){
                val ref=refs.item(i) as Element
                val item=checkNotNull(byId[ref.getAttribute("idref")]){"EPUB spine resource missing"}
                if(readingLabels==null){if(i==0)nav.add(caption to item.href)}
                else{
                    val actual=URI(item.href).path.removePrefix(prefix)
                    val label=checkNotNull(readingLabels[actual]){"Joined volume reader member changed"}
                    require(seenLabels.add(actual))
                    nav.add((caption+" / "+label) to item.href)
                }
                spine.add(Spine(item.id,ref.getAttribute("linear"),ref.getAttribute("properties")))
            }
            if(readingLabels!=null)require(seenLabels==readingLabels.keys){"Joined volume reader coverage changed"}
            // All local assets, including original navigation and styles,
            // keep their exact folder relationships and binary content.
            for(entry in entries)copy(source,entry,prefix+safePath(entry.name))
        }
    }
    private fun readXml(source:ZipFile,name:String):org.w3c.dom.Document{
        val member=checkNotNull(source.getEntry(name)){"Missing EPUB package metadata"}
        val heap=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
        check(member.size in 1..minOf(Int.MAX_VALUE.toLong(),heap/32)){"EPUB package metadata exceeds currently available parsing memory"}
        val raw=source.getInputStream(member).use{input->
            val content=java.io.ByteArrayOutputStream(member.size.toInt())
            val buffer=ByteArray(32*1024)
            while(true){active();val n=input.read(buffer);if(n<0)break
                check(n>0&&n<=member.size-content.size());content.write(buffer,0,n)}
            content.toByteArray()
        }
        check(raw.size.toLong()==member.size&&CRC32().apply{update(raw)}.value==member.crc)
        // Container and OPF are data, not a document capable of loading
        // external entities. Use a rejecting resolver and disallow declarations.
        check(raw.none{it==0.toByte()}&&!String(raw,Charsets.UTF_8).contains("<!DOCTYPE",true)){"EPUB package DTD or unsupported metadata encoding"}
        val factory=DocumentBuilderFactory.newInstance().apply{
            isNamespaceAware=true;isExpandEntityReferences=false
        }
        val builder=factory.newDocumentBuilder()
        builder.setEntityResolver{_,_->throw org.xml.sax.SAXException("External EPUB entity denied")}
        val doc=builder.parse(raw.inputStream())
        check(doc.doctype==null){"EPUB package DTD not supported"}
        return doc
    }
    fun finish(){
        check(!finished&&volumes>=2)
        active()
        if(epub){
            val declared=manifest.map{it.id}.toSet()
            check(manifest.size==declared.size&&manifest.all{(it.fallback==null||it.fallback in declared)&&
                (it.overlay==null||it.overlay in declared)})
            write("META-INF/container.xml","""<?xml version="1.0" encoding="UTF-8"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="package.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray())
            val language=volumeLanguages.takeIf{it.size==volumes&&it.all{value->value!=null}}
                ?.distinct()?.singleOrNull()?:"und"
            val identifier="urn:uuid:"+java.util.UUID.nameUUIDFromBytes((title+manifest.joinToString{it.id+it.href}).toByteArray())
            val modified=constructionModified.toString()
            val opf=buildString{
                append("""<?xml version="1.0" encoding="UTF-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="book-id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="book-id">${xml(identifier)}</dc:identifier><dc:title>${xml(title)}</dc:title><dc:language>${xml(language)}</dc:language><meta property="dcterms:modified">${xml(modified)}</meta></metadata><manifest><item id="combined-nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""")
                for(item in manifest){
                    append("<item id=\"${xml(item.id)}\" href=\"${xml(item.href)}\" media-type=\"${xml(item.media)}\"")
                    if(item.properties.isNotBlank())append(" properties=\"${xml(item.properties)}\"")
                    item.fallback?.let{append(" fallback=\"${xml(it)}\"")}
                    item.overlay?.let{append(" media-overlay=\"${xml(it)}\"")}
                    append("/>")
                }
                append("</manifest><spine")
                progression.singleOrNull()?.let{append(" page-progression-direction=\"${xml(it)}\"")}
                append(">")
                for(row in spine){
                    append("<itemref idref=\"${xml(row.id)}\"")
                    if(row.linear.isNotBlank())append(" linear=\"${xml(row.linear)}\"")
                    if(row.properties.isNotBlank())append(" properties=\"${xml(row.properties)}\"")
                    append("/>")
                }
                append("</spine></package>")
            }
            // Avoid any title or file name interpolation into markup without escaping.
            write("package.opf",opf.toByteArray(Charsets.UTF_8))
            val navigation="""<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>${xml(title)}</title></head><body><nav epub:type="toc" id="toc"><h1>${xml(title)}</h1><ol>"""+
                nav.joinToString(""){(caption,link)->"""<li><a href="${xml(link)}">${xml(caption)}</a></li>"""}+"</ol></nav></body></html>"
            write("nav.xhtml",navigation.toByteArray(Charsets.UTF_8))
        }else check(pages>0)
        zip.finish();zip.close();finished=true
        ZipFile(output).use{reopened->
            check(reopened.size()==proofs.size)
            for((name,proof) in proofs){
                active()
                val entry=checkNotNull(reopened.getEntry(name))
                check(entry.size==proof.length&&entry.crc==proof.crc)
                val crc=CRC32();var count=0L
                reopened.getInputStream(entry).use{input->
                    val buffer=ByteArray(256*1024)
                    while(true){active();val n=input.read(buffer);if(n<0)break
                        check(n>0&&n<=proof.length-count);crc.update(buffer,0,n);count+=n}
                }
                check(count==proof.length&&crc.value==proof.crc){"Assembled book failed readback"}
            }
        }
    }
    override fun close(){if(!finished)zip.close()}
}
