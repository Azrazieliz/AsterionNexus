package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import com.azrael.galleryflow.AdaptiveProviderEngine
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.GalleryListing
import com.azrael.pixivdumpsync.NovelEpubParser
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import java.io.File
import java.io.InterruptedIOException
import java.util.Locale

/** Shared publisher discovery for written titles outside the historical
 * novel-specific adapters. Learn only actual title-scoped chapter links,
 * never synthesize an endpoint, visitor session or chapter count. */
internal object NexusDownloadV11AdaptiveBook {
    private const val regions="#chapters,#chapter-list,.chapter-list,.chapters-list,.novel-chapters,.comic-chapters,[data-chapter-list],[itemprop=tableOfContents]"
    private const val excluded="[hidden],aside,.related,.related-posts,.recommendations,.recommended,.ads,.ad,.advertisement,.carousel"
    private val bookTypes=setOf("Book","Novel","Manuscript")
    private val comicTypes=setOf("ComicStory","ComicIssue","GraphicNovel")
    private fun types(row:JSONObject):Set<String> = when(val type=row.opt("@type")){
        is String->listOf(type)
        is JSONArray->List(type.length()){type.optString(it)}
        else->emptyList()
    }.map{it.substringAfterLast('/').substringAfterLast('#')}.toSet()
    private fun rows(raw:Any?):List<JSONObject> = when(raw){
        is JSONObject->listOf(raw)
        is JSONArray->List(raw.length()){raw.optJSONObject(it)}.filterNotNull()
        else->emptyList()
    }
    private fun text(row:JSONObject,k:String)=row.optString(k).takeIf{it.isNotBlank()&&it!="null"}
    private fun address(root:String,raw:String?):String?=raw?.takeUnless{it.isBlank()||'#' in it}
        ?.let{AdaptiveProviderUrl.resolve(root,it)}?.takeIf{GalleryListing.retainable(it)&&AdaptiveProviderUrl.samePublisher(root,it)}
    private fun key(url:String):String=checkNotNull(AdaptiveProviderUrl.parse(url)).let{
        it.host.removePrefix("www.")+it.encodedPath.removeSuffix("/")+(it.encodedQuery?.let{"?$it"}?:"")
    }
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Written inventory paused")}
    private fun hasDeclaredChapter(entities:List<JSONObject>)=entities.any{entity->
        types(entity).any{it in bookTypes||it in comicTypes}&&rows(entity.opt("hasPart")).any{row->"Chapter" in types(row)}
    }
    fun hasRoster(document:Document,entities:List<JSONObject>):Boolean=
        hasDeclaredChapter(entities)||document.select(regions).any{it.closest(excluded)==null&&it.select("a[href]").any{a->
            a.closest(excluded)==null&&(NovelEpubParser.parseChapterNumber(a.text())!=null||a.hasAttr("data-chapter-number"))
        }}
    /** A typed comic cannot become written just because its TOC has numbers.
     * Untyped roster pages need an explicit novel/text signal or caller's
     * established Written scope; unknown mixed pages remain unresolved. */
    fun format(document:Document,entities:List<JSONObject>):String?{
        val kinds=entities.flatMap(::types).toSet()
        if(kinds.any{it in comicTypes})return if(kinds.any{it in bookTypes})null else "illustrated"
        if(kinds.any{it in bookTypes})return "written"
        val declared=document.selectFirst("[data-book-format]")?.attr("data-book-format")?.lowercase(Locale.ROOT)
        if(declared in setOf("written","illustrated"))return declared
        val marked=document.selectFirst(".novel-chapters,[data-novel-chapters]")!=null
        if(marked&&hasRoster(document,entities))return "written"
        return null
    }
    data class Chapter(val url:String,val number:Double,val title:String,val revision:String?){
        fun wire()=JSONObject().put("url",url).put("number",number).put("title",title).put("revision",revision?:JSONObject.NULL)
    }
    data class Window(val chapters:List<Chapter>,val expected:Long?,val declaredFull:Boolean,val editionRevision:String?)

    /** Exact structured Chapter records or numbered links inside an actual
     * chapter roster. A related item's "Chapter 1" in a sidebar is never
     * admitted. Distinct chapter numbers/identities must agree. */
    internal fun window(doc:Document,title:String,entities:List<JSONObject>, illustrated:Boolean=false):Window{
        require(AdaptiveProviderUrl.sameSelection(doc.location(),title)||AdaptiveProviderEngine.paginationSibling(title,doc.location()))
        val found=linkedMapOf<String,Chapter>()
        fun add(url:String?,number:Double?,caption:String?,revision:String?){
            val exact=address(doc.location(),url)?:return
            if(!AdaptiveProviderUrl.samePublisher(title,exact)||AdaptiveProviderUrl.sameSelection(title,exact)||
                AdaptiveProviderEngine.paginationSibling(title,exact))return
            require(number!=null&&number.isFinite()&&number>=0){"Chapter roster has an unresolved ordering"}
            val chapter=Chapter(exact,number,caption?.takeIf(String::isNotBlank)?:"Chapter "+number,revision)
            val previous=found[key(exact)]
            require(previous==null||previous.number==number&&(previous.revision==null||revision==null||previous.revision==revision)){
                "Conflicting exact chapter identity or revision"
            }
            if(previous==null||previous.revision==null&&revision!=null)found[key(exact)]=chapter
        }
        val acceptedTypes=if(illustrated)comicTypes else bookTypes
        val selected=entities.filter{entity->types(entity).any{it in acceptedTypes}}
        for(entity in selected)for(row in rows(entity.opt("hasPart")).filter{"Chapter" in types(it)}){
            val caption=text(row,"name")?:text(row,"headline")
            add(text(row,"url")?:text(row,"@id"),text(row,"position")?.toDoubleOrNull()
                ?:text(row,"chapterNumber")?.toDoubleOrNull()?:caption?.let(NovelEpubParser::parseChapterNumber),
                caption,text(row,"version")?:text(row,"dateModified"))
        }
        val scope=doc.select(regions).filter{it.closest(excluded)==null}
        for(region in scope)for(a in region.select("a[href]")){
            if(a.closest(excluded)!=null||a.closest(".pagination,.chapter-pagination,.pager")!=null||
                a.attr("rel").split(Regex("\\s+")).any{it.equals("next",true)||it.equals("prev",true)})continue
            val caption=a.text().trim()
            val n=a.attr("data-chapter-number").toDoubleOrNull()?:NovelEpubParser.parseChapterNumber(caption)
            if(n==null)continue
            add(a.attr("href"),n,caption,listOf("data-revision","data-updated","data-last-modified").firstNotNullOfOrNull{
                a.attr(it).takeIf(String::isNotBlank)
            }?:a.selectFirst("time[datetime]")?.attr("datetime")?.takeIf(String::isNotBlank))
        }
        val counts=selected.flatMap{r->listOf("numberOfChapters","chapterCount","totalChapters").mapNotNull{ text(r,it)?.toLongOrNull() }}+
            scope.flatMap{r->listOf("data-chapter-count","data-total-chapters").mapNotNull{r.attr(it).toLongOrNull()}}+
            doc.select("[data-total-chapters]").filter{it.closest(excluded)==null}.mapNotNull{it.attr("data-total-chapters").toLongOrNull()}
        require(counts.all{it>0}&&counts.distinct().size<=1){"Conflicting publisher chapter totals"}
        val revision=selected.mapNotNull{ text(it,"version")?:text(it,"dateModified") }.distinct()
        require(revision.size<=1){"Conflicting title revisions"}
        val full=scope.any{it.attr("data-complete-inventory").equals("true",true)||it.attr("data-all-chapters").equals("true",true)}
        return Window(found.values.toList(),counts.firstOrNull(),full,revision.singleOrNull())
    }
    private fun read(file:AtomicFile):JSONObject?=runCatching{JSONObject(file.readFully().toString(Charsets.UTF_8))}.getOrNull()
    private fun save(file:AtomicFile,row:JSONObject){
        val out=file.startWrite()
        try{out.write(row.toString().toByteArray(Charsets.UTF_8));file.finishWrite(out)}
        catch(t:Throwable){file.failWrite(out);throw t}
    }
    private fun unpack(row:JSONObject)=Chapter(row.getString("url"),row.getDouble("number"),row.getString("title"),
        row.optString("revision").takeIf{it.isNotBlank()&&it!="null"})

    /** The independent title census is journalled after each successfully
     * observed page. A stopped chapter roster no longer repeats every older
     * page. Completed censuses are short-lived snapshots, not permanent end
     * claims; ordinary release passes obtain a new current inventory. */
    fun inventory(c:Context,source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,
                  title:String,language:String,stop:()->Boolean):List<NexusDownloadV11Contract.Member> =
        inventory(c,source,work,title,language,stop,false)
    fun inventory(c:Context,source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,
                  title:String,language:String,stop:()->Boolean,illustrated:Boolean):List<NexusDownloadV11Contract.Member>{
        require(source.module=="Books"&&AdaptiveProviderUrl.samePublisher(source.url,title)&&GalleryListing.retainable(title))
        val root=File(c.noBackupFilesDir,"nexus-written-inventories").canonicalFile
        require(root.isDirectory||root.mkdirs()||root.isDirectory)
        val binding=NexusCorpusProtocol.digest(source.id+"\n"+source.url+"\n"+source.metadata+"\n"+work.id+"\n"+work.edition+"\n"+title+(if(illustrated)"\nillustrated-title" else ""))
        val atomic=AtomicFile(File(root,binding+".json"))
        return NexusPublicationLock.withObjectLock(c.filesDir,"v11-written-index",binding,{stop()}){
            val saved=read(atomic)?.takeIf{it.optString("binding")==binding&&
                (it.optLong("completed",0L)==0L||System.currentTimeMillis()-it.optLong("completed") in 0 until 300_000L)}
            val state=saved?:JSONObject().put("binding",binding).put("next",title).put("visited",JSONArray())
                .put("chapters",JSONArray()).put("completed",0L)
            val visited=state.getJSONArray("visited").let{a->(0 until a.length()).map(a::getString).toMutableSet()}
            val chapters=state.getJSONArray("chapters").let{a->(0 until a.length()).map{unpack(a.getJSONObject(it))}.associateByTo(linkedMapOf()){key(it.url)}}
            var expected=state.optLong("expected",-1L).takeIf{it>0}
            var revision=state.optString("editionRevision").takeIf{it.isNotBlank()&&it!="null"}
            while(state.optLong("completed",0L)==0L){
                active(stop)
                val next=state.getString("next")
                require(AdaptiveProviderUrl.sameSelection(title,next)||AdaptiveProviderEngine.paginationSibling(title,next))
                require(key(next) !in visited)
                val doc=NexusDownloadV11Web.writtenPage(c,source,next,stop){d->hasRoster(d,NexusDownloadV11Web.subjects(d))}
                require(!NexusDownloadV11Web.selectedAttachmentGraphIncomplete(doc)){"Publisher chapter roster has unresolved attachment references"}
                val incoming=window(doc,title,NexusDownloadV11Web.subjects(doc),illustrated)
                require(incoming.chapters.isNotEmpty()){"Publisher chapter window remains unresolved"}
                if(incoming.expected!=null&&expected!=null&&incoming.expected!=expected||
                    incoming.editionRevision!=null&&revision!=null&&incoming.editionRevision!=revision){
                    atomic.delete();throw IllegalStateException("Publisher chapter inventory changed during enumeration")
                }
                expected=expected?:incoming.expected;revision=revision?:incoming.editionRevision
                val count=chapters.size
                for(chapter in incoming.chapters){
                    val old=chapters[key(chapter.url)]
                    if(old!=null&&(old.number!=chapter.number||old.revision!=null&&chapter.revision!=null&&old.revision!=chapter.revision)){
                        atomic.delete();throw IllegalStateException("Publisher chapter changed during enumeration")
                    }
                    if(old==null||old.revision==null&&chapter.revision!=null)chapters[key(chapter.url)]=chapter
                }
                if(chapters.size==count){
                    // Once the publisher changes/rotates a paginated index,
                    // the earlier observation might be stale. Reopen from
                    // the actual title next pass rather than looping forever.
                    atomic.delete();throw IllegalStateException("Chapter continuation repeated the retained roster")
                }
                val continuation=NexusDownloadV11Web.writtenContinuation(doc,source)
                require(!continuation.blocked){"Chapter pagination is not resolved"}
                val following=continuation.address
                if(following!=null){
                    require(AdaptiveProviderEngine.paginationSibling(title,following)&&key(following) !in visited&&key(following)!=key(next))
                }else{
                    // Missing Next alone is not evidence that these are all
                    // chapters. Accept a reconciled total, an explicit
                    // whole-title roster, or an observed terminal pager.
                    require(expected?.let{it==chapters.size.toLong()}?: (incoming.declaredFull||continuation.explicitEnd)){
                        "Publisher chapter roster has no verified end or complete count"
                    }
                    require(chapters.values.map{it.number}.distinct().size==chapters.size){"Conflicting chapter numbers require an exact volume mapping"}
                    state.put("completed",System.currentTimeMillis())
                }
                visited+=key(next)
                state.put("visited",JSONArray(visited.toList())).put("chapters",JSONArray(chapters.values.map(Chapter::wire)))
                    .put("expected",expected?:JSONObject.NULL).put("editionRevision",revision?:JSONObject.NULL)
                    .put("next",following?:JSONObject.NULL)
                save(atomic,state)
            }
            require(chapters.isNotEmpty()&&chapters.values.map{it.number}.distinct().size==chapters.size)
            val ordered=chapters.values.sortedWith(compareBy<Chapter>{it.number}.thenBy{it.url})
            val tag=language.trim().takeIf{it.matches(Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*"))}
                ?:if(language.equals("English",true))"en" else "und"
            ordered.mapIndexed{i,ch->
                val stable=NexusCorpusProtocol.digest(work.id+"\n"+key(ch.url))
                NexusDownloadV11Contract.Member(stable,ch.url,"chapter-"+stable.take(24)+".epub","application/epub+zip",
                    method="novel-chapter",metadata=JSONObject().put("seriesUrl",title).put("chapterOrdinal",i+1)
                        .put("language",tag).put("number",ch.number).put("chapterTitle",ch.title).put("role","written-chapter")
                        .put("chapterReader","adaptive-v1").apply{ch.revision?.let{put("sourceRevision",it)}
                        if(illustrated)revision?.let{put("titleRevision",it)}}.toString())
            }
        }
    }

    /** Reopen exactly a leaf from the established roster with the same
     * shared publisher transport. A positively declared within-chapter page
     * roster uses its own durable exact source transaction; unresolved
     * controls remain pending rather than certify a truncated reader. */
    fun reader(c:Context,source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,
               member:NexusDownloadV11Contract.Member,destination:File,stop:()->Boolean):Document{
        val meta=JSONObject(member.metadata)
        val title=meta.getString("seriesUrl")
        require(work.completeInventory&&member in work.members&&source.module=="Books"&&
            meta.optString("chapterReader")=="adaptive-v1"&&title==JSONObject(work.metadata).optString("seriesUrl")&&
            member.id==NexusCorpusProtocol.digest(work.id+"\n"+key(member.url))&&AdaptiveProviderUrl.samePublisher(title,member.url)&&
            AdaptiveProviderUrl.samePublisher(source.url,title)&&GalleryListing.retainable(member.url))
        val doc=NexusDownloadV11Web.fullWrittenChapter(c,source,member.url,stop,allowPage=true)
        require(AdaptiveProviderUrl.sameSelection(member.url,doc.location())){"Publisher returned another chapter"}
        val listed=com.azrael.pixivdumpsync.NovelChapter(meta.getDouble("number"),meta.getString("chapterTitle"),member.url)
        val selectedChapter=runCatching{NovelEpubParser.readerChapter(doc,member.url,listed)}.getOrNull()
        if(selectedChapter!=null)require(selectedChapter.number==listed.number)
        else{
            val declared=NexusDownloadV11Web.subjects(doc).filter{"Chapter" in types(it)}.mapNotNull{row->
                text(row,"position")?.toDoubleOrNull()?:text(row,"chapterNumber")?.toDoubleOrNull()
            }.distinct()
            val heading=doc.select("h1,h2,.chapter-title,.chapter-name,[itemprop=headline]").any{
                it.text().trim().equals(listed.title.trim(),true)
            }
            require((declared.isNotEmpty()&&declared.singleOrNull()==listed.number)||(declared.isEmpty()&&heading)){
                "Reader identity does not agree with the exact chapter roster"
            }
        }
        // An explicitly observed next/previous chapter can share this
        // reader's opaque path but have a different exact item query.
        // Remove only links proven to reach another already admitted
        // chapter; every unresolved within-chapter pagination control
        // remains an actual possible missing page.
        val ordinal=meta.getInt("chapterOrdinal")
        val knownUrls=listOfNotNull(work.members.getOrNull(ordinal-2),work.members.getOrNull(ordinal)).filter{
            JSONObject(it.metadata).optInt("chapterOrdinal") in setOf(ordinal-1,ordinal+1)
        }.map{it.url}
        val known=knownUrls.map(::key).toHashSet()
        fun withinChapter(page:Document):AdaptiveProviderEngine.Continuation{
            val continuationDoc=page.clone()
            for(control in continuationDoc.select("a[href],link[rel],[data-next-url],[data-next-page]")){
                val declared=listOf(control.attr("href"),control.attr("data-next-url"),control.attr("data-next-page")).filter(String::isNotBlank)
                if(declared.any{it.all(Char::isDigit)})continue
                val urls=declared.map{raw->address(page.location(),raw)}
                if(urls.isNotEmpty()&&urls.all{it!=null&&key(it) in known})control.remove()
            }
            return NexusDownloadV11Web.writtenContinuation(continuationDoc,source)
        }
        return NexusDownloadV11ChapterPages.assemble(c,source,work,member,destination,doc,listed.number,knownUrls,::withinChapter,stop)
    }
}
