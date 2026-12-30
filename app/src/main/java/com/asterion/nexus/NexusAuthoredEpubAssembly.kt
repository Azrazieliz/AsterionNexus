package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import java.io.*
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.zip.ZipEntry
import javax.xml.parsers.SAXParserFactory
import org.json.JSONObject
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

/** Ordinary autonomous novels use a complete disk-backed authored page
 * roster and the shared resumable ZIP64 writer. OPF/NAV are streamed metadata,
 * not reader text pages, so their total size is not a chapter-size limit.
 * A finished ZIP is independently reopened member by member before the
 * actual BookArchive reader and ordinary publication are allowed to run. */
internal object NexusAuthoredEpubAssembly {
    const val FORMAT="nexus.authored-epub-paged/1"
    private const val ROW=96L
    private val p=NexusCorpusProtocol
    private data class Row(val chapter:Int,val ordinal:Int,val offset:Long,val bytes:Long,
                           val encodedBytes:Long,val rawSha:String,val encodedSha:String){
        val path get()="EPUB/chapter-$chapter-$ordinal.xhtml"
        val part get()=NexusAuthoredBookEdition.Part(path,chapter,ordinal,rawSha)
    }
    private data class Member(val name:String,val file:File,val bytes:Long,val sha:String)
    data class Candidate(val file:File,val edition:NexusAuthoredBookEdition.Edition)
    private fun path(work:File,name:String)=File(work,name).also{
        require(work.canonicalFile==work&&it.canonicalFile==it&&!Files.isSymbolicLink(it.toPath()))
    }
    private fun marker(work:File,name:String)=AtomicFile(path(work,name))
    private fun hash(file:File,check:()->Unit):String{
        val digest=MessageDigest.getInstance("SHA-256");val block=ByteArray(65536)
        file.inputStream().use{input->while(true){check();val n=input.read(block);if(n<0)break;require(n>0);digest.update(block,0,n)}}
        return p.hex(digest.digest())
    }
    private fun sha(raw:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
    private fun unhex(value:String)=ByteArray(32){index->value.substring(index*2,index*2+2).toInt(16).toByte()}
    private fun markup(chapter:Int,ordinal:Int,raw:ByteArray):ByteArray{
        val literal=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(raw)).toString()
        val label="Chapter $chapter"+(if(ordinal>1)" (continued $ordinal)"else "")
        return p.utf8("<?xml version='1.0'?><html xmlns='http://www.w3.org/1999/xhtml'><head><title>"+label+
            "</title></head><body><h1>"+label+"</h1><div id='manuscript' style='white-space: pre-wrap'>"+
            NexusAuthoredBookEdition.xml(literal)+"</div></body></html>")
    }
    private class Ledger(val file:File,val count:Int,val digest:String){
        private fun read(input:RandomAccessFile):Row{
            val chapter=input.readInt();val ordinal=input.readInt();val offset=input.readLong();val bytes=input.readLong()
            val encoded=input.readLong();val a=ByteArray(32);val z=ByteArray(32);input.readFully(a);input.readFully(z)
            require(chapter>0&&ordinal>0&&offset>=0&&bytes>0&&encoded>0)
            return Row(chapter,ordinal,offset,bytes,encoded,p.hex(a),p.hex(z))
        }
        fun at(index:Int):Row{
            require(index in 0 until count)
            return RandomAccessFile(file,"r").use{input->input.seek(index.toLong()*ROW);read(input)}
        }
        fun each(check:()->Unit,accept:(Int,Row)->Unit){
            RandomAccessFile(file,"r").use{input->
                require(input.length()==count.toLong()*ROW)
                for(i in 0 until count){check();accept(i,read(input))}
                require(input.filePointer==input.length())
            }
        }
        fun parts():List<NexusAuthoredBookEdition.Part> = object:AbstractList<NexusAuthoredBookEdition.Part>(){
            override val size get()=count
            override fun get(index:Int)=at(index).part
        }
    }
    private fun roster(chapters:List<NexusAuthoredBookEdition.Chapter>,source:String,title:String,created:Long,capacity:Int):String{
        val h=MessageDigest.getInstance("SHA-256")
        h.update(p.utf8("$FORMAT:$source:$created:$capacity:${p.digest(title)}:\n"))
        for(c in chapters){
            require(c.offset>=0&&c.bytes>0&&p.sha.matches(c.sha))
            h.update(p.utf8("${c.offset}:${c.bytes}:${c.sha}\n"))
        }
        return p.hex(h.digest())
    }
    /** The catalogue is compact fixed-size rows on disk. Complete planning
     * is exact against all native section hashes and whole manuscript SHA.
     * Its signed roster survives repeated interrupted ZIP production. */
    private fun plan(work:File,manuscript:File,chapters:List<NexusAuthoredBookEdition.Chapter>,sourceSha:String,
                     revision:String,capacity:Int,check:()->Unit):Ledger{
        val file=path(work,"authored-pages.bin");val mark=marker(work,"authored-pages.signed")
        NexusPhoneReview.load(mark)?.let{row->
            require(row.getString("schema")==FORMAT&&row.getString("revision")==revision&&row.getString("source")==sourceSha)
            val count=row.getInt("parts");val digest=row.getString("sha")
            require(count>0&&NexusOriginalStore.matches(file,count.toLong()*ROW,digest){check()})
            return Ledger(file,count,digest)
        }
        val pending=path(work,"authored-pages.pending")
        var count=0
        val full=MessageDigest.getInstance("SHA-256")
        try{
            RandomAccessFile(pending,"rw").use{out->
                out.setLength(0)
                RandomAccessFile(manuscript,"r").use{input->
                    var position=0L
                    chapters.forEachIndexed{index,chapter->
                        check()
                        if(index>0){
                            input.seek(position);require(input.readUnsignedByte()==10&&input.readUnsignedByte()==10)
                            full.update(byteArrayOf(10,10));position+=2
                        }
                        require(chapter.offset==position&&chapter.bytes<=input.length()-position)
                        val end=Math.addExact(position,chapter.bytes);val h=MessageDigest.getInstance("SHA-256");var ordinal=0
                        while(position<end){
                            check()
                            var next=minOf(end,Math.addExact(position,(capacity-4096).toLong()/6))
                            while(next<end){input.seek(next);if(input.readUnsignedByte() and 0xc0!=0x80)break;next--}
                            require(next>position)
                            require(NexusJournalWire.admitLocal(next-position,8))
                            val raw=ByteArray(Math.toIntExact(next-position));input.seek(position);input.readFully(raw)
                            full.update(raw);h.update(raw);ordinal=Math.addExact(ordinal,1)
                            val encoded=markup(index+1,ordinal,raw);require(encoded.size<=capacity)
                            require(NexusPhoneBudget.spendable(work)>=ROW)
                            out.writeInt(index+1);out.writeInt(ordinal);out.writeLong(position);out.writeLong(raw.size.toLong())
                            out.writeLong(encoded.size.toLong());out.write(unhex(sha(raw)));out.write(unhex(sha(encoded)))
                            count=Math.addExact(count,1);position=next
                        }
                        require(p.hex(h.digest())==chapter.sha){"Authored section changed"}
                    }
                    require(position==input.length()&&p.hex(full.digest())==sourceSha){"Complete manuscript changed"}
                }
                require(out.length()==count.toLong()*ROW&&count>0)
                check();out.fd.sync()
            }
            val digest=hash(pending,check)
            Files.move(pending.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            NexusPhoneReview.save(mark,JSONObject().put("schema",FORMAT).put("revision",revision).put("source",sourceSha)
                .put("parts",count).put("sha",digest))
            return Ledger(file,count,digest)
        }finally{pending.delete()}
    }
    private fun metadata(work:File,ledger:Ledger,title:String,sourceSha:String,created:Long,check:()->Unit):List<Member>{
        val mark=marker(work,"authored-metadata.signed")
        val specs=listOf("META-INF/container.xml","EPUB/nav.xhtml","EPUB/book.opf")
        val files=listOf("authored-container.xml","authored-nav.xhtml","authored-book.opf").map{path(work,it)}
        val previous=NexusPhoneReview.load(mark)
        previous?.let{row->
            require(row.getString("schema")==FORMAT&&row.getString("ledger")==ledger.digest)
            val members=row.getJSONArray("members");require(members.length()==specs.size)
            val retained=List(specs.size){i->val pin=members.getJSONObject(i);require(pin.getString("name")==specs[i])
                Member(specs[i],files[i],pin.getLong("bytes"),pin.getString("sha"))}
            if(retained.all{NexusOriginalStore.matches(it.file,it.bytes,it.sha){check()}})return retained
        }
        fun write(i:Int,body:(Writer)->Unit):Member{
            val pending=File.createTempFile("authored-metadata-",null,work)
            try{
                FileOutputStream(pending).use{raw->
                    val stream=object:FilterOutputStream(raw){
                        override fun write(b:ByteArray,off:Int,len:Int){
                            check();require(NexusPhoneBudget.spendable(work)>=len);raw.write(b,off,len)
                        }
                        override fun write(v:Int){check();require(NexusPhoneBudget.spendable(work)>0);raw.write(v)}
                    }
                    val writer=BufferedWriter(OutputStreamWriter(stream,Charsets.UTF_8))
                    body(writer);writer.flush();raw.fd.sync()
                }
                val digest=hash(pending,check);val size=pending.length();require(size>0)
                Files.move(pending.toPath(),files[i].toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
                return Member(specs[i],files[i],size,digest)
            }finally{pending.delete()}
        }
        val container=write(0){it.write("<?xml version='1.0'?><container xmlns='urn:oasis:names:tc:opendocument:xmlns:container' version='1.0'><rootfiles><rootfile full-path='EPUB/book.opf' media-type='application/oebps-package+xml'/></rootfiles></container>")}
        val nav=write(1){out->
            out.write("<?xml version='1.0'?><html xmlns='http://www.w3.org/1999/xhtml' xmlns:epub='http://www.idpf.org/2007/ops'><head><title>Contents</title></head><body><nav epub:type='toc'><ol>")
            ledger.each(check){_,part->
                val label="Chapter ${part.chapter}"+(if(part.ordinal>1)" (continued ${part.ordinal})"else "")
                out.write("<li><a href='${part.path.substringAfter('/')}'>$label</a></li>")
            }
            out.write("</ol></nav></body></html>")
        }
        val opf=write(2){out->
            val stamp=Instant.ofEpochMilli(created).truncatedTo(ChronoUnit.SECONDS).toString()
            out.write("<?xml version='1.0'?><package xmlns='http://www.idpf.org/2007/opf' version='3.0' unique-identifier='id'><metadata xmlns:dc='http://purl.org/dc/elements/1.1/'><dc:identifier id='id'>urn:sha256:$sourceSha</dc:identifier><dc:title>")
            out.write(NexusAuthoredBookEdition.xml(title));out.write("</dc:title><dc:language>und</dc:language><meta property='dcterms:modified'>$stamp</meta></metadata><manifest><item id='nav' href='nav.xhtml' properties='nav' media-type='application/xhtml+xml'/>")
            ledger.each(check){i,part->out.write("<item id='p$i' href='${part.path.substringAfter('/')}' media-type='application/xhtml+xml'/>")}
            out.write("</manifest><spine>")
            ledger.each(check){i,_->out.write("<itemref idref='p$i'/>")}
            out.write("</spine></package>")
        }
        val result=listOf(container,nav,opf)
        val row=JSONObject().put("schema",FORMAT).put("ledger",ledger.digest).put("members",org.json.JSONArray(result.map{
            JSONObject().put("name",it.name).put("bytes",it.bytes).put("sha",it.sha)
        }))
        if(previous!=null)require(p.same(previous,row))else NexusPhoneReview.save(mark,row)
        return result
    }
    private fun provePage(input:InputStream,expected:String,check:()->Unit){
        val factory=SAXParserFactory.newInstance().apply{
            isNamespaceAware=true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl",true)
            setFeature("http://xml.org/sax/features/external-general-entities",false)
            setFeature("http://xml.org/sax/features/external-parameter-entities",false)
        }
        val digest=MessageDigest.getInstance("SHA-256");var inside=false;var found=false;var carry=""
        factory.newSAXParser().parse(object:FilterInputStream(input){override fun close(){}},object:DefaultHandler(){
            override fun startElement(uri:String?,local:String?,qName:String?,attrs:Attributes){
                check()
                if(attrs.getValue("id")=="manuscript"){require(!found&&local=="div");inside=true;found=true}
                else require(!inside){"Unexpected nested markup in authored literal"}
            }
            override fun characters(ch:CharArray,start:Int,length:Int){
                check();if(!inside)return
                val text=carry+String(ch,start,length)
                val cut=if(text.lastOrNull()?.isHighSurrogate()==true)text.length-1 else text.length
                val actual=text.substring(0,cut);carry=text.substring(cut)
                val raw=p.utf8(actual);require(raw.toString(Charsets.UTF_8)==actual);digest.update(raw)
            }
            override fun endElement(uri:String?,local:String?,qName:String?){
                if(inside){require(local=="div"&&carry.isEmpty());inside=false}
            }
        })
        // The checked archive input must actually observe EOF to issue its
        // expected markup SHA, extent and CRC proof.
        val block=ByteArray(65536);while(input.read(block)!=-1)check()
        require(found&&!inside&&carry.isEmpty()&&p.hex(digest.digest())==expected){"Reading edition differs from original manuscript"}
    }

    fun build(c:Context,manuscript:File,work:File,stage:File,chapters:List<NexusAuthoredBookEdition.Chapter>,
              title:String,sourceSha:String,created:Long,capacity:Int,stop:()->Boolean,check:()->Unit):Candidate{
        require(chapters.isNotEmpty()&&capacity>8192&&p.sha.matches(sourceSha)&&work.canonicalFile==work&&
            (work.mkdirs()||work.isDirectory)&&stage.canonicalFile==stage)
        val revision=roster(chapters,sourceSha,title,created,capacity)
        val ledger=plan(work,manuscript,chapters,sourceSha,revision,capacity,check)
        val members=metadata(work,ledger,title,sourceSha,created,check)
        val mime=p.utf8("application/epub+zip");val mimeSha=sha(mime)
        val count=Math.addExact(ledger.count,4)
        val planRevision=p.digest("$revision:${ledger.digest}:${members.joinToString(":"){it.sha}}")
        // A pre-journal legacy crash may have left an unsealed temporary
        // ZIP at the old path. Only a moved generated assembly with its
        // corresponding exact journal can use that path on restart. Never
        // erase a signed visible/Library artifact; this is private staging.
        if(stage.exists()&&(!path(work,"generated-zip-assembly.json").isFile||path(work,"generated.edition.assembling").exists())){
            require(stage.isFile&&!Files.isSymbolicLink(stage.toPath())&&stage.delete())
        }
        val candidate=if(stage.isFile)stage else NexusEpubZipWriter(work,sourceSha,planRevision,count,count,stop,generated=true).use{writer->
            RandomAccessFile(manuscript,"r").use{source->
                while(writer.cursor<count){
                    check();val i=writer.cursor
                    when{
                        i==0->writer.generated(i,"mimetype",mime.size.toLong(),mimeSha){it.write(mime)}
                        i==1||i>=ledger.count+2->{
                            val member=members[if(i==1)0 else i-ledger.count-1]
                            writer.generated(i,member.name,member.bytes,member.sha){out->
                                member.file.inputStream().use{input->
                                    val block=ByteArray(65536)
                                    while(true){check();val n=input.read(block);if(n<0)break;out.write(block,0,n)}
                                }
                            }
                        }
                        else->{
                            val row=ledger.at(i-2)
                            require(NexusJournalWire.admitLocal(row.bytes,8)&&NexusJournalWire.admitLocal(row.encodedBytes,4))
                            val raw=ByteArray(Math.toIntExact(row.bytes));source.seek(row.offset);source.readFully(raw)
                            require(sha(raw)==row.rawSha)
                            val encoded=markup(row.chapter,row.ordinal,raw)
                            require(encoded.size.toLong()==row.encodedBytes&&sha(encoded)==row.encodedSha)
                            writer.generated(i,row.path,row.encodedBytes,row.encodedSha){it.write(encoded)}
                        }
                    }
                }
                writer.finish()
            }
            writer.generatedProofs().use{proof->
                proof.member(0,"mimetype",mime.size.toLong(),mimeSha)
                proof.member(1,members[0].name,members[0].bytes,members[0].sha)
                ledger.each(check){i,row->proof.member(i+2,row.path,row.encodedBytes,row.encodedSha)}
                proof.member(count-2,members[1].name,members[1].bytes,members[1].sha)
                proof.member(count-1,members[2].name,members[2].bytes,members[2].sha)
                proof.finish()
            }
            writer.file
        }
        // Paged central-directory roster: no ZipFile-sized in-memory entry
        // list, and every physical output member is checked against its
        // exact independent source/metadata SHA through EOF.
        NexusZipExtraction.openPaged(c,candidate){stop()}.use{session->
            require(session.roster.fileCount()==count)
            val block=ByteArray(65536)
            fun checkMember(i:Int,name:String,bytes:Long,sha:String,page:Row?=null){
                check();val entry=session.roster.file(i)
                require(entry.originalPath()==name&&entry.length()==bytes&&entry.method()==ZipEntry.STORED)
                session.openProven(entry,sha){stop()}.use{input->
                    if(page!=null)provePage(input,page.rawSha,check)else while(input.read(block)!=-1)check()
                }
            }
            checkMember(0,"mimetype",mime.size.toLong(),mimeSha)
            checkMember(1,members[0].name,members[0].bytes,members[0].sha)
            ledger.each(check){i,row->checkMember(i+2,row.path,row.encodedBytes,row.encodedSha,row)}
            checkMember(count-2,members[1].name,members[1].bytes,members[1].sha)
            checkMember(count-1,members[2].name,members[2].bytes,members[2].sha)
        }
        return Candidate(candidate,NexusAuthoredBookEdition.Edition(hash(candidate,check),candidate.length(),ledger.parts()))
    }
}
