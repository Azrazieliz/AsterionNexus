package com.asterion.nexus

import java.io.*
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.zip.*
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

/** Reader edition of an exact authored manuscript. The native sections,
 * including their ordering and hashes, are authoritative. No translation or
 * editorial approval is inferred. Page segmentation follows the existing
 * reader's member capacity rather than limiting the complete manuscript. */
internal object NexusAuthoredBookEdition {
    data class Chapter(val offset:Long,val bytes:Long,val sha:String)
    data class Part(val path:String,val chapter:Int,val ordinal:Int,val sha:String)
    data class Edition(val sha:String,val bytes:Long,val parts:List<Part>)
    private fun hex(hash:ByteArray)=hash.joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
    private fun hash(raw:ByteArray)=hex(MessageDigest.getInstance("SHA-256").digest(raw))
    internal fun xml(text:String)=buildString{
        text.codePoints().forEachOrdered{cp->
            when(cp){
                38->append("&amp;");60->append("&lt;");62->append("&gt;");34->append("&quot;");39->append("&apos;")
                13->append("&#13;")
                else->{require(cp==9||cp==10||cp in 0x20..0xd7ff||cp in 0xe000..0xfffd||cp in 0x10000..0x10ffff){"Invalid manuscript XML character"};appendCodePoint(cp)}
            }
        }
    }
    fun build(manuscript:File,output:File,chapters:List<Chapter>,title:String,sourceSha:String,created:Long,
              memberCapacity:Int,space:()->Long,check:()->Unit):Edition{
        require(chapters.isNotEmpty()&&memberCapacity>8192&&sourceSha.matches(Regex("[0-9a-f]{64}")))
        val parts=mutableListOf<Part>()
        val packageId="urn:sha256:"+sourceSha
        val digest=MessageDigest.getInstance("SHA-256")
        fun valid(raw:ByteArray)=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(raw)).toString()
        try {
            RandomAccessFile(manuscript,"r").use{source->
                var position=0L
                ZipOutputStream(BufferedOutputStream(FileOutputStream(output))).use{zip->
                    fun put(path:String,text:String,stored:Boolean=false){
                        check();val bytes=text.toByteArray(Charsets.UTF_8)
                        require(bytes.size<=memberCapacity&&space()>=bytes.size.toLong()){"Reader member or working storage unavailable"}
                        zip.putNextEntry(ZipEntry(path).apply{
                            time=0L
                            if(stored){method=ZipEntry.STORED;size=bytes.size.toLong();crc=CRC32().apply{update(bytes)}.value}
                        })
                        zip.write(bytes);zip.closeEntry()
                    }
                    put("mimetype","application/epub+zip",true)
                    put("META-INF/container.xml","<?xml version='1.0'?><container xmlns='urn:oasis:names:tc:opendocument:xmlns:container' version='1.0'><rootfiles><rootfile full-path='EPUB/book.opf' media-type='application/oebps-package+xml'/></rootfiles></container>")
                    chapters.forEachIndexed{index,chapter->
                        check()
                        if(index>0){source.seek(position);require(source.readUnsignedByte()==10&&source.readUnsignedByte()==10);digest.update(byteArrayOf(10,10));position+=2}
                        require(chapter.offset==position&&chapter.bytes>0&&chapter.bytes<=source.length()-position)
                        val end=Math.addExact(position,chapter.bytes)
                        val chapterHash=MessageDigest.getInstance("SHA-256");var ordinal=0
                        while(position<end){
                            check()
                            // XML escaping can expand an ASCII byte to six
                            // bytes. Keep each page below the actual reader cap.
                            var next=minOf(end,position+(memberCapacity-4096)/6)
                            while(next<end){source.seek(next);if(source.readUnsignedByte() and 0xc0!=0x80)break;next--}
                            require(next>position)
                            val raw=ByteArray(Math.toIntExact(next-position));source.seek(position);source.readFully(raw)
                            digest.update(raw);chapterHash.update(raw)
                            val literal=valid(raw);ordinal++
                            val member="EPUB/chapter-"+(index+1)+"-"+ordinal+".xhtml"
                            val label="Chapter "+(index+1)+(if(ordinal>1)" (continued "+ordinal+")"else "")
                            put(member,"<?xml version='1.0'?><html xmlns='http://www.w3.org/1999/xhtml'><head><title>"+label+"</title></head><body><h1>"+label+"</h1><div id='manuscript' style='white-space: pre-wrap'>"+xml(literal)+"</div></body></html>")
                            parts.add(Part(member,index+1,ordinal,hash(raw)));position=next
                        }
                        require(hex(chapterHash.digest())==chapter.sha){"Authored section changed"}
                    }
                    require(position==source.length()&&hex(digest.digest())==sourceSha){"Complete manuscript changed"}
                    val manifest=parts.mapIndexed{i,part->"<item id='p"+i+"' href='"+part.path.substringAfter('/')+"' media-type='application/xhtml+xml'/>"}.joinToString("")
                    val spine=parts.indices.joinToString(""){"<itemref idref='p"+it+"'/>"}
                    val links=parts.joinToString(""){"<li><a href='"+it.path.substringAfter('/')+"'>Chapter "+it.chapter+(if(it.ordinal>1)" (continued "+it.ordinal+")"else "")+"</a></li>"}
                    put("EPUB/nav.xhtml","<?xml version='1.0'?><html xmlns='http://www.w3.org/1999/xhtml' xmlns:epub='http://www.idpf.org/2007/ops'><head><title>Contents</title></head><body><nav epub:type='toc'><ol>"+links+"</ol></nav></body></html>")
                    val stamp=Instant.ofEpochMilli(created).truncatedTo(ChronoUnit.SECONDS).toString()
                    // Creative language is independent of the app interface.
                    // The source does not claim an independent language assessment.
                    put("EPUB/book.opf","<?xml version='1.0'?><package xmlns='http://www.idpf.org/2007/opf' version='3.0' unique-identifier='id'><metadata xmlns:dc='http://purl.org/dc/elements/1.1/'><dc:identifier id='id'>"+packageId+"</dc:identifier><dc:title>"+xml(title)+"</dc:title><dc:language>und</dc:language><meta property='dcterms:modified'>"+stamp+"</meta></metadata><manifest><item id='nav' href='nav.xhtml' properties='nav' media-type='application/xhtml+xml'/>"+manifest+"</manifest><spine>"+spine+"</spine></package>")
                }
            }
            // Reopen the actual bytes and independently compare decoded text
            // against every verified native source range; do not infer success
            // from the existence of an archive or its central directory.
            verify(output,parts,memberCapacity,check)
            val archiveHash=MessageDigest.getInstance("SHA-256")
            output.inputStream().use{input->val block=ByteArray(65536);while(true){check();val n=input.read(block);if(n<0)break;archiveHash.update(block,0,n)}}
            return Edition(hex(archiveHash.digest()),output.length(),parts)
        }catch(e:Throwable){output.delete();throw e}
    }
    internal fun verify(file:File,parts:List<Part>,capacity:Int,check:()->Unit){
        val factory=SAXParserFactory.newInstance().apply{
            isNamespaceAware=true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl",true)
            setFeature("http://xml.org/sax/features/external-general-entities",false)
            setFeature("http://xml.org/sax/features/external-parameter-entities",false)
        }
        ZipFile(file).use{zip->
            require(zip.entries().nextElement().name=="mimetype"&&zip.getEntry("mimetype").method==ZipEntry.STORED)
            require(zip.getInputStream(zip.getEntry("mimetype")).bufferedReader().use{it.readText()}=="application/epub+zip")
            require(zip.size()==parts.size+4)
            for(part in parts){
                check();val entry=checkNotNull(zip.getEntry(part.path));require(entry.size in 1..capacity.toLong())
                val text=StringBuilder();var inside=false;var found=false
                zip.getInputStream(entry).use{input->factory.newSAXParser().parse(input,object:DefaultHandler(){
                    override fun startElement(uri:String?,local:String?,qName:String?,attrs:Attributes){
                        if(attrs.getValue("id")=="manuscript"){require(!found&&local=="div");inside=true;found=true}
                        else require(!inside){"Unexpected nested markup in authored literal"}
                    }
                    override fun characters(ch:CharArray,start:Int,length:Int){check();if(inside)text.append(ch,start,length)}
                    override fun endElement(uri:String?,local:String?,qName:String?){if(inside){require(local=="div");inside=false}}
                })}
                require(found&&!inside&&hash(text.toString().toByteArray(Charsets.UTF_8))==part.sha){"Reading edition differs from original text"}
            }
        }
    }
}
