package com.azrael.pixivdumpsync

import com.azrael.galleryflow.AdaptiveProviderEngine
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.OutputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class NovelChapter(val number:Double,val title:String,val url:String)
data class NovelText(val title:String,val paragraphs:List<String>)

/** Extract only actual numbered chapters from the same novel, never sidebar links. */
object NovelEpubParser {
    private val number=Regex("""(?i)(?:^|[/\s_-])(?:chapter|chapitre|ch|episode)[/_\s.-]*(\d+(?:[._]\d+)?)""")
    private val readerHosts=setOf(
        "freewebnovel.com","novelbuddy.com","novelbuddy.me","readnovelfull.com")
    private val unsafePathEscape=Regex("(?i)%(?:2f|5c|00)")
    private const val NON_CHAPTER="[hidden],aside,.related,.related-posts,.recommendations,"+
        ".recommended,.ads,.ad,.advertisement,[data-ad],.carousel,.slider"
    private const val READER_NAV=".chapter-nav,.chapter-navigation,.chapter-controls,.reader-nav"
    private val nextCaption=Regex("""(?i)^next\s*(chapter)?\s*[→»›]?$""")
    private val nextClass=Regex("(?i)(?:btn[-_])?(?:next(?:[-_]chapter)?|chapter[-_]next)")
    private fun canonicalReaderHost(host:String?):String{
        val normalized=host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.")
        return if(normalized=="novelbuddy.com")"novelbuddy.me" else normalized
    }
    private fun sameReaderHost(a:String?,b:String?):Boolean{
        val host=canonicalReaderHost(a)
        return host.isNotBlank() && host==canonicalReaderHost(b)
    }
    /** Text-based novels are always EPUB. ZIP is for image-based series. */
    fun readableZipSeries(url:String):Boolean=false
    private fun readerAddress(url:String):URI? {
        if(url.length !in 1..8192)return null
        val uri=runCatching{URI(url)}.getOrNull()?:return null
        val path=uri.rawPath?:return null
        return uri.takeIf{uri.scheme=="https"&&uri.port in setOf(-1,443)&&
            uri.host.orEmpty().lowercase(Locale.ROOT).removePrefix("www.") in readerHosts&&
            uri.rawUserInfo==null&&uri.rawFragment==null&&!unsafePathEscape.containsMatchIn(path)&&
            uri.path.split('/').none{it=="."||it==".."||it.any{ch->ch<' '||ch=='\\'}}}
    }
    fun supportedSeries(url:String):Boolean {
        val path=readerAddress(url)?.path?.trimEnd('/')?:return false
        return (path.contains("/novel/") || path.contains("/book/")) &&
            !Regex("""(?i)/(?:chapter|chapitre)[-_]?\d+""").containsMatchIn(path)
    }
    /** Chapter requests and listing reads may never borrow each other's
     * authority. Compare encoded paths and query order without normalizing
     * one selected chapter/edition into another. */
    internal fun indexAddress(source:String,address:String):Boolean{
        val series=readerAddress(source)?:return false
        val item=readerAddress(address)?:return false
        return supportedSeries(source)&&sameReaderHost(series.host,item.host)&&
            item.rawPath.removeSuffix("/")==series.rawPath.removeSuffix("/")
    }
    internal fun chapterAddress(source:String,address:String):Boolean{
        val series=readerAddress(source)?:return false
        val item=readerAddress(address)?:return false
        val prefix=series.rawPath.removeSuffix("/")+"/"
        return supportedSeries(source)&&sameReaderHost(series.host,item.host)&&
            item.rawPath.startsWith(prefix)&&item.rawPath.removePrefix(prefix).trimEnd('/').isNotBlank()
    }
    internal fun pageIdentity(address:String):String?{
        val uri=readerAddress(address)?.toASCIIString()?.let(::URI)?:return null
        return canonicalReaderHost(uri.host)+uri.rawPath.removeSuffix("/")+
            (uri.rawQuery?.let{"?$it"}.orEmpty())
    }
    internal fun sameReaderPage(expected:String,actual:String):Boolean{
        val selected=pageIdentity(expected)?:return false
        return selected==pageIdentity(actual)
    }
    /** Never silently package only the visible page of a paginated chapter list. */
    fun chapterCountHint(doc:Document):Int {
        val chapterRegion=doc.selectFirst(
            "#chapter-list,.chapter-list,.chapter-list-container,"+
            ".novel-chapters,#chapters,.chapters-list")
        val text=(chapterRegion?.parent()?.text().orEmpty()+" "+
            doc.select(".pagination,.chapter-pagination,.chapter-page-list")
                .text()).take(50000)
        val ranges=Regex("""(?i)C\s*\.\s*\d+\s*[-–—]\s*C\s*\.\s*(\d+)""")
            .findAll(doc.text()).mapNotNull{it.groupValues[1].toIntOrNull()}
        val total=Regex("""(?i)(\d{1,6})\s+(?:total\s+)?chapters\b""")
            .findAll(text).mapNotNull{it.groupValues[1].toIntOrNull()}
        return (ranges+total).maxOrNull()?:0
    }
    internal fun parseChapterNumber(input:String):Double? =
        number.find(input)?.groupValues?.get(1)?.replace('_','.')?.toDoubleOrNull()
    fun chapters(doc:Document,source:String):List<NovelChapter>{
        if(!indexAddress(source,doc.location()))return emptyList()
        val index=URI(doc.location())
        val found=LinkedHashMap<String,Pair<NovelChapter,Boolean>>()
        for(a in doc.select("a[href]")){
            if(a.closest(NON_CHAPTER)!=null)continue
            val url=runCatching{index.resolve(a.attr("href"))}.getOrNull()?:continue
            if(!chapterAddress(source,url.toString()))continue
            // The displayed chapter number may differ from the provider's URL ID.
            // FreeWebNovel uses chapter-1596 for a displayed Chapter 1314.
            val label=parseChapterNumber(a.text())
            val n=label?:parseChapterNumber(url.path)?:continue
            if(n<0.0 || !n.isFinite())continue
            val title=a.text().trim().ifBlank{"Chapter "+n}
            val id=checkNotNull(pageIdentity(url.toString()))
            val previous=found[id]
            check(previous==null||!previous.second||label==null||previous.first.number==n){
                "The index lists conflicting numbers for one chapter"
            }
            if(previous==null||!previous.second&&label!=null)
                found[id]=NovelChapter(n,title.take(180),url.toString()) to (label!=null)
            val heap=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
            check(Math.multiplyExact(found.size.toLong(),512L)<=heap/4){"Insufficient current memory to retain the complete novel index"}
        }
        return found.values.map{it.first}.sortedWith(compareBy<NovelChapter>{it.number}.thenBy{it.url})
    }
    internal data class IndexCoverage(val expected:Long?,val declaredFull:Boolean)
    /** Exact declared count is not the maximum printed chapter number.
     * Fractional chapters, prologues and differently numbered publishers
     * make the latter an unsuitable completeness proof. */
    internal fun indexCoverage(doc:Document,source:String):IndexCoverage{
        require(indexAddress(source,doc.location()))
        val scope=doc.select("#chapter-list,.chapter-list,.chapter-list-container,.novel-chapters,#chapters,.chapters-list")
            .filter{region->region.closest(NON_CHAPTER)==null&&region.select("a[href]").any{a->
                a.closest(NON_CHAPTER)==null&&chapterAddress(source,a.absUrl("href"))
            }}
        val counts=linkedSetOf<Long>()
        val exactCount=Regex("(?i)(?:\\btotal\\s+chapters?\\s*[:=]?\\s*([0-9][0-9,]*)\\b|\\b([0-9][0-9,]*)\\s+total\\s+chapters?\\b)")
        val evidence=(scope+scope.mapNotNull{it.parent()}).distinct()
        for(region in evidence){
            for(key in listOf("data-total-chapters","data-chapter-count"))if(region.hasAttr(key))
                counts+=region.attr(key).trim().toLongOrNull()?:error("Publisher chapter count cannot be interpreted")
            // Restrict visible labelled totals to the roster's own heading
            // or metadata, not all story text or a recommendation sidebar.
            val labels=region.children().filter{it.closest(NON_CHAPTER)==null&&
                (it.normalName() in setOf("h1","h2","h3","h4","legend","summary")||it.hasClass("chapter-count")||it.hasClass("total-chapters"))}
            for(label in labels)for(match in exactCount.findAll(label.text())){
                val value=match.groupValues[1].ifBlank{match.groupValues[2]}.replace(",","")
                counts+=value.toLongOrNull()?:error("Invalid publisher chapter count")
            }
        }
        require(counts.size<=1&&counts.all{it>0}){"Conflicting publisher chapter totals"}
        val full=scope.any{it.attr("data-complete-inventory").equals("true",true)||it.attr("data-all-chapters").equals("true",true)}
        return IndexCoverage(counts.singleOrNull(),full)
    }
    internal fun indexContinuation(doc:Document,source:String,visited:Set<String>):AdaptiveProviderEngine.Continuation{
        check(indexAddress(source,doc.location())){"The publisher returned another novel index"}
        // Use the existing exact-cursor checks: numeric gaps, competing Next
        // links and script-only load-more must not prove a complete book.
        val host=URI(source).host
        val proof=AdaptiveProviderEngine.continuation(doc,false,{address->
            readerAddress(address)?.let{sameReaderHost(host,it.host)}==true
        },native=true)
        check(!proof.blocked){"The publisher’s chapter index continuation is incomplete; no EPUB was saved."}
        val next=proof.address
        if(next!=null)check(indexAddress(source,next)&&visited.none{sameReaderPage(it,next)}){
            "The publisher repeated or changed this novel’s index page; no EPUB was saved."
        }
        return proof
    }
    fun nextIndex(doc:Document,source:String,visited:Set<String>):String?=indexContinuation(doc,source,visited).address
    /** Follow a provider's actual Next Chapter href rather than guessing IDs. */
    fun nextReader(doc:Document,source:String,current:String):String? {
        check(chapterAddress(source,current)&&sameReaderPage(current,doc.location())){
            "The publisher returned another chapter; no EPUB was saved."
        }
        val targets=linkedMapOf<String,String>()
        var unresolved=false
        for(a in doc.select("a,button,link[rel],#next_url,[role=button],[data-next-chapter]")){
            if(a.closest(NON_CHAPTER)!=null||
                a.closest("[disabled],.disabled,[aria-disabled=true]")!=null)continue
            val nav=a.closest(READER_NAV)!=null
            val explicit=a.id()=="next_url"||a.hasAttr("data-next-chapter")||
                a.attr("rel").split(Regex("""\s+""")).any{it.equals("next",true)}
            val next=explicit||nextCaption.matches(a.text().trim())||nextCaption.matches(a.attr("aria-label").trim())||
                a.classNames().any{nextClass.matches(it)||nav&&it.contains("next",true)}
            if(!next)continue
            val link=a.attr("href").trim()
            val dest=if(link.isBlank()||link.startsWith('#'))null else
                runCatching{URI(doc.location()).resolve(link).toString()}.getOrNull()
            if(dest!=null&&chapterAddress(source,dest)&&parseChapterNumber(URI(dest).path)!=null){
                val identity=checkNotNull(pageIdentity(dest))
                if(sameReaderPage(current,dest))unresolved=true else targets.putIfAbsent(identity,dest)
            }else if(explicit||nav||dest.isNullOrBlank()){
                unresolved=true
            }
        }
        check(!unresolved&&targets.size<=1){
            "The next chapter is unresolved or conflicting. Previous chapters were kept; no EPUB was saved."
        }
        return targets.values.singleOrNull()
    }
    /** The visible title is authoritative: chapter-N URLs can use different IDs. */
    fun readerChapter(doc:Document,address:String,listed:NovelChapter?=null):NovelChapter {
        // FreeWebNovel's rendered chapter title is not always an H1-H4:
        // some templates put only the book title in H1 and identify the
        // numbered chapter in document <title> / og:title or reader blocks.
        // Prefer visible reader headings first; retain the displayed number,
        // which may differ from the site's opaque chapter-N URL ID.
        val headings=doc.select(
            "h1,h2,h3,h4,h5,h6,.chapter-title,.chapter-name,"+
            ".reader-title,.entry-title,[itemprop=headline]")
            .map{it.text().trim()}.filter{it.isNotBlank()}
        val metadata=doc.select("meta[property=og:title],meta[name=twitter:title]")
            .map{it.attr("content").trim()}.filter{it.isNotBlank()}
        val heading=(headings+metadata+listOf(doc.title().trim()))
            .firstOrNull{parseChapterNumber(it)!=null}
            ?:run {
                // A publisher may omit the numbered heading on this reader
                // template. Reuse only the exact numbered link witnessed in
                // its own chapter index; never guess from an opaque URL ID.
                if(listed!=null && listed.url.trimEnd('/')==address.trimEnd('/') &&
                    parseChapterNumber(listed.title)!=null)return listed
                throw IllegalStateException(
                    "Reader chapter number missing and no verified index entry")
            }
        val number=parseChapterNumber(heading)
            ?:throw IllegalStateException("Reader chapter number missing")
        // Strip only site suffixes when the title came from browser metadata.
        val clean=heading.substringBefore(" | ").substringBefore(" - Free Web Novel")
            .trim().take(180)
        return NovelChapter(number,clean,address)
    }
    fun chapterText(doc:Document):NovelText {
        // FreeWebNovel's live reader wraps its text in #article, with the
        // numbered heading inside h4. Generic readers use the other selectors.
        val candidates=doc.select("#article,#chapter-content,.chapter-content,"+
            "#chapterContent,.reading-content,.read-content,.novel-content,"+
            "#chapter-body,#chapter-body-content,.txtnav,.text-left")
        require(candidates.isNotEmpty()){"No novel chapter reader was found"}
        // Some live reader templates wrap a short navigation notice in
        // #article while the actual chapter is in .chapter-content. Taking
        // the first matching element wrongly rejected complete chapters.
        val paragraphs=candidates.map{content->
            val cloned=content.clone()
            cloned.select("script,style,iframe,form,aside,nav,.ads,.ad,"+
                ".advertisement,.chapter-nav,.chapter-controls,"+
                ".reading-settings,.related-posts").remove()
            cloned.select("br").forEach{it.after("\n")}
            val direct=cloned.select("p").map{it.text().trim()}
                .filter{it.isNotBlank() && it.length<20000}
            val fallback=cloned.wholeText().replace("\r","")
                .split(Regex("\n{2,}")).map{it.trim()}
                .filter{it.isNotBlank() && it.length<20000}
            if(direct.sumOf{it.length}>=fallback.sumOf{it.length}*8/10)
                direct.ifEmpty{fallback}
            else fallback
        }.maxByOrNull{parts->parts.sumOf{it.length}}.orEmpty()
        require(paragraphs.sumOf{it.length}>=80){
            "Chapter content missing or truncated ("+
                paragraphs.sumOf{it.length}+" text characters); refusing incomplete EPUB"
        }
        val title=doc.selectFirst("h1,h2,h3")?.text()?.trim()
            ?.takeIf{it.isNotBlank()}?:doc.title()
        return NovelText(title.take(180),paragraphs)
    }
    private fun quote(raw:String):String=raw.replace("&","&amp;")
        .replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;")
        .replace("'","&apos;")

    /**
     * Single portable reader archive: an offline HTML table of contents,
     * individually ordered chapter pages, and a standard EPUB for readers.
     * Call only after the entire chapter list and every text are complete.
     */
    fun writeReadableZip(output:OutputStream,bookTitle:String,source:String,
                         chapters:List<NovelText>){
        require(chapters.isNotEmpty() && chapters.size<=10000)
        ZipOutputStream(output.buffered()).use{zip->
            fun add(name:String,bytes:ByteArray){
                val entry=ZipEntry(name)
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
            fun addText(name:String,content:String)=add(
                name,content.toByteArray(StandardCharsets.UTF_8))
            val toc=StringBuilder()
            for((i,chapter) in chapters.withIndex()){
                val path="chapters/chapter-"+(i+1).toString().padStart(5,'0')+".html"
                toc.append("<li><a href=\"").append(path).append("\">")
                    .append(quote(chapter.title)).append("</a></li>")
            }
            addText("index.html", """<!doctype html><html lang="en"><head>
                <meta charset="utf-8"><meta name="viewport" content="width=device-width">
                <title>"""+quote(bookTitle)+"""</title></head><body>
                <h1>"""+quote(bookTitle)+"""</h1><p>"""+chapters.size+
                """ chapters. Offline readable archive. Source: """+
                "<a href=\""+quote(source)+"\">Original series</a>"+
                ".</p><ol>"+toc+
                "</ol></body></html>")
            for((i,chapter) in chapters.withIndex()){
                val id=(i+1).toString().padStart(5,'0')
                val path="chapters/chapter-"+id+".html"
                val next=if(i+1<chapters.size)
                    "<a href=\"chapter-"+(i+2).toString().padStart(5,'0')+
                    ".html\">Next chapter</a>" else ""
                val previous=if(i>0)
                    "<a href=\"chapter-"+i.toString().padStart(5,'0')+
                    ".html\">Previous chapter</a> " else ""
                val body=chapter.paragraphs.joinToString(""){"<p>"+quote(it)+"</p>"}
                addText(path,"""<!doctype html><html lang="en"><head>
                    <meta charset="utf-8"><meta name="viewport" content="width=device-width">
                    <title>"""+quote(chapter.title)+"""</title></head><body>
                    <nav><a href="../index.html">Contents</a></nav><h1>"""+
                    quote(chapter.title)+"</h1>"+body+"<nav>"+previous+next+
                    "</nav></body></html>")
            }
            val epub=ByteArrayOutputStream()
            writeEpub(epub,bookTitle,source,chapters)
            add("book.epub",epub.toByteArray())
        }
    }

    /** Standard EPUB3: STORED mimetype first, XHTML chapters, nav and OPF/spine.
     * Caller commits this output to MediaStore only after all chapters succeeded.
     */
    fun writeEpub(output:OutputStream,bookTitle:String,source:String,
                  chapters:List<NovelText>) =
        writeEpubStreaming(output,bookTitle,source,
            chapters.map{it.title}){chapters[it]}

    /**
     * Stream each chapter separately into the EPUB. A multi-thousand-chapter
     * book must never hold every chapter's text in Android's Java heap.
     */
    fun writeEpubStreaming(output:OutputStream,bookTitle:String,source:String,
                           chapterTitles:List<String>,
                           sourceLanguage:String="en",
                           readChapter:(Int)->NovelText){
        require(chapterTitles.isNotEmpty()&&sourceLanguage.matches(Regex("[a-z]{2,3}(-[a-z0-9]{2,8})*")))
        // Manifest/navigation state is proportional to the real chapter
        // inventory. Admit against available heap instead of a fixed title cap.
        val inventoryBytes=chapterTitles.fold(0L){total,title->
            Math.addExact(total,Math.addExact(1024L,Math.multiplyExact(title.length.toLong(),12L)))
        }
        val heap=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
        require(inventoryBytes<=heap/4){"Insufficient current memory for the complete EPUB navigation"}
        val title=quote(bookTitle)
        val identifier=UUID.nameUUIDFromBytes(source.toByteArray(StandardCharsets.UTF_8))
        ZipOutputStream(output.buffered()).use{zip->
            fun bytes(name:String,value:String,stored:Boolean=false){
                val data=value.toByteArray(StandardCharsets.UTF_8)
                // Stable revisions do not acquire a different digest merely
                // because Android interrupted a previous archive pass.
                val entry=ZipEntry(name).apply{time=0L}
                if(stored) {
                    entry.method=ZipEntry.STORED
                    entry.size=data.size.toLong()
                    val crc=CRC32();crc.update(data);entry.crc=crc.value
                }
                zip.putNextEntry(entry);zip.write(data);zip.closeEntry()
            }
            bytes("mimetype","application/epub+zip",true)
            bytes("META-INF/container.xml",
                """<?xml version="1.0" encoding="UTF-8"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            val manifest=StringBuilder()
            val spine=StringBuilder()
            val nav=StringBuilder()
            for((i,heading) in chapterTitles.withIndex()){
                val chapter=readChapter(i)
                require(chapter.paragraphs.isNotEmpty()){
                    "EPUB chapter text missing for "+heading
                }
                val n=i+1
                val id="ch"+n
                val path="chapter-"+n+".xhtml"
                manifest.append("<item id=\"").append(id).append("\" href=\"")
                    .append(path).append("\" media-type=\"application/xhtml+xml\"/>")
                spine.append("<itemref idref=\"").append(id).append("\"/>")
                nav.append("<li><a href=\"").append(path).append("\">")
                    .append(quote(chapter.title)).append("</a></li>")
                val body=chapter.paragraphs.joinToString(""){"<p>"+quote(it)+"</p>"}
                bytes("OEBPS/"+path,
                    """<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>"""+
                    quote(chapter.title)+"""</title><meta charset="utf-8"/></head><body><h2>"""+
                    quote(chapter.title)+"</h2>"+body+"</body></html>")
            }
            bytes("OEBPS/nav.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body><nav epub:type="toc"><h1>Contents</h1><ol>"""+
                nav.toString()+"</ol></nav></body></html>")
            bytes("OEBPS/content.opf",
                """<?xml version="1.0" encoding="UTF-8"?><package xmlns="http://www.idpf.org/2007/opf" unique-identifier="bookid" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="bookid">urn:uuid:"""+
                identifier+"""</dc:identifier><dc:title>"""+title+
                """</dc:title><dc:language>${quote(sourceLanguage)}</dc:language><meta property="dcterms:modified">2026-01-01T00:00:00Z</meta></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>"""+
                manifest.toString()+"</manifest><spine>"+spine+"</spine></package>")
        }
    }
}
