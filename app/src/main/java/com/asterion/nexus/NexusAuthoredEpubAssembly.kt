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
    data class FileStamp(val device:Long,val inode:Long,val bytes:Long,val modified:Long,val changed:Long,val modifiedNs:Long,val changedNs:Long)
    data class Candidate(val file:File,val edition:NexusAuthoredBookEdition.Edition,val revision:String?=null,val stamp:FileStamp?=null,
                         val measurement:NexusPrivateResumableHash.Measurement?=null)
    fun archiveScope(sourceSha:String,revision:String)="$FORMAT:$sourceSha:$revision"
    fun measureArchive(file:File,work:File,scope:String,stop:()->Boolean)=
        NexusPrivateResumableHash.measure(file,path(work,"authored-archive.sha.json"),scope,stop)
    private fun stamp(file:File):FileStamp{
        require(file.isFile&&file.canonicalFile==file&&!Files.isSymbolicLink(file.toPath()))
        val s=android.system.Os.lstat(file.path);require(s.st_nlink.toLong()==1L)
        return FileStamp(s.st_dev,s.st_ino,s.st_size,s.st_mtime,s.st_ctime,s.st_mtim.tv_nsec,s.st_ctim.tv_nsec)
    }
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
    private fun snapshot(digest:MessageDigest,file:File,bytes:Long,check:()->Unit):String{
        val copy=runCatching{digest.clone() as MessageDigest}.getOrNull()
        if(copy!=null)return p.hex(copy.digest())
        val fallback=MessageDigest.getInstance("SHA-256");val block=ByteArray(65536)
        RandomAccessFile(file,"r").use{input->
            var left=bytes
            while(left>0){check();val n=minOf(left,block.size.toLong()).toInt();input.readFully(block,0,n)
                fallback.update(block,0,n);left-=n}
        }
        return p.hex(fallback.digest())
    }
    /** A signed exact page-planning frontier survives interruption within
     * a chapter, including the already computed markup hashes. Reopening
     * authenticates the compact roster and exact source prefix, not another
     * expensive XML escape/encoding pass over completed pages. */
    private fun plan(work:File,manuscript:File,chapters:List<NexusAuthoredBookEdition.Chapter>,sourceSha:String,
                     revision:String,capacity:Int,check:()->Unit):Ledger{
        val file=path(work,"authored-pages.bin");val mark=marker(work,"authored-pages.signed")
        val progress=marker(work,"authored-pages.progress")
        NexusPhoneReview.load(mark)?.let{row->
            require(row.getString("schema")==FORMAT&&row.getString("revision")==revision&&row.getString("source")==sourceSha)
            val count=row.getInt("parts");val digest=row.getString("sha")
            require(count>0&&NexusOriginalStore.matches(file,count.toLong()*ROW,digest){check()})
            progress.delete();return Ledger(file,count,digest)
        }
        val retained=NexusPhoneReview.load(progress)
        val before=stamp(manuscript)
        val full=MessageDigest.getInstance("SHA-256");val ledgerHash=MessageDigest.getInstance("SHA-256")
        var chapterHash=MessageDigest.getInstance("SHA-256")
        var count=0;var chapterIndex=0;var ordinal=0;var position=0L;var lastCheckpoint=0L
        if(file.exists())require(file.isFile&&android.system.Os.lstat(file.path).st_nlink.toLong()==1L)
        RandomAccessFile(file,"rw").use{out->
            RandomAccessFile(manuscript,"r").use{input->
                if(retained==null){out.setLength(0);out.fd.sync()}
                else{
                    require(retained.getString("schema")=="nexus.authored-page-plan-progress/1"&&retained.getString("revision")==revision&&
                        retained.getString("source")==sourceSha&&retained.getLong("sourceBytes")==before.bytes)
                    count=retained.getInt("parts");chapterIndex=retained.getInt("chapter");ordinal=retained.getInt("ordinal")
                    position=retained.getLong("position");lastCheckpoint=position
                    val ledgerBytes=Math.multiplyExact(count.toLong(),ROW)
                    require(count>0&&chapterIndex in 0..chapters.size&&ordinal>=0&&position in 1..input.length()&&out.length()>=ledgerBytes)
                    require(if(chapterIndex==chapters.size)ordinal==0 else
                        ordinal==0||position>chapters[chapterIndex].offset&&position<Math.addExact(chapters[chapterIndex].offset,chapters[chapterIndex].bytes))
                    // An uncommitted row tail is derived scratch only.
                    out.setLength(ledgerBytes);out.seek(0)
                    val block=ByteArray(65536)
                    var left=ledgerBytes
                    while(left>0){check();val n=minOf(left,block.size.toLong()).toInt();out.readFully(block,0,n);ledgerHash.update(block,0,n);left-=n}
                    val proof=retained.getString("ledgerSha")
                    require(snapshot(ledgerHash,file,ledgerBytes,check)==proof)
                    var expectedChapter=0;var expectedOrdinal=0;var expectedPosition=0L
                    Ledger(file,count,proof).each(check){_,row->
                        require(expectedChapter<chapters.size)
                        val chapter=chapters[expectedChapter]
                        if(expectedOrdinal==0){
                            if(expectedChapter>0)expectedPosition=Math.addExact(expectedPosition,2)
                            require(chapter.offset==expectedPosition)
                        }
                        require(row.chapter==expectedChapter+1&&row.ordinal==expectedOrdinal+1&&row.offset==expectedPosition&&
                            row.bytes<=Math.addExact(chapter.offset,chapter.bytes)-expectedPosition&&row.encodedBytes<=capacity)
                        expectedPosition=Math.addExact(expectedPosition,row.bytes);expectedOrdinal++
                        if(expectedPosition==Math.addExact(chapter.offset,chapter.bytes)){expectedChapter++;expectedOrdinal=0}
                    }
                    require(expectedChapter==chapterIndex&&expectedOrdinal==ordinal&&expectedPosition==position){"The retained page roster does not match its signed frontier."}
                    // Reconstruct complete/pending source hash state in one
                    // bounded physical pass. The signed earlier markup proof
                    // is reauthenticated above, never recomputed.
                    input.seek(0);var at=0L
                    val partialStart=if(ordinal>0)chapters[chapterIndex].offset else position
                    while(at<position){
                        check();val n=minOf(block.size.toLong(),position-at).toInt();input.readFully(block,0,n);full.update(block,0,n)
                        if(at+n>partialStart){val start=maxOf(0L,partialStart-at).toInt();chapterHash.update(block,start,n-start)}
                        at+=n
                    }
                    require(snapshot(full,manuscript,position,check)==retained.getString("sourcePrefixSha")&&stamp(manuscript)==before)
                }
                out.seek(out.length())
                fun saveProgress(){
                    check();require(stamp(manuscript)==before&&out.filePointer==count.toLong()*ROW);out.fd.sync()
                    NexusPhoneReview.save(progress,JSONObject().put("schema","nexus.authored-page-plan-progress/1")
                        .put("revision",revision).put("source",sourceSha).put("sourceBytes",before.bytes)
                        .put("parts",count).put("chapter",chapterIndex).put("ordinal",ordinal).put("position",position)
                        .put("ledgerSha",snapshot(ledgerHash,file,out.filePointer,check))
                        .put("sourcePrefixSha",snapshot(full,manuscript,position,check)))
                    lastCheckpoint=position
                }
                while(chapterIndex<chapters.size){
                    check();val chapter=chapters[chapterIndex]
                    if(ordinal==0){
                        if(chapterIndex>0){
                            input.seek(position);require(input.readUnsignedByte()==10&&input.readUnsignedByte()==10)
                            full.update(byteArrayOf(10,10));position+=2
                        }
                        require(chapter.offset==position&&chapter.bytes<=input.length()-position)
                    }
                    val end=Math.addExact(chapter.offset,chapter.bytes)
                    while(position<end){
                        check()
                        var next=minOf(end,Math.addExact(position,(capacity-4096).toLong()/6))
                        while(next<end){input.seek(next);if(input.readUnsignedByte() and 0xc0!=0x80)break;next--}
                        require(next>position&&NexusJournalWire.admitLocal(next-position,8))
                        val raw=ByteArray(Math.toIntExact(next-position));input.seek(position);input.readFully(raw)
                        full.update(raw);chapterHash.update(raw);ordinal=Math.addExact(ordinal,1)
                        val encoded=markup(chapterIndex+1,ordinal,raw);require(encoded.size<=capacity)
                        require(NexusPhoneBudget.spendable(work)>=ROW)
                        val record=java.nio.ByteBuffer.allocate(ROW.toInt()).putInt(chapterIndex+1).putInt(ordinal)
                            .putLong(position).putLong(raw.size.toLong()).putLong(encoded.size.toLong())
                            .put(unhex(sha(raw))).put(unhex(sha(encoded))).array()
                        out.write(record);ledgerHash.update(record);count=Math.addExact(count,1);position=next
                        if(position<end&&position-lastCheckpoint>=8L*1024*1024)saveProgress()
                    }
                    require(p.hex(chapterHash.digest())==chapter.sha){"Authored section changed"}
                    chapterIndex++;ordinal=0;chapterHash=MessageDigest.getInstance("SHA-256");saveProgress()
                }
                require(position==input.length()&&p.hex(full.digest())==sourceSha&&stamp(manuscript)==before){"Complete manuscript changed"}
            }
            require(out.length()==count.toLong()*ROW&&count>0);check();out.fd.sync()
        }
        val digest=p.hex(ledgerHash.digest())
        NexusPhoneReview.save(mark,JSONObject().put("schema",FORMAT).put("revision",revision).put("source",sourceSha)
            .put("parts",count).put("sha",digest))
        progress.delete();return Ledger(file,count,digest)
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
        val metadataBasis=p.digest("${ledger.digest}:$sourceSha:$created:${p.digest(title)}")
        fun write(i:Int,body:(Writer)->Unit):Member{
            val individual=marker(work,"authored-metadata-$i.signed")
            val old=NexusPhoneReview.load(individual)
            old?.let{row->
                require(row.getString("schema")=="nexus.authored-metadata-member/1"&&row.getString("basis")==metadataBasis&&
                    row.getInt("ordinal")==i&&row.getString("name")==specs[i])
                val retained=Member(specs[i],files[i],row.getLong("bytes"),row.getString("sha"))
                if(NexusOriginalStore.matches(retained.file,retained.bytes,retained.sha){check()})return retained
            }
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
                val proof=JSONObject().put("schema","nexus.authored-metadata-member/1").put("basis",metadataBasis)
                    .put("ordinal",i).put("name",specs[i]).put("bytes",size).put("sha",digest)
                if(old!=null)require(p.same(old,proof))
                Files.move(pending.toPath(),files[i].toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
                if(old==null)NexusPhoneReview.save(individual,proof)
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
        // Verify the exact whole archive once per reopening to bind old
        // independent evidence to unchanged physical bytes. The saved
        // per-member frontier does not skip an unchecked or altered member.
        // Same exact app-private file and plan get a durable FIPS SHA-256
        // block frontier. A long verification can resume in a later worker
        // window, and only a completed actual SHA may bind readback evidence.
        val measured=measureArchive(candidate,work,archiveScope(sourceSha,planRevision),stop)
        check();val archiveSha=measured.requireCurrent();val captured=stamp(candidate)
        require(captured.bytes==measured.bytes&&measured.current())
        val readback=marker(work,"authored-archive-readback.signed")
        val prior=NexusPhoneReview.load(readback)
        var checked=0
        if(prior!=null){
            require(prior.getString("schema")=="nexus.authored-archive-readback/1"&&
                prior.getString("revision")==planRevision&&prior.getString("archive")==archiveSha&&
                prior.getLong("bytes")==captured.bytes&&prior.getInt("members")==count)
            checked=prior.getInt("next");require(checked in 1..count)
        }
        if(checked<count)NexusZipExtraction.openPaged(c,candidate){stop()}.use{session->
            require(session.roster.fileCount()==count&&stamp(candidate)==captured)
            val block=ByteArray(65536);var since=0;var sinceBytes=0L
            fun retain(){
                check();require(stamp(candidate)==captured)
                NexusPhoneReview.save(readback,JSONObject().put("schema","nexus.authored-archive-readback/1")
                    .put("revision",planRevision).put("archive",archiveSha).put("bytes",captured.bytes)
                    .put("members",count).put("next",checked))
                since=0;sinceBytes=0
            }
            fun checkMember(i:Int,name:String,bytes:Long,sha:String,page:Row?=null){
                check();require(i==checked&&stamp(candidate)==captured)
                val entry=session.roster.file(i)
                require(entry.originalPath()==name&&entry.length()==bytes&&entry.method()==ZipEntry.STORED)
                session.openProven(entry,sha){stop()}.use{input->
                    if(page!=null)provePage(input,page.rawSha,check)else while(input.read(block)!=-1)check()
                }
                require(stamp(candidate)==captured)
                checked++;since++;sinceBytes=Math.addExact(sinceBytes,bytes)
                if(since>=32||sinceBytes>=8L*1024*1024||checked==count)retain()
            }
            while(checked<count){
                val i=checked
                when{
                    i==0->checkMember(i,"mimetype",mime.size.toLong(),mimeSha)
                    i==1||i>=ledger.count+2->{
                        val member=members[if(i==1)0 else i-ledger.count-1]
                        checkMember(i,member.name,member.bytes,member.sha)
                    }
                    else->{
                        val row=ledger.at(i-2)
                        checkMember(i,row.path,row.encodedBytes,row.encodedSha,row)
                    }
                }
            }
        }
        require(checked==count&&stamp(candidate)==captured)
        return Candidate(candidate,NexusAuthoredBookEdition.Edition(archiveSha,captured.bytes,ledger.parts()),planRevision,captured,measured)
    }
    /** Ordinary-reader qualification is a distinct signed frontier over
     * the same complete archive already independently checked through EOF.
     * A reopened exact archive need not reopen every previously observed
     * chapter; a different archive can never inherit their evidence. */
    fun verifyReader(c:Context,work:File,candidate:Candidate,check:()->Unit){
        val edition=candidate.edition;val revision=checkNotNull(candidate.revision);val captured=checkNotNull(candidate.stamp)
        require(stamp(candidate.file)==captured&&edition.bytes==captured.bytes&&
            checkNotNull(candidate.measurement).requireCurrent()==edition.sha)
        val archive=checkNotNull(NexusPhoneReview.load(marker(work,"authored-archive-readback.signed")))
        val memberCount=Math.addExact(edition.parts.size,4)
        require(archive.getString("schema")=="nexus.authored-archive-readback/1"&&archive.getString("revision")==revision&&
            archive.getString("archive")==edition.sha&&archive.getLong("bytes")==edition.bytes&&
            archive.getInt("members")==memberCount&&archive.getInt("next")==memberCount)
        val mark=marker(work,"authored-reader-readback.signed")
        val prior=NexusPhoneReview.load(mark)
        var next=0
        if(prior!=null){
            require(prior.getString("schema")=="nexus.authored-reader-readback/1"&&prior.getString("revision")==revision&&
                prior.getString("archive")==edition.sha&&prior.getLong("bytes")==edition.bytes&&
                prior.getInt("parts")==edition.parts.size)
            next=prior.getInt("next");require(next in 1..edition.parts.size)
        }
        if(next==edition.parts.size)return
        com.openlocal.office.core.BookArchive(c,android.net.Uri.fromFile(candidate.file),true,null,
            com.openlocal.office.core.BookArchive.DescriptorSource{android.os.ParcelFileDescriptor.open(candidate.file,android.os.ParcelFileDescriptor.MODE_READ_ONLY)}).use{book->
            require(book.chapterCount()==edition.parts.size&&stamp(candidate.file)==captured)
            var since=0
            while(next<edition.parts.size){
                check();require(stamp(candidate.file)==captured)
                require(book.chapterMember(next)==edition.parts[next].path);book.chapter(next)
                require(stamp(candidate.file)==captured)
                next++;since++
                if(since>=32||next==edition.parts.size){
                    check()
                    NexusPhoneReview.save(mark,JSONObject().put("schema","nexus.authored-reader-readback/1")
                        .put("revision",revision).put("archive",edition.sha).put("bytes",edition.bytes)
                        .put("parts",edition.parts.size).put("next",next))
                    since=0
                }
            }
        }
        require(next==edition.parts.size&&stamp(candidate.file)==captured)
    }

}
