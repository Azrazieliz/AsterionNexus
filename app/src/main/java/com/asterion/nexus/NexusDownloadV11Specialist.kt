package com.asterion.nexus

import android.content.Context
import com.azrael.pixivdumpsync.ChapterScraper
import com.azrael.pixivdumpsync.NovelChapter
import com.azrael.pixivdumpsync.NovelChapterTransport
import com.azrael.pixivdumpsync.NovelEpubParser
import com.azrael.pixivdumpsync.NovelEpubService
import com.azrael.pixivdumpsync.NovelText
import com.azrael.pixivdumpsync.SequenceOrder
import com.openlocal.office.core.BookArchive
import com.openlocal.office.core.KoikatsuCards
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

private typealias Source = NexusDownloadV11Contract.Source
private typealias Work = NexusDownloadV11Contract.Work
private typealias Member = NexusDownloadV11Contract.Member
private typealias Output = NexusDownloadV11Contract.Output
private typealias Page = NexusDownloadV11Contract.Page
private typealias Scope = NexusDownloadV11Contract.Scope


/** Specialized construction methods, not separate acquisition engines.
 * Catalogue identity, claims, original transfer, publication and indexing
 * remain in the common V11 pipeline. No installer or player runs a package. */
internal object NexusDownloadV11Specialist : NexusDownloadV11Contract.Adapter {
    private val domain=setOf("Books","Games","Audio","3D Assets")
    private val p=NexusCorpusProtocol

    override fun supports(source:Source)=source.module in domain
    override fun requiresCompleteAssembly(work:Work)=work.module=="Books"
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Acquisition paused")}
    private fun metadata(raw:String)=JSONObject(raw)
    private fun clean(raw:String)=raw.trim().replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"),"_")
        .trim('.',' ').ifBlank{"Work"}
    internal fun path(raw:String):String{
        require(raw.isNotBlank()&&!raw.startsWith("/")&&!raw.contains('\\')&&
            raw.split('/').none{it.isBlank()||it=="."||it==".."||it.contains(':')||it.any(Char::isISOControl)})
        return raw
    }
    private fun key(raw:String)=p.digest(raw)
    private fun ext(name:String)=name.substringBefore('?').substringAfterLast('.',"").lowercase(Locale.ROOT)
    private val imageExtensions=setOf("jpg","jpeg","png","webp","avif","gif","bmp")
    private val audioExtensions=setOf("mp3","m4a","aac","flac","wav","ogg","opus","aiff","aif","wma","mka","alac")
    private fun supportedImage(m:Member)=m.mime.startsWith("image/")||ext(m.name) in imageExtensions
    private fun supportedAudio(m:Member)=m.mime.startsWith("audio/")||ext(m.name) in audioExtensions
    private fun id(work:Work,role:String)=key(work.id+"\n"+role)

    override fun discover(context:Context,source:Source,scope:Scope,cursor:String?,query:String?,stop:()->Boolean):Page{
        if(source.module=="3D Assets"&&runCatching{java.net.URI(source.url).host.equals("db.bepis.moe",true)}.getOrDefault(false))
            return cards(source,cursor,query,stop)
        val page=NexusDownloadV11Web.discover(context,source,scope,cursor,query,stop)
        val works=page.works.flatMap{work->
            active(stop)
            when(source.module){
                "Books"->listOf(bookInventory(context,source,work,stop))
                "Audio"->recordings(source,work)
                "Games","3D Assets"->listOf(packageInventory(source,work))
                else->listOf(work)
            }
        }
        return Page(works,page.nextCursor,page.complete)
    }

    private fun cards(source:Source,cursor:String?,query:String?,stop:()->Boolean):Page{
        active(stop)
        val page=cursor?.toIntOrNull()?.takeIf{it>0}?:1
        val rows=com.azrael.pixivdumpsync.KoikatsuCards.bepisCatalogue(page,query)
        active(stop)
        val works=rows.distinctBy{it.page}.map{card->
            val identity="bepis:"+card.page.substringAfterLast('/')
            val member=Member(key(identity),card.download,clean(card.name)+".png","image/png",
                metadata=JSONObject().put("assetKind","koikatsu-card").put("sourcePage",card.page).toString())
            Work(key(source.id+"|"+identity),source.id,"3D Assets",card.name,identity,"original-card",listOf(member),true,
                JSONObject().put("destinationCategory","assets").put("assetKind","character").put("format","koikatsu-card")
                    .put("author",card.author).put("workUrl",card.page).put("preview",card.preview?:"")
                    .put("renderingVerified",false).toString(),kind="character")
        }
        // The current page is only the observed catalogue window; the next
        // engine slice discovers further history rather than a fixed three pages.
        return Page(works,if(rows.isEmpty())null else Math.addExact(page,1).toString(),rows.isEmpty())
    }

    private fun bookInventory(c:Context,source:Source,work:Work,stop:()->Boolean):Work{
        val m=metadata(work.metadata);val site=metadata(source.metadata)
        val mode=m.optString("bookFormat",site.optString("bookFormat")).lowercase(Locale.ROOT)
        val address=m.optString("workUrl")
        val publicationKind=m.optString("bookKind",site.optString("bookKind"))
        if(mode in setOf("written","illustrated"))m.put("bookFormat",mode)
        val inferred=if(mode=="written"||work.members.any{ext(it.name)=="epub"})"books"
            else if(mode=="illustrated"||work.members.any{ext(it.name) in setOf("zip","cbz")})"comics" else "books"
        m.put("destinationCategory",inferred)
        // Distinct WN and LN titles of the same name must not alias each other.
        val normalized=work.copy(identity=if(publicationKind.isBlank())work.identity else work.identity+"|book-kind:"+publicationKind,
            metadata=m.toString())
        if(mode.isBlank()||address.isBlank()||work.members.any{ext(it.name) in setOf("epub","zip","cbz","pdf")})return normalized
        if(mode !in setOf("written","illustrated"))return normalized.copy(completeInventory=false)
        return try{
            val entries=if(mode=="illustrated")comic(c,normalized,address,stop) else novel(c,normalized,address,m.optString("language",site.optString("language")),stop)
            m.put("bookFormat",mode).put("bookKind",publicationKind).put("seriesUrl",address)
                .put("inventorySource","exact-publisher-title")
            normalized.copy(members=entries,completeInventory=true,metadata=m.toString(),kind=mode)
        }catch(e:InterruptedIOException){throw e}
        catch(e:java.util.concurrent.CancellationException){throw e}
        catch(e:Exception){active(stop);normalized.copy(completeInventory=false,
            metadata=m.put("inventoryPending",e.message.orEmpty().take(240)).toString())}
    }

    private fun comic(c:Context,work:Work,address:String,stop:()->Boolean):List<Member>{
        require(!ChapterScraper.isSingleChapter(address)){"Select the complete title inventory, not one chapter"}
        val chapters=ChapterScraper.chapters(address,c,stop)
        require(chapters.isNotEmpty())
        val result=mutableListOf<Member>()
        // Publisher volume labels, when consistently present, define distinct
        // groups. Preserve original labels and assign contiguous archive
        // ordinal independently of fractional or special chapter numbering.
        val labels=chapters.map{SequenceOrder.index(SequenceOrder.Kind.VOLUME,it.title)}
        require(labels.all{it==null}||labels.all{it!=null}){"Publisher volume grouping remains ambiguous"}
        val groupOrder=labels.distinct().sortedWith(compareBy<SequenceOrder.Index?>{it})
        val counts=mutableMapOf<Int,Int>()
        for((chapterIndex,chapter) in chapters.withIndex()){
            val volume=groupOrder.indexOf(labels[chapterIndex])+1
            val chapterOrdinal=(counts[volume]?:0)+1
            counts[volume]=chapterOrdinal
            active(stop)
            val pages=ChapterScraper.pageImages(chapter.url,c,stop)
            require(pages.isNotEmpty()&&(chapter.declaredPages==null||chapter.declaredPages==pages.size))
            for((pageOrdinal,url) in pages.withIndex()){
                val suffix=ext(url).takeIf{it in imageExtensions}
                val memberName="page-"+(pageOrdinal+1)+(suffix?.let{".$it"}?:"")
                result+=Member(id(work,chapter.url+"\n"+pageOrdinal),url,memberName,
                    mime=suffix?.let{"image/"+if(it=="jpg")"jpeg" else it}?:"application/octet-stream",method="direct",
                    metadata=JSONObject().put("role","book-page").put("chapterOrdinal",chapterOrdinal)
                        .put("volumeOrdinal",volume).put("chapterTitle",chapter.title).put("pageOrdinal",pageOrdinal+1)
                        .put("chapterUrl",chapter.url).put("referer",chapter.url).toString())
            }
        }
        require(result.isNotEmpty()&&result.map{it.id}.distinct().size==result.size)
        return result
    }

    /** The donor's authorized index and chapter parsers are reused without its
     * independent worker. A partial/free-running index is never called complete. */
    private fun novel(c:Context,work:Work,address:String,language:String,stop:()->Boolean):List<Member>{
        require(NovelEpubParser.supportedSeries(address)){"No qualified written-series parser for this entry"}
        require(language.lowercase(Locale.ROOT).let{it=="en"||it=="english"||it.startsWith("en-")}){"An English text edition must be verified before text-only assembly"}
        val seen=hashSetOf<String>();val chapters=linkedMapOf<String,NovelChapter>()
        var current:String?=address;var minimum=0
        while(current!=null){
            active(stop);val selected=current
            require(seen.add(selected)){"Repeated novel index"}
            val document=NovelEpubService.indexPage(c,selected,address,stop)
            require(NovelEpubParser.sameReaderPage(selected,document.location()))
            minimum=maxOf(minimum,NovelEpubParser.chapterCountHint(document))
            val old=chapters.size
            for(chapter in NovelEpubParser.chapters(document,address)){
                val exact=checkNotNull(NovelEpubParser.pageIdentity(chapter.url))
                val previous=chapters.putIfAbsent(exact,chapter)
                require(previous==null||previous.number==chapter.number)
            }
            require(chapters.size>old){"No additional chapters on continuation"}
            current=NovelEpubParser.nextIndex(document,address,seen)
        }
        require(chapters.isNotEmpty()&&chapters.size>=minimum){"The complete novel index remains unavailable"}
        val ordered=chapters.values.sortedWith(compareBy<NovelChapter>{it.number}.thenBy{it.url})
        require(ordered.map{it.number}.distinct().size==ordered.size){"Conflicting chapter numbers require an exact volume/edition mapping"}
        return ordered.mapIndexed{i,ch->Member(id(work,ch.url),ch.url,"chapter-"+(i+1)+".json",
            mime="application/json",method="novel-text",
            metadata=JSONObject().put("seriesUrl",address).put("chapterOrdinal",i+1)
                .put("number",ch.number).put("chapterTitle",ch.title).put("role","written-chapter").toString())}
    }

    override fun retrieve(context:Context,source:Source,work:Work,member:Member,destination:File,stop:()->Boolean):File{
        if(member.method!="novel-text")return NexusDownloadV11Web.retrieve(context,source,work,member,destination,stop)
        require(source.module=="Books")
        val m=metadata(member.metadata);val address=m.getString("seriesUrl")
        require(NovelEpubParser.chapterAddress(address,member.url))
        val reader=NovelChapterTransport(context,address,stop)
        val listed=NovelChapter(m.getDouble("number"),m.getString("chapterTitle"),member.url)
        val page=reader.load(member.url)
        val actual=NovelEpubParser.readerChapter(page,member.url,listed)
        require(actual.number==listed.number)
        // The text projection of the legacy writer cannot faithfully retain
        // image/figure assets; keep such a work pending, not a false complete EPUB.
        require(page.select("#article img,#chapter-content img,.chapter-content img,#chapterContent img,.reading-content img,.novel-content img,#chapter-body img,.txtnav img").isEmpty()){
            "Chapter has illustrations; acquire a complete illustrated EPUB or exact chapter resources"}
        val text=NovelEpubParser.chapterText(page)
        active(stop)
        val stage=File(destination.parentFile,destination.name+".novel-part")
        try{
            stage.outputStream().use{out->
                out.write(JSONObject().put("source",member.url).put("title",listed.title)
                    .put("paragraphs",JSONArray(text.paragraphs)).toString().toByteArray(Charsets.UTF_8));out.fd.sync()
            }
            active(stop);check(stage.renameTo(destination));return destination
        }finally{stage.delete()}
    }

    private fun recordings(source:Source,work:Work):List<Work>{
        val album=metadata(work.metadata)
        val tracks=work.members.filter(::supportedAudio)
        if(tracks.isEmpty())return listOf(work.copy(completeInventory=false))
        if(album.optString("audioKind",metadata(source.metadata).optString("audioKind"))=="audiobook")return emptyList()
        return tracks.map{track->
            val info=metadata(track.metadata)
            val recording=info.optString("recordingId").takeIf{it.isNotBlank()}?:track.sha256?.let{"sha256:"+it}
                ?:work.identity+"|"+track.id
            val edition=info.optString("edition",work.edition)
            val m=JSONObject(album.toString()).put("destinationCategory","audio").put("recordingId",recording)
                .put("releaseId",album.optString("releaseId",work.identity))
                .put("albumTitle",album.optString("albumTitle",work.title))
                .put("albumCompletionRequired",false)
            // Individual supplied credits/recording variants take precedence;
            // filename and album membership alone do not identify a recording.
            for(field in listOf("artist","artists","credits","trackNumber","releaseDate","associatedWork","recordingVariant","audioKind","coverUrl"))
                if(info.has(field))m.put(field,info.get(field))
            if(!m.has("artist"))album.optString("creator").takeIf{it.isNotBlank()}?.let{m.put("artist",it)}
            work.copy(id=id(work,track.id),title=info.optString("title",if(tracks.size==1)work.title else track.name.substringBeforeLast('.')),
                identity=recording,edition=edition,members=listOf(track),completeInventory=work.completeInventory,
                kind=m.optString("audioKind",work.kind),metadata=m.toString(),
                explicit=work.explicit&&(tracks.size==1||album.optString("selectedMemberId")==track.id))
        }
    }

    private fun packageInventory(source:Source,work:Work):Work{
        val m=metadata(work.metadata)
        val site=metadata(source.metadata)
        val compat=m.optJSONObject("compatibility")?:site.optJSONObject("compatibility")
        if(compat!=null)m.put("compatibility",compat)
        if(source.module=="Games"){
            m.put("destinationCategory","games").put("requiresExplicitSelection",true).put("installationVerified",false)
        }else m.put("destinationCategory","assets").put("renderingVerified",false)
        return work.copy(metadata=m.toString())
    }

    override fun outputs(context:Context,source:Source,work:Work,files:Map<String,File>,directory:File,stop:()->Boolean):List<Output>{
        active(stop)
        require(work.module==source.module&&supports(source)&&work.completeInventory&&work.members.isNotEmpty()&&
            work.members.map{it.id}.distinct().size==work.members.size&&work.members.map{it.id}.containsAll(files.keys))
        if(requiresCompleteAssembly(work)||work.module=="Audio")require(files.keys.containsAll(work.members.map{it.id}))
        for(member in work.members.filter{it.id in files}){
            val file=files.getValue(member.id);require(file.isFile&&file.length()>0)
            member.bytes?.let{require(file.length()==it)}
        }
        return when(work.module){
            "Books"->assembleBook(work,files,directory,stop)
            "Audio"->listOf(audio(work,files,stop))
            "Games","3D Assets"->packageOutputs(work,files,stop)
            else->error("Unsupported specialist work")
        }
    }

    private fun ordered(members:List<Member>,field:String):List<Member>{
        if(members.size==1&&field=="volumeOrdinal"&&!metadata(members.single().metadata).has(field))return members
        val ordinals=members.map{metadata(it.metadata).getInt(field)}
        require(ordinals.sorted()==(1..members.size).toList()){"Incomplete or ambiguous $field inventory"}
        return members.sortedBy{metadata(it.metadata).getInt(field)}
    }

    internal fun assembleBook(work:Work,files:Map<String,File>,directory:File,stop:()->Boolean):List<Output>{
        val m=metadata(work.metadata)
        val members=work.members
        val extensions=members.map{ext(it.name)}.toSet()
        val written=m.optString("bookFormat")=="written"||extensions==setOf("epub")
        val filename=clean(work.title)+(if(written)".epub" else ".zip")
        val facts=JSONObject(m.toString()).put("completePackage",true)
            .put("destinationCategory",if(written)"books" else "comics")
        // A genuine single source PDF is retained as PDF, never masquerading
        // as an EPUB or comic ZIP.
        if(extensions==setOf("pdf")){
            require(members.size==1);val member=members.single();val file=files.getValue(member.id)
            require(file.inputStream().use{String(it.readNBytes(5),Charsets.US_ASCII)}=="%PDF-")
            return listOf(Output(file,clean(work.title)+".pdf","application/pdf","Books",listOf(member.id),metadata=facts.put("destinationCategory","books").toString()))
        }
        require(directory.isDirectory||directory.mkdirs())
        val temp=File(directory,"book-"+key(work.id+"\n"+work.edition)+".part")
        val target=File(directory,"book-"+key(work.id+"\n"+work.edition)+(if(written)".epub" else ".zip"))
        require(temp.canonicalFile.parentFile==directory.canonicalFile&&target.canonicalFile.parentFile==directory.canonicalFile)
        try{
            if(written&&extensions==setOf("epub")){
                val volumes=ordered(members,"volumeOrdinal")
                if(volumes.size==1){
                    val original=files.getValue(volumes.single().id)
                    verifyArchive(original,stop,true)
                    return listOf(Output(original,filename,"application/epub+zip","Books",members.map{it.id},metadata=facts.toString()))
                }
                NexusBookJoiner(temp,work.title,true,stop,{NexusPhoneBudget.spendable(directory)}).use{join->
                    for(volume in volumes){active(stop);join.add(files.getValue(volume.id),volume.name)}
                    join.finish()
                }
            }else if(written&&members.all{it.method=="novel-text"}){
                val chapters=ordered(members,"chapterOrdinal")
                NovelEpubParser.writeEpubStreaming(temp.outputStream(),work.title,work.identity+"|"+work.edition,
                    chapters.map{metadata(it.metadata).getString("chapterTitle")}){i->
                    active(stop)
                    val member=chapters[i];val row=JSONObject(files.getValue(member.id).readText())
                    require(row.getString("source")==member.url)
                    val paragraphs=row.getJSONArray("paragraphs")
                    NovelText(row.getString("title"),(0 until paragraphs.length()).map(paragraphs::getString))
                }
            }else if(!written){
                if(members.size==1&&extensions==setOf("zip")){
                    val original=files.getValue(members.single().id)
                    if(exactIllustratedLayout(original,stop)){
                        verifyArchive(original,stop,false)
                        return listOf(Output(original,filename,"application/zip","Books",members.map{it.id},metadata=facts.toString()))
                    }
                }
                val reused=illustrated(members,files,temp,stop)
                if(reused.length()>0)facts.put("archiveMembers",reused)
            }else error("Incomplete or incompatible written book inventory")
            verifyArchive(temp,stop,written)
            active(stop)
            if(target.exists())require(target.delete())
            require(temp.renameTo(target))
            return listOf(Output(target,filename,if(written)"application/epub+zip" else "application/zip","Books",members.map{it.id},metadata=facts.toString()))
        }finally{temp.delete()}
    }

    /** Reuse already complete ordinary ZIP titles with the owner's
     * chapter/page shape. Do not gratuitously repack a verified edition. */
    private fun exactIllustratedLayout(file:File,stop:()->Boolean):Boolean=ZipFile(file).use{zip->
        val pages=zip.entries().toList().filterNot{it.isDirectory}
        val numbered=Regex("""(?:[0-9]+(?:[._][0-9]+)?/){1,2}[0-9]+(?:[._][0-9]+)?\.[A-Za-z0-9]+""")
        if(pages.isEmpty()||pages.any{ext(it.name) in setOf("zip","cbz","rar","7z")})return@use false
        val images=pages.filter{ext(it.name) in imageExtensions}
        if(images.isEmpty()||images.any{!numbered.matches(it.name)})return@use false
        val depth=images.map{it.name.count{c->c=='/'}}.distinct().singleOrNull()?:return@use false
        require(depth in 1..2)
        for(entry in images){active(stop);require(imageType(zip.getInputStream(entry).use{it.readNBytes(16)})!=null)}
        true
    }

    /** One outer ZIP, source ordering retained as chapter/page directories,
     * no nested ZIP and no filename-order guess for loose pages. */
    private fun illustrated(members:List<Member>,files:Map<String,File>,target:File,stop:()->Boolean):JSONObject{
        val exact=JSONObject()
        val allArchives=members.all{ext(it.name) in setOf("zip","cbz")}
        ZipOutputStream(target.outputStream().buffered()).use{out->
            out.setLevel(0)
            if(allArchives){
                val volumes=ordered(members,"volumeOrdinal")
                for((v,member) in volumes.withIndex()){
                    active(stop)
                    ZipFile(files.getValue(member.id)).use{zip->
                        val entries=zip.entries().toList().filterNot{it.isDirectory}
                        val pictures=entries.filter{ext(it.name) in imageExtensions&&!it.name.startsWith("__MACOSX/")}
                        require(pictures.isNotEmpty()&&pictures.map{it.name}.distinct().size==pictures.size)
                        val byChapter=pictures.groupBy{path(it.name).substringBeforeLast('/',"")}
                        for((chapterOrdinal,chapter) in byChapter.keys.sortedWith{a,b->BookArchive.compareNatural(a,b)}.withIndex()){
                            val pages=byChapter.getValue(chapter).sortedWith{a,b->BookArchive.compareNatural(a.name,b.name)}
                            for((pageOrdinal,page) in pages.withIndex()){
                                val prefix=if(volumes.size>1)number(v+1)+"/" else ""
                                zip.getInputStream(page).use{input->
                                    writePage(out,prefix+number(chapterOrdinal+1)+"/"+number(pageOrdinal+1),input,ext(page.name),page.size,page.crc,stop)
                                }
                            }
                        }
                    }
                }
            }else{
                val grouped=members.groupBy{metadata(it.metadata).optInt("volumeOrdinal",1)}
                require(grouped.keys.sorted()==(1..grouped.size).toList())
                for((volume,entries) in grouped.toSortedMap()){
                    val chapters=entries.groupBy{metadata(it.metadata).getInt("chapterOrdinal")}
                    require(chapters.keys.sorted()==(1..chapters.size).toList())
                    for((chapter,pages) in chapters.toSortedMap()){
                        val ordered=ordered(pages,"pageOrdinal")
                        for((i,member) in ordered.withIndex()){
                            active(stop);val file=files.getValue(member.id)
                            val prefix=if(grouped.size>1)number(volume)+"/" else ""
                            file.inputStream().buffered().use{input->
                                exact.put(member.id,writePage(out,prefix+number(chapter)+"/"+number(i+1),input,ext(member.name),file.length(),null,stop))
                            }
                        }
                    }
                }
            }
        }
        return exact
    }
    private fun number(i:Int)=i.toString().padStart(6,'0')
    private fun imageType(header:ByteArray):String?{
        fun ascii(offset:Int,count:Int)=if(header.size>=offset+count)String(header,offset,count,Charsets.US_ASCII) else ""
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
    private fun writePage(out:ZipOutputStream,prefix:String,input:java.io.InputStream,suffix:String,expected:Long,
                          expectedCrc:Long?,stop:()->Boolean):JSONObject{
        active(stop);val header=input.readNBytes(16)
        val type=checkNotNull(imageType(header)){"Archive page is not a supported original image"}
        require(suffix.isBlank()||suffix !in imageExtensions||suffix==type||suffix=="jpeg"&&type=="jpg")
        val crc=CRC32();val digest=MessageDigest.getInstance("SHA-256");var count=header.size.toLong()
        val entry=path(prefix+"."+type)
        out.putNextEntry(ZipEntry(entry).apply{time=0L})
        out.write(header);crc.update(header);digest.update(header)
        val bytes=ByteArray(128*1024)
        while(true){active(stop);val n=input.read(bytes);if(n<0)break;if(n==0)continue;out.write(bytes,0,n);crc.update(bytes,0,n);digest.update(bytes,0,n);count+=n}
        require(count==expected&&(expectedCrc==null||crc.value==expectedCrc))
        out.closeEntry()
        return JSONObject().put("path",entry).put("bytes",count).put("sha256",p.hex(digest.digest()))
    }

    private fun verifyArchive(file:File,stop:()->Boolean,epub:Boolean=false){
        ZipFile(file).use{zip->
            val visited=hashSetOf<String>();val entries=zip.entries()
            var content=0
            if(epub){
                val mime=zip.getEntry("mimetype")?:error("Missing EPUB mimetype")
                require(mime.method==ZipEntry.STORED&&mime.size==20L&&zip.getInputStream(mime).use{it.readBytes().toString(Charsets.US_ASCII)}=="application/epub+zip")
                require(zip.getEntry("META-INF/container.xml")!=null)
                verifyEpubSpine(zip,stop)
            }
            val buffer=ByteArray(128*1024)
            while(entries.hasMoreElements()){
                active(stop)
                val entry=entries.nextElement()
                path(entry.name.removeSuffix("/"));require(visited.add(entry.name))
                if(entry.isDirectory)continue
                require(entry.size>=0&&entry.crc>=0)
                val crc=CRC32();var count=0L
                zip.getInputStream(entry).use{input->
                    while(true){active(stop);val n=input.read(buffer);if(n<0)break;if(n==0)continue;crc.update(buffer,0,n);count+=n}
                }
                require(count==entry.size&&crc.value==entry.crc)
                if(!epub&&ext(entry.name) in imageExtensions||epub&&ext(entry.name) in setOf("html","xhtml","htm"))content++
            }
            require(content>0){"Book archive has no readable content"}
        }
    }

    private fun verifyEpubSpine(zip:ZipFile,stop:()->Boolean){
        fun xml(name:String):org.w3c.dom.Document{
            active(stop)
            val item=zip.getEntry(path(name))?:error("Missing EPUB package member")
            val heap=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
            require(item.size>0&&item.size<=heap/32){"EPUB structure exceeds currently available parsing memory"}
            val builder=javax.xml.parsers.DocumentBuilderFactory.newInstance().apply{
                isNamespaceAware=true
                setFeature("http://apache.org/xml/features/disallow-doctype-decl",true)
                setFeature("http://xml.org/sax/features/external-general-entities",false)
                setFeature("http://xml.org/sax/features/external-parameter-entities",false)
                isExpandEntityReferences=false
            }.newDocumentBuilder()
            return zip.getInputStream(item).use{builder.parse(it)}
        }
        val roots=xml("META-INF/container.xml").getElementsByTagNameNS("*","rootfile")
        require(roots.length==1)
        val opf=path((roots.item(0) as org.w3c.dom.Element).getAttribute("full-path"))
        val doc=xml(opf)
        val manifest=doc.getElementsByTagNameNS("*","item")
        val ids=hashMapOf<String,String>()
        for(i in 0 until manifest.length){
            val node=manifest.item(i) as org.w3c.dom.Element
            val href=java.net.URI(node.getAttribute("href"))
            require(!href.isAbsolute&&href.rawAuthority==null&&href.rawPath?.isNotBlank()==true)
            val uri=java.net.URI(null,null,"/"+opf,null).resolve(href).normalize()
            val original=path(uri.path.removePrefix("/"))
            require(zip.getEntry(original)!=null&&ids.put(node.getAttribute("id"),original)==null)
        }
        val spine=doc.getElementsByTagNameNS("*","itemref")
        require(spine.length>0)
        for(i in 0 until spine.length()){
            val ref=spine.item(i) as org.w3c.dom.Element
            require(ids.containsKey(ref.getAttribute("idref")))
        }
    }

    private fun audio(work:Work,files:Map<String,File>,stop:()->Boolean):Output{
        val member=work.members.single();require(supportedAudio(member))
        val file=files.getValue(member.id);active(stop)
        val retriever=android.media.MediaMetadataRetriever()
        val observed=JSONObject()
        try{
            retriever.setDataSource(file.path)
            val duration=retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            require(retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)=="yes"&&duration!=null&&duration>0)
            observed.put("durationMs",duration)
            for((field,key) in listOf("title" to android.media.MediaMetadataRetriever.METADATA_KEY_TITLE,
                "artist" to android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST,
                "albumArtist" to android.media.MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST,
                "album" to android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM,
                "trackNumber" to android.media.MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER,
                "date" to android.media.MediaMetadataRetriever.METADATA_KEY_DATE,
                "bitrate" to android.media.MediaMetadataRetriever.METADATA_KEY_BITRATE,
                "mime" to android.media.MediaMetadataRetriever.METADATA_KEY_MIMETYPE)){
                retriever.extractMetadata(key)?.takeIf{it.isNotBlank()}?.let{observed.put(field,it)}
            }
        }finally{retriever.release()}
        val m=metadata(work.metadata).put("recordingReadback",observed).put("destinationCategory","audio")
        require(m.optString("audioKind")!="audiobook")
        val artist=m.optString("artist").takeIf{it.isNotBlank()}?:observed.optString("artist").takeIf{it.isNotBlank()}
        val outputName=path(member.name).substringAfterLast('/')
        return Output(file,outputName,observed.optString("mime",member.mime),"Audio",listOf(member.id),
            path(if(artist==null)outputName else clean(artist)+"/"+outputName),m.toString())
    }

    private fun packageOutputs(work:Work,files:Map<String,File>,stop:()->Boolean):List<Output>{
        val meta=metadata(work.metadata)
        val series=meta.optString("seriesTitle").takeIf{it.isNotBlank()}
        val group=if(series==null)clean(work.title) else clean(series)+"/"+clean(work.title)
        val resources=work.members.associateBy{it.id}
        val dependencies=meta.optJSONArray("dependencies")?:JSONArray()
        if(meta.optBoolean("requiresDependencies"))require(dependencies.length()>0){"Source has unresolved required dependencies"}
        if(work.module=="Games"&&meta.optString("releaseRole") in setOf("patch","dlc","expansion","translation-patch")){
            require(meta.optString("baseEdition").isNotBlank()&&meta.optString("platform").isNotBlank()&&dependencies.length()>0){
                "The update lacks its exact base-edition, platform and verified dependency declarations"
            }
        }
        for(i in 0 until dependencies.length()){
            val dep=dependencies.getJSONObject(i);val required=resources[dep.getString("memberId")]
                ?:error("Required dependency is not in the exact package")
            require(required.sha256!=null&&required.sha256==dep.getString("sha256")){"Dependency identity/version not verified"}
            if(dep.has("version"))require(metadata(required.metadata).optString("version")==dep.getString("version"))
        }
        val paths=hashSetOf<String>()
        for(member in work.members)require(paths.add(path(member.relativePath).lowercase(Locale.ROOT))){"Conflicting package paths"}
        return work.members.filter{it.id in files}.map{member->
            active(stop);val exact=files.getValue(member.id)
            val relative=path(member.relativePath)
            val facts=JSONObject(meta.toString()).put("member",metadata(member.metadata)).put("relativePath",relative)
                .put("installationVerified",false).put("renderingVerified",false)
            if(ext(relative) in setOf("zip","apk","jar","xapk","apks"))verifyPackageZip(exact,stop)
            if(work.module=="3D Assets"&&ext(relative) in setOf("gltf","glb")){
                facts.put("geometryPackageReadback",verifyGeometry(exact,relative,work.members,stop))
            }
            if(work.module=="3D Assets"&&metadata(member.metadata).optString("assetKind")=="koikatsu-card"){
                RandomAccessFile(exact,"r").use{r->
                    val evidence=KoikatsuCards.inspect(r.length()){offset,count->
                        active(stop);r.seek(offset);ByteArray(count).also{r.readFully(it)}
                    }
                    require(evidence!=null){"The exact original has no Koikatsu character payload"}
                    facts.put("assetKind","character").put("format","koikatsu-card")
                        .put("cardPayload",JSONObject().put("marker",evidence.marker).put("offset",evidence.markerOffset)
                            .put("pngBytes",evidence.pngBytes).put("verifiedInteractiveRendering",false))
                }
            }
            Output(exact,relative.substringAfterLast('/'),member.mime,work.module,listOf(member.id),path(group+"/"+relative),facts.toString())
        }
    }
    /** Validate actual buffer/image relationships from the selected glTF
     * document. No network URI, guess at a same-named texture or model
     * execution. A full rig/render assessment remains a separate capability. */
    private fun verifyGeometry(file:File,relative:String,members:List<Member>,stop:()->Boolean):JSONObject{
        val heap=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
        var binaryExtent:Long?=null
        val payload=if(ext(relative)=="glb")RandomAccessFile(file,"r").use{r->
            fun le32()=Integer.toUnsignedLong(Integer.reverseBytes(r.readInt()))
            require(r.length()>=20&&le32()==0x46546c67L&&le32()==2L&&le32()==r.length())
            val length=le32();require(le32()==0x4e4f534aL&&length<=r.length()-r.filePointer&&length<=heap/16&&length<=Int.MAX_VALUE)
            val text=ByteArray(length.toInt()).also{r.readFully(it)}.toString(Charsets.UTF_8).trimEnd()
            while(r.filePointer<r.length()){
                active(stop)
                require(r.length()-r.filePointer>=8)
                val size=le32();val kind=le32()
                require(size<=r.length()-r.filePointer&&size%4==0L)
                if(kind==0x004e4942L){require(binaryExtent==null);binaryExtent=size}
                r.seek(r.filePointer+size)
            }
            text
        }else{
            require(file.length()<=heap/16&&file.length()<=Int.MAX_VALUE)
            file.readText()
        }
        val model=JSONObject(payload);val asset=model.getJSONObject("asset")
        require(asset.getString("version").startsWith("2")&&model.optJSONArray("meshes")?.length()?.let{it>0}==true)
        val available=members.associateBy{path(it.relativePath)}
        val observed=JSONArray()
        for(field in listOf("buffers","images")){
            val entries=model.optJSONArray(field)?:JSONArray()
            for(i in 0 until entries.length()){
                active(stop)
                val entry=entries.getJSONObject(i);val uri=entry.optString("uri")
                if(uri.isBlank()){
                    if(field=="buffers"){
                        val size=entry.getLong("byteLength")
                        require(ext(relative)=="glb"&&i==0&&binaryExtent?.let{it>=size&&it-size<=3}==true){"Missing native GLB buffer"}
                    }else require(entry.has("bufferView")){"Missing native geometry image"}
                    continue
                }
                if(uri.startsWith("data:"))continue
                val href=java.net.URI(uri)
                require(!href.isAbsolute&&href.rawAuthority==null&&href.rawQuery==null&&href.rawFragment==null){"Remote active asset URI cannot prove an intact package"}
                val base=java.net.URI(null,null,"/"+relative,null)
                val resolved=path(base.resolve(href).normalize().path.removePrefix("/"))
                val member=available[resolved]?:error("Required original asset missing: "+resolved)
                if(field=="buffers"&&member.bytes!=null&&entry.has("byteLength"))require(member.bytes==entry.getLong("byteLength"))
                observed.put(JSONObject().put("relativePath",resolved).put("memberId",member.id).apply{member.sha256?.let{put("sha256",it)}})
            }
        }
        return JSONObject().put("format",ext(relative)).put("assetVersion",asset.getString("version"))
            .put("dependencies",observed).put("verifiedInteractiveRendering",false)
    }
    private fun verifyPackageZip(file:File,stop:()->Boolean){
        ZipFile(file).use{archive->
            val seen=hashSetOf<String>();val buffer=ByteArray(128*1024)
            val entries=archive.entries()
            while(entries.hasMoreElements()){
                active(stop);val e=entries.nextElement()
                path(e.name.removeSuffix("/"));require(seen.add(e.name))
                if(e.isDirectory)continue
                val crc=CRC32();var size=0L
                archive.getInputStream(e).use{input->
                    while(true){active(stop);val n=input.read(buffer);if(n<0)break;if(n==0)continue;size+=n;crc.update(buffer,0,n)}
                }
                require(size==e.size&&crc.value==e.crc)
            }
            require(seen.isNotEmpty())
        }
    }
}
