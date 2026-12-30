package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.GalleryListing
import com.azrael.pixivdumpsync.SequenceOrder
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.File
import java.io.InterruptedIOException
import java.util.Locale

/** Exact unfamiliar illustrated reader source: no preview grid or unknown
 * continuation is ever treated as a complete original page inventory. */
internal object NexusDownloadV11AdaptiveIllustrated {
    private const val scope="[data-comic-reader],[data-page-roster],[data-reader-pages],#comic-reader,#chapter-pages,.comic-reader,.chapter-pages"
    private const val excluded="[hidden],aside,.related,.recommendations,.recommended,.advertisement,.ads,.ad,.thumbnail,.preview,.carousel"
    private const val loading="[aria-busy=true],[data-loading=true],[data-hydration-pending=true],[data-reader-state=loading],[data-reader-state=pending],[data-reader-state=incomplete]"
    private const val ordinals="[data-page-number],[data-page-ordinal],[data-page-index]"
    private val extensions=mapOf("jpg" to "image/jpeg","jpeg" to "image/jpeg","png" to "image/png","webp" to "image/webp",
        "gif" to "image/gif","avif" to "image/avif","bmp" to "image/bmp")
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Illustrated reader roster paused")}
    private fun field(e:Element,name:String)=e.attr(name).trim().takeIf{it.isNotEmpty()}
    private fun jsonField(o:JSONObject,name:String)=o.optString(name).takeIf{it.isNotBlank()&&it!="null"}
    private fun absolute(base:String,raw:String):String?=AdaptiveProviderUrl.resolve(base,raw)?.takeIf{GalleryListing.retainable(it)}
    private fun number(e:Element,names:List<String>):Long?{
        val parsed=names.mapNotNull{field(e,it)}.map{it.toLongOrNull()?:error("Publisher page count or order cannot be interpreted")}
        require(parsed.distinct().size<=1){"Conflicting page count or order"}
        return parsed.firstOrNull()
    }
    private fun read(file:AtomicFile):JSONObject?=runCatching{JSONObject(file.readFully().toString(Charsets.UTF_8))}.getOrNull()
    private fun write(file:AtomicFile,row:JSONObject){
        val out=file.startWrite()
        try{out.write(row.toString().toByteArray(Charsets.UTF_8));file.finishWrite(out)}
        catch(t:Throwable){file.failWrite(out);throw t}
    }
    data class TranslationOf(val chapterUrl:String,val pageUrl:String,val ordinal:Long,val sha:String?,val bytes:Long?){
        fun wire()=JSONObject().put("chapterUrl",chapterUrl).put("pageUrl",pageUrl).put("ordinal",ordinal)
            .put("sha256",sha?:JSONObject.NULL).put("bytes",bytes?:JSONObject.NULL)
    }
    private fun translationRead(row:JSONObject):TranslationOf{
        val origin=TranslationOf(row.getString("chapterUrl"),row.getString("pageUrl"),row.getLong("ordinal"),
            jsonField(row,"sha256"),row.optLong("bytes",-1L).takeIf{it>0})
        require(GalleryListing.retainable(origin.chapterUrl)&&GalleryListing.retainable(origin.pageUrl)&&origin.ordinal>0&&
            (origin.sha==null||origin.sha.matches(Regex("[0-9a-f]{64}"))))
        return origin
    }
    data class Original(val ordinal:Long,val url:String,val mime:String,val bytes:Long?,val sha:String?,val revision:String?,
                        val translationOf:TranslationOf?=null,val unresolvedTranslation:Boolean=false,val sourcePage:String?=null){
        fun wire()=JSONObject().put("ordinal",ordinal).put("url",url).put("mime",mime)
            .put("bytes",bytes?:JSONObject.NULL).put("sha256",sha?:JSONObject.NULL).put("revision",revision?:JSONObject.NULL)
            .put("translationOf",translationOf?.wire()?:JSONObject.NULL).put("unresolvedTranslation",unresolvedTranslation)
            .put("sourcePage",sourcePage?:JSONObject.NULL)
    }
    private fun unpack(o:JSONObject)=Original(o.getLong("ordinal"),o.getString("url"),o.getString("mime"),
        o.optLong("bytes",-1).takeIf{it>0},jsonField(o,"sha256"),jsonField(o,"revision"),
        o.optJSONObject("translationOf")?.let(::translationRead),o.optBoolean("unresolvedTranslation"),jsonField(o,"sourcePage"))
    data class Proof(val url:String,val chapterRevision:String?,val pages:List<Original>,val windows:List<JSONObject> = emptyList())
    internal data class Window(val canonical:String,val observation:String,val total:Long,val start:Long,val end:Long,
        val chapterId:String?,val identityProof:String,val chapterRevision:String?,val pages:List<Original>,
        val declaredNext:String?,val more:Boolean,val genericNext:Boolean=false){
        fun seal(next:String?)=JSONObject().put("canonical",canonical).put("observation",observation).put("total",total)
            .put("start",start).put("end",end).put("chapterId",chapterId?:JSONObject.NULL).put("identityProof",identityProof)
            .put("chapterRevision",chapterRevision?:JSONObject.NULL).put("next",next?:JSONObject.NULL)
            .put("pageRosterSha256",NexusCorpusProtocol.digest(JSONArray(pages.map(Original::wire)).toString()))
        fun wire(next:String?)=seal(next).put("pages",JSONArray(pages.map(Original::wire)))
    }
    private fun types(row:JSONObject):Set<String> = when(val t=row.opt("@type")){
        is String->listOf(t)
        is JSONArray->List(t.length()){t.optString(it)}
        else->emptyList()
    }.map{it.substringAfterLast('/').substringAfterLast('#')}.toSet()

    private fun rows(raw:Any?):List<JSONObject> = when(raw){
        is JSONObject->listOf(raw)
        is JSONArray->List(raw.length()){raw.optJSONObject(it)}.filterNotNull()
        else->emptyList()
    }
    /** A partial English page can only replace its actual original when
     * a publisher explicitly attests the foreign chapter, original page
     * URL and original ordinal. The normal original-image URL attribute
     * alone is not cross-edition evidence. Conflicts remain descriptive
     * unresolved claims, not authority to omit original pages. */
    private fun correspondence(doc:Document,nodes:List<Element>,typedChapters:List<JSONObject>,pageUrl:String,position:Long):
        Pair<TranslationOf?,Boolean>{
        val candidates=mutableListOf<TranslationOf>();var mentioned=false;var unresolved=false
        fun admit(chapter:String?,page:String?,ordinal:String?,sha:String?,bytes:String?){
            mentioned=true
            val ch=chapter?.let{absolute(doc.location(),it)};val p=page?.let{absolute(doc.location(),it)}
            val n=ordinal?.toLongOrNull()?.takeIf{it>0}
            val hash=sha?.lowercase()?.takeIf{it.matches(Regex("[0-9a-f]{64}"))}
            val extent=bytes?.toLongOrNull()?.takeIf{it>0}
            if(ch==null||p==null||n==null||sha!=null&&hash==null||bytes!=null&&extent==null||
                AdaptiveProviderUrl.sameSelection(p,pageUrl)){
                unresolved=true;return
            }
            candidates+=TranslationOf(ch,p,n,hash,extent)
        }
        // Attributes can be on the scoped page wrapper or original image,
        // but only explicit translation-of fields qualify.
        val names=listOf("data-translation-of-chapter-url","data-translation-of-page-url","data-translation-of-page-ordinal",
            "data-translation-of-page-sha256","data-translation-of-page-bytes")
        val values=names.map{key->nodes.mapNotNull{field(it,key)}.distinct()}
        if(values.any{it.isNotEmpty()}){
            if(values.any{it.size>1}){mentioned=true;unresolved=true}
            else admit(values[0].singleOrNull(),values[1].singleOrNull(),values[2].singleOrNull(),values[3].singleOrNull(),values[4].singleOrNull())
        }
        for(chapter in typedChapters)for(image in listOf("hasPart","associatedMedia","encoding").flatMap{rows(chapter.opt(it))}){
            if("ImageObject" !in types(image))continue
            val locator=jsonField(image,"contentUrl")?.let{absolute(doc.location(),it)}?:continue
            if(!AdaptiveProviderUrl.sameSelection(locator,pageUrl))continue
            val donorPosition=(jsonField(image,"pageNumber")?:jsonField(image,"position"))?.toLongOrNull()
            if(donorPosition!=position){
                if(image.has("translationOfWork")){mentioned=true;unresolved=true}
                continue
            }
            if(!image.has("translationOfWork"))continue
            val relations=rows(image.opt("translationOfWork"))
            if(relations.size!=1||"ImageObject" !in types(relations.single())){mentioned=true;unresolved=true;continue}
            val origin=relations.single()
            val parent=rows(origin.opt("isPartOf")).singleOrNull()?.takeIf{"Chapter" in types(it)}
            admit(parent?.let{jsonField(it,"url")?:jsonField(it,"@id")},jsonField(origin,"contentUrl"),
                jsonField(origin,"pageNumber")?:jsonField(origin,"position"),
                jsonField(origin,"sha256"),jsonField(origin,"bytes"))
        }
        if(!mentioned)return null to false
        val unique=candidates.distinct()
        if(unresolved||unique.isEmpty())return null to true
        // Some structured sources enrich the same explicit relation with
        // an actual checksum/extent. Reconcile only noncontradictory facts.
        val first=unique.first()
        if(unique.any{it.ordinal!=first.ordinal||!AdaptiveProviderUrl.sameSelection(it.chapterUrl,first.chapterUrl)||
            !AdaptiveProviderUrl.sameSelection(it.pageUrl,first.pageUrl)}||
            unique.mapNotNull{it.sha}.distinct().size>1||unique.mapNotNull{it.bytes}.distinct().size>1)return null to true
        return first.copy(sha=unique.mapNotNull{it.sha}.firstOrNull(),bytes=unique.mapNotNull{it.bytes}.firstOrNull()) to false
    }

    /** Explicit page ordinals can be on the image or its page wrapper.
     * Identical originals at distinct positions remain distinct leaves. */
    internal fun prove(doc:Document,url:String,chapterNumber:Double,chapterRevision:String?,chapterTitle:String,
                       entities:List<JSONObject>,stop:()->Boolean):Proof{
        val actual=window(doc,url,url,chapterNumber,chapterRevision,chapterTitle,entities,true,null,stop)
        require(actual.start==1L&&actual.end==actual.total&&!actual.more&&actual.declaredNext==null){"Illustrated reader page roster is not complete"}
        return Proof(actual.canonical,actual.chapterRevision,actual.pages,listOf(actual.seal(null)))
    }

    internal fun window(doc:Document,url:String,requested:String,chapterNumber:Double,chapterRevision:String?,chapterTitle:String,
                        entities:List<JSONObject>,first:Boolean,firstId:String?,stop:()->Boolean):Window{
        active(stop)
        require(AdaptiveProviderUrl.sameSelection(requested,doc.location())&&AdaptiveProviderUrl.samePublisher(url,doc.location())&&
            (!first||AdaptiveProviderUrl.sameSelection(url,requested)))
        val candidatesRoots=doc.select(scope).filter{it.closest(excluded)==null}
        val root=candidatesRoots.filter{candidate->candidate.parents().none{it in candidatesRoots}}.singleOrNull()
            ?:error("Illustrated reader has no unique positively scoped page roster")
        require(root.closest(loading)==null&&root.select(loading).isEmpty()){"Illustrated reader declares unfinished current pages"}
        val typed=entities.filter{"Chapter" in types(it)}
        val typedNumbers=typed.mapNotNull{jsonField(it,"chapterNumber")?:jsonField(it,"position")}.map{
            it.toDoubleOrNull()?:error("Invalid typed illustrated chapter number")
        }
        val scopedNumber=field(root,"data-chapter-number")?.let{it.toDoubleOrNull()?:error("Invalid illustrated reader chapter")}
        val numbers=typedNumbers+listOfNotNull(scopedNumber)
        require(numbers.all{it==chapterNumber}&&(numbers.isNotEmpty()||
            doc.select("h1,h2,.chapter-title,.chapter-name").any{it.closest(excluded)==null&&it.text().trim().equals(chapterTitle.trim(),true)})){
            "Illustrated reader identity does not agree with the exact chapter roster"
        }
        val explicitRoots=listOf("data-chapter-url","data-canonical-chapter","data-reader-chapter-url").mapNotNull{field(root,it)}
            .map{absolute(doc.location(),it)?:error("Illustrated page window declares a nonlocal chapter root")}
        require(explicitRoots.all{AdaptiveProviderUrl.sameSelection(url,it)})
        val canonicals=doc.select("link[rel~=canonical]").mapNotNull{field(it,"href")}
            .map{absolute(doc.location(),it)?:error("Illustrated page canonical is unresolved")}
        require(canonicals.all{AdaptiveProviderUrl.sameSelection(url,it)||AdaptiveProviderUrl.sameSelection(doc.location(),it)})
        val rootTyped=typed.filter{row->(jsonField(row,"url")?:jsonField(row,"@id"))?.let{absolute(doc.location(),it)}
            ?.let{AdaptiveProviderUrl.sameSelection(url,it)}==true}
        val identifiers=(listOfNotNull(field(root,"data-chapter-id"))+typed.mapNotNull{jsonField(it,"identifier")}).distinct()
        require(identifiers.size<=1&& (firstId==null||identifiers.isEmpty()||identifiers.single()==firstId))
        val identity=identifiers.singleOrNull()
        val canonicalProof=first||explicitRoots.isNotEmpty()||rootTyped.isNotEmpty()||canonicals.any{AdaptiveProviderUrl.sameSelection(url,it)}
        require(canonicalProof||firstId!=null&&identity==firstId&&numbers.isNotEmpty()){
            "Illustrated page window does not positively bind the original chapter"
        }
        // A page-local modified timestamp is not a chapter-wide revision.
        // Full first readers retain the existing explicit whole-chapter
        // version evidence; later windows require a direct root witness.
        val revisionRows=if(first)typed else rootTyped
        val versions=(listOfNotNull(field(root,"data-chapter-revision"))+revisionRows.mapNotNull{jsonField(it,"version")}).distinct()
        val revisions=versions.ifEmpty{revisionRows.mapNotNull{jsonField(it,"dateModified")}.distinct()}
        require(revisions.size<=1&&(chapterRevision==null||revisions.isEmpty()||revisions.single()==chapterRevision)){
            "Illustrated chapter revision changed during enumeration"
        }
        val explicitWindow=listOf("data-window-start-page","data-page-window-start","data-first-page-ordinal",
            "data-window-end-page","data-page-window-end","data-last-page-ordinal").any(root::hasAttr)
        val count=number(root,listOf("data-page-count"))
        val windowCount=number(root,listOf("data-window-page-count","data-current-page-count"))
        // A page count on an explicitly bounded current window is not
        // automatically the entire chapter count. Whole totals must come
        // from the actual root's separate total declaration or exact
        // canonical Chapter metadata. Single unbounded complete readers
        // retain their existing page-count authority.
        val wholeCount=number(root,listOf("data-total-pages","data-original-page-count","data-chapter-page-count"))
        val authorityRows=if(explicitWindow)rootTyped else typed
        val totals=listOfNotNull(wholeCount)+authorityRows.flatMap{row->
            listOf("numberOfPages","pageCount","totalPages").mapNotNull{jsonField(row,it)}
        }.map{it.toLongOrNull()?:error("Invalid typed illustrated page total")}+
            (if(!explicitWindow)listOfNotNull(count)else emptyList())
        val total=totals.firstOrNull()?:error("Illustrated reader has no positive whole-chapter page total")
        require(total>0&&totals.all{it==total}){"Conflicting illustrated whole-chapter page totals"}
        val found=linkedMapOf<Long,Original>()
        val candidates=root.select(ordinals).filter{it.closest(excluded)==null}
        require(candidates.isNotEmpty())
        for(e in candidates){
            active(stop)
            val ordinal=number(e,listOf("data-page-number","data-page-ordinal"))
            val zero=number(e,listOf("data-page-index"))
            require(zero==null||zero>=0&&zero<Long.MAX_VALUE)
            val position=ordinal?:zero?.plus(1)?:error("Missing illustrated page position")
            require(position in 1..total&&(zero==null||zero+1==position))
            val pictures=if(e.normalName()=="img")listOf(e) else e.select("img").filter{it.closest(excluded)==null}
            val anchors=(if(e.normalName()=="a")listOf(e) else e.select("a[href]").filter{it.closest(excluded)==null})
                .filter{it.attr("rel").split(Regex("\\s+")).any{r->r.equals("original",true)}}
            val nodes=listOf(e)+pictures+anchors
            val urls=(nodes.flatMap{node->listOf("data-original","data-original-url","data-full-url","data-full-src").mapNotNull{field(node,it)}}+
                anchors.mapNotNull{field(it,"href")}).map{absolute(doc.location(),it)?:error("Unresolved original page locator")}.distinct()
            val original=urls.singleOrNull()?:error("Page has no unambiguous publisher original locator")
            val declared=nodes.mapNotNull{field(it,"data-original-mime")}.map{it.lowercase(Locale.ROOT)}.distinct()
            require(declared.size<=1)
            val suffix=AdaptiveProviderUrl.parse(original)?.encodedPath?.substringAfterLast('.',"")?.lowercase(Locale.ROOT)
            val inferred=suffix?.let(extensions::get)
            val mime=declared.singleOrNull()?:inferred?:error("Publisher original page format remains unresolved")
            require(mime in extensions.values&&(inferred==null||mime==inferred))
            val sizes=nodes.mapNotNull{number(it,listOf("data-original-bytes","data-original-size"))}.distinct()
            require(sizes.size<=1&&sizes.all{it>0})
            val hashes=nodes.mapNotNull{field(it,"data-original-sha256")}.map{it.lowercase(Locale.ROOT)}.distinct()
            require(hashes.size<=1&&hashes.all{it.matches(Regex("[0-9a-f]{64}"))})
            val pageRevisions=nodes.mapNotNull{field(it,"data-page-revision")}.distinct()
            require(pageRevisions.size<=1)
            val relation=correspondence(doc,nodes,typed,original,position)
            val row=Original(position,original,mime,sizes.singleOrNull(),hashes.singleOrNull(),pageRevisions.singleOrNull(),
                relation.first,relation.second,doc.location())
            val old=found[position]
            if(old==null)found[position]=row else{
                require(old.copy(translationOf=null,unresolvedTranslation=false)==row.copy(translationOf=null,unresolvedTranslation=false)){
                    "Conflicting original page declarations"
                }
                val a=old.translationOf;val b=row.translationOf
                val contradictory=a!=null&&b!=null&&(a.ordinal!=b.ordinal||
                    !AdaptiveProviderUrl.sameSelection(a.chapterUrl,b.chapterUrl)||!AdaptiveProviderUrl.sameSelection(a.pageUrl,b.pageUrl)||
                    a.sha!=null&&b.sha!=null&&a.sha!=b.sha||a.bytes!=null&&b.bytes!=null&&a.bytes!=b.bytes)
                val unresolved=old.unresolvedTranslation||row.unresolvedTranslation||contradictory
                val merged=if(unresolved)null else (a?:b)?.let{it.copy(sha=a?.sha?:b?.sha,bytes=a?.bytes?:b?.bytes)}
                found[position]=old.copy(translationOf=merged,unresolvedTranslation=unresolved)
            }
        }
        require(root.select("img").filter{it.closest(excluded)==null}.all{image->image.closest(ordinals)?.let{it in candidates}==true}){
            "Illustrated reader has an unnumbered image"
        }
        val pages=found.values.sortedBy{it.ordinal}
        val declaredStart=number(root,listOf("data-window-start-page","data-page-window-start","data-first-page-ordinal"))
        val declaredEnd=number(root,listOf("data-window-end-page","data-page-window-end","data-last-page-ordinal"))
        val whole=pages.size.toLong()==total&&pages.first().ordinal==1L&&pages.last().ordinal==total
        val start=if(whole)declaredStart?:1L else declaredStart?:error("Partial illustrated window has no declared first ordinal")
        val end=if(whole)declaredEnd?:total else declaredEnd?:error("Partial illustrated window has no declared last ordinal")
        val completeFlags=listOf("data-window-complete","data-page-window-complete","data-complete-page-window").filter(root::hasAttr)
            .map{root.attr(it).lowercase(Locale.ROOT)}
        require(completeFlags.none{it in setOf("false","0")}&&(whole||completeFlags.any{it in setOf("true","1")})){
            "Publisher has not positively established the complete current illustrated window"
        }
        require(start in 1L..total&&(!first||start==1L)&&end in start..total&&pages.size.toLong()==end-start+1L&&
            pages.withIndex().all{(i,page)->page.ordinal==start+i.toLong()}){
            "Illustrated reader window has missing or conflicting page ordinals"
        }
        require(windowCount?.let{it==pages.size.toLong()}!=false&&count?.let{it==total||explicitWindow&&it==pages.size.toLong()}!=false){
            "Illustrated window count contradicts its exact observed original page extent"
        }
        val specificallyNamed=listOf("data-next-window-url","data-page-window-next","data-chapter-next-page").any{field(root,it)?.lowercase(Locale.ROOT)
            ?.let{v->v !in setOf("false","0")}==true}
        val declaredNext=listOf("data-next-window-url","data-page-window-next","data-chapter-next-page","data-next-url")
            .mapNotNull{field(root,it)?.takeUnless{v->v.lowercase(Locale.ROOT) in setOf("false","0")}}
            .map{absolute(doc.location(),it)?:error("Illustrated next window is not an exact publisher URL")}.distinct()
        require(declaredNext.size<=1&&declaredNext.all{AdaptiveProviderUrl.samePublisher(url,it)&&
            !AdaptiveProviderUrl.sameSelection(doc.location(),it)&&!AdaptiveProviderUrl.sameSelection(url,it)})
        val more=(listOf(root)+root.select("[data-has-more],[data-has-next-page],[data-next-cursor],[data-infinite-scroll]")).any{node->
            node.attr("data-has-more").lowercase(Locale.ROOT) in setOf("true","1")||
                node.attr("data-has-next-page").lowercase(Locale.ROOT) in setOf("true","1")||
                node.attr("data-next-cursor").isNotBlank()||
                node.hasAttr("data-infinite-scroll")&&node.attr("data-infinite-scroll").lowercase(Locale.ROOT) !in setOf("false","0")
        }
        return Window(url,doc.location(),total,start,end,identity,if(canonicalProof)"canonical-chapter"else "exact-chapter-id",
            revisions.singleOrNull(),pages,declaredNext.singleOrNull(),more,!specificallyNamed&&declaredNext.isNotEmpty())
    }

    private fun nextWindow(doc:Document,source:NexusDownloadV11Contract.Source,window:Window,known:List<String>):String?{
        val continuation=NexusDownloadV11AdaptiveBook.withinChapterContinuation(doc,source,known)
        val declared=window.declaredNext?.takeUnless{url->window.genericNext&&known.any{AdaptiveProviderUrl.sameSelection(it,url)}}
        require(declared==null||continuation.address==null||AdaptiveProviderUrl.sameSelection(declared,continuation.address)){
            "Illustrated next-window controls disagree"
        }
        if(window.end==window.total){
            require(!continuation.blocked&&continuation.address==null&&declared==null&&!window.more){
                "Illustrated terminal window still declares unresolved pages"
            }
            return null
        }
        if(continuation.blocked){
            val exact=declared?:error("Illustrated source has unresolved next-window controls")
            val competitors=doc.select("a[rel~=next],link[rel~=next],[data-next-url],[data-next-page],[data-next-cursor],"+
                "[data-load-more],[data-has-more=true],[data-has-next-page=true],[data-infinite-scroll],.load-more,.load-more-pages").filter{
                it.closest(excluded)==null&&it.closest("[disabled],[aria-disabled=true],.disabled")==null&&
                !it.attr("data-load-more").equals("false",true)&&!it.attr("data-infinite-scroll").equals("false",true)
            }
            require(competitors.all{node->
                val urls=listOf("href","data-next-url","data-next-page","data-next-window-url","data-page-window-next","data-chapter-next-page")
                    .mapNotNull{field(node,it)?.takeUnless{v->v.lowercase(Locale.ROOT) in setOf("false","0")}}
                urls.isNotEmpty()&&urls.all{raw->!raw.all(Char::isDigit)&&absolute(doc.location(),raw)?.let{url->
                    AdaptiveProviderUrl.sameSelection(exact,url)||known.any{AdaptiveProviderUrl.sameSelection(it,url)}
                }==true}
            }){"Illustrated source has competing unresolved page controls"}
        }
        val next=declared?:continuation.address?:error("Illustrated page roster has an unobserved continuation")
        require(GalleryListing.retainable(next)&&AdaptiveProviderUrl.samePublisher(window.canonical,next)&&
            !AdaptiveProviderUrl.sameSelection(window.observation,next)&&!AdaptiveProviderUrl.sameSelection(window.canonical,next)&&
            known.none{AdaptiveProviderUrl.sameSelection(it,next)}){"Illustrated continuation leaves the exact chapter"}
        return next
    }

    /** Durable metadata only, scoped to the freshly reobserved first
     * window and explicit chapter-wide revision. Never retain media bytes
     * or reuse a page-local revision as a whole chapter checkpoint. */
    private class Windows(private val directory:File,private val binding:String,private val first:Window,firstNext:String,
                          private val stop:()->Boolean){
        private val rootDigest=NexusCorpusProtocol.digest(JSONObject().put("binding",binding).put("first",first.wire(firstNext)).toString())
        private var invalid=false
        init{
            require(directory.canonicalFile==directory.absoluteFile&&(directory.isDirectory||directory.mkdirs()))
            val marker=AtomicFile(File(directory,"root.json"))
            if(NexusDownloadV11AdaptiveIllustrated.read(marker)?.optString("rootDigest")!=rootDigest){
                clear()
                NexusDownloadV11AdaptiveIllustrated.write(marker,JSONObject().put("rootDigest",rootDigest))
            }
        }
        private fun file(start:Long)=AtomicFile(File(directory,"window-"+start+".json"))
        fun read(start:Long,request:String):Pair<Window,String?>?{
            NexusDownloadV11AdaptiveIllustrated.active(stop);if(invalid||first.chapterRevision==null)return null
            val record=NexusDownloadV11AdaptiveIllustrated.read(file(start))?:return null
            return runCatching{
                val raw=record.getString("payload");require(record.getString("sha256")==NexusCorpusProtocol.digest(raw))
                val row=JSONObject(raw)
                require(row.getString("rootDigest")==rootDigest&&row.getString("binding")==binding)
                val value=row.getJSONObject("window")
                val canonical=value.getString("canonical");val observation=value.getString("observation")
                val total=value.getLong("total");val begin=value.getLong("start");val end=value.getLong("end")
                val id=NexusDownloadV11AdaptiveIllustrated.jsonField(value,"chapterId");val identity=value.getString("identityProof")
                require(canonical==first.canonical&&AdaptiveProviderUrl.sameSelection(observation,request)&&
                    AdaptiveProviderUrl.samePublisher(canonical,observation)&&total==first.total&&begin==start&&end in begin..total&&
                    value.optString("chapterRevision")==first.chapterRevision&&
                    (first.chapterId==null||id==null||id==first.chapterId)&&
                    (identity=="canonical-chapter"||identity=="exact-chapter-id"&&first.chapterId!=null&&id==first.chapterId))
                val pages=value.getJSONArray("pages")
                require(value.getString("pageRosterSha256")==NexusCorpusProtocol.digest(pages.toString())&&pages.length().toLong()==end-begin+1)
                val actual=List(pages.length()){NexusDownloadV11AdaptiveIllustrated.unpack(pages.getJSONObject(it))}
                require(actual.withIndex().all{(i,p)->p.ordinal==begin+i.toLong()&&GalleryListing.retainable(p.url)&&
                    p.mime in NexusDownloadV11AdaptiveIllustrated.extensions.values&&(p.sha==null||p.sha.matches(Regex("[0-9a-f]{64}")))&&
                    p.sourcePage?.let{AdaptiveProviderUrl.sameSelection(it,observation)}==true})
                val next=NexusDownloadV11AdaptiveIllustrated.jsonField(value,"next")
                require((end<total)==(next!=null)&&next?.let{GalleryListing.retainable(it)&&
                    AdaptiveProviderUrl.samePublisher(canonical,it)&&!AdaptiveProviderUrl.sameSelection(observation,it)&&
                    !AdaptiveProviderUrl.sameSelection(canonical,it)}!=false)
                Window(canonical,observation,total,begin,end,id,identity,first.chapterRevision,actual,next,end<total) to next
            }.getOrNull()
        }
        fun keep(window:Window,next:String?){
            NexusDownloadV11AdaptiveIllustrated.active(stop);if(invalid||first.chapterRevision==null||window.chapterRevision!=first.chapterRevision)return
            val raw=JSONObject().put("rootDigest",rootDigest).put("binding",binding).put("window",window.wire(next)).toString()
            val record=JSONObject().put("payload",raw).put("sha256",NexusCorpusProtocol.digest(raw))
            if(directory.usableSpace<record.toString().toByteArray(Charsets.UTF_8).size.toLong())return
            try{NexusDownloadV11AdaptiveIllustrated.write(file(window.start),record)}catch(e:java.io.IOException){NexusDownloadV11AdaptiveIllustrated.active(stop)}
        }
        private fun clear(){directory.listFiles()?.filter{it.name.startsWith("window-")}?.forEach{it.delete()}}
        fun invalidate(){invalid=true;clear()}
    }

    private fun readWindows(c:Context,source:NexusDownloadV11Contract.Source,chapter:String,number:Double,revision:String?,title:String,
                            known:List<String>,directory:File,binding:String,stop:()->Boolean):Proof{
        val firstDoc=NexusDownloadV11Web.illustratedChapter(c,source,chapter,stop)
        val first=window(firstDoc,chapter,chapter,number,revision,title,NexusDownloadV11Web.subjects(firstDoc),true,null,stop)
        require(first.start==1L){"Selected illustrated reader did not start with original page one"}
        val firstNext=nextWindow(firstDoc,source,first,known)
        if(firstNext==null){
            directory.deleteRecursively()
            return Proof(chapter,first.chapterRevision,first.pages,listOf(first.seal(null)))
        }
        val cache=if(first.chapterRevision!=null)Windows(directory,binding,first,firstNext,stop)else{
            directory.deleteRecursively();null
        }
        val pages=first.pages.toMutableList();val windows=mutableListOf(first.seal(firstNext))
        val visited=mutableListOf(first.observation)
        var expected=Math.addExact(first.end,1L);var request:String?=firstNext
        var observedRevision=first.chapterRevision;var usedRetained=false;var reuse=cache!=null
        while(request!=null){
            active(stop);val current=request
            if(!AdaptiveProviderUrl.samePublisher(chapter,current)||visited.any{AdaptiveProviderUrl.sameSelection(it,current)}||
                known.any{AdaptiveProviderUrl.sameSelection(it,current)}){
                cache?.invalidate();throw IllegalStateException("Repeated or unrelated illustrated continuation")
            }
            val retained=if(reuse)cache?.read(expected,current)else null
            if(retained!=null)usedRetained=true
            val (actual,next)=retained?:run{
                val doc=NexusDownloadV11Web.illustratedChapter(c,source,current,stop)
                val fresh=window(doc,chapter,current,number,revision,title,NexusDownloadV11Web.subjects(doc),false,first.chapterId,stop)
                val following=nextWindow(doc,source,fresh,known)
                if(first.chapterRevision==null||fresh.chapterRevision==null){
                    reuse=false;cache?.invalidate()
                    if(usedRetained)throw IllegalStateException("Unversioned current illustrated window requires a fresh complete reader pass")
                }
                if(reuse)cache?.keep(fresh,following)
                fresh to following
            }
            if(actual.start!=expected||actual.total!=first.total||actual.end !in expected..first.total||
                !AdaptiveProviderUrl.sameSelection(current,actual.observation)){
                cache?.invalidate();throw IllegalStateException("Illustrated windows overlap, omit originals or change their declared total")
            }
            if(observedRevision!=null&&actual.chapterRevision!=null&&actual.chapterRevision!=observedRevision){
                cache?.invalidate();throw IllegalStateException("Illustrated chapter-wide revision changed during acquisition")
            }
            if(observedRevision==null)observedRevision=actual.chapterRevision
            visited+=actual.observation;pages+=actual.pages;windows+=actual.seal(next)
            if(actual.end==first.total){require(next==null);break}
            expected=Math.addExact(actual.end,1L);request=checkNotNull(next)
        }
        require(pages.size.toLong()==first.total&&pages.withIndex().all{(i,page)->page.ordinal==i.toLong()+1}){
            "Illustrated original roster remains incomplete"
        }
        // Only one whole chapter revision independently observed on all
        // windows can qualify a future title-list-based complete receipt.
        val completeRevision=first.chapterRevision?.takeIf{version->windows.all{it.optString("chapterRevision")==version}}
        return Proof(chapter,completeRevision,pages,windows)
    }

    /** Reuse the exact title census, then maintain atomic per-chapter
     * page rosters. Reuse requires a current title roster independently
     * identifying the same revision witnessed by the actual chapter reader. */
    fun inventory(c:Context,source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,
                  title:String,language:String,stop:()->Boolean):List<NexusDownloadV11Contract.Member>{
        val chapters=NexusDownloadV11AdaptiveBook.inventory(c,source,work,title,language,stop,illustrated=true)
        val root=File(c.noBackupFilesDir,"nexus-illustrated-inventories/"+NexusCorpusProtocol.digest(source.id+"\n"+work.id+"\n"+work.edition+"\n"+title)).canonicalFile
        require(root.isDirectory||root.mkdirs()||root.isDirectory)
        val out=mutableListOf<NexusDownloadV11Contract.Member>()
        val labels=chapters.map{SequenceOrder.index(SequenceOrder.Kind.VOLUME,JSONObject(it.metadata).getString("chapterTitle"))}
        require(labels.all{it==null}||labels.all{it!=null}){"Publisher volume grouping remains ambiguous"}
        val groupOrder=labels.distinct().sortedWith(compareBy<SequenceOrder.Index?>{it})
        val counts=mutableMapOf<Int,Int>()
        for((chapterIndex,chapter) in chapters.withIndex()){
            val volume=groupOrder.indexOf(labels[chapterIndex])+1
            val chapterOrdinal=(counts[volume]?:0)+1
            counts[volume]=chapterOrdinal
            active(stop)
            val data=JSONObject(chapter.metadata)
            val revision=jsonField(data,"sourceRevision")
            val binding=NexusCorpusProtocol.digest(chapter.id+"\n"+chapter.url+"\n"+data.getDouble("number")+"\n"+revision)
            val receipt=AtomicFile(File(root,chapter.id+".json"))
            val windowsDir=File(root,chapter.id+".windows").canonicalFile
            require(windowsDir.parentFile==root)
            val proof=NexusPublicationLock.withObjectLock(c.filesDir,"v11-illustrated-chapter",NexusCorpusProtocol.digest(chapter.id),stop){
                val cached=read(receipt)?.takeIf{r->revision!=null&&r.optString("schema") in
                    setOf("nexus.illustrated-reader-census/2","nexus.illustrated-reader-census/3")&&r.optString("binding")==binding&&
                    r.optString("chapterRevision")==revision&&AdaptiveProviderUrl.sameSelection(chapter.url,r.optString("url"))}
                cached?.let{r->runCatching{
                    val roster=r.getJSONArray("pages")
                    require(r.getLong("total")==roster.length().toLong()&&r.getString("rosterSha256")==NexusCorpusProtocol.digest(roster.toString()))
                    val pages=List(roster.length()){unpack(roster.getJSONObject(it))}
                    require(pages.isNotEmpty()&&pages.withIndex().all{(i,page)->page.ordinal==i.toLong()+1&&
                        GalleryListing.retainable(page.url)&&page.mime in extensions.values&&
                        (page.sha==null||page.sha.matches(Regex("[0-9a-f]{64}")))&&
                        page.sourcePage?.let{GalleryListing.retainable(it)&&AdaptiveProviderUrl.samePublisher(chapter.url,it)}!=false})
                    val windows=r.optJSONArray("windows")?.let{a->List(a.length()){a.getJSONObject(it)}}.orEmpty()
                    if(r.optString("schema")=="nexus.illustrated-reader-census/3"){
                        require(windows.isNotEmpty()&&r.optString("windowsSha256")==NexusCorpusProtocol.digest(JSONArray(windows).toString()))
                        var expected=1L
                        for((i,w) in windows.withIndex()){
                            val start=w.getLong("start");val end=w.getLong("end");val url=w.getString("observation")
                            require(start==expected&&end in start..pages.size.toLong()&&w.getLong("total")==pages.size.toLong()&&
                                AdaptiveProviderUrl.sameSelection(chapter.url,w.getString("canonical"))&&w.optString("chapterRevision")==revision&&
                                GalleryListing.retainable(url)&&AdaptiveProviderUrl.samePublisher(chapter.url,url)&&
                                (i!=0||AdaptiveProviderUrl.sameSelection(chapter.url,url)))
                            val selected=pages.subList(Math.toIntExact(start-1L),Math.toIntExact(end))
                            require(selected.all{it.sourcePage?.let{origin->AdaptiveProviderUrl.sameSelection(url,origin)}==true}&&
                                w.getString("pageRosterSha256")==NexusCorpusProtocol.digest(JSONArray(selected.map(Original::wire)).toString()))
                            val next=jsonField(w,"next")
                            require(if(i==windows.lastIndex)next==null else next!=null&&
                                AdaptiveProviderUrl.sameSelection(next,windows[i+1].getString("observation")))
                            expected=Math.addExact(end,1L)
                        }
                        require(expected==pages.size.toLong()+1L)
                    }
                    Proof(r.getString("url"),revision,pages,windows)
                }.getOrNull()}?:run{
                    val index=data.getInt("chapterOrdinal")-1
                    val known=listOfNotNull(chapters.getOrNull(index-1),chapters.getOrNull(index+1)).map{it.url}
                    val expectedVersion=revision?.takeUnless{data.optString("sourceRevisionKind")=="modified"}
                    val observed=readWindows(c,source,chapter.url,data.getDouble("number"),expectedVersion,data.getString("chapterTitle"),
                        known,windowsDir,binding,stop)
                    if(revision!=null&&revision==observed.chapterRevision){
                        val roster=JSONArray(observed.pages.map(Original::wire));val windows=JSONArray(observed.windows)
                        write(receipt,JSONObject().put("schema","nexus.illustrated-reader-census/3").put("binding",binding).put("url",observed.url)
                            .put("chapterRevision",revision).put("total",observed.pages.size).put("windows",windows)
                            .put("windowsSha256",NexusCorpusProtocol.digest(windows.toString()))
                            .put("rosterSha256",NexusCorpusProtocol.digest(roster.toString())).put("pages",roster))
                        windowsDir.deleteRecursively()
                    }else receipt.delete()
                    observed
                }
            }
            for(page in proof.pages){
                active(stop)
                val id=NexusCorpusProtocol.digest(chapter.id+"\nillustrated-page\n"+page.ordinal)
                val suffix=extensions.entries.first{it.value==page.mime}.key
                val meta=JSONObject().put("role","book-page").put("chapterOrdinal",chapterOrdinal)
                    .put("volumeOrdinal",volume).put("chapterTitle",data.getString("chapterTitle")).put("pageOrdinal",page.ordinal)
                    .put("number",data.getDouble("number")).apply{
                        Regex("(?i)\\b(?:volume|vol[.]?)\\s*[-_:#.]?\\s*([0-9]+(?:[._][0-9]+)?)")
                            .find(data.getString("chapterTitle"))?.groupValues?.get(1)?.replace('_','.')?.let{put("originalVolumeLabel",it)}
                    }
                    .put("chapterUrl",chapter.url).put("referer",page.sourcePage?:proof.url).put("sourcePage",page.sourcePage?:proof.url)
                    .put("publisherPageRoster",JSONObject().put("schema","nexus.illustrated-original-roster/1")
                        .put("chapterUrl",proof.url).put("observedPageUrl",page.sourcePage?:proof.url).put("pageOrdinal",page.ordinal).put("pageTotal",proof.pages.size)
                        .put("explicitOriginal",true))
                page.translationOf?.let{relation->meta.put("pageTranslationEvidence",relation.wire()
                    .put("schema","nexus.illustrated-page-translation/1").put("donorPageUrl",page.url)
                    .put("donorChapterUrl",proof.url).put("donorPageOrdinal",page.ordinal))}
                if(page.unresolvedTranslation)meta.put("pageTranslationEvidenceUnresolved",true)
                (page.revision?:proof.chapterRevision)?.let{meta.put("sourceRevision",it)}
                out+=NexusDownloadV11Contract.Member(id,page.url,"page-"+id.take(24)+"."+suffix,page.mime,
                    page.bytes,page.sha,method="direct",metadata=meta.toString())
            }
        }
        require(out.isNotEmpty()&&out.map{it.id}.distinct().size==out.size)
        return out
    }
}
