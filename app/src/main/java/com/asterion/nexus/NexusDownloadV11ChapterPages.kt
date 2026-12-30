package com.asterion.nexus

import android.content.Context
import android.util.AtomicFile
import com.azrael.galleryflow.AdaptiveCatalogueResources
import com.azrael.galleryflow.AdaptiveProviderEngine
import com.azrael.galleryflow.AdaptiveProviderUrl
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.Writer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

/** Positive source-declared pagination of one admitted Written chapter.
 * Every actual page is a distinct source observation, not a title chapter
 * invented from URL patterns. A complete page roster is kept in private
 * work custody and its bodies are read one at a time by the EPUB writer. */
internal object NexusDownloadV11ChapterPages {
    private val p=NexusCorpusProtocol
    private val observed=java.util.WeakHashMap<Document,Roster>()
    internal fun evidence(document:Document)=synchronized(observed){observed[document]}
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Chapter page acquisition paused")}
    private fun read(file:File)=runCatching{JSONObject(AtomicFile(file).readFully().toString(Charsets.UTF_8))}.getOrNull()
    private fun write(file:File,row:JSONObject){
        val atomic=AtomicFile(file);val out=atomic.startWrite()
        try{out.write(row.toString().toByteArray(Charsets.UTF_8));atomic.finishWrite(out)}
        catch(e:Throwable){atomic.failWrite(out);throw e}
    }
    private fun nonBlank(row:JSONObject,key:String)=row.optString(key).takeIf{it.isNotBlank()&&it!="null"}
    private fun actualUrl(base:String,raw:String):String?=raw.takeUnless{'#' in it}
        ?.let{AdaptiveProviderUrl.resolve(base,it)}?.takeIf{AdaptiveProviderUrl.samePublisher(base,it)}
    private fun pageKey(url:String):String=checkNotNull(AdaptiveProviderUrl.parse(url)).let{
        it.host.removePrefix("www.")+it.encodedPath.removeSuffix("/")+(it.encodedQuery?.let{q->"?"+q}.orEmpty())
    }
    private fun chapterRows(doc:Document)=NexusDownloadV11Web.subjects(doc).filter{row->
        val raw=nonBlank(row,"url")?:nonBlank(row,"@id")?:return@filter false
        val exact=actualUrl(doc.location(),raw)?.let{AdaptiveProviderUrl.sameSelection(doc.location(),it)}==true
        val types=when(val t=row.opt("@type")){
            is String->listOf(t)
            is JSONArray->(0 until t.length()).map{t.optString(it)}
            else->emptyList()
        }
        exact&&types.any{it.substringAfterLast('/').substringAfterLast('#')=="Chapter"}
    }
    private fun single(values:List<String>,message:String):String?{
        val exact=values.filter(String::isNotBlank).distinct()
        require(exact.size<=1){message};return exact.singleOrNull()
    }
    private data class Identity(val root:String?,val id:String?,val number:Double?,val revision:String?)
    private fun identity(doc:Document,body:Element,memberUrl:String,listedNumber:Double,first:Boolean,
                         samePage:(String,String)->Boolean):Identity{
        val chapter=chapterRows(doc)
        val roots=listOf("data-chapter-url","data-canonical-chapter","data-reader-chapter-url").filter(body::hasAttr).map{key->
            AdaptiveProviderUrl.resolve(doc.location(),body.attr(key))?.takeIf{samePage(memberUrl,it)}
                ?:throw IOException("Chapter page root is not an exact publisher URL")
        }
        require(roots.all{samePage(memberUrl,it)}){"Chapter page declares a different canonical chapter"}
        val canonicals=doc.select("link[rel~=canonical]").mapNotNull{tag->tag.attr("href").takeIf(String::isNotBlank)}
            .map{AdaptiveProviderUrl.resolve(doc.location(),it)?.takeIf{u->samePage(memberUrl,u)||samePage(doc.location(),u)}
                ?:throw IOException("Chapter page canonical identity is not on its publisher")}
        require(canonicals.all{samePage(memberUrl,it)||samePage(doc.location(),it)}){
            "Chapter page has a contradictory canonical identity"
        }
        val root=if(first||roots.isNotEmpty()||canonicals.any{samePage(memberUrl,it)})memberUrl else null
        val ids=listOfNotNull(body.attr("data-chapter-id").takeIf(String::isNotBlank))+
            chapter.mapNotNull{row->(row.opt("identifier") as? String)?.takeIf(String::isNotBlank)}
        val id=single(ids,"Conflicting explicit page chapter identifiers")
        val rawNumbers=listOfNotNull(body.attr("data-chapter-number").takeIf(String::isNotBlank))+
            chapter.mapNotNull{row->nonBlank(row,"chapterNumber")?:nonBlank(row,"position")}
        val numbers=rawNumbers.map{it.toDoubleOrNull()?.takeIf(Double::isFinite)?:throw IOException("Invalid chapter number")}.distinct()
        require(numbers.size<=1&&numbers.all{it==listedNumber}){"Chapter page number contradicts the admitted title roster"}
        // Only an explicitly chapter-wide revision can qualify cached
        // cross-wake page reuse. A generic page modified date cannot.
        val revision=body.attr("data-chapter-revision").takeIf(String::isNotBlank)
        return Identity(root,id,numbers.singleOrNull(),revision)
    }
    private fun pageLanguage(doc:Document,body:Element):JSONObject{
        val root=NexusDownloadV11BookLanguage.language(body.attr("lang").ifBlank{body.attr("xml:lang")})
        val typed=chapterRows(doc).mapNotNull{NexusDownloadV11BookLanguage.language(it.opt("inLanguage") as? String)}.toSet()
        val inline=body.getAllElements().filter{it.hasAttr("lang")||it.hasAttr("xml:lang")}.mapNotNull{node->
            NexusDownloadV11BookLanguage.language(node.attr("lang").ifBlank{node.attr("xml:lang")})
        }.toSet()
        val declared=listOfNotNull(root).toSet()+typed
        val mixed=(declared+inline).size>1
        val language=if(mixed)"mul" else declared.singleOrNull()?:"und"
        return JSONObject().put("schema","nexus.reader-language/1").put("sourceUrl",doc.location())
            .put("language",language).put("scope",when{mixed->"mixed-scoped-reader";root!=null->"selected-reader-root";typed.size==1->"exact-typed-chapter";else->"unknown"})
            .put("readerRootLanguage",root?:JSONObject.NULL).put("typedChapterLanguages",JSONArray(typed.sorted()))
            .put("inlineLanguages",JSONArray(inline.sorted())).put("independentlyIdentified",false)
    }

    /** Retain only the inert source reader fields needed by chapter output,
     * page proof and media provenance. This is not a new public HTML reader,
     * a raw session dump, or a script/form export. */
    private val attributes=setOf("id","class","itemprop","href","src","alt","title","lang","xml:lang","dir",
        "colspan","rowspan","start","value","type","width","height","data-original-url","data-original","data-full",
        "data-src","data-sha256","data-bytes","data-chapter-page-number","data-page-number","data-current-page",
        "data-chapter-page-count","data-page-count","data-total-pages","data-complete-page","data-page-complete",
        "data-complete-chapter","data-chapter-complete","data-all-pages","data-loaded-page-count","data-image-count",
        "data-illustration-count","data-chapter-url","data-canonical-chapter","data-reader-chapter-url","data-chapter-id",
        "data-chapter-number","data-chapter-revision","data-chapter-next-page","data-has-more","data-next-cursor",
        "data-next-url","data-next-page","data-loading","data-hydration-pending","data-reader-state","aria-busy")
    private val tagName=Regex("[A-Za-z][A-Za-z0-9_.:-]*")
    private fun escaped(out:Writer,raw:String,stop:()->Boolean){
        var from=0
        for(i in raw.indices){
            val ch=raw[i]
            if(i%8192==0)active(stop)
            if(i-from>=8192&&!Character.isLowSurrogate(ch)){out.write(raw,from,i-from);from=i}
            require(!(ch<' '&&ch !in setOf('\t','\n','\r')||ch=='\uFFFE'||ch=='\uFFFF'))
            if(Character.isHighSurrogate(ch))require(i+1<raw.length&&Character.isLowSurrogate(raw[i+1]))
            if(Character.isLowSurrogate(ch))require(i>0&&Character.isHighSurrogate(raw[i-1]))
            val escape=when(ch){'&'->"&amp;";'<'->"&lt;";'>'->"&gt;";'"'->"&quot;";'\''->"&apos;";else->null}
            if(escape!=null){if(i>from)out.write(raw,from,i-from);out.write(escape);from=i+1}
        }
        if(from<raw.length)out.write(raw,from,raw.length-from)
    }
    private fun serialize(body:Element,output:OutputStream,stop:()->Boolean){
        val out=OutputStreamWriter(output.buffered(),Charsets.UTF_8)
        data class Frame(val children:Iterator<Node>,val close:String)
        val stack=java.util.ArrayDeque<Frame>()
        fun open(node:Element){
            val name=node.normalName();require(tagName.matches(name)){"Unsupported source reader element name"}
            require(name !in setOf("script","style","form","input","textarea","select","object","embed","audio","video","canvas","svg","iframe","math")){
                "Unsupported source page content cannot be flattened into a partial chapter"
            }
            out.append("<").append(name)
            for(attr in node.attributes().asList().filter{it.key in attributes}.sortedBy{it.key}){
                out.append(" ").append(attr.key).append("=\"");escaped(out,attr.value,stop);out.append("\"")
            }
            out.append(">")
            stack.addLast(Frame(node.childNodes().iterator(),name))
        }
        open(body)
        while(stack.isNotEmpty()){
            active(stop);val frame=stack.peekLast()
            if(!frame.children.hasNext()){stack.removeLast();out.append("</").append(frame.close).append(">");continue}
            when(val node=frame.children.next()){
                is Element->open(node)
                is TextNode->escaped(out,node.wholeText,stop)
            }
        }
        out.flush()
    }
    private data class Seal(val bytes:Long,val sha:String)
    private fun parse(file:File,url:String,seal:Seal,stop:()->Boolean):Element{
        require(file.canonicalFile==file.absoluteFile&&file.isFile&&file.length()==seal.bytes)
        active(stop)
        // Re-admit the actual page body to the current handset memory, not
        // yesterday's resource decision. Hash and measure actual tag density
        // before any DOM allocation, then fence the parse itself as well.
        val observed=MessageDigest.getInstance("SHA-256");var measured=0L;var tags=0L
        file.inputStream().buffered().use{input->
            val buf=ByteArray(128*1024)
            while(true){
                active(stop);val n=input.read(buf);if(n<0)break;if(n==0)continue
                measured=Math.addExact(measured,n.toLong());require(measured<=seal.bytes)
                for(i in 0 until n)if(buf[i]==60.toByte())tags=Math.addExact(tags,1L)
                observed.update(buf,0,n)
            }
        }
        require(measured==seal.bytes&&p.hex(observed.digest())==seal.sha){"Retained chapter page body changed"}
        val md=MessageDigest.getInstance("SHA-256")
        val doc=AdaptiveCatalogueResources.withAdmission(measured,tags){
            DigestInputStream(file.inputStream().buffered(),md).use{input->Jsoup.parse(input,"UTF-8",url,Parser.xmlParser())}
        }
        require(file.length()==seal.bytes&&p.hex(md.digest())==seal.sha){"Retained chapter page body changed during parse"}
        active(stop)
        return doc.children().singleOrNull()?:throw IOException("Retained chapter page has no exact reader root")
    }
    private fun snapshot(body:Element,url:String,file:File,stop:()->Boolean):Seal{
        require(file.canonicalFile==file.absoluteFile)
        val digest=MessageDigest.getInstance("SHA-256")
        FileOutputStream(file).use{out->
            val bounded=object:OutputStream(){
                override fun write(b:Int){
                    active(stop);if(NexusPhoneBudget.spendable(file.parentFile!!)<1L)throw IOException("Insufficient private chapter page storage")
                    out.write(b)
                }
                override fun write(b:ByteArray,off:Int,len:Int){
                    active(stop);if(NexusPhoneBudget.spendable(file.parentFile!!)<len.toLong())throw IOException("Insufficient private chapter page storage")
                    out.write(b,off,len)
                }
            }
            serialize(body,DigestOutputStream(bounded,digest),stop)
            out.fd.sync()
        }
        val seal=Seal(file.length(),p.hex(digest.digest()));require(seal.bytes>0)
        val reopened=parse(file,url,seal,stop)
        val again=MessageDigest.getInstance("SHA-256")
        val sink=object:OutputStream(){
            override fun write(b:Int){}
            override fun write(b:ByteArray,off:Int,len:Int){}
        }
        serialize(reopened,DigestOutputStream(sink,again),stop)
        require(p.hex(again.digest())==seal.sha){"Chapter page source tree cannot round-trip exactly"}
        return seal
    }

    internal data class Page(val ordinal:Long,val total:Long,val sourceUrl:String,val bodySha256:String,val bodyBytes:Long,
                             val proof:String,val chapterRoot:String?,val chapterId:String?,val chapterNumber:Double?,
                             val chapterRevision:String?,val next:String?,val languageAuthority:JSONObject,val file:File){
        fun provenance()=JSONObject().put("ordinal",ordinal).put("total",total).put("sourceUrl",sourceUrl)
            .put("bodySha256",bodySha256).put("bodyBytes",bodyBytes).put("proof",proof)
            .put("chapterRoot",chapterRoot?:JSONObject.NULL).put("chapterId",chapterId?:JSONObject.NULL)
            .put("chapterNumber",chapterNumber?:JSONObject.NULL).put("chapterRevision",chapterRevision?:JSONObject.NULL)
            .put("next",next?:JSONObject.NULL)
        fun languageWire()=JSONObject().put("ordinal",ordinal).put("total",total).put("sourceUrl",sourceUrl)
            .put("bodySha256",bodySha256).put("bodyBytes",bodyBytes).put("authority",languageAuthority)
        fun body(stop:()->Boolean)=parse(file,sourceUrl,Seal(bodyBytes,bodySha256),stop)
    }
    internal data class Roster(val sourceUrl:String,val binding:String,val pages:List<Page>){
        fun pagesWire()=JSONArray(pages.map{it.provenance()})
        fun pageLanguages()=JSONArray(pages.map{it.languageWire()})
    }
    private fun pageFile(root:File,ordinal:Long)=File(root,"page-$ordinal.xhtml")
    private fun receiptFile(root:File,ordinal:Long)=File(root,"page-$ordinal.json")
    private fun stored(root:File,binding:String,ordinal:Long,total:Long,url:String,memberUrl:String,revision:String,
                       firstId:String?,listedNumber:Double,stop:()->Boolean,samePage:(String,String)->Boolean):Page?{
        val file=pageFile(root,ordinal);val receipt=receiptFile(root,ordinal)
        if(receipt.canonicalFile!=receipt.absoluteFile||file.canonicalFile!=file.absoluteFile)return null
        val row=read(receipt)?:return null
        val actualPageUrl=row.optString("sourceUrl")
        if(row.optString("binding")!=binding||row.optLong("ordinal")!=ordinal||row.optLong("total")!=total||
            !samePage(url,actualPageUrl)||row.optString("chapterRevision")!=revision)return null
        val sha=row.optString("bodySha256");val bytes=row.optLong("bodyBytes")
        if(!p.sha.matches(sha)||bytes<=0L)return null
        val canonical=nonBlank(row,"chapterRoot");val chapterId=nonBlank(row,"chapterId")
        val number=row.opt("chapterNumber")?.takeUnless{it==JSONObject.NULL}?.toString()?.toDoubleOrNull()
        if(canonical!=memberUrl&&(firstId==null||chapterId!=firstId||number!=listedNumber))return null
        if(firstId!=null&&chapterId!=null&&chapterId!=firstId)return null
        if(number!=null&&number!=listedNumber)return null
        val next=nonBlank(row,"next")
        if((ordinal<total)!=(next!=null)||next!=null&&actualUrl(actualPageUrl,next)!=next)return null
        val proof=row.optString("proof")
        if(proof !in setOf("complete-static-http-body","rendered-explicit-complete-page"))return null
        val language=row.optJSONObject("languageAuthority")?:return null
        if(language.optString("schema")!="nexus.reader-language/1"||language.optString("sourceUrl")!=actualPageUrl||
            language.optBoolean("independentlyIdentified",true))return null
        val page=Page(ordinal,total,actualPageUrl,sha,bytes,proof,canonical,chapterId,number,revision,next,language,file)
        return try{
            val body=page.body(stop)
            require(NexusDownloadV11WrittenChapter.pageExtent(body)==NexusDownloadV11WrittenChapter.PageExtent(ordinal,total))
            page
        }catch(e:Exception){active(stop);null}
    }
    private fun retain(root:File,binding:String,page:Page,temporary:File):Page{
        val target=pageFile(root,page.ordinal);val receipt=receiptFile(root,page.ordinal)
        require(target.canonicalFile==target.absoluteFile&&receipt.canonicalFile==receipt.absoluteFile)
        Files.move(temporary.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING)
        val actual=page.copy(file=target)
        write(receipt,actual.provenance().put("binding",binding).put("languageAuthority",actual.languageAuthority))
        return actual
    }

    /** Follow only a positively observed selected chapter continuation.
     * Explicit next-page controls can use an unfamiliar URL shape, but
     * must name the next ordinal in the actual reader scope, and the page
     * reached must independently bind the canonical chapter and ordinal. */
    private fun next(doc:Document,body:Element,ordinal:Long,total:Long,continuation:AdaptiveProviderEngine.Continuation,knownChapterUrls:List<String>,samePage:(String,String)->Boolean):String?{
        val direct=body.attr("data-chapter-next-page").takeIf{it.isNotBlank()&&it.lowercase() !in setOf("false","0")}?.let{raw->
            actualUrl(doc.location(),raw)?:throw IOException("Chapter next-page declaration is not a publisher URL")
        }
        val controls=body.select("a[href][data-chapter-page-number],a[href][data-page-number]").filter{node->
            val n=node.attr("data-chapter-page-number").ifBlank{node.attr("data-page-number")}.toLongOrNull()
            ordinal<total&&n==ordinal+1L
        }.map{actualUrl(doc.location(),it.attr("href"))?:throw IOException("Chapter page link is outside its publisher")}
        val explicit=(listOfNotNull(direct)+controls).distinct()
        require(explicit.size<=1){"Chapter page has divergent next URLs"}
        val declared=explicit.singleOrNull()
        require(declared==null||continuation.address==null||AdaptiveProviderUrl.sameSelection(declared,continuation.address)){"Chapter next-page controls disagree"}
        if(ordinal==total){
            require(!continuation.blocked&&continuation.address==null&&declared==null){"Terminal chapter page still has unresolved continuation"}
            return null
        }
        // The exact reader can positively name an opaque next-page URL
        // not recognized by the generic pager. Admit it only if every
        // other explicit next URL agrees or is an already known adjacent
        // title chapter; the reached page must independently re-prove its
        // canonical chapter and ordinal before it joins this roster.
        if(continuation.blocked){
            val exactDeclared=declared?:throw IOException("Chapter source has unresolved next-page controls")
            val competitors=doc.select("a[rel~=next],link[rel~=next],[data-next-url]").filter{
                it.closest("aside,.related,.recommendations,.recommended,.ads,.advertisement,.carousel,[hidden],[disabled],[aria-disabled=true]")==null
            }.flatMap{node->listOf(node.attr("href"),node.attr("data-next-url")).filter(String::isNotBlank)}
                .map{raw->
                    val resolved=AdaptiveProviderUrl.resolve(doc.location(),raw)
                    if(resolved!=null&&knownChapterUrls.any{samePage(it,resolved)})resolved
                    else actualUrl(doc.location(),raw)?:throw IOException("Unresolved competing chapter next URL")
                }
            require(competitors.all{candidate->AdaptiveProviderUrl.sameSelection(exactDeclared,candidate)||
                knownChapterUrls.any{samePage(it,candidate)}}){
                "Competing chapter next-page controls"
            }
        }
        val next=declared?:continuation.address
            ?:throw IOException("Chapter page roster has an unobserved next page")
        return actualUrl(doc.location(),next)?:throw IOException("Chapter next page leaves the selected publisher")
    }

    fun assemble(c:Context,source:NexusDownloadV11Contract.Source,work:NexusDownloadV11Contract.Work,
                 member:NexusDownloadV11Contract.Member,destination:File,firstDoc:Document,listedNumber:Double,knownChapterUrls:List<String>,
                 continuation:(Document)->AdaptiveProviderEngine.Continuation,stop:()->Boolean,
                 pageLoader:((String)->Document)?=null,samePage:(String,String)->Boolean={a,b->AdaptiveProviderUrl.sameSelection(a,b)}):Document{
        require(samePage(member.url,firstDoc.location())){"Publisher returned another first chapter page"}
        val (firstBody,firstProof)=NexusDownloadV11WrittenChapter.sourceReader(firstDoc,stop)
        val extent=NexusDownloadV11WrittenChapter.pageExtent(firstBody)
        val firstNext=continuation(firstDoc)
        val firstIdentity=identity(firstDoc,firstBody,member.url,listedNumber,true,samePage)
        val listedMetadata=JSONObject(member.metadata)
        val listedRevision=listedMetadata.optString("sourceRevision").takeIf{it.isNotBlank()&&it!="null"&&
            listedMetadata.optString("sourceRevisionKind")=="version"}
        require(listedRevision==null||firstIdentity.revision==null||listedRevision==firstIdentity.revision){
            "Actual chapter revision conflicts with the current admitted title roster"
        }
        if(extent==null||extent.total==1L){
            require(extent==null||extent.ordinal==1L)
            if(extent!=null)next(firstDoc,firstBody,1L,1L,firstNext,knownChapterUrls,samePage)
            else require(!firstNext.blocked&&firstNext.address==null&&(firstBody.attr("data-chapter-next-page").isBlank()||firstBody.attr("data-chapter-next-page").lowercase() in setOf("false","0"))){
                "Chapter reader exposes additional unresolved pages"
            }
            return firstDoc
        }
        require(extent.ordinal==1L&&extent.total>1L){"Selected chapter did not begin at its declared first page"}
        val total=extent.total
        require(firstProof in setOf("complete-static-http-body","rendered-explicit-complete-page")&&
            (firstProof!="complete-static-http-body"||NexusDownloadV11WrittenChapter.staticPageReady(firstDoc,stop))){
            "First chapter page remains unfinished"
        }

        val nextUrl=checkNotNull(next(firstDoc,firstBody,1L,total,firstNext,knownChapterUrls,samePage))
        val parent=checkNotNull(destination.parentFile).canonicalFile
        val cache=File(parent,destination.name+".reader-pages")
        require(cache.canonicalFile==cache.absoluteFile&&(cache.isDirectory||cache.mkdirs()))
        val temporaryFirst=File(cache,"current-first.part")
        val firstSeal=snapshot(firstBody,firstDoc.location(),temporaryFirst,stop)
        val firstLanguage=pageLanguage(firstDoc,firstBody)
        val binding=p.digest(JSONObject().put("schema","nexus.chapter-pages/1").put("source",source.id).put("work",work.id)
            .put("edition",work.edition).put("member",member.id).put("metadata",member.metadata).put("root",member.url)
            .put("firstSha256",firstSeal.sha).put("firstBytes",firstSeal.bytes).put("total",total).put("firstNext",nextUrl)
            .put("firstOrigin",firstDoc.location()).put("firstProof",firstProof).put("firstLanguage",firstLanguage)
            .put("firstId",firstIdentity.id?:JSONObject.NULL).put("chapterRevision",firstIdentity.revision?:JSONObject.NULL)
            .apply{if(pageLoader!=null)put("transportScope","native-known-reader")}.toString())
        val root=File(cache,binding)
        require(root.canonicalFile==root.absoluteFile&&(root.isDirectory||root.mkdirs()))
        val pages=mutableListOf<Page>()
        val first=Page(1L,total,firstDoc.location(),firstSeal.sha,firstSeal.bytes,firstProof,member.url,firstIdentity.id,
            listedNumber,firstIdentity.revision,nextUrl,firstLanguage,temporaryFirst)
        pages+=retain(root,binding,first,temporaryFirst)
        val visited=hashSetOf(pageKey(member.url),pageKey(first.sourceUrl))
        var ordinal=2L;var url=nextUrl
        var observedRevision=firstIdentity.revision
        var retainedUsed=false;var reusable=firstIdentity.revision!=null
        while(true){
            active(stop)
            require(visited.add(pageKey(url))){"Chapter page continuation repeated a source URL"}
            val retained=if(reusable)firstIdentity.revision?.let{revision->stored(root,binding,ordinal,total,url,member.url,revision,firstIdentity.id,listedNumber,stop,samePage)}else null
            if(retained!=null)retainedUsed=true
            val page=retained?:run{
                val doc=pageLoader?.invoke(url)?:NexusDownloadV11Web.fullWrittenChapter(c,source,url,stop,allowPage=true)
                require(samePage(url,doc.location())){"Publisher returned another chapter page"}
                val (body,proof)=NexusDownloadV11WrittenChapter.sourceReader(doc,stop)
                require(proof in setOf("complete-static-http-body","rendered-explicit-complete-page")&&
                    (proof!="complete-static-http-body"||NexusDownloadV11WrittenChapter.staticPageReady(doc,stop))){
                    "Selected chapter page remains unfinished"
                }
                require(NexusDownloadV11WrittenChapter.pageExtent(body)==NexusDownloadV11WrittenChapter.PageExtent(ordinal,total)){
                    "Chapter page ordinal or total does not agree with the exact source roster"
                }
                val identity=identity(doc,body,member.url,listedNumber,false,samePage)
                require(identity.root==member.url||firstIdentity.id!=null&&identity.id==firstIdentity.id&&identity.number==listedNumber){
                    "Page does not positively bind the original canonical chapter"
                }
                if(firstIdentity.id!=null&&identity.id!=null)require(identity.id==firstIdentity.id){
                    "Page declares a contradictory chapter identity"
                }
                if(observedRevision!=null&&identity.revision!=null)require(observedRevision==identity.revision){"Chapter-wide revision changed during acquisition"}
                if(observedRevision==null)observedRevision=identity.revision
                if(firstIdentity.revision==null||identity.revision==null){
                    reusable=false
                    if(retainedUsed){
                        // An unversioned fresh continuation cannot certify
                        // a chapter pieced together from prior cached pages.
                        root.deleteRecursively()
                        throw IOException("Current unversioned chapter continuation requires a fresh complete reader pass")
                    }
                }
                val next=next(doc,body,ordinal,total,continuation(doc),knownChapterUrls,samePage)
                val temp=File(root,"page-$ordinal.part")
                val seal=snapshot(body,doc.location(),temp,stop)
                val current=Page(ordinal,total,doc.location(),seal.sha,seal.bytes,proof,identity.root,identity.id,identity.number,
                    identity.revision,next,pageLanguage(doc,body),temp)
                retain(root,binding,current,temp)
            }
            require(page.ordinal==ordinal&&page.total==total)
            pages+=page
            if(ordinal==total){require(page.next==null);break}
            url=checkNotNull(page.next);ordinal=Math.addExact(ordinal,1L)
        }
        require(pages.size.toLong()==total){"Chapter page roster is incomplete"}
        // Synthetic document is only a handle for the independently
        // observed disk roster. Do not combine the chapter DOM in memory or
        // present this placeholder as publisher content.
        val handle=Jsoup.parse("<html><head><title></title></head><body></body></html>",member.url)
        synchronized(observed){observed[handle]=Roster(member.url,binding,pages.toList())}
        return handle
    }
}
