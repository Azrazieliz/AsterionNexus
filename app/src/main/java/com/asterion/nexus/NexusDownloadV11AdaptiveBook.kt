package com.asterion.nexus

import android.content.Context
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
    data class Chapter(val url:String,val number:Double,val title:String,val revision:String?,val revisionKind:String?=null){
        fun wire()=JSONObject().put("url",url).put("number",number).put("title",title).put("revision",revision?:JSONObject.NULL)
            .put("revisionKind",revisionKind?:JSONObject.NULL)
    }
    data class Window(val chapters:List<Chapter>,val expected:Long?,val declaredFull:Boolean,val editionRevision:String?)

    /** Exact structured Chapter records or numbered links inside an actual
     * chapter roster. A related item's "Chapter 1" in a sidebar is never
     * admitted. Distinct chapter numbers/identities must agree. */
    internal fun window(doc:Document,title:String,entities:List<JSONObject>, illustrated:Boolean=false):Window{
        require(AdaptiveProviderUrl.sameSelection(doc.location(),title)||AdaptiveProviderEngine.paginationSibling(title,doc.location()))
        val found=linkedMapOf<String,Chapter>()
        fun add(url:String?,number:Double?,caption:String?,revision:String?,revisionKind:String?){
            val exact=address(doc.location(),url)?:return
            if(!AdaptiveProviderUrl.samePublisher(title,exact)||AdaptiveProviderUrl.sameSelection(title,exact)||
                AdaptiveProviderEngine.paginationSibling(title,exact))return
            require(number!=null&&number.isFinite()&&number>=0){"Chapter roster has an unresolved ordering"}
            val chapter=Chapter(exact,number,caption?.takeIf(String::isNotBlank)?:"Chapter "+number,revision,revisionKind)
            val previous=found[key(exact)]
            require(previous==null||previous.number==number&&(previous.revision==null||revision==null||previous.revisionKind!=revisionKind||previous.revision==revision)){
                "Conflicting exact chapter identity or revision"
            }
            if(previous==null||previous.revision==null&&revision!=null||
                previous.revisionKind!="version"&&revisionKind=="version")found[key(exact)]=chapter
        }
        val acceptedTypes=if(illustrated)comicTypes else bookTypes
        val selected=entities.filter{entity->types(entity).any{it in acceptedTypes}}
        for(entity in selected)for(row in rows(entity.opt("hasPart")).filter{"Chapter" in types(it)}){
            val caption=text(row,"name")?:text(row,"headline")
            add(text(row,"url")?:text(row,"@id"),text(row,"position")?.toDoubleOrNull()
                ?:text(row,"chapterNumber")?.toDoubleOrNull()?:caption?.let(NovelEpubParser::parseChapterNumber),
                caption,text(row,"version")?:text(row,"dateModified"),
                if(text(row,"version")!=null)"version"else if(text(row,"dateModified")!=null)"modified"else null)
        }
        val scope=doc.select(regions).filter{it.closest(excluded)==null}
        for(region in scope)for(a in region.select("a[href]")){
            if(a.closest(excluded)!=null||a.closest(".pagination,.chapter-pagination,.pager")!=null||
                a.attr("rel").split(Regex("\\s+")).any{it.equals("next",true)||it.equals("prev",true)})continue
            val caption=a.text().trim()
            val n=a.attr("data-chapter-number").toDoubleOrNull()?:NovelEpubParser.parseChapterNumber(caption)
            if(n==null)continue
            val version=a.attr("data-revision").takeIf(String::isNotBlank)
            val modified=listOf("data-updated","data-last-modified").firstNotNullOfOrNull{
                a.attr(it).takeIf(String::isNotBlank)
            }?:a.selectFirst("time[datetime]")?.attr("datetime")?.takeIf(String::isNotBlank)
            add(a.attr("href"),n,caption,version?:modified,if(version!=null)"version"else if(modified!=null)"modified"else null)
        }
        val counts=selected.flatMap{r->listOf("numberOfChapters","chapterCount","totalChapters").mapNotNull{ text(r,it)?.toLongOrNull() }}+
            scope.flatMap{r->listOf("data-chapter-count","data-total-chapters").mapNotNull{r.attr(it).toLongOrNull()}}+
            doc.select("[data-total-chapters]").filter{e->e.closest(excluded)==null&&
                scope.any{root->root==e||root.parents().contains(e)||e.parents().contains(root)}}.mapNotNull{it.attr("data-total-chapters").toLongOrNull()}
        require(counts.all{it>0}&&counts.distinct().size<=1){"Conflicting publisher chapter totals"}
        val revision=selected.mapNotNull{ text(it,"version")?:text(it,"dateModified") }.distinct()
        require(revision.size<=1){"Conflicting title revisions"}
        val full=scope.any{it.attr("data-complete-inventory").equals("true",true)||it.attr("data-all-chapters").equals("true",true)}
        return Window(found.values.toList(),counts.firstOrNull(),full,revision.singleOrNull())
    }
    internal fun unpack(row:JSONObject)=Chapter(row.getString("url"),row.getDouble("number"),row.getString("title"),
        row.optString("revision").takeIf{it.isNotBlank()&&it!="null"},
        row.optString("revisionKind").takeIf{it in setOf("version","modified")})

    /** A final page is not proof of an entire title when the selected
     * root itself advertises an earlier chapter-index page. Never invent
     * a missing first-page endpoint from numeric/opaque pagination. */
    internal fun firstPage(doc:Document,title:String):Boolean{
        if(!AdaptiveProviderUrl.sameSelection(doc.location(),title))return false
        val uri=java.net.URI(doc.location())
        val pathPage=Regex("(?i)/(?:page|paged|p)/(\\d+)$").find(uri.rawPath.orEmpty().trimEnd('/'))
            ?.groupValues?.get(1)?.toLongOrNull()
        if(pathPage!=null&&pathPage>1L)return false
        val ordinalKeys=setOf("page","paged","p","pagenum","page_num")
        for(pair in uri.rawQuery.orEmpty().split('&').filter{it.isNotBlank()}){
            val key=pair.substringBefore('=').lowercase(Locale.ROOT);val value=pair.substringAfter('=',"")
            if(key in ordinalKeys||key.matches(Regex("query-[0-9]+-page"))){
                if(value.toLongOrNull()?.let{it>1L||it<0L}!=false)return false
            }
            if(key in setOf("offset","start")&&value.toLongOrNull()!=0L)return false
            if(key in setOf("cursor","after","before","next_cursor","page_cursor","page_token","pagetoken","continuation","continuation_token","startafter","start_after")&&value.isNotBlank())return false
        }
        val pagers=".pagination,.chapter-pagination,.chapter-page-list,.pager,.page-links,.wp-pagenavi,.pagination-links,nav[aria-label*=pagination],[data-pagination]"
        val markers=doc.select("[aria-current=page],.pagination .active,.pagination .current,.chapter-pagination .active,.chapter-pagination .current,.chapter-page-list .active,.chapter-page-list .current,.pager .active,.pager .current,.page-numbers.current")
            .filter{it.closest(excluded)==null}.mapNotNull{it.text().trim().toLongOrNull()}
        if(markers.any{it>1L})return false
        for(e in doc.select("a[href],link[rel]")){
            if(e.closest(excluded)!=null||e.hasAttr("disabled")||e.attr("aria-disabled").equals("true",true)||
                e.closest(".disabled,[aria-disabled=true]")!=null)continue
            val prev=e.attr("rel").split(Regex("\\s+")).any{it.equals("prev",true)||it.equals("previous",true)}||
                e.closest(pagers)!=null&&(e.hasClass("prev")||e.hasClass("previous")||e.parent()?.hasClass("prev")==true||
                    e.attr("aria-label").trim().lowercase(Locale.ROOT) in setOf("previous","previous page","prev","first page"))
            if(prev&&address(doc.location(),e.attr("href"))?.let{AdaptiveProviderEngine.paginationSibling(title,it)}==true)return false
        }
        return true
    }

    internal fun positiveFirstPage(doc:Document):Boolean{
        val path=java.net.URI(doc.location())
        val page=Regex("(?i)/(?:page|paged|p)/(1)$").find(path.rawPath.orEmpty().trimEnd('/'))
        if(page!=null)return true
        if(path.rawQuery.orEmpty().split('&').any{pair->
            val k=pair.substringBefore('=').lowercase(Locale.ROOT);val v=pair.substringAfter('=',"")
            (k in setOf("page","paged","p","pagenum","page_num")||k.matches(Regex("query-[0-9]+-page")))&&v=="1"||
                k in setOf("offset","start")&&v=="0"
        })return true
        val first=doc.select("[data-first-page=true],[data-chapter-start=0],[data-start-index=0]").any{it.closest(excluded)==null&&it.closest(regions)!=null}
        if(first)return true
        val markers=doc.select("[aria-current=page],.pagination .active,.pagination .current,.chapter-pagination .active,.chapter-pagination .current,.chapter-page-list .active,.chapter-page-list .current,.pager .active,.pager .current,.page-numbers.current")
            .filter{it.closest(excluded)==null}.mapNotNull{it.text().trim().toLongOrNull()}
        if(markers.isNotEmpty()&&markers.all{it==1L})return true
        return doc.select(".pagination .prev.disabled,.pagination .previous.disabled,.chapter-pagination .prev.disabled,.chapter-page-list .prev.disabled,.pager .prev.disabled,[rel=prev][aria-disabled=true]")
            .any{it.closest(excluded)==null}
    }
    /** Each reusable continuation page must positively echo the same
     * whole-title identity/revision as a freshly observed exact first page.
     * Unversioned censuses can complete in one uninterrupted observation,
     * but cannot splice old cached prefixes onto later current pages. */
    fun inventory(c:Context,source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,
                  title:String,language:String,stop:()->Boolean):List<NexusDownloadV11Contract.Member> =
        inventory(c,source,work,title,language,stop,false)
    fun inventory(c:Context,source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,
                  title:String,language:String,stop:()->Boolean,illustrated:Boolean):List<NexusDownloadV11Contract.Member>{
        require(source.module=="Books"&&AdaptiveProviderUrl.samePublisher(source.url,title)&&GalleryListing.retainable(title))
        val binding=NexusCorpusProtocol.digest(source.id+"\n"+source.url+"\n"+source.metadata+"\n"+work.id+"\n"+title+(if(illustrated)"\nillustrated-title" else ""))
        return NexusPublicationLock.withObjectLock(c.filesDir,"v11-written-index",binding,{stop()}){
            fun observe(next:String):Triple<Document,Window,com.azrael.galleryflow.AdaptiveProviderEngine.Continuation>{
                active(stop)
                val doc=NexusDownloadV11Web.writtenPage(c,source,next,stop){d->hasRoster(d,NexusDownloadV11Web.subjects(d))}
                require(AdaptiveProviderUrl.sameSelection(next,doc.location())&&!NexusDownloadV11Web.selectedAttachmentGraphIncomplete(doc)){
                    "Publisher chapter roster has unresolved attachment references or changed selection"
                }
                val incoming=window(doc,title,NexusDownloadV11Web.subjects(doc),illustrated)
                require(incoming.chapters.isNotEmpty()){"Publisher chapter window remains unresolved"}
                val continuation=NexusDownloadV11Web.writtenContinuation(doc,source)
                require(!continuation.blocked){"Chapter pagination is not resolved"}
                return Triple(doc,incoming,continuation)
            }
            // Always reobserve the actual title root, even if the previous
            // census completed moments ago. A changed root never inherits
            // another source revision's cached continuation.
            val first=observe(title)
            require(firstPage(first.first,title)){"Selected chapter index begins after the actual first page"}
            val acceptedTypes=if(illustrated)comicTypes else bookTypes
            val authority=NexusDownloadV11WorkPages.root(first.first,NexusDownloadV11Web.subjects(first.first)
                .filter{row->types(row).any{it in acceptedTypes}})
            val legacyBinding=NexusCorpusProtocol.digest(source.id+"\n"+source.url+"\n"+source.metadata+"\n"+work.id+"\n"+work.edition+"\n"+title+
                (if(illustrated)"\nillustrated-title" else ""))
            // This obsolete cache could combine unversioned observations
            // from different runs. Retire only its private index metadata.
            android.util.AtomicFile(File(c.noBackupFilesDir,"nexus-written-inventories/"+legacyBinding+".json")).delete()
            val frontier=authority?.let{NexusDownloadV11ChapterCensus.open(c,binding,title,it,first.second,first.third,stop)}
            val chapters=linkedMapOf<String,Chapter>()
            val visited=linkedSetOf<String>()
            var expected:Long?=null;var revision:String?=null
            var next:String?=title
            var freshRequired=false
            var usedRetained=false
            while(next!=null){
                active(stop);val selected=next
                require(AdaptiveProviderUrl.sameSelection(title,selected)||AdaptiveProviderEngine.paginationSibling(title,selected))
                require(visited.add(key(selected))){"Repeated chapter continuation"}
                val retained=if(selected==title||freshRequired)null else frontier?.read(selected)
                if(retained!=null)usedRetained=true
                val actual=if(selected==title)first else if(retained==null)observe(selected)else null
                val incoming=actual?.second?:checkNotNull(retained).window
                val continuation=actual?.third?:checkNotNull(retained).continuation
                require(!incoming.declaredFull||continuation.address==null){"Publisher full chapter roster contradicts its continuation"}
                // Once an unversioned continuation is actually observed,
                // no later old checkpoint can serve as current evidence.
                if(actual!=null&&selected!=title){
                    if(authority==null||!NexusDownloadV11WorkPages.witness(actual.first,title,authority,NexusDownloadV11Web.subjects(actual.first))){
                        freshRequired=true;frontier?.invalidate()
                        if(usedRetained)throw IllegalStateException("A current unversioned chapter window cannot extend a retained prior census; restart from the title")
                    }else if(!freshRequired)frontier?.write(selected,incoming,continuation)
                }
                if(incoming.expected!=null&&expected!=null&&incoming.expected!=expected||
                    incoming.editionRevision!=null&&revision!=null&&incoming.editionRevision!=revision){
                    frontier?.invalidate();throw IllegalStateException("Publisher chapter inventory changed during enumeration")
                }
                expected=expected?:incoming.expected;revision=revision?:incoming.editionRevision
                val count=chapters.size
                for(chapter in incoming.chapters){
                    val old=chapters[key(chapter.url)]
                    if(old!=null&&(old.number!=chapter.number||old.revision!=null&&chapter.revision!=null&&old.revisionKind==chapter.revisionKind&&old.revision!=chapter.revision)){
                        frontier?.invalidate();throw IllegalStateException("Publisher chapter changed during enumeration")
                    }
                    if(old==null||old.revision==null&&chapter.revision!=null||old.revisionKind!="version"&&chapter.revisionKind=="version")chapters[key(chapter.url)]=chapter
                }
                if(chapters.size==count){
                    frontier?.invalidate();throw IllegalStateException("Chapter continuation repeated the retained roster")
                }
                if(expected?.let{chapters.size.toLong()>it}==true){
                    frontier?.invalidate();throw IllegalStateException("Chapter roster exceeds the declared complete count")
                }
                next=continuation.address
                if(next!=null){
                    require(AdaptiveProviderEngine.paginationSibling(title,next)&&key(next) !in visited)
                }else{
                    // A disabled final pager alone is acceptable only after
                    // a positively current first-root traversal, and cannot
                    // contradict an independently advertised chapter total.
                    require(expected?.let{it==chapters.size.toLong()}?: (first.second.declaredFull||
                        continuation.explicitEnd&&positiveFirstPage(first.first))){
                        "Publisher chapter roster has no verified end or complete count"
                    }
                }
            }
            require(chapters.isNotEmpty()&&chapters.values.map{it.number}.distinct().size==chapters.size){
                "Conflicting chapter numbers require an exact volume mapping"
            }
            frontier?.finish()
            val ordered=chapters.values.sortedWith(compareBy<Chapter>{it.number}.thenBy{it.url})
            val tag=language.trim().takeIf{it.matches(Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*"))}
                ?:if(language.equals("English",true))"en" else "und"
            ordered.mapIndexed{i,ch->
                val stable=NexusCorpusProtocol.digest(work.id+"\n"+key(ch.url))
                NexusDownloadV11Contract.Member(stable,ch.url,"chapter-"+stable.take(24)+".epub","application/epub+zip",
                    method="novel-chapter",metadata=JSONObject().put("seriesUrl",title).put("chapterOrdinal",i+1)
                        .put("language",tag).put("number",ch.number).put("chapterTitle",ch.title).put("role","written-chapter")
                        .put("chapterReader","adaptive-v1").apply{ch.revision?.let{put("sourceRevision",it)}
                        ch.revisionKind?.let{put("sourceRevisionKind",it)}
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
        fun withinChapter(page:Document)=withinChapterContinuation(page,source,knownUrls)
        return NexusDownloadV11ChapterPages.assemble(c,source,work,member,destination,doc,listed.number,knownUrls,::withinChapter,stop)
    }
    /** Remove only actual controls whose every declared destination is
     * one of the exact adjacent chapters in this independently completed
     * source census. Native reader host aliases may be compared by the
     * existing authorized native identity rule; nothing new is followed. */
    internal fun withinChapterContinuation(page:Document,source:NexusDownloadV11Contract.Source,knownUrls:List<String>,
                                           samePage:(String,String)->Boolean={a,b->AdaptiveProviderUrl.sameSelection(a,b)}):AdaptiveProviderEngine.Continuation{
        val continuationDoc=page.clone()
        for(control in continuationDoc.select("a[href],link[rel],[data-next-url],[data-next-page]")){
            val declared=listOf(control.attr("href"),control.attr("data-next-url"),control.attr("data-next-page")).filter(String::isNotBlank)
            if(declared.any{it.all(Char::isDigit)})continue
            val urls=declared.map{raw->AdaptiveProviderUrl.resolve(page.location(),raw)?.takeIf{GalleryListing.retainable(it)}}
            if(urls.isNotEmpty()&&urls.all{url->url!=null&&knownUrls.any{samePage(it,url)}})control.remove()
        }
        return NexusDownloadV11Web.writtenContinuation(continuationDoc,source)
    }

}
