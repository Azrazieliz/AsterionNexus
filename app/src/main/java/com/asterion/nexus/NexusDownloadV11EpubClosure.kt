package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.util.Xml
import com.openlocal.office.core.BookArchive
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URI
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Compose only positively aligned reading slots whose precise passive
 * source resource closure is known. All selected bytes retain the original
 * archive directory relationships, source IDs and internal anchors. */
internal object NexusDownloadV11EpubClosure{
    data class Chapter(val key:String,val title:String,val path:String,val bytes:Long,val sha:String)
    data class Composition(val file:File,val proof:JSONObject)
    private data class Resource(val path:String,val media:String,val properties:String,val unsupported:Boolean)
    private data class Ref(val path:String,val fragment:String?)
    private data class Scan(val refs:Set<Ref>,val ids:Set<String>)
    private data class Leaf(val path:String,val bytes:Long,val sha:String,val crc:Long)
    private data class Closure(val paths:Set<String>,val chapters:Set<String>)
    private val markup=setOf("application/xhtml+xml","image/svg+xml")
    private val passive=setOf("text/css","image/png","image/jpeg","image/gif","image/webp","image/avif","image/svg+xml",
        "font/ttf","font/otf","font/woff","font/woff2","application/font-woff","application/font-sfnt",
        "application/vnd.ms-opentype","application/x-font-ttf","application/xhtml+xml")
    private val activeElements=setOf("script","iframe","frame","frameset","object","embed","applet","base","form","input","button","video","audio","source","track","foreignobject","animate","animatecolor","animatemotion","animatetransform","set")
    private val riskyAttrs=setOf("srcset","ping","action","formaction","background","codebase","archive","classid","profile","manifest","data")
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("EPUB resource closure interrupted")}
    private fun safe(path:String):String{
        require(path.isNotBlank()&&!path.startsWith('/')&&!path.contains('\\')&&path.split('/').none{it in setOf("",".","..")}&&path.none{it.isISOControl()})
        return path
    }
    private fun uri(path:String)=URI(null,null,path,null).toASCIIString()
    private fun escape(raw:String)=raw.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&apos;")
    private fun resolve(base:String,raw:String,externalAnchor:Boolean=false):Ref?{
        if(raw.isBlank())return null
        val value=URI(raw.trim())
        if(externalAnchor&&value.scheme in setOf("https","http","mailto"))return null // authored outbound hyperlink only, never fetched
        require(!value.isAbsolute&&value.rawAuthority==null&&value.rawQuery==null)
        val target=URI(null,null,"/"+base,null).resolve(value).normalize()
        require(target.path.startsWith('/')&&!target.path.startsWith("/../"))
        return Ref(safe(target.path.removePrefix("/")),target.fragment?.takeIf{it.isNotEmpty()})
    }
    private fun parser(zip:ZipFile,path:String,stop:()->Boolean,consume:(XmlPullParser,Int)->Unit){
        val entry=checkNotNull(zip.getEntry(safe(path)));require(entry.size>0&&!entry.isDirectory)
        zip.getInputStream(entry).use{input->
            val xml=Xml.newPullParser();xml.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true)
            xml.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false);xml.setInput(input,null)
            while(true){active(stop);val event=xml.nextToken()
                if(event==XmlPullParser.END_DOCUMENT)break
                require(event!=XmlPullParser.DOCDECL&&event!=XmlPullParser.PROCESSING_INSTRUCTION&&!(event==XmlPullParser.ENTITY_REF&&xml.text==null))
                consume(xml,event)
            }
        }
    }
    private fun css(raw:String,base:String):Set<Ref>{
        // CSS escaped URLs, indirect image sets and executable historical
        // CSS extensions cannot be safely resolved without a full lexer.
        // Abstain from this chapter, never infer missing dependency bytes.
        require(!raw.contains('\\')&&!raw.contains("expression(",true)&&!raw.contains("image-set(",true)&&
            !raw.contains("behavior:",true)&&!raw.contains("-moz-binding",true))
        val comment=Regex("/\\*.*?\\*/",RegexOption.DOT_MATCHES_ALL)
        var text=comment.replace(raw," ");require(!text.contains("/*"))
        val result=linkedSetOf<Ref>()
        val url=Regex("(?is)\\burl\\s*\\(\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s()'\";]+))\\s*\\)")
        val imports=Regex("(?is)@import\\s+(\"([^\"]+)\"|'([^']+)')")
        fun add(value:String){
            require(value.isNotBlank())
            // No data URI splitting/reconstruction: inline data bytes are
            // retained verbatim, with the narrow passive image contract.
            if(value.startsWith("data:",true)){
                require(value.substringBefore(',').lowercase() in setOf("data:image/png;base64","data:image/jpeg;base64","data:image/gif;base64","data:image/webp;base64"))
            }else resolve(base,value)?.let(result::add)
        }
        text=url.replace(text){m->add(m.groupValues.drop(1).first{it.isNotEmpty()});" "}
        text=imports.replace(text){m->add(m.groupValues[2].ifBlank{m.groupValues[3]});" "}
        // @import url(...) was consumed above; require no other import
        // target or URL syntax that remains unresolved.
        text=Regex("(?i)@import\\s*(?=;|[\\w-]+\\s*;)").replace(text," ")
        require(!Regex("(?i)\\burl\\s*\\(|@import|@document").containsMatchIn(text))
        return result
    }
    private class Source(val prefix:String,val zip:ZipFile,val chapters:List<Chapter>,val stop:()->Boolean){
        private val resources=linkedMapOf<String,Resource>()
        private val byPath=chapters.associateBy(Chapter::path)
        private val scans=hashMapOf<String,Scan>()
        private val readingLinear=hashMapOf<String,String>()
        private val leaves=hashMapOf<String,Leaf>()
        private val closureCache=hashMapOf<String,Closure?>()
        var progression="";private set
        init{
            require(zip.getEntry("META-INF/encryption.xml")==null&&byPath.size==chapters.size)
            var opf:String?=null
            parser(zip,"META-INF/container.xml",stop){x,e->if(e==XmlPullParser.START_TAG&&x.name=="rootfile"&&x.namespace=="urn:oasis:names:tc:opendocument:xmlns:container"){
                require(opf==null);opf=safe(x.getAttributeValue(null,"full-path"))
            }}
            val packagePath=checkNotNull(opf)
            var manifestDepth=0;var spineDepth=0
            val ids=hashSetOf<String>();val idPaths=hashMapOf<String,String>()
            val actualSpine=mutableListOf<String>()
            parser(zip,packagePath,stop){x,e->
                if(e==XmlPullParser.START_TAG){
                    require(x.getAttributeValue("http://www.w3.org/XML/1998/namespace","base")==null)
                    if(x.namespace!="http://www.idpf.org/2007/opf")return@parser
                    when(x.name){
                        "manifest"->{require(manifestDepth==0);manifestDepth=x.depth}
                        "spine"->{require(spineDepth==0);spineDepth=x.depth;progression=x.getAttributeValue(null,"page-progression-direction").orEmpty()}
                        "item"->if(manifestDepth>0&&x.depth==manifestDepth+1){
                            val id=x.getAttributeValue(null,"id");val href=x.getAttributeValue(null,"href")
                            val path=checkNotNull(resolve(packagePath,href)).also{require(it.fragment==null)}.path
                            val media=x.getAttributeValue(null,"media-type")
                            val properties=x.getAttributeValue(null,"properties").orEmpty()
                            val unsupported=x.getAttributeValue(null,"fallback")!=null||x.getAttributeValue(null,"media-overlay")!=null||
                                properties.split(Regex("\\s+")).any{it in setOf("scripted","remote-resources","switch")}
                            require(id.isNotBlank()&&ids.add(id)&&zip.getEntry(path)?.isDirectory==false&&
                                resources.put(path,Resource(path,media,properties,unsupported))==null)
                            idPaths[id]=path
                        }
                        "itemref"->if(spineDepth>0&&x.depth==spineDepth+1){
                            val path=checkNotNull(idPaths[x.getAttributeValue(null,"idref")])
                            // Source fixed layout, alternate rendering
                            // properties and media overlays cannot silently
                            // become another layout during composition.
                            require(x.getAttributeValue(null,"properties").isNullOrBlank())
                            val linear=x.getAttributeValue(null,"linear").orEmpty()
                            require(linear in setOf("","yes","no")&&readingLinear.put(path,linear)==null)
                            actualSpine+=path
                        }
                    }
                }else if(e==XmlPullParser.END_TAG){
                    if(x.name=="manifest"&&x.depth==manifestDepth)manifestDepth=0
                    if(x.name=="spine"&&x.depth==spineDepth)spineDepth=0
                }
            }
            require(actualSpine==chapters.map(Chapter::path)){"Actual source package spine differs from the numbered reader roster"}
        }
        fun resource(path:String)=checkNotNull(resources[path])
        fun linear(path:String)=readingLinear.getValue(path)
        fun leaf(path:String):Leaf=leaves.getOrPut(path){
            val entry=checkNotNull(zip.getEntry(path));require(entry.size>0&&entry.crc>=0)
            val d=MessageDigest.getInstance("SHA-256");val crc=CRC32();var count=0L;val buffer=ByteArray(128*1024)
            zip.getInputStream(entry).use{input->while(true){
                active(stop);val n=input.read(buffer);if(n<0)break;require(n>0&&n<=entry.size-count)
                d.update(buffer,0,n);crc.update(buffer,0,n);count+=n
            }}
            require(count==entry.size&&crc.value==entry.crc)
            Leaf(path,count,d.digest().joinToString(""){"%02x".format(it.toInt()and 255)},entry.crc)
        }
        private fun scan(path:String):Scan=scans.getOrPut(path){
            val r=resource(path);require(!r.unsupported&&r.media in passive)
            val refs=linkedSetOf<Ref>();val ids=linkedSetOf<String>()
            fun add(raw:String,externalAnchor:Boolean=false){
                if(raw.startsWith("data:",true)){
                    require(raw.substringBefore(',').lowercase() in setOf("data:image/png;base64","data:image/jpeg;base64","data:image/gif;base64","data:image/webp;base64"));return
                }
                resolve(path,raw,externalAnchor)?.let(refs::add)
            }
            if(r.media in markup){
                var styleDepth=0;var styleText=StringBuilder()
                parser(zip,path,stop){x,e->
                    when(e){
                        XmlPullParser.START_TAG->{
                            val name=x.name.lowercase();require(name !in activeElements&&
                                !(name=="meta"&&x.getAttributeValue(null,"http-equiv").orEmpty().equals("refresh",true)))
                            require(x.getAttributeValue("http://www.w3.org/XML/1998/namespace","base")==null)
                            if(name=="style"){require(styleDepth==0);styleDepth=x.depth;styleText=StringBuilder()}
                            for(i in 0 until x.attributeCount){
                                val key=x.getAttributeName(i).lowercase();val value=x.getAttributeValue(i)
                                require(!key.startsWith("on")&&key !in riskyAttrs)
                                when(key){
                                    "id"->require(value.isNotBlank()&&ids.add(value))
                                    "name"->if(name=="a"&&value.isNotBlank())ids.add(value)
                                    "href"->add(value,name=="a")
                                    "src","poster"->add(value)
                                    "style"->refs.addAll(css(value,path))
                                    else->if(value.contains("url(",true))refs.addAll(css(value,path))
                                }
                            }
                        }
                        XmlPullParser.TEXT,XmlPullParser.CDSECT->if(styleDepth>0){
                            val heap=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
                            require(styleText.length.toLong()+x.text.length<=heap/16)
                            styleText.append(x.text)
                        }
                        XmlPullParser.END_TAG->if(styleDepth==x.depth&&x.name.equals("style",true)){
                            refs.addAll(css(styleText.toString(),path));styleDepth=0
                        }
                    }
                }
                require(styleDepth==0)
            }else if(r.media=="text/css"){
                val size=leaf(path).bytes
                val heap=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
                require(size<=heap/16){"Stylesheet exceeds current safe parsing memory"}
                val text=zip.getInputStream(zip.getEntry(path)).bufferedReader(Charsets.UTF_8).use{it.readText()}
                refs.addAll(css(text,path))
            }
            Scan(refs,ids)
        }
        fun closure(chapter:Chapter):Closure?{
            if(closureCache.containsKey(chapter.key))return closureCache[chapter.key]
            val result=try{
                require(byPath[chapter.path]==chapter)
                val actual=leaf(chapter.path);require(actual.sha==chapter.sha&&actual.bytes==chapter.bytes)
                val pending=ArrayDeque<String>();pending.add(chapter.path)
                val paths=linkedSetOf<String>();val keys=linkedSetOf<String>()
                while(pending.isNotEmpty()){
                    active(stop);val path=pending.removeFirst();if(!paths.add(path))continue
                    byPath[path]?.let{keys.add(it.key)}
                    for(ref in scan(path).refs){
                        val target=scan(ref.path)
                        if(ref.fragment!=null)require(ref.fragment in target.ids){"Unresolved authored link or resource anchor"}
                        if(ref.path !in paths)pending.add(ref.path)
                    }
                }
                Closure(paths,keys)
            }catch(e:InterruptedIOException){throw e}
             catch(e:Exception){active(stop);null}
            closureCache[chapter.key]=result
            return result
        }
        fun copy(path:String,out:ZipOutputStream,directory:File):Leaf{
            val proof=leaf(path);val entry=checkNotNull(zip.getEntry(path));require(NexusPhoneBudget.spendable(directory)>=proof.bytes)
            val d=MessageDigest.getInstance("SHA-256");val buffer=ByteArray(128*1024);var count=0L
            out.putNextEntry(ZipEntry(prefix+path).apply{time=0L;method=ZipEntry.STORED;size=proof.bytes;compressedSize=size;crc=proof.crc})
            zip.getInputStream(entry).use{input->while(true){
                active(stop);val n=input.read(buffer);if(n<0)break;require(n>0&&n<=proof.bytes-count)
                out.write(buffer,0,n);d.update(buffer,0,n);count+=n
            }}
            require(count==proof.bytes&&d.digest().joinToString(""){"%02x".format(it.toInt()and 255)}==proof.sha)
            out.closeEntry();return proof
        }
    }
    fun compose(context:Context,original:File,english:File,slots:List<Pair<Chapter,Chapter?>>,directory:File,
                identity:String,stop:()->Boolean,title:String):Composition?{
        require(identity.matches(Regex("[0-9a-f]{64}"))&&slots.isNotEmpty())
        val temp=File(directory,"archive-composition-"+identity+".epub.part")
        val target=File(directory,"archive-composition-"+identity+".epub")
        require(temp.canonicalFile.parentFile==directory.canonicalFile&&target.canonicalFile.parentFile==directory.canonicalFile)
        try{
            ZipFile(original).use{az->ZipFile(english).use{bz->
                val a=Source("original/",az,slots.map{it.first},stop)
                val b=Source("english/",bz,slots.mapNotNull{it.second},stop)
                val keyOrd=slots.mapIndexed{i,s->s.first.key to i}.toMap();require(keyOrd.size==slots.size)
                val useEnglish=BooleanArray(slots.size){i->slots[i].second?.let{b.closure(it)}!=null}
                // A link to a chapter in the same source forces that slot
                // to stay in that source. Resolve conflicts monotonically
                // by giving the complete original priority, not arbitrary
                // anchor rewriting between distinct translations.
                var changed=true
                while(changed){
                    active(stop);changed=false
                    for(i in slots.indices){
                        val choice=slots[i]
                        val source=if(useEnglish[i])b else a
                        val chapter=if(useEnglish[i])checkNotNull(choice.second)else choice.first
                        val closure=source.closure(chapter)?:return null
                        if(useEnglish[i]&&closure.chapters.any{k->!useEnglish[keyOrd.getValue(k)]}){
                            useEnglish[i]=false;changed=true
                        }else if(!useEnglish[i]){
                            for(k in closure.chapters){
                                val j=keyOrd.getValue(k)
                                if(useEnglish[j]){useEnglish[j]=false;changed=true}
                            }
                        }
                    }
                }
                if(useEnglish.none{it})return null
                val choices=slots.mapIndexed{i,row->
                    val source=if(useEnglish[i])b else a
                    val chapter=if(useEnglish[i])checkNotNull(row.second)else row.first
                    Triple(source,chapter,checkNotNull(source.closure(chapter)))
                }
                val resources=linkedMapOf<String,Pair<Source,String>>()
                choices.forEach{(source,_,closure)->closure.paths.forEach{path->resources[source.prefix+path]=source to path}}
                val ids=resources.keys.mapIndexed{i,path->path to "item-"+(i+1)}.toMap()
                val emitted=linkedMapOf<String,Leaf>()
                fun writeStored(out:ZipOutputStream,name:String,body:ByteArray){
                    active(stop);require(NexusPhoneBudget.spendable(directory)>=body.size)
                    val crc=CRC32().apply{update(body)}.value
                    out.putNextEntry(ZipEntry(name).apply{time=0L;method=ZipEntry.STORED;size=body.size.toLong();compressedSize=size;this.crc=crc})
                    out.write(body);out.closeEntry()
                }
                fun markup(out:ZipOutputStream,name:String,block:(emit:(String)->Unit)->Unit){
                    active(stop);out.putNextEntry(ZipEntry(name).apply{time=0L})
                    block{value->active(stop);val bytes=value.toByteArray(Charsets.UTF_8)
                        require(NexusPhoneBudget.spendable(directory)>=bytes.size);out.write(bytes)}
                    out.closeEntry()
                }
                val direction=setOf(a.progression,b.progression).filter{it.isNotBlank()&&it!="default"}.distinct()
                if(direction.size>1)return null
                ZipOutputStream(temp.outputStream().buffered()).use{out->
                    writeStored(out,"mimetype","application/epub+zip".toByteArray(Charsets.US_ASCII))
                    writeStored(out,"META-INF/container.xml","""<?xml version="1.0" encoding="UTF-8"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="package.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray())
                    for((dest,sourcePath) in resources){
                        val (source,path)=sourcePath
                        emitted[dest]=source.copy(path,out,directory)
                    }
                    markup(out,"package.opf"){emit->
                        emit("""<?xml version="1.0" encoding="UTF-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="book-id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="book-id">urn:nexus:archive-composition:$identity</dc:identifier><dc:title>${escape(title)}</dc:title><dc:language>mul</dc:language><meta property="dcterms:modified">1980-01-01T00:00:00Z</meta></metadata><manifest><item id="combined-nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""")
                        for((dest,sourcePath) in resources){
                            val (source,path)=sourcePath;val r=source.resource(path)
                            val properties=r.properties.split(Regex("\\s+")).filter{it.isNotBlank()&&it !in setOf("nav","cover-image")}.joinToString(" ")
                            emit("<item id=\""+ids.getValue(dest)+"\" href=\""+escape(uri(dest))+"\" media-type=\""+escape(r.media)+"\""+
                                (if(properties.isBlank())""else " properties=\""+escape(properties)+"\"")+"/>")
                        }
                        emit("</manifest><spine"+(direction.singleOrNull()?.takeIf{it in setOf("ltr","rtl")}?.let{" page-progression-direction=\"$it\""}?:"")+">")
                        for((source,chapter) in choices){
                            val linear=source.linear(chapter.path)
                            emit("<itemref idref=\""+ids.getValue(source.prefix+chapter.path)+"\""+
                                (if(linear.isBlank())""else " linear=\""+linear+"\"")+"/>")
                        }
                        emit("</spine></package>")
                    }
                    markup(out,"nav.xhtml"){emit->
                        emit("""<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body><nav epub:type="toc" id="toc"><ol>""")
                        for((source,chapter) in choices)emit("<li><a href=\""+escape(uri(source.prefix+chapter.path))+"\">"+escape(chapter.title)+"</a></li>")
                        emit("</ol></nav></body></html>")
                    }
                }
                val buffer=ByteArray(128*1024)
                ZipFile(temp).use{zip->
                    require(zip.size()==emitted.size+4)
                    for((path,expected) in emitted){
                        val e=checkNotNull(zip.getEntry(path));require(e.size==expected.bytes&&e.crc==expected.crc)
                        val digest=MessageDigest.getInstance("SHA-256");var count=0L
                        zip.getInputStream(e).use{input->while(true){active(stop);val n=input.read(buffer);if(n<0)break
                            require(n>0&&n<=expected.bytes-count);digest.update(buffer,0,n);count+=n}}
                        require(count==expected.bytes&&digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)}==expected.sha)
                    }
                }
                BookArchive(context,Uri.fromFile(temp),true).use{reader->
                    require(reader.chapterCount()==choices.size)
                    for(i in choices.indices){
                        active(stop);val (source,chapter)=choices[i]
                        require(reader.chapterMember(i)==source.prefix+chapter.path&&reader.chapterBytes(i)==chapter.bytes)
                    }
                }
                active(stop);if(target.exists())require(target.delete());require(temp.renameTo(target))
                val proof=JSONObject().put("schema","nexus.epub-chapter-resource-closure/1")
                    .put("exactReaderReopened",true).put("independentSemanticEquivalence",false)
                    .put("orderedSlots",JSONArray(choices.map{(source,chapter,closure)->JSONObject().put("slot",chapter.key)
                        .put("source",if(source===b)"existing-english"else "original-translation")
                        .put("sourcePath",chapter.path).put("outputPath",source.prefix+chapter.path)
                        .put("sourceSha256",chapter.sha).put("sourceBytes",chapter.bytes)
                        .put("readingDependencies",JSONArray(closure.chapters.toList().sorted()))
                        .put("unmodifiedResourcePaths",JSONArray(closure.paths.map{source.prefix+it}))}))
                    .put("resourceReadback",JSONArray(emitted.map{(path,leaf)->JSONObject().put("path",path).put("sha256",leaf.sha).put("bytes",leaf.bytes)}))
                return Composition(target,proof)
            }}
        }catch(e:InterruptedIOException){throw e}
         catch(e:Exception){active(stop);return null}
         finally{temp.delete()}
    }
}
