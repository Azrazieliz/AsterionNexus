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
    private const val pending="[aria-busy=true],[data-loading=true],[data-has-more=true],[data-has-next-page=true]"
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
                        val translationOf:TranslationOf?=null,val unresolvedTranslation:Boolean=false){
        fun wire()=JSONObject().put("ordinal",ordinal).put("url",url).put("mime",mime)
            .put("bytes",bytes?:JSONObject.NULL).put("sha256",sha?:JSONObject.NULL).put("revision",revision?:JSONObject.NULL)
            .put("translationOf",translationOf?.wire()?:JSONObject.NULL).put("unresolvedTranslation",unresolvedTranslation)
    }
    private fun unpack(o:JSONObject)=Original(o.getLong("ordinal"),o.getString("url"),o.getString("mime"),
        o.optLong("bytes",-1).takeIf{it>0},jsonField(o,"sha256"),jsonField(o,"revision"),
        o.optJSONObject("translationOf")?.let(::translationRead),o.optBoolean("unresolvedTranslation"))
    data class Proof(val url:String,val chapterRevision:String?,val pages:List<Original>)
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
        active(stop)
        require(AdaptiveProviderUrl.sameSelection(url,doc.location()))
        val candidatesRoots=doc.select(scope).filter{it.closest(excluded)==null}
        val root=candidatesRoots.filter{candidate->candidate.parents().none{it in candidatesRoots}}.singleOrNull()
            ?:error("Illustrated reader has no unique positively scoped page roster")
        require(root.closest(pending)==null&&root.select(pending).isEmpty()){"Illustrated reader declares unfinished pages"}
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
        val revisions=(listOfNotNull(field(root,"data-chapter-revision"))+
            typed.mapNotNull{jsonField(it,"version")?:jsonField(it,"dateModified")}).distinct()
        require(revisions.size<=1&&(chapterRevision==null||revisions.isEmpty()||revisions.single()==chapterRevision)){
            "Illustrated chapter revision changed during enumeration"
        }
        val totals=listOfNotNull(number(root,listOf("data-page-count","data-total-pages","data-original-page-count")))+
            typed.flatMap{row->listOf("numberOfPages","pageCount","totalPages").mapNotNull{jsonField(row,it)}}
                .map{it.toLongOrNull()?:error("Invalid typed illustrated page total")}
        val total=totals.firstOrNull()?:error("Illustrated reader has no positive page total")
        require(total>0&&totals.all{it==total}){"Conflicting illustrated page totals"}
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
                relation.first,relation.second)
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
        require(found.size.toLong()==total&&found.keys.sorted().withIndex().all{(i,n)->n==i.toLong()+1}){
            "Illustrated reader page roster is not complete"
        }
        return Proof(doc.location(),revisions.singleOrNull(),found.values.sortedBy{it.ordinal})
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
            val cached=read(receipt)?.takeIf{r->revision!=null&&r.optString("schema")=="nexus.illustrated-reader-census/2"&&r.optString("binding")==binding&&
                r.optString("chapterRevision")==revision&&AdaptiveProviderUrl.sameSelection(chapter.url,r.optString("url"))}
            val proof=cached?.let{r->runCatching{
                val roster=r.getJSONArray("pages")
                require(r.getLong("total")==roster.length().toLong()&&r.getString("rosterSha256")==NexusCorpusProtocol.digest(roster.toString()))
                val pages=List(roster.length()){unpack(roster.getJSONObject(it))}
                require(pages.isNotEmpty()&&pages.withIndex().all{(i,page)->page.ordinal==i.toLong()+1&&
                    GalleryListing.retainable(page.url)&&page.mime in extensions.values&&
                    (page.sha==null||page.sha.matches(Regex("[0-9a-f]{64}")))})
                Proof(r.getString("url"),revision,pages)
            }.getOrNull()}?:run{
                val document=NexusDownloadV11Web.illustratedChapter(c,source,chapter.url,stop)
                val observed=prove(document,chapter.url,data.getDouble("number"),revision,data.getString("chapterTitle"),
                    NexusDownloadV11Web.subjects(document),stop)
                val copy=document.clone()
                val index=data.getInt("chapterOrdinal")-1
                val known=listOfNotNull(chapters.getOrNull(index-1),chapters.getOrNull(index+1)).map{it.url}
                for(control in copy.select("a[href],link[rel],[data-next-url],[data-next-page]")){
                    val addresses=listOf("href","data-next-url","data-next-page").mapNotNull{field(control,it)}
                    if(addresses.isNotEmpty()&&addresses.all{raw->
                        !raw.all(Char::isDigit)&&absolute(document.location(),raw)?.let{u->known.any{AdaptiveProviderUrl.sameSelection(it,u)}}==true
                    })control.remove()
                }
                val continuation=NexusDownloadV11Web.writtenContinuation(copy,source)
                require(!continuation.blocked&&continuation.address==null){"Illustrated reader has unobserved additional pages"}
                if(revision!=null&&revision==observed.chapterRevision){
                    val roster=JSONArray(observed.pages.map(Original::wire))
                    write(receipt,JSONObject().put("schema","nexus.illustrated-reader-census/2").put("binding",binding).put("url",observed.url)
                        .put("chapterRevision",revision).put("total",observed.pages.size)
                        .put("rosterSha256",NexusCorpusProtocol.digest(roster.toString())).put("pages",roster))
                }else receipt.delete()
                observed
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
                    .put("chapterUrl",chapter.url).put("referer",proof.url).put("sourcePage",proof.url)
                    .put("publisherPageRoster",JSONObject().put("schema","nexus.illustrated-original-roster/1")
                        .put("chapterUrl",proof.url).put("pageOrdinal",page.ordinal).put("pageTotal",proof.pages.size)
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
